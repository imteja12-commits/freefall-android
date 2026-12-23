/*
 * Copyright (c) 2026 Freefall contributors
 * Copyright (c) 2026 Freefall Android contributors
 * Licensed under the MIT License. See LICENSE in the project root.
 */

package com.freefall.android.data

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import com.freefall.android.model.ProviderKind
import com.freefall.android.model.SecretRedactor
import java.io.File
import java.security.KeyStore
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

object AesGcmCodec {
    private const val TRANSFORMATION = "AES/GCM/NoPadding"
    private const val IV_LEN_BYTES = 12
    private const val TAG_LEN_BITS = 128

    fun encrypt(key: SecretKey, plaintext: ByteArray): ByteArray {
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.ENCRYPT_MODE, key)
        val iv = cipher.iv
        val ciphertext = cipher.doFinal(plaintext)
        return ByteArray(1 + iv.size + ciphertext.size).apply {
            this[0] = iv.size.toByte()
            System.arraycopy(iv, 0, this, 1, iv.size)
            System.arraycopy(ciphertext, 0, this, 1 + iv.size, ciphertext.size)
        }
    }

    fun decrypt(key: SecretKey, blob: ByteArray): ByteArray {
        require(blob.size > 2) { "Corrupt encrypted key blob" }
        val ivLen = blob[0].toInt() and 0xFF
        require(ivLen == IV_LEN_BYTES && blob.size > 1 + ivLen) { "Invalid GCM IV length" }
        val iv = blob.copyOfRange(1, 1 + ivLen)
        val ciphertext = blob.copyOfRange(1 + ivLen, blob.size)
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(TAG_LEN_BITS, iv))
        return cipher.doFinal(ciphertext)
    }

    fun generateSoftwareKeyForTests(): SecretKey {
        val bytes = ByteArray(32).also { SecureRandom().nextBytes(it) }
        return javax.crypto.spec.SecretKeySpec(bytes, "AES")
    }
}

/**
 * Encrypts API keys with an Android Keystore AES-256-GCM key and stores ciphertext in a private
 * directory excluded from Android Auto Backup and Device Transfer. Keys are never logged.
 */
class KeyVault(context: Context) {

    companion object {
        private const val KEY_ALIAS = "freefall_api_key_aes_gcm_v1"
        private const val ANDROID_KEYSTORE = "AndroidKeyStore"
    }

    private val vaultDir: File = File(context.filesDir, "freefall_vault").apply { mkdirs() }

    private fun getOrCreateMasterKey(): SecretKey {
        val ks = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }
        val existing = (ks.getEntry(KEY_ALIAS, null) as? KeyStore.SecretKeyEntry)?.secretKey
        if (existing != null) return existing

        val spec = KeyGenParameterSpec.Builder(
            KEY_ALIAS,
            KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT,
        )
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .setKeySize(256)
            .build()
        val kg = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, ANDROID_KEYSTORE)
        kg.init(spec)
        return kg.generateKey()
    }

    private fun fileFor(slot: String): File {
        val safeName = slot.replace(Regex("[^a-zA-Z0-9_-]"), "_")
        return File(vaultDir, "$safeName.enc")
    }

    fun saveKey(slot: String, apiKey: String) {
        val trimmed = apiKey.trim()
        val file = fileFor(slot)
        if (trimmed.isEmpty()) {
            file.delete()
            return
        }
        SecretRedactor.registerKnownSecret(trimmed)
        val encrypted = AesGcmCodec.encrypt(getOrCreateMasterKey(), trimmed.toByteArray(Charsets.UTF_8))
        file.writeBytes(encrypted)
    }

    fun readKey(slot: String): String {
        val file = fileFor(slot)
        if (!file.exists()) return ""
        return runCatching {
            val raw = file.readBytes()
            val plain = AesGcmCodec.decrypt(getOrCreateMasterKey(), raw).toString(Charsets.UTF_8)
            if (plain.isNotBlank()) SecretRedactor.registerKnownSecret(plain)
            plain
        }.getOrDefault("")
    }

    fun deleteKey(slot: String) {
        fileFor(slot).delete()
    }

    fun deleteKey(kind: ProviderKind) {
        deleteKey(slotFor(kind))
    }

    fun hasKey(slot: String): Boolean = readKey(slot).isNotBlank()

    fun maskedPreview(kind: ProviderKind): String {
        if (kind == ProviderKind.FAKE_DEMO) return "Built-in"
        val key = readKey(slotFor(kind)).trim()
        if (key.isEmpty()) return ""
        return if (key.length >= 8) "••••${key.takeLast(4)}" else "Saved"
    }

    fun allMaskedPreviews(): Map<ProviderKind, String> =
        ProviderKind.entries.associateWith { maskedPreview(it) }

    fun clearAll() {
        vaultDir.listFiles()?.forEach { it.delete() }
    }

    fun slotFor(kind: ProviderKind): String = when (kind) {
        ProviderKind.OPENAI_COMPATIBLE -> "provider_openai"
        ProviderKind.GROQ -> "provider_groq"
        ProviderKind.ANTHROPIC -> "provider_anthropic"
        ProviderKind.GEMINI -> "provider_gemini"
        ProviderKind.FAKE_DEMO -> "provider_demo"
    }
}
