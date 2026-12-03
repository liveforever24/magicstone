package com.ylowstone.magicstone.core.network

import com.ylowstone.magicstone.core.crypto.VaultConfig
import com.ylowstone.magicstone.core.engine.BackupManager
import com.ylowstone.magicstone.core.model.PlaylistEntry
import com.ylowstone.magicstone.core.model.VercelEnvMeta
import com.ylowstone.magicstone.core.model.WorkspaceConfig
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody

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

data class VercelDeployOutcome(
    val ok: Boolean,
    val deploymentId: String = "",
    val deploymentUrl: String = "",
    val finalState: String = "",
    val updatedKeys: List<String> = emptyList(),
    val updatedMetaByKey: Map<String, VercelEnvMeta> = emptyMap(),
    val message: String = ""
)

private data class ResolvedVercelProject(
    val id: String,
    val name: String
)

object VercelApiClient {

    private val JSON_MEDIA_TYPE = "application/json; charset=utf-8".toMediaType()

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

    /**
     * Eksekusi 1-Klik Deploy Production:
     * 1. Validasi payload env (khususnya PLAYLISTS_JSON valid array JSON).
     * 2. PATCH / Upsert setiap Env Var yang berubah.
     * 3. Resolve Project ID asli + ambil deployment production terakhir.
     * 4. Trigger redeploy production (`POST /v13/deployments`).
     * 5. Poller status deployment sampai READY / ERROR / timeout aman.
     */
    suspend fun deployWorkspaceChanges(
        config: VaultConfig,
        envUpdates: Map<String, String>,
        existingMeta: Map<String, VercelEnvMeta>,
        triggerRedeploy: Boolean,
        onProgress: (String) -> Unit
    ): VercelDeployOutcome = withContext(Dispatchers.IO) {
        val token = config.vercelToken.trim()
        val projectRef = config.vercelProjectId.trim()
        if (token.isEmpty() || projectRef.isEmpty()) {
            return@withContext VercelDeployOutcome(
                ok = false,
                message = "Token Vercel atau Project ID belum diisi di Vault."
            )
        }

        // Validasi ketat PLAYLISTS_JSON jika ikut dikirim
        envUpdates["PLAYLISTS_JSON"]?.let { raw ->
            val validCheck = runCatching {
                val parsed = OkHttpProvider.json.parseToJsonElement(raw)
                require(parsed is JsonArray) { "PLAYLISTS_JSON harus berupa array JSON." }
                require(parsed.isNotEmpty()) { "PLAYLISTS_JSON tidak boleh kosong total." }
            }
            if (validCheck.isFailure) {
                return@withContext VercelDeployOutcome(
                    ok = false,
                    message = "Validasi JSON gagal: ${validCheck.exceptionOrNull()?.message}"
                )
            }
        }

        val updatedMeta = existingMeta.toMutableMap()
        val pushedKeys = mutableListOf<String>()

        try {
            // 1. Update Environment Variables
            for ((key, value) in envUpdates) {
                onProgress("Mengirim Env Var: $key...")
                val meta = existingMeta[key]
                val savedMeta = upsertSingleEnv(
                    config = config,
                    key = key,
                    value = value,
                    existingMeta = meta
                )
                updatedMeta[key] = savedMeta
                pushedKeys.add(key)
                onProgress("OK • $key tersimpan di Vercel.")
            }

            if (!triggerRedeploy) {
                return@withContext VercelDeployOutcome(
                    ok = true,
                    finalState = "ENV_ONLY",
                    updatedKeys = pushedKeys,
                    updatedMetaByKey = updatedMeta,
                    message = "${pushedKeys.size} Env Var diperbarui (tanpa redeploy)."
                )
            }

            // 2. Resolve ID project asli
            onProgress("Mencari metadata project '$projectRef'...")
            val project = resolveProjectInfo(config)

            // 3. Ambil deployment production terakhir
            onProgress("Mencari deployment production terakhir (${project.name})...")
            val latestDeploymentId = fetchLatestProductionDeploymentId(config, project.id)
                ?: return@withContext VercelDeployOutcome(
                    ok = false,
                    updatedKeys = pushedKeys,
                    updatedMetaByKey = updatedMeta,
                    message = "Env Var tersimpan, tetapi deployment production sebelumnya tidak ditemukan untuk di-redeploy."
                )

            // 4. Trigger redeploy production
            onProgress("Memicu Production Redeploy dari $latestDeploymentId...")
            val (newDeployId, newDeployUrl) = triggerRedeploy(
                config = config,
                project = project,
                sourceDeploymentId = latestDeploymentId
            )
            onProgress("Build dimulai ($newDeployId). Memantau status...")

            // 5. Poller status hingga READY / ERROR / CANCELED (maks ~150 detik)
            var lastState = "QUEUED"
            var resolvedUrl = newDeployUrl
            for (attempt in 1..50) {
                delay(3000L)
                val (state, url) = fetchDeploymentStatus(config, newDeployId)
                if (url.isNotBlank()) resolvedUrl = url
                if (state != lastState || attempt % 4 == 0) {
                    onProgress("Status Vercel: $state (${attempt * 3}s)")
                }
                lastState = state

                if (state.equals("READY", ignoreCase = true)) {
                    return@withContext VercelDeployOutcome(
                        ok = true,
                        deploymentId = newDeployId,
                        deploymentUrl = resolvedUrl,
                        finalState = state,
                        updatedKeys = pushedKeys,
                        updatedMetaByKey = updatedMeta,
                        message = "Production READY! Semua perubahan sudah live."
                    )
                }
                if (state.equals("ERROR", ignoreCase = true) || state.equals("CANCELED", ignoreCase = true)) {
                    return@withContext VercelDeployOutcome(
                        ok = false,
                        deploymentId = newDeployId,
                        deploymentUrl = resolvedUrl,
                        finalState = state,
                        updatedKeys = pushedKeys,
                        updatedMetaByKey = updatedMeta,
                        message = "Deploy berhenti dengan status: $state"
                    )
                }
            }

            VercelDeployOutcome(
                ok = true,
                deploymentId = newDeployId,
                deploymentUrl = resolvedUrl,
                finalState = lastState,
                updatedKeys = pushedKeys,
                updatedMetaByKey = updatedMeta,
                message = "Redeploy sudah dipicu (status terakhir: $lastState). Build lanjut di background Vercel."
            )
        } catch (e: Exception) {
            VercelDeployOutcome(
                ok = false,
                updatedKeys = pushedKeys,
                updatedMetaByKey = updatedMeta,
                message = e.message ?: "Gagal menghubungi Vercel API."
            )
        }
    }

    private fun upsertSingleEnv(
        config: VaultConfig,
        key: String,
        value: String,
        existingMeta: VercelEnvMeta?
    ): VercelEnvMeta {
        val targets = existingMeta?.target?.ifEmpty { listOf("production", "preview", "development") }
            ?: listOf("production", "preview", "development")
        val envType = existingMeta?.type?.ifBlank { "encrypted" } ?: "encrypted"

        if (existingMeta != null && existingMeta.id.isNotBlank()) {
            val urlBuilder = "https://api.vercel.com/v9/projects".toHttpUrl()
                .newBuilder()
                .addPathSegment(config.vercelProjectId.trim())
                .addPathSegment("env")
                .addPathSegment(existingMeta.id)
            if (config.vercelTeamId.isNotBlank()) {
                urlBuilder.addQueryParameter("teamId", config.vercelTeamId.trim())
            }

            val payload = buildJsonObject {
                put("value", JsonPrimitive(value))
                put("type", JsonPrimitive(envType))
                put("target", buildJsonArray { targets.forEach { add(JsonPrimitive(it)) } })
            }.toString()

            val req = Request.Builder()
                .url(urlBuilder.build())
                .header("Authorization", "Bearer ${config.vercelToken.trim()}")
                .header("Accept", "application/json")
                .patch(payload.toRequestBody(JSON_MEDIA_TYPE))
                .build()

            OkHttpProvider.apiClient.newCall(req).execute().use { resp ->
                val body = resp.body?.string().orEmpty()
                if (!resp.isSuccessful) {
                    error("PATCH Env '$key' gagal (${resp.code}): ${extractVercelError(body)}")
                }
                return existingMeta
            }
        } else {
            val urlBuilder = "https://api.vercel.com/v10/projects".toHttpUrl()
                .newBuilder()
                .addPathSegment(config.vercelProjectId.trim())
                .addPathSegment("env")
                .addQueryParameter("upsert", "true")
            if (config.vercelTeamId.isNotBlank()) {
                urlBuilder.addQueryParameter("teamId", config.vercelTeamId.trim())
            }

            val payload = buildJsonObject {
                put("key", JsonPrimitive(key))
                put("value", JsonPrimitive(value))
                put("type", JsonPrimitive("encrypted"))
                put("target", buildJsonArray { targets.forEach { add(JsonPrimitive(it)) } })
            }.toString()

            val req = Request.Builder()
                .url(urlBuilder.build())
                .header("Authorization", "Bearer ${config.vercelToken.trim()}")
                .header("Accept", "application/json")
                .post(payload.toRequestBody(JSON_MEDIA_TYPE))
                .build()

            OkHttpProvider.apiClient.newCall(req).execute().use { resp ->
                val body = resp.body?.string().orEmpty()
                if (!resp.isSuccessful) {
                    error("POST Env '$key' gagal (${resp.code}): ${extractVercelError(body)}")
                }
                val createdObj = runCatching {
                    val el = OkHttpProvider.json.parseToJsonElement(body).jsonObject
                    el["created"]?.jsonObject ?: el
                }.getOrNull()
                val newId = createdObj?.get("id")?.jsonPrimitive?.contentOrNull.orEmpty()
                return VercelEnvMeta(id = newId, key = key, target = targets, type = "encrypted")
            }
        }
    }

    private fun resolveProjectInfo(config: VaultConfig): ResolvedVercelProject {
        val urlBuilder = "https://api.vercel.com/v9/projects".toHttpUrl()
            .newBuilder()
            .addPathSegment(config.vercelProjectId.trim())
        if (config.vercelTeamId.isNotBlank()) {
            urlBuilder.addQueryParameter("teamId", config.vercelTeamId.trim())
        }

        val req = Request.Builder()
            .url(urlBuilder.build())
            .header("Authorization", "Bearer ${config.vercelToken.trim()}")
            .header("Accept", "application/json")
            .get()
            .build()

        OkHttpProvider.apiClient.newCall(req).execute().use { resp ->
            val body = resp.body?.string().orEmpty()
            if (!resp.isSuccessful) {
                error("Gagal baca project Vercel (${resp.code}): ${extractVercelError(body)}")
            }
            val obj = OkHttpProvider.json.parseToJsonElement(body).jsonObject
            val id = obj["id"]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() }
                ?: config.vercelProjectId.trim()
            val name = obj["name"]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() }
                ?: config.vercelProjectId.trim()
            return ResolvedVercelProject(id = id, name = name)
        }
    }

    private fun fetchLatestProductionDeploymentId(config: VaultConfig, realProjectId: String): String? {
        val urlBuilder = "https://api.vercel.com/v6/deployments".toHttpUrl()
            .newBuilder()
            .addQueryParameter("projectId", realProjectId)
            .addQueryParameter("target", "production")
            .addQueryParameter("limit", "1")
        if (config.vercelTeamId.isNotBlank()) {
            urlBuilder.addQueryParameter("teamId", config.vercelTeamId.trim())
        }

        val req = Request.Builder()
            .url(urlBuilder.build())
            .header("Authorization", "Bearer ${config.vercelToken.trim()}")
            .header("Accept", "application/json")
            .get()
            .build()

        OkHttpProvider.apiClient.newCall(req).execute().use { resp ->
            val body = resp.body?.string().orEmpty()
            if (!resp.isSuccessful) {
                error("Gagal mengambil daftar deployment (${resp.code}): ${extractVercelError(body)}")
            }
            val root = OkHttpProvider.json.parseToJsonElement(body).jsonObject
            val deployments = root["deployments"]?.jsonArray ?: return null
            val first = deployments.firstOrNull()?.jsonObject ?: return null
            return first["uid"]?.jsonPrimitive?.contentOrNull
                ?: first["id"]?.jsonPrimitive?.contentOrNull
        }
    }

    private fun triggerRedeploy(
        config: VaultConfig,
        project: ResolvedVercelProject,
        sourceDeploymentId: String
    ): Pair<String, String> {
        val urlBuilder = "https://api.vercel.com/v13/deployments".toHttpUrl()
            .newBuilder()
            .addQueryParameter("forceNew", "1")
        if (config.vercelTeamId.isNotBlank()) {
            urlBuilder.addQueryParameter("teamId", config.vercelTeamId.trim())
        }

        val payload = buildJsonObject {
            put("name", JsonPrimitive(project.name))
            put("project", JsonPrimitive(project.id))
            put("deploymentId", JsonPrimitive(sourceDeploymentId))
            put("target", JsonPrimitive("production"))
        }.toString()

        val req = Request.Builder()
            .url(urlBuilder.build())
            .header("Authorization", "Bearer ${config.vercelToken.trim()}")
            .header("Accept", "application/json")
            .post(payload.toRequestBody(JSON_MEDIA_TYPE))
            .build()

        OkHttpProvider.apiClient.newCall(req).execute().use { resp ->
            val body = resp.body?.string().orEmpty()
            if (!resp.isSuccessful) {
                error("Trigger redeploy gagal (${resp.code}): ${extractVercelError(body)}")
            }
            val obj = OkHttpProvider.json.parseToJsonElement(body).jsonObject
            val id = obj["id"]?.jsonPrimitive?.contentOrNull
                ?: obj["uid"]?.jsonPrimitive?.contentOrNull
                ?: error("Deployment ID tidak ditemukan di respon Vercel.")
            val url = obj["url"]?.jsonPrimitive?.contentOrNull.orEmpty()
            return id to url
        }
    }

    private fun fetchDeploymentStatus(config: VaultConfig, deploymentId: String): Pair<String, String> {
        val urlBuilder = "https://api.vercel.com/v13/deployments".toHttpUrl()
            .newBuilder()
            .addPathSegment(deploymentId)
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
                if (!resp.isSuccessful) return@use "CHECKING" to ""
                val body = resp.body?.string().orEmpty()
                val obj = OkHttpProvider.json.parseToJsonElement(body).jsonObject
                val state = obj["readyState"]?.jsonPrimitive?.contentOrNull
                    ?: obj["status"]?.jsonPrimitive?.contentOrNull
                    ?: "BUILDING"
                val url = obj["url"]?.jsonPrimitive?.contentOrNull.orEmpty()
                state to url
            }
        }.getOrDefault("CHECKING" to "")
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

    private fun extractVercelError(rawBody: String): String {
        val parsed = runCatching {
            val obj = OkHttpProvider.json.parseToJsonElement(rawBody).jsonObject
            val errObj = obj["error"] as? JsonObject
            errObj?.get("message")?.jsonPrimitive?.contentOrNull
                ?: obj["message"]?.jsonPrimitive?.contentOrNull
        }.getOrNull()
        return parsed?.take(140) ?: rawBody.take(120).ifBlank { "Error tidak diketahui" }
    }
}
