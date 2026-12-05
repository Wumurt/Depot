package ru.depot.core

import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import java.io.IOException
import java.net.URI
import java.net.URLEncoder
import java.time.Instant
import javax.crypto.AEADBadTagException
import java.util.UUID

data class GoogleDriveConfig(val account: String, override val passphrase: String) : CloudConnection {
    init {
        require(account.isNotBlank() && account.length <= 254) { "Выберите аккаунт Google" }
        require(passphrase.length >= 12) { "Фраза шифрования должна содержать минимум 12 символов" }
    }
}

internal const val driveAppDataScope = "https://www.googleapis.com/auth/drive.appdata"

private const val driveFiles = "https://www.googleapis.com/drive/v3/files"
private const val driveUploads = "https://www.googleapis.com/upload/drive/v3/files"
private const val snapshotPrefix = "depot-v1-"
private const val mediaType = "application/octet-stream"
private val snapshotName = Regex("${snapshotPrefix}[0-9a-f]{8}(-[0-9a-f]{4}){3}-[0-9a-f]{12}\\.encrypted")
private val fileId = Regex("[A-Za-z0-9_-]+")

internal class DriveTokenExpired : IOException("Google Диск отклонил авторизацию")

internal class GoogleDriveRemote(private val http: Http, token: String, device: String) {
    private val headers = mapOf("Authorization" to "Bearer $token")
    private val ownName = "$snapshotPrefix${UUID.fromString(device)}.encrypted"

    private data class Snapshot(val id: String, val name: String, val created: Instant, val generation: String)
    private data class CloudRead(val book: Book, val own: Snapshot?, val generation: String?)

    fun sync(local: Book, passphrase: String): Book {
        val cloud = read(passphrase)
        val merged = local.merge(cloud.book)
        if (cloud.generation == null || merged != cloud.book) {
            val bytes = CloudCipher.encrypt(Codec.encodeBook(merged), passphrase)
            if (cloud.own == null || !upload(cloud.own.id, null, bytes)) {
                val generation = cloud.generation ?: UUID.randomUUID().toString()
                val metadata = JSONObject().put("name", ownName).put("mimeType", mediaType)
                    .put("parents", JSONArray().put("appDataFolder"))
                    .put("appProperties", JSONObject().put("depotGeneration", generation))
                upload(null, metadata, bytes)
            }
        }
        // Confirm the initial phrase against any other installation that created its first snapshot concurrently.
        return if (cloud.generation == null) merged.merge(read(passphrase).book) else merged
    }

    private fun read(passphrase: String): CloudRead {
        var cloud = Book()
        var generation: String? = null
        var own: Snapshot? = null
        for (snapshot in listSnapshots()) {
            val reply = http.exchange(Request("$driveFiles/${snapshot.id}?alt=media", headers = headers))
            if (reply.code == 404) continue
            reply.checkSuccess()
            val book = try {
                Codec.book(CloudCipher.decrypt(reply.body, passphrase))
            } catch (failure: AEADBadTagException) {
                // A competing first upload can have a different phrase. The oldest snapshot establishes
                // the active phrase. Preserve the competing snapshot and keep its installation's data local.
                if (generation == null || generation == snapshot.generation) throw failure
                continue
            }
            cloud = cloud.merge(book)
            if (generation == null) generation = snapshot.generation
            if (snapshot.name == ownName && own == null) own = snapshot
        }
        return CloudRead(cloud, own, generation)
    }

    private fun listSnapshots(): List<Snapshot> {
        val fields = "nextPageToken,incompleteSearch,files(id,name,createdTime,appProperties)".encoded()
        val query = "trashed = false and name contains '$snapshotPrefix'".encoded()
        val listed = mutableListOf<Snapshot>()
        val seenPages = mutableSetOf<String>()
        var page: String? = null
        do {
            val url = "$driveFiles?spaces=appDataFolder&pageSize=100&q=$query&fields=$fields" +
                page?.let { "&pageToken=${it.encoded()}" }.orEmpty()
            val reply = http.exchange(Request(url, headers = headers))
            reply.checkSuccess()
            try {
                val json = JSONObject(reply.body.decodeToString())
                if (json.optBoolean("incompleteSearch")) throw IOException("Google Диск вернул неполный список файлов")
                val files = if (json.has("files")) json.getJSONArray("files") else JSONArray()
                for (i in 0 until files.length()) {
                    val file = files.getJSONObject(i)
                    val name = file.getString("name")
                    if (!snapshotName.matches(name)) continue
                    val id = file.getString("id")
                    if (!fileId.matches(id)) throw IOException("Некорректный идентификатор файла Google Диска")
                    val created = file.optString("createdTime").takeIf(String::isNotBlank)?.let(Instant::parse) ?: Instant.EPOCH
                    val generation = file.optJSONObject("appProperties")?.optString("depotGeneration").orEmpty()
                    listed += Snapshot(id, name, created, generation)
                }
                page = json.optString("nextPageToken").takeIf(String::isNotBlank)
                if (page != null && !seenPages.add(page)) throw IOException("Google Диск вернул повторяющуюся страницу")
            } catch (error: JSONException) {
                throw IOException("Некорректный ответ Google Диска", error)
            }
        } while (page != null)
        return listed.distinctBy(Snapshot::id).sortedWith(compareBy(Snapshot::created, Snapshot::id))
    }

    private fun upload(id: String?, metadata: JSONObject?, bytes: ByteArray): Boolean {
        val target = id?.let { "$driveUploads/$it" } ?: driveUploads
        val uploadHeaders = headers + mapOf(
            "X-Upload-Content-Type" to mediaType,
            "X-Upload-Content-Length" to bytes.size.toString(),
        )
        val body = metadata?.toString()?.encodeToByteArray() ?: ByteArray(0)
        val initial = http.exchange(Request("$target?uploadType=resumable", if (id == null) "POST" else "PATCH",
            if (metadata != null) uploadHeaders + ("Content-Type" to "application/json; charset=UTF-8") else uploadHeaders, body))
        if (id != null && initial.code == 404) return false
        initial.checkSuccess()
        val session = initial.location?.let { runCatching { URI(it) }.getOrNull() }
        if (session?.scheme != "https" || session.host != "www.googleapis.com" || session.port != -1 ||
            session.rawUserInfo != null || session.rawFragment != null ||
            !session.rawPath.startsWith("/upload/drive/v3/files") || session.rawQuery.isNullOrBlank()
        ) throw IOException("Google Диск не вернул адрес загрузки")
        http.exchange(Request(session.toString(), "PUT", mapOf("Content-Type" to mediaType), bytes)).checkSuccess()
        return true
    }

    private fun Reply.checkSuccess() {
        when (code) {
            in 200..299 -> return
            401 -> throw DriveTokenExpired()
            403 -> throw IOException("Google Диск отклонил доступ. Проверьте разрешение и настройки проекта Google Cloud.")
            else -> throw IOException("Google Диск ответил HTTP $code")
        }
    }

    private fun String.encoded() = URLEncoder.encode(this, Charsets.UTF_8.name())
}
