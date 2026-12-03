package com.ylowstone.magicstone.core.network

import com.ylowstone.magicstone.core.crypto.VaultConfig
import com.ylowstone.magicstone.core.engine.BackupManager
import com.ylowstone.magicstone.core.model.PlaylistEntry
import com.ylowstone.magicstone.core.model.VercelEnvMeta
import com.ylowstone.magicstone.core.model.WorkspaceConfig
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.Request

@Serializable
private data class VercelEnvListResponse(
    val envs: List<VercelEnvRaw> = emptyList()
)

@Serializable
private data class VercelEnvRaw(
    val id: String = "",
    val key: String = "",
    val value: String? = null,
    val type: String = "encrypted",
    val target: List<String> = emptyList()
)

object VercelApiClient {

    private val TARGET_KEYS = setOf(
        "PLAYLISTS_JSON",
        "PLAYLISTS_BACKUP_JSON",
        "ADMIN_PIN",
        "USER_PIN",
        "DEFAULT_USER_AGENT"
    )

    suspend fun fetchWorkspace(config: VaultConfig): Result<WorkspaceConfig> = withContext(Dispatchers.IO) {
        runCatching {
            val token = config.vercelToken.trim()
            val projectId = config.vercelProjectId.trim()
            require(token.isNotEmpty() && projectId.isNotEmpty()) {
                "Isi Vercel Token & Project ID di Vault dulu."
            }

            val urlBuilder = "https://api.vercel.com/v9/projects".toHttpUrl()
                .newBuilder()
                .addPathSegment(projectId)
                .addPathSegment("env")
                .addQueryParameter("decrypt", "true")
            if (config.vercelTeamId.isNotBlank()) {
                urlBuilder.addQueryParameter("teamId", config.vercelTeamId.trim())
            }

            val listRequest = Request.Builder()
                .url(urlBuilder.build())
                .header("Authorization", "Bearer $token")
                .header("Accept", "application/json")
                .get()
                .build()

            val envItems = OkHttpProvider.apiClient.newCall(listRequest).execute().use { resp ->
                val body = resp.body?.string().orEmpty()
                if (!resp.isSuccessful) {
                    error("Vercel API gagal (${resp.code}): gagal menarik Environment Variables.")
                }
                OkHttpProvider.json.decodeFromString<VercelEnvListResponse>(body).envs
            }

            val selectedByKey = mutableMapOf<String, VercelEnvRaw>()
            for (item in envItems) {
                if (item.key !in TARGET_KEYS) continue
                val existing = selectedByKey[item.key]
                val isProd = item.target.any { it.equals("production", ignoreCase = true) }
                if (existing == null || isProd) {
                    selectedByKey[item.key] = item
                }
            }

            val resolvedValues = mutableMapOf<String, String>()
            val envMeta = mutableMapOf<String, VercelEnvMeta>()

            for ((key, raw) in selectedByKey) {
                envMeta[key] = VercelEnvMeta(
                    id = raw.id,
                    key = key,
                    target = raw.target.ifEmpty { listOf("production", "preview", "development") },
                    type = raw.type
                )
                val directVal = raw.value
                val finalVal = if (!directVal.isNullOrBlank()) {
                    directVal
                } else if (raw.id.isNotBlank()) {
                    fetchSingleEnvValue(config, raw.id).orEmpty()
                } else {
                    ""
                }
                resolvedValues[key] = finalVal
            }

            val playlistsRaw = resolvedValues["PLAYLISTS_JSON"].orEmpty()
            val playlists = if (playlistsRaw.isNotBlank()) {
                PlaylistEntry.parseList(playlistsRaw)
            } else {
                emptyList()
            }

            WorkspaceConfig(
                playlists = playlists,
                backupPlaylistsRaw = resolvedValues["PLAYLISTS_BACKUP_JSON"].orEmpty(),
                adminPin = resolvedValues["ADMIN_PIN"].orEmpty(),
                userPin = resolvedValues["USER_PIN"].orEmpty(),
                defaultUserAgent = resolvedValues["DEFAULT_USER_AGENT"]
                    ?.takeIf { it.isNotBlank() }
                    ?: PlaylistEntry.PRESET_USER_AGENTS.first(),
                envMetaByKey = envMeta,
                lastSyncedWib = BackupManager.nowWibDisplay()
            )
        }
    }

    private fun fetchSingleEnvValue(config: VaultConfig, envId: String): String? {
        val urlBuilder = "https://api.vercel.com/v1/projects".toHttpUrl()
            .newBuilder()
            .addPathSegment(config.vercelProjectId.trim())
            .addPathSegment("env")
            .addPathSegment(envId)
        if (config.vercelTeamId.isNotBlank()) {
            urlBuilder.addQueryParameter("teamId", config.vercelTeamId.trim())
        }

        val req = Request.Builder()
            .url(urlBuilder.build())
            .header("Authorization", "Bearer ${config.vercelToken.trim()}")
            .header("Accept", "application/json")
            .get()
            .build()

        return runCatching {
            OkHttpProvider.apiClient.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return@use null
                val body = resp.body?.string().orEmpty()
                OkHttpProvider.json.decodeFromString<VercelEnvRaw>(body).value
            }
        }.getOrNull()
    }
}
