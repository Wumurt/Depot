package ru.depot

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import ru.depot.core.*
import java.io.IOException
import java.time.Instant
import javax.crypto.AEADBadTagException

class GoogleDriveSyncTest {
    private val phrase = "тестовая фраза общего хранилища"
    private val firstDevice = "f4327ae3-96b7-4ab1-916a-bd76f7f60d5a"
    private val secondDevice = "0b4a0ed2-ebf4-4fc7-9516-204e8c0b6698"

    @Test fun overlappingFirstUploadsKeepBothDevicesAndLaterEdits() {
        val server = DriveServer()
        val first = GoogleDriveRemote(server, "token", firstDevice)
        val second = GoogleDriveRemote(server, "token", secondDevice)
        val firstBook = Book(portfolios = listOf(Portfolio("one", "Первый", Stamp(1, firstDevice))))
        val secondBook = Book(portfolios = listOf(Portfolio("two", "Второй", Stamp(1, secondDevice))))
        server.beforeCreate = { assertEquals(secondBook, second.sync(secondBook, phrase)) }
        val combined = firstBook.merge(secondBook)
        assertEquals(combined, first.sync(firstBook, phrase))
        assertEquals(2, server.files.size)
        assertTrue(server.files.values.all { it.bytes.decodeToString().startsWith("DEPOT-1\n") })
        assertEquals(combined, first.sync(firstBook, phrase))
        assertEquals(combined, second.sync(secondBook, phrase))
        assertEquals(2, server.writes)

        val deleted = combined.copy(portfolios = combined.portfolios.map {
            if (it.id == "one") it.copy(deleted = true, stamp = Stamp(2, firstDevice)) else it
        })
        assertEquals(deleted, first.sync(deleted, phrase))
        assertEquals(deleted, second.sync(secondBook, phrase))
        assertEquals(2, server.files.size)
        assertEquals(3, server.writes)
    }

    @Test fun simultaneousFirstConnectionsWithDifferentPhrasesCanRecover() {
        val server = DriveServer()
        val first = GoogleDriveRemote(server, "token", firstDevice)
        val second = GoogleDriveRemote(server, "token", secondDevice)
        val firstBook = Book(portfolios = listOf(Portfolio("one", "Первый")))
        val secondBook = Book(portfolios = listOf(Portfolio("two", "Второй")))
        val wrongPhrase = "другая фраза шифрования"
        server.beforeCreate = { assertEquals(firstBook, first.sync(firstBook, phrase)) }
        assertThrows(AEADBadTagException::class.java) { second.sync(secondBook, wrongPhrase) }
        assertThrows(AEADBadTagException::class.java) { second.sync(secondBook, wrongPhrase) }
        assertEquals(firstBook, first.sync(firstBook, phrase))
        val combined = firstBook.merge(secondBook)
        assertEquals(combined, second.sync(secondBook, phrase))
        assertEquals(combined, first.sync(firstBook, phrase))
    }

    @Test fun wrongPhraseAndIncompleteListingsPreventUploads() {
        val server = DriveServer()
        val first = GoogleDriveRemote(server, "token", firstDevice)
        val second = GoogleDriveRemote(server, "token", secondDevice)
        val original = Book(portfolios = listOf(Portfolio("one", "Первый")))
        val local = Book(portfolios = listOf(Portfolio("two", "Второй")))
        first.sync(original, phrase)
        assertThrows(AEADBadTagException::class.java) { second.sync(local, "другая фраза шифрования") }
        server.incomplete = true
        assertThrows(IOException::class.java) { second.sync(local, phrase) }
        assertEquals(1, server.writes)
    }

    @Test fun anEmptyBookStillEstablishesTheEncryptionPhrase() {
        val server = DriveServer()
        val first = GoogleDriveRemote(server, "token", firstDevice)
        val second = GoogleDriveRemote(server, "token", secondDevice)
        assertEquals(Book(), first.sync(Book(), phrase))
        assertThrows(AEADBadTagException::class.java) { second.sync(Book(), "другая фраза шифрования") }
        assertEquals(Book(), second.sync(Book(), phrase))
        assertEquals(1, server.writes)
    }

    @Test fun paginatedListingsAndDeletedFilesStillAllowRecovery() {
        val server = DriveServer()
        val first = GoogleDriveRemote(server, "token", firstDevice)
        val second = GoogleDriveRemote(server, "token", secondDevice)
        val book = Book(portfolios = listOf(Portfolio("one", "Первый")))
        first.sync(book, phrase)
        server.paginate = true
        assertEquals(book, second.sync(Book(), phrase))
        assertEquals(1, server.writes)
        server.files.clear()
        assertEquals(book, first.sync(book, phrase))
        assertEquals(2, server.writes)
    }

    @Test fun uploadsLargeBooksAndRejectsAnUntrustedSessionLocation() {
        val server = DriveServer()
        val remote = GoogleDriveRemote(server, "token", firstDevice)
        val note = "x".repeat(1000)
        val book = Book(properties = List(4800) { i ->
            Property("property-%05d".format(java.util.Locale.ROOT, i), "Актив", Category.OTHER,
                Money(java.math.BigDecimal.ONE, Fx.RUB), null, null, note)
        })
        server.locationOverride = "https://example.org/upload/drive/v3/files?upload_id=test"
        assertThrows(IOException::class.java) { remote.sync(book, phrase) }
        assertEquals(0, server.writes)
        server.locationOverride = null
        assertEquals(book, remote.sync(book, phrase))
        assertTrue(server.files.values.single().bytes.size > 5_000_000)
    }

    private class DriveServer : Http {
        data class File(val name: String, val bytes: ByteArray, val generation: String, val created: Instant)
        private data class Upload(val id: String, val name: String, val generation: String, val size: Int)

        val files = linkedMapOf<String, File>()
        private val sessions = mutableMapOf<String, Upload>()
        private var nextSession = 0
        var locationOverride: String? = null
        var beforeCreate: (() -> Unit)? = null
        var writes = 0
        var incomplete = false
        var paginate = false

        override fun exchange(request: Request): Reply {
            if (request.method == "PUT") assertNull(request.headers["Authorization"])
            else assertEquals("Bearer token", request.headers["Authorization"])
            val url = request.url
            assertTrue(url.startsWith("https://www.googleapis.com/"))
            val id = url.substringBefore('?').substringAfterLast('/')
            return when {
                request.method == "GET" && id == "files" -> list(url)
                request.method == "GET" && url.endsWith("?alt=media") ->
                    files[id]?.let { Reply(200, it.bytes) } ?: Reply(404, byteArrayOf())
                request.method == "POST" && url.endsWith("files?uploadType=resumable") -> begin(request, null)
                request.method == "PATCH" && url.endsWith("?uploadType=resumable") -> begin(request, id)
                request.method == "PUT" -> finish(url.substringAfter("upload_id="), request)
                else -> throw AssertionError(request)
            }
        }

        private fun list(url: String): Reply {
            assertTrue(url.contains("spaces=appDataFolder"))
            val response = JSONObject().put("incompleteSearch", incomplete)
            if (paginate && !url.contains("pageToken=next")) {
                response.put("nextPageToken", "next").put("files", JSONArray())
            } else {
                response.put("files", JSONArray(files.map { (id, file) ->
                    JSONObject().put("id", id).put("name", file.name).put("createdTime", file.created.toString())
                        .put("appProperties", JSONObject().put("depotGeneration", file.generation))
                }))
            }
            return Reply(200, response.toString().encodeToByteArray())
        }

        private fun begin(request: Request, id: String?): Reply {
            val size = requireNotNull(request.headers["X-Upload-Content-Length"]).toInt()
            val session = "session-${nextSession++}"
            val upload = if (id == null) {
                beforeCreate?.also { beforeCreate = null }?.invoke()
                val metadata = JSONObject(requireNotNull(request.body).decodeToString())
                assertEquals("appDataFolder", metadata.getJSONArray("parents").getString(0))
                Upload("file-$session", metadata.getString("name"),
                    metadata.getJSONObject("appProperties").getString("depotGeneration"), size)
            } else {
                val existing = files[id] ?: return Reply(404, byteArrayOf())
                Upload(id, existing.name, existing.generation, size)
            }
            sessions[session] = upload
            val location = locationOverride
                ?: "https://www.googleapis.com/upload/drive/v3/files?uploadType=resumable&upload_id=$session"
            return Reply(200, byteArrayOf(), location = location)
        }

        private fun finish(session: String, request: Request): Reply {
            val upload = sessions.remove(session) ?: throw AssertionError("Unknown upload session")
            val bytes = requireNotNull(request.body)
            assertEquals(upload.size, bytes.size)
            assertEquals("application/octet-stream", request.headers["Content-Type"])
            val created = files[upload.id]?.created ?: Instant.EPOCH.plusSeconds(writes.toLong())
            files[upload.id] = File(upload.name, bytes, upload.generation, created)
            writes++
            return Reply(200, byteArrayOf())
        }
    }
}
