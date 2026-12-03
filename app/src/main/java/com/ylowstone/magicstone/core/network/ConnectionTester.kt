package com.ylowstone.magicstone.core.network

import android.os.SystemClock
import com.ylowstone.magicstone.core.crypto.VaultConfig
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.Request

data class ConnectionResult(
    val ok: Boolean,
    val title: String,
    val detail: String,
    val latencyMs: Long = 0L
)

@Serializable
private data class VercelProjectResponse(
    val id: String = "",
    val name: String = "",
    val framework: String? = null
)

@Serializable
private data class GitHubPermissions(
    val admin: Boolean = false,
    val push: Boolean = false,
    val pull: Boolean = false
)

@Serializable
private data class GitHubRepoResponse(
    @SerialName("full_name") val fullName: String = "",
    @SerialName("private") val isPrivate: Boolean = false,
    @SerialName("default_branch") val defaultBranch: String = "main",
    val permissions: GitHubPermissions? = null
)

object ConnectionTester {

    suspend fun testVercel(config: VaultConfig): ConnectionResult = withContext(Dispatchers.IO) {
        val token = config.vercelToken.trim()
        val projectId = config.vercelProjectId.trim()
        if (token.isEmpty() || projectId.isEmpty()) {
            return@withContext ConnectionResult(
                ok = false,
                title = "Data Vercel belum lengkap",
                detail = "Isi Vercel Token dan Project ID/Nama dulu."
            )
        }

        val urlBuilder = "https://api.vercel.com/v9/projects".toHttpUrl()
            .newBuilder()
            .addPathSegment(projectId)
        if (config.vercelTeamId.isNotBlank()) {
            urlBuilder.addQueryParameter("teamId", config.vercelTeamId.trim())
        }

        val request = Request.Builder()
            .url(urlBuilder.build())
            .header("Authorization", "Bearer $token")
            .header("Accept", "application/json")
            .get()
            .build()

        val start = SystemClock.elapsedRealtime()
        try {
            OkHttpProvider.apiClient.newCall(request).execute().use { response ->
                val elapsed = SystemClock.elapsedRealtime() - start
                val body = response.body?.string().orEmpty()
                if (!response.isSuccessful) {
                    val hint = when (response.code) {
                        401, 403 -> "Token ditolak atau scope kurang."
                        404 -> "Project '$projectId' tidak ditemukan (cek nama/Team ID)."
                        else -> "HTTP ${response.code}"
                    }
                    return@withContext ConnectionResult(
                        ok = false,
                        title = "Vercel gagal (${response.code})",
                        detail = hint,
                        latencyMs = elapsed
                    )
                }

                val parsed = runCatching {
                    OkHttpProvider.json.decodeFromString<VercelProjectResponse>(body)
                }.getOrNull()

                val label = parsed?.name?.takeIf { it.isNotBlank() } ?: projectId
                val shortId = parsed?.id?.take(14).orEmpty()
                ConnectionResult(
                    ok = true,
                    title = "Vercel Terhubung • ${elapsed} ms",
                    detail = if (shortId.isNotBlank()) "Project: $label ($shortId...)" else "Project: $label",
                    latencyMs = elapsed
                )
            }
        } catch (e: Exception) {
            ConnectionResult(
                ok = false,
                title = "Koneksi Vercel Error",
                detail = e.message ?: "Gagal menghubungi api.vercel.com"
            )
        }
    }

    suspend fun testGitHub(config: VaultConfig): ConnectionResult = withContext(Dispatchers.IO) {
        val token = config.githubToken.trim()
        val owner = config.githubOwner.trim()
        val repo = config.githubRepo.trim()
        if (token.isEmpty() || owner.isEmpty() || repo.isEmpty()) {
            return@withContext ConnectionResult(
                ok = false,
                title = "Data GitHub belum lengkap",
                detail = "Isi GitHub PAT, Owner, dan Nama Repo dulu."
            )
        }

        val url = "https://api.github.com/repos".toHttpUrl()
            .newBuilder()
            .addPathSegment(owner)
            .addPathSegment(repo)
            .build()

        val request = Request.Builder()
            .url(url)
            .header("Authorization", "Bearer $token")
            .header("Accept", "application/vnd.github+json")
            .header("X-GitHub-Api-Version", "2022-11-28")
            .header("User-Agent", "Magicstone-Admin/1.0")
            .get()
            .build()

        val start = SystemClock.elapsedRealtime()
        try {
            OkHttpProvider.apiClient.newCall(request).execute().use { response ->
                val elapsed = SystemClock.elapsedRealtime() - start
                val body = response.body?.string().orEmpty()
                if (!response.isSuccessful) {
                    val hint = when (response.code) {
                        401 -> "PAT tidak valid atau sudah expired."
                        403 -> "Akses ditolak / kena rate-limit."
                        404 -> "Repo '$owner/$repo' tidak ditemukan atau PAT belum diberi akses ke repo ini."
                        else -> "HTTP ${response.code}"
                    }
                    return@withContext ConnectionResult(
                        ok = false,
                        title = "GitHub gagal (${response.code})",
                        detail = hint,
                        latencyMs = elapsed
                    )
                }

                val parsed = runCatching {
                    OkHttpProvider.json.decodeFromString<GitHubRepoResponse>(body)
                }.getOrNull()

                val canPush = parsed?.permissions?.push == true || parsed?.permissions?.admin == true
                val visibility = if (parsed?.isPrivate == true) "Private" else "Public"
                val pushText = if (canPush) "Push: YES" else "Push: READ-ONLY (cek izin Contents Write!)"

                ConnectionResult(
                    ok = canPush,
                    title = if (canPush) "GitHub Siap Push • ${elapsed} ms" else "GitHub Read-Only • ${elapsed} ms",
                    detail = "${parsed?.fullName ?: "$owner/$repo"} ($visibility) • $pushText",
                    latencyMs = elapsed
                )
            }
        } catch (e: Exception) {
            ConnectionResult(
                ok = false,
                title = "Koneksi GitHub Error",
                detail = e.message ?: "Gagal menghubungi api.github.com"
            )
        }
    }
}
