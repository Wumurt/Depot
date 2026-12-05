package ru.depot.data

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.AtomicFile
import ru.depot.core.*
import org.json.JSONObject
import java.io.File
import java.io.FileNotFoundException
import java.security.KeyStore
import java.util.Base64
import java.util.UUID
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

data class Settings(
    val currency: Fx = Fx.RUB,
    val marketKey: String = "",
    val tiingoKey: String = "",
    val cloud: CloudConnection? = null,
    val syncedAt: Long = 0,
    val theme: ThemeMode = ThemeMode.SYSTEM,
    val orderControl: OrderControl = OrderControl.BUTTONS,
    val propertySort: PropertySort = PropertySort.NAME_ASC,
)

internal class DeviceVault(context: Context) {
    private val files = context.filesDir
    private val book = AtomicFile(File(files, "holdings.json"))
    private val market = AtomicFile(File(files, "market.json"))
    private val prefsFile = AtomicFile(File(files, "settings.json"))
    private val deviceFile = AtomicFile(File(files, "device-id"))
    val device: String by lazy {
        read(deviceFile)?.decodeToString()?.takeIf { it.isNotBlank() }
            ?: UUID.randomUUID().toString().also { save(deviceFile, it.encodeToByteArray()) }
    }

    fun book() = read(book)?.let(Codec::book) ?: Book()
    fun market() = read(market)?.let(Codec::market) ?: MarketCache()
    fun saveBook(value: Book) = save(book, Codec.encodeBook(value))
    fun saveMarket(value: MarketCache) = save(market, Codec.encodeMarket(value))

    fun settings(): Settings {
        val source = read(prefsFile)?.decodeToString()?.let(::JSONObject) ?: return Settings()
        val cloud = source.optJSONObject("cloud")?.let {
            val phrase = SecretBox.open(it.getString("phrase"))
            when (it.optString("provider")) {
                "googleDrive" -> GoogleDriveConfig(SecretBox.open(it.getString("account")), phrase)
                else -> CloudConfig(it.getString("folder"), it.getString("user"), SecretBox.open(it.getString("password")), phrase)
            }
        }
        return Settings(
            currency = Fx.parse(source.optString("currency")) ?: Fx.RUB,
            marketKey = source.optString("key").takeIf { it.isNotBlank() }?.let(SecretBox::open).orEmpty(),
            tiingoKey = source.optString("tiingoKey").takeIf { it.isNotBlank() }?.let(SecretBox::open).orEmpty(),
            cloud = cloud,
            syncedAt = source.optLong("synced"),
            theme = ThemeMode.fromStored(source.optString("theme")),
            orderControl = OrderControl.fromStored(source.optString("orderControl")),
            propertySort = PropertySort.fromStored(source.optString("propertySort")),
        )
    }

    fun saveSettings(value: Settings) {
        val cloud = when (val config = value.cloud) {
            is CloudConfig -> JSONObject().put("folder", config.folder).put("user", config.username)
                .put("password", SecretBox.seal(config.password)).put("phrase", SecretBox.seal(config.passphrase))
            is GoogleDriveConfig -> JSONObject().put("provider", "googleDrive")
                .put("account", SecretBox.seal(config.account)).put("phrase", SecretBox.seal(config.passphrase))
            null -> null
        }
        val data = JSONObject().put("currency", value.currency.name)
            .put("key", value.marketKey.takeIf { it.isNotBlank() }?.let(SecretBox::seal))
            .put("tiingoKey", value.tiingoKey.takeIf { it.isNotBlank() }?.let(SecretBox::seal))
            .put("cloud", cloud).put("synced", value.syncedAt)
            .put("theme", value.theme.name).put("orderControl", value.orderControl.name)
            .put("propertySort", value.propertySort.name).toString().encodeToByteArray()
        save(prefsFile, data)
    }

    private fun read(file: AtomicFile): ByteArray? = try {
        file.openRead().use { it.readLimited() }
    } catch (e: FileNotFoundException) {
        if (file.baseFile.exists()) throw e
        null
    }

    private fun save(file: AtomicFile, bytes: ByteArray) {
        require(bytes.size <= Codec.maxFileSize) { "Хранилище превышает допустимый размер" }
        val stream = file.startWrite()
        try {
            stream.write(bytes)
            file.finishWrite(stream)
        } catch (error: Exception) {
            file.failWrite(stream)
            throw error
        }
    }
}

private object SecretBox {
    private const val alias = "depot.credentials"
    private const val nonceLength = 12

    private fun key(): SecretKey {
        val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (store.getKey(alias, null) as? SecretKey)?.let { return it }
        return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore").run {
            init(KeyGenParameterSpec.Builder(alias, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE).setKeySize(256).build())
            generateKey()
        }
    }

    fun seal(value: String): String {
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, key())
        check(cipher.iv.size == nonceLength)
        return Base64.getEncoder().encodeToString(cipher.iv + cipher.doFinal(value.encodeToByteArray()))
    }

    fun open(value: String): String {
        val bytes = Base64.getDecoder().decode(value)
        require(bytes.size >= nonceLength + 16)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(128, bytes.copyOf(nonceLength)))
        return cipher.doFinal(bytes, nonceLength, bytes.size - nonceLength).decodeToString()
    }
}
