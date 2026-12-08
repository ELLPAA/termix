package dev.termix.app.engine

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import android.util.Log
import dev.termix.app.model.SshKeyIdentity
import com.jcraft.jsch.JSch
import com.jcraft.jsch.KeyPair
import org.bouncycastle.crypto.generators.Ed25519KeyPairGenerator
import org.bouncycastle.crypto.params.Ed25519KeyGenerationParameters
import org.bouncycastle.crypto.params.Ed25519PrivateKeyParameters
import org.bouncycastle.crypto.params.Ed25519PublicKeyParameters
import org.bouncycastle.crypto.util.OpenSSHPrivateKeyUtil
import org.bouncycastle.crypto.util.OpenSSHPublicKeyUtil
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.security.GeneralSecurityException
import java.security.KeyStore
import java.security.MessageDigest
import java.security.ProviderException
import java.security.SecureRandom
import javax.crypto.AEADBadTagException
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

private const val TAG = "SshKeyManager"
private const val ANDROID_KEYSTORE = "AndroidKeyStore"
private const val KEYSTORE_ALIAS = "termix_ssh_key_aes256_gcm"
private const val GCM_TAG_BITS = 128
private const val GCM_IV_BYTES = 12
private const val KEY_COMMENT = "termix@local"

/**
 * Manages the local Ed25519 SSH identity encrypted at rest with an AndroidKeyStore AES-256-GCM key.
 *
 * Intentionally never mutates java.security.Security providers so Android's AndroidKeyStoreBCWorkaround
 * routes Cipher.getInstance("AES/GCM/NoPadding") cleanly on Android 7-16 devices.
 * Ed25519 keys are generated via BouncyCastle's lightweight crypto API (or mwiede/jsch fallback).
 */
class SshKeyManager(private val context: Context) {

    private val sshDir = File(context.filesDir, "ssh").apply { mkdirs() }
    private val encPrivateFile = File(sshDir, "id_termix.enc")
    private val publicFile = File(sshDir, "id_termix.pub")

    companion object {
        fun computeSha256Fingerprint(keyBlob: ByteArray): String {
            val digest = MessageDigest.getInstance("SHA-256").digest(keyBlob)
            val b64 = Base64.encodeToString(digest, Base64.NO_WRAP or Base64.NO_PADDING)
            return "SHA256:$b64"
        }

        fun parsePublicKeyBlob(openSshPubLine: String): ByteArray? {
            val parts = openSshPubLine.trim().split(Regex("\\s+"))
            if (parts.size < 2) return null
            return runCatching { Base64.decode(parts[1], Base64.DEFAULT) }.getOrNull()
        }

        private fun formatOpenSshPrivatePem(rawOpenSshKeyV1: ByteArray): ByteArray {
            val b64 = Base64.encodeToString(rawOpenSshKeyV1, Base64.NO_WRAP)
            val sb = StringBuilder()
            sb.append("-----BEGIN OPENSSH PRIVATE KEY-----\n")
            var idx = 0
            while (idx < b64.length) {
                val end = (idx + 70).coerceAtMost(b64.length)
                sb.append(b64, idx, end).append('\n')
                idx = end
            }
            sb.append("-----END OPENSSH PRIVATE KEY-----\n")
            return sb.toString().toByteArray(Charsets.UTF_8)
        }
    }

    @Synchronized
    fun getOrCreateIdentity(): SshKeyIdentity {
        if (encPrivateFile.exists() && publicFile.exists()) {
            return try {
                val prv = decryptPrivateKeyBytes()
                prv.fill(0)
                buildIdentityFromPublicFile()
            } catch (e: AEADBadTagException) {
                Log.w(TAG, "Stored SSH private key GCM tag mismatch; requiring key regeneration", e)
                corruptedIdentityState("Keystore AES-GCM tag mismatch — tap Regenerate Key.")
            } catch (e: GeneralSecurityException) {
                Log.w(TAG, "AndroidKeyStore decryption error; requiring key regeneration", e)
                corruptedIdentityState("Keystore decryption unavailable (${e.javaClass.simpleName}) — tap Regenerate Key.")
            } catch (e: ProviderException) {
                Log.w(TAG, "AndroidKeyStore provider exception; requiring key regeneration", e)
                corruptedIdentityState("Hardware Keystore key invalidated — tap Regenerate Key.")
            } catch (e: Exception) {
                Log.w(TAG, "Corrupt SSH key blob; requiring key regeneration", e)
                corruptedIdentityState("Stored key blob unreadable — tap Regenerate Key.")
            }
        }
        return regenerateKey()
    }

    private fun corruptedIdentityState(reason: String): SshKeyIdentity {
        val existingPub = runCatching { buildIdentityFromPublicFile() }.getOrNull()
        return SshKeyIdentity(
            publicKeyLine = existingPub?.publicKeyLine.orEmpty(),
            fingerprintSha256 = existingPub?.fingerprintSha256.orEmpty(),
            algorithmLabel = existingPub?.algorithmLabel ?: "Ed25519",
            needsRegeneration = true,
            recoveryReason = reason
        )
    }

    @Synchronized
    fun regenerateKey(): SshKeyIdentity {
        val generated = runCatching {
            generateEd25519WithLightweightBc()
        }.getOrElse { bcErr ->
            Log.w(TAG, "Lightweight BC Ed25519 failed (${bcErr.message}); trying JSch KeyPair", bcErr)
            generateWithJschFallback()
        }

        val (prvBytes, pubLine, algorithmLabel) = generated
        return try {
            encryptAndSavePrivateKey(prvBytes)
            publicFile.writeText(pubLine + "\n", Charsets.UTF_8)
            val blob = parsePublicKeyBlob(pubLine) ?: ByteArray(0)
            val fp = if (blob.isNotEmpty()) computeSha256Fingerprint(blob) else ""
            SshKeyIdentity(
                publicKeyLine = pubLine,
                fingerprintSha256 = fp,
                algorithmLabel = algorithmLabel,
                needsRegeneration = false,
                recoveryReason = null
            )
        } finally {
            prvBytes.fill(0)
        }
    }

    private fun generateEd25519WithLightweightBc(): Triple<ByteArray, String, String> {
        val generator = Ed25519KeyPairGenerator()
        generator.init(Ed25519KeyGenerationParameters(SecureRandom()))
        val pair = generator.generateKeyPair()
        val prvParam = pair.private as Ed25519PrivateKeyParameters
        val pubParam = pair.public as Ed25519PublicKeyParameters

        val rawOpenSshPrv = OpenSSHPrivateKeyUtil.encodePrivateKey(prvParam)
        val pemPrvBytes = try {
            formatOpenSshPrivatePem(rawOpenSshPrv)
        } finally {
            rawOpenSshPrv.fill(0)
        }
        val pubBlob = OpenSSHPublicKeyUtil.encodePublicKey(pubParam)
        val pubLine = "ssh-ed25519 ${Base64.encodeToString(pubBlob, Base64.NO_WRAP)} $KEY_COMMENT"
        return Triple(pemPrvBytes, pubLine, "Ed25519")
    }

    private fun generateWithJschFallback(): Triple<ByteArray, String, String> {
        val jsch = JSch()
        var algorithmLabel = "Ed25519"
        val keyPair = runCatching {
            KeyPair.genKeyPair(jsch, KeyPair.ED25519, 256)
        }.getOrElse { err ->
            Log.w(TAG, "JSch Ed25519 failed (${err.message}), falling back to ECDSA P-256")
            algorithmLabel = "ECDSA P-256"
            KeyPair.genKeyPair(jsch, KeyPair.ECDSA, 256)
        }

        val prvOut = ByteArrayOutputStream()
        val pubOut = ByteArrayOutputStream()
        try {
            keyPair.writePrivateKey(prvOut)
            keyPair.writePublicKey(pubOut, KEY_COMMENT)
            val prvBytes = prvOut.toByteArray()
            val pubLine = pubOut.toString(Charsets.UTF_8.name()).trim()
            val resolvedAlgo = if (pubLine.startsWith("ssh-ed25519")) "Ed25519" else algorithmLabel
            return Triple(prvBytes, pubLine, resolvedAlgo)
        } finally {
            runCatching { keyPair.dispose() }
            runCatching { prvOut.close() }
            runCatching { pubOut.close() }
        }
    }

    @Synchronized
    fun loadPrivateKeyBytes(): ByteArray {
        val id = getOrCreateIdentity()
        if (id.needsRegeneration) {
            throw IllegalStateException(id.recoveryReason ?: "SSH key needs regeneration")
        }
        return decryptPrivateKeyBytes()
    }

    @Synchronized
    fun loadPublicKeyBytes(): ByteArray {
        val id = getOrCreateIdentity()
        if (id.needsRegeneration) {
            throw IllegalStateException(id.recoveryReason ?: "SSH key needs regeneration")
        }
        return publicFile.readBytes()
    }

    private fun buildIdentityFromPublicFile(): SshKeyIdentity {
        val pubLine = publicFile.readText(Charsets.UTF_8).trim()
        require(pubLine.isNotBlank()) { "Public key file empty" }
        val blob = parsePublicKeyBlob(pubLine) ?: throw IllegalStateException("Invalid public key encoding")
        val algo = when {
            pubLine.startsWith("ssh-ed25519") -> "Ed25519"
            pubLine.startsWith("ecdsa-sha2-") -> "ECDSA P-256"
            else -> "SSH Key"
        }
        return SshKeyIdentity(
            publicKeyLine = pubLine,
            fingerprintSha256 = computeSha256Fingerprint(blob),
            algorithmLabel = algo,
            needsRegeneration = false,
            recoveryReason = null
        )
    }

    private fun encryptAndSavePrivateKey(plainBytes: ByteArray) {
        val secretKey = getOrCreateAesKey()
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, secretKey)
        val iv = cipher.iv
        require(iv.size == GCM_IV_BYTES) { "Unexpected GCM IV length ${iv.size}" }
        val encrypted = cipher.doFinal(plainBytes)

        DataOutputStream(encPrivateFile.outputStream().buffered()).use { out ->
            out.writeInt(iv.size)
            out.write(iv)
            out.writeInt(encrypted.size)
            out.write(encrypted)
        }
    }

    private fun decryptPrivateKeyBytes(): ByteArray {
        val secretKey = getOrCreateAesKey()
        DataInputStream(encPrivateFile.inputStream().buffered()).use { input ->
            val ivLen = input.readInt()
            require(ivLen in 8..32) { "Corrupt IV header" }
            val iv = ByteArray(ivLen)
            input.readFully(iv)
            val dataLen = input.readInt()
            require(dataLen in 16..1_048_576) { "Corrupt encrypted key length" }
            val ciphertext = ByteArray(dataLen)
            input.readFully(ciphertext)

            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.DECRYPT_MODE, secretKey, GCMParameterSpec(GCM_TAG_BITS, iv))
            return cipher.doFinal(ciphertext)
        }
    }

    private fun getOrCreateAesKey(): SecretKey {
        val keyStore = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }
        val existing = keyStore.getKey(KEYSTORE_ALIAS, null) as? SecretKey
        if (existing != null) return existing

        val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, ANDROID_KEYSTORE)
        val spec = KeyGenParameterSpec.Builder(
            KEYSTORE_ALIAS,
            KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT
        )
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .setKeySize(256)
            .setRandomizedEncryptionRequired(true)
            .build()
        generator.init(spec)
        return generator.generateKey()
    }
}
