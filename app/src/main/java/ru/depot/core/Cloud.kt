package ru.depot.core

import java.io.IOException
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.PBEKeySpec
import javax.crypto.spec.SecretKeySpec

object CloudCipher {
    private val header = "DEPOT-1\n".encodeToByteArray()
    private val random = SecureRandom()
    private const val saltSize = 16
    private const val nonceSize = 12

    fun encrypt(data: ByteArray, passphrase: String): ByteArray {
        val salt = ByteArray(saltSize).also(random::nextBytes)
        val nonce = ByteArray(nonceSize).also(random::nextBytes)
        return header + salt + nonce + cipher(Cipher.ENCRYPT_MODE, passphrase, salt, nonce).doFinal(data)
    }

    fun decrypt(data: ByteArray, passphrase: String): ByteArray {
        val nonceStart = header.size + saltSize
        val payloadStart = nonceStart + nonceSize
        require(data.size >= payloadStart + 16 && data.copyOf(header.size).contentEquals(header)) {
            "Неизвестный формат облачного файла"
        }
        val salt = data.copyOfRange(header.size, nonceStart)
        val nonce = data.copyOfRange(nonceStart, payloadStart)
        return cipher(Cipher.DECRYPT_MODE, passphrase, salt, nonce).doFinal(data, payloadStart, data.size - payloadStart)
    }

    private fun cipher(mode: Int, passphrase: String, salt: ByteArray, nonce: ByteArray): Cipher {
        val characters = passphrase.toCharArray()
        val spec = PBEKeySpec(characters, salt, 600_000, 256)
        characters.fill('\u0000')
        val key = try {
            SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(spec).encoded
        } finally {
            spec.clearPassword()
        }
        return try {
            Cipher.getInstance("AES/GCM/NoPadding").apply {
                init(mode, SecretKeySpec(key, "AES"), GCMParameterSpec(128, nonce))
                updateAAD(header)
            }
        } finally {
            key.fill(0)
        }
    }
}

sealed interface CloudConnection {
    val passphrase: String
}

data class CloudDocument(val bytes: ByteArray, val etag: String)

interface CloudRemote {
    fun read(): CloudDocument?
    fun write(bytes: ByteArray, previousTag: String?): Boolean
}

fun synchronize(remote: CloudRemote, local: Book, passphrase: String): Book {
    var candidate = local
    repeat(4) {
        val stored = remote.read()
        val remoteBook = stored?.let { Codec.book(CloudCipher.decrypt(it.bytes, passphrase)) } ?: Book()
        candidate = candidate.merge(remoteBook)
        if (stored != null && candidate == remoteBook) return candidate
        if (stored == null && candidate == Book()) return candidate
        if (remote.write(CloudCipher.encrypt(Codec.encodeBook(candidate), passphrase), stored?.etag)) return candidate
    }
    throw IOException("Данные изменились на другом устройстве. Повторите синхронизацию.")
}
