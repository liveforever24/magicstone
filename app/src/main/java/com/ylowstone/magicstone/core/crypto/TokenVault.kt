package com.ylowstone.magicstone.core.crypto

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

data class VaultConfig(
    val vercelToken: String = "",
    val vercelProjectId: String = "ylowstonetv",
    val vercelTeamId: String = "",
    val githubToken: String = "",
    val githubOwner: String = "liveforever24",
    val githubRepo: String = "ylowstonetv",
    val githubBranch: String = "main"
) {
    val isVercelReady: Boolean
        get() = vercelToken.isNotBlank() && vercelProjectId.isNotBlank()

    val isGitHubReady: Boolean
        get() = githubToken.isNotBlank() && githubOwner.isNotBlank() && githubRepo.isNotBlank()

    val isFullyReady: Boolean
        get() = isVercelReady && isGitHubReady
}

class TokenVault(context: Context) {

    private val prefs = context.applicationContext.getSharedPreferences(
        PREFS_NAME,
        Context.MODE_PRIVATE
    )

    fun load(): VaultConfig {
        return VaultConfig(
            vercelToken = decrypt(prefs.getString(KEY_VERCEL_TOKEN, null)),
            vercelProjectId = prefs.getString(KEY_VERCEL_PROJECT, null)?.takeIf { it.isNotBlank() }
                ?: "ylowstonetv",
            vercelTeamId = prefs.getString(KEY_VERCEL_TEAM, "") ?: "",
            githubToken = decrypt(prefs.getString(KEY_GITHUB_TOKEN, null)),
            githubOwner = prefs.getString(KEY_GITHUB_OWNER, null)?.takeIf { it.isNotBlank() }
                ?: "liveforever24",
            githubRepo = prefs.getString(KEY_GITHUB_REPO, null)?.takeIf { it.isNotBlank() }
                ?: "ylowstonetv",
            githubBranch = prefs.getString(KEY_GITHUB_BRANCH, null)?.takeIf { it.isNotBlank() }
                ?: "main"
        )
    }

    fun save(config: VaultConfig) {
        prefs.edit()
            .putString(KEY_VERCEL_TOKEN, encrypt(config.vercelToken.trim()))
            .putString(KEY_VERCEL_PROJECT, config.vercelProjectId.trim().ifBlank { "ylowstonetv" })
            .putString(KEY_VERCEL_TEAM, config.vercelTeamId.trim())
            .putString(KEY_GITHUB_TOKEN, encrypt(config.githubToken.trim()))
            .putString(KEY_GITHUB_OWNER, config.githubOwner.trim().ifBlank { "liveforever24" })
            .putString(KEY_GITHUB_REPO, config.githubRepo.trim().ifBlank { "ylowstonetv" })
            .putString(KEY_GITHUB_BRANCH, config.githubBranch.trim().ifBlank { "main" })
            .apply()
    }

    fun clearSecrets() {
        prefs.edit()
            .remove(KEY_VERCEL_TOKEN)
            .remove(KEY_GITHUB_TOKEN)
            .apply()
    }

    private fun getOrCreateKey(): SecretKey {
        val keyStore = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }
        val existing = keyStore.getEntry(KEY_ALIAS, null) as? KeyStore.SecretKeyEntry
        if (existing != null) return existing.secretKey

        val keyGenerator = KeyGenerator.getInstance(
            KeyProperties.KEY_ALGORITHM_AES,
            ANDROID_KEYSTORE
        )
        val spec = KeyGenParameterSpec.Builder(
            KEY_ALIAS,
            KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT
        )
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .setKeySize(256)
            .build()
        keyGenerator.init(spec)
        return keyGenerator.generateKey()
    }

    private fun encrypt(plainText: String): String {
        if (plainText.isEmpty()) return ""
        return try {
            val cipher = Cipher.getInstance(TRANSFORMATION)
            cipher.init(Cipher.ENCRYPT_MODE, getOrCreateKey())
            val iv = cipher.iv
            val encrypted = cipher.doFinal(plainText.toByteArray(Charsets.UTF_8))
            val combined = ByteArray(iv.size + encrypted.size)
            System.arraycopy(iv, 0, combined, 0, iv.size)
            System.arraycopy(encrypted, 0, combined, iv.size, encrypted.size)
            Base64.encodeToString(combined, Base64.NO_WRAP)
        } catch (_: Exception) {
            ""
        }
    }

    private fun decrypt(encoded: String?): String {
        if (encoded.isNullOrBlank()) return ""
        return try {
            val combined = Base64.decode(encoded, Base64.NO_WRAP)
            if (combined.size <= GCM_IV_LENGTH) return ""
            val iv = combined.copyOfRange(0, GCM_IV_LENGTH)
            val cipherBytes = combined.copyOfRange(GCM_IV_LENGTH, combined.size)
            val cipher = Cipher.getInstance(TRANSFORMATION)
            cipher.init(Cipher.DECRYPT_MODE, getOrCreateKey(), GCMParameterSpec(GCM_TAG_BITS, iv))
            String(cipher.doFinal(cipherBytes), Charsets.UTF_8)
        } catch (_: Exception) {
            ""
        }
    }

    companion object {
        private const val ANDROID_KEYSTORE = "AndroidKeyStore"
        private const val KEY_ALIAS = "magicstone_vault_aes256_v1"
        private const val TRANSFORMATION = "AES/GCM/NoPadding"
        private const val GCM_IV_LENGTH = 12
        private const val GCM_TAG_BITS = 128

        private const val PREFS_NAME = "magicstone_secure_vault"
        private const val KEY_VERCEL_TOKEN = "enc_vercel_token"
        private const val KEY_VERCEL_PROJECT = "vercel_project_id"
        private const val KEY_VERCEL_TEAM = "vercel_team_id"
        private const val KEY_GITHUB_TOKEN = "enc_github_token"
        private const val KEY_GITHUB_OWNER = "github_owner"
        private const val KEY_GITHUB_REPO = "github_repo"
        private const val KEY_GITHUB_BRANCH = "github_branch"
    }
}
