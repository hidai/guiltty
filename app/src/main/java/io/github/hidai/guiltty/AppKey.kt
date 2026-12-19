package io.github.hidai.guiltty

import android.content.Context
import android.os.Build
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Log
import java.io.File
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * The app's own SSH key pair (Ed25519).
 *
 * The private key is stored encrypted with an AES key that lives in Android Keystore and
 * cannot be read out of it. The public key is stored as plain text.
 */
class AppKey(context: Context) {
    private val dir = File(context.filesDir, "keys")
    private val privateFile = File(dir, "id_ed25519.enc")
    private val publicFile = File(dir, "id_ed25519.pub")

    // The key pair and the Keystore key do not change while the app runs.
    private var fingerprint: String? = null
    private val wrappingKey: SecretKey by lazy { loadWrappingKey() }

    /** The `authorized_keys` line. Makes the key pair first if there is none. */
    fun publicKey(): String {
        ensure()
        return publicFile.readText().trim()
    }

    /** For example "ED25519 SHA256:abc...", the same form as OpenSSH shows. */
    fun fingerprint(): String = fingerprint ?: try {
        Native.fingerprint(publicKey()).also { fingerprint = it }
    } catch (e: Exception) {
        Log.w(TAG, "cannot read the public key", e)
        "(the key cannot be read)"
    }

    /**
     * The private key in OpenSSH format, or null if it cannot be read.
     * The caller should fill the array with zeros after use.
     */
    fun privateKey(): ByteArray? = try {
        ensure()
        decrypt(privateFile.readBytes())
    } catch (e: Exception) {
        // For example the Keystore key was lost. Password login still works.
        Log.w(TAG, "cannot read the private key", e)
        null
    }

    private fun ensure() {
        if (privateFile.exists() && publicFile.exists()) return
        dir.mkdirs()
        val comment = "guiltty@" + Build.MODEL.replace(Regex("\\s+"), "-")
        val pem = Native.generateKey(comment)
        try {
            val public = Native.publicKey(pem)
            writeAtomically(privateFile, encrypt(pem))
            writeAtomically(publicFile, "$public\n".toByteArray())
        } finally {
            pem.fill(0)
        }
    }

    private fun loadWrappingKey(): SecretKey {
        val ks = KeyStore.getInstance(KEYSTORE).apply { load(null) }
        (ks.getKey(ALIAS, null) as? SecretKey)?.let { return it }
        val gen = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, KEYSTORE)
        gen.init(
            KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                .build(),
        )
        return gen.generateKey()
    }

    /** Format: IV length (1 byte), IV, ciphertext with GCM tag. */
    private fun encrypt(plain: ByteArray): ByteArray {
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.ENCRYPT_MODE, wrappingKey)
        val iv = cipher.iv
        return byteArrayOf(iv.size.toByte()) + iv + cipher.doFinal(plain)
    }

    private fun decrypt(data: ByteArray): ByteArray {
        val ivLen = data[0].toInt()
        val iv = data.copyOfRange(1, 1 + ivLen)
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.DECRYPT_MODE, wrappingKey, GCMParameterSpec(128, iv))
        return cipher.doFinal(data, 1 + ivLen, data.size - 1 - ivLen)
    }

    companion object {
        private const val TAG = "AppKey"
        private const val KEYSTORE = "AndroidKeyStore"
        private const val ALIAS = "ssh-key-wrap"
        private const val TRANSFORMATION = "AES/GCM/NoPadding"
    }
}
