package com.ylowstone.magicstone.core.network

import android.util.Base64
import com.ylowstone.magicstone.core.crypto.VaultConfig
import com.ylowstone.magicstone.core.engine.ParsedZipPatch
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.util.concurrent.atomic.AtomicInteger

data class GitHubCommitOutcome(
    val ok: Boolean,
    val commitSha: String = "",
    val commitUrl: String = "",
    val fileCount: Int = 0,
    val finalCommitMessage: String = "",
    val message: String = ""
)

object GitHubGitApiClient {

    private val JSON_MEDIA_TYPE = "application/json; charset=utf-8".toMediaType()

    /**
     * Commit & push banyak file dari ZIP dalam 1 COMMIT ATOMIK via GitHub Git Data API:
     * 1) Get Ref (HEAD commit SHA)
     * 2) Get Commit (Base Tree SHA)
     * 3) Create Blobs paralel (Base64)
     * 4) Create Tree (base_tree + semua blob baru)
     * 5) Create Commit (dengan pesan + [skip ci] opsional)
     * 6) Update Ref (fast-forward branch target -> 1x push = 1x build atau 0 build!)
     */
    suspend fun commitZipPatchAtomically(
        config: VaultConfig,
        patch: ParsedZipPatch,
        stripWrapperFolder: Boolean,
        commitMessage: String,
        appendSkipCi: Boolean,
        onProgress: (String) -> Unit
    ): GitHubCommitOutcome = withContext(Dispatchers.IO) {
        val token = config.githubToken.trim()
        val owner = config.githubOwner.trim()
        val repo = config.githubRepo.trim()
        val branch = config.githubBranch.trim().ifBlank { "main" }

        if (token.isEmpty() || owner.isEmpty() || repo.isEmpty()) {
            return@withContext GitHubCommitOutcome(
                ok = false,
                message = "Isi GitHub PAT, Owner, dan Repo di Vault dulu."
            )
        }

        val cleanMsg = commitMessage.trim().ifBlank { "chore: apply patch ${patch.zipFileName}" }
        val finalMsg = if (appendSkipCi && !cleanMsg.contains("[skip ci]", ignoreCase = true)) {
            "$cleanMsg [skip ci]"
        } else {
            cleanMsg
        }

        val wrapperPrefix = if (stripWrapperFolder) patch.detectedWrapperFolder else null

        try {
            // 1. Get branch HEAD SHA
            onProgress("1/6 Membaca HEAD branch $owner/$repo ($branch)...")
            val headSha = getBranchHeadSha(token, owner, repo, branch)

            // 2. Get base tree SHA from HEAD commit
            onProgress("2/6 Membaca base tree (${headSha.take(7)})...")
            val baseTreeSha = getCommitTreeSha(token, owner, repo, headSha)

            // 3. Upload blobs paralel (Semaphore 5 agar kencang & aman rate-limit)
            val totalFiles = patch.entries.size
            val doneCounter = AtomicInteger(0)
            onProgress("3/6 Mengunggah $totalFiles file blob ke GitHub...")

            val treeEntries = coroutineScope {
                val semaphore = Semaphore(5)
                patch.entries.map { entry ->
                    async(Dispatchers.IO) {
                        semaphore.withPermit {
                            val targetPath = entry.resolvedPath(wrapperPrefix)
                            val blobSha = createBlob(token, owner, repo, entry.bytes)
                            val done = doneCounter.incrementAndGet()
                            if (done == totalFiles || done % 3 == 0) {
                                onProgress("3/6 Blob terunggah: $done/$totalFiles ($targetPath)")
                            }
                            Triple(targetPath, if (entry.isExecutable) "100755" else "100644", blobSha)
                        }
                    }
                }.awaitAll()
            }

            // 4. Create new Git Tree
            onProgress("4/6 Menyusun Git Tree atomik ($totalFiles file)...")
            val newTreeSha = createTree(token, owner, repo, baseTreeSha, treeEntries)

            // 5. Create Commit
            onProgress("5/6 Membuat 1 commit atomik...")
            val newCommitSha = createCommit(token, owner, repo, finalMsg, newTreeSha, headSha)

            // 6. Update Ref (Push ke branch)
            onProgress("6/6 Push fast-forward ke refs/heads/$branch...")
            updateBranchRef(token, owner, repo, branch, newCommitSha)

            val commitUrl = "https://github.com/$owner/$repo/commit/$newCommitSha"
            onProgress("SUKSES! Commit ${newCommitSha.take(7)} mendarat di $branch.")

            GitHubCommitOutcome(
                ok = true,
                commitSha = newCommitSha,
                commitUrl = commitUrl,
                fileCount = totalFiles,
                finalCommitMessage = finalMsg,
                message = "$totalFiles file berhasil di-push dalam 1 commit (${newCommitSha.take(7)})."
            )
        } catch (e: Exception) {
            GitHubCommitOutcome(
                ok = false,
                finalCommitMessage = finalMsg,
                message = e.message ?: "Gagal melakukan commit via GitHub API."
            )
        }
    }

    private fun baseRequest(token: String, url: String): Request.Builder =
        Request.Builder()
            .url(url)
            .header("Authorization", "Bearer $token")
            .header("Accept", "application/vnd.github+json")
            .header("X-GitHub-Api-Version", "2022-11-28")
            .header("User-Agent", "Magicstone-Admin/1.0")

    private fun repoUrl(owner: String, repo: String, vararg segments: String): String {
        val builder = "https://api.github.com/repos".toHttpUrl()
            .newBuilder()
            .addPathSegment(owner)
            .addPathSegment(repo)
        segments.forEach { builder.addPathSegment(it) }
        return builder.build().toString()
    }

    private fun getBranchHeadSha(token: String, owner: String, repo: String, branch: String): String {
        val url = repoUrl(owner, repo, "git", "ref", "heads", branch)
        val req = baseRequest(token, url).get().build()
        OkHttpProvider.apiClient.newCall(req).execute().use { resp ->
            val body = resp.body?.string().orEmpty()
            if (!resp.isSuccessful) {
                error("Gagal baca branch '$branch' (${resp.code}): ${extractGitHubError(body)}")
            }
            val obj = OkHttpProvider.json.parseToJsonElement(body).jsonObject
            return obj["object"]?.jsonObject?.get("sha")?.jsonPrimitive?.contentOrNull
                ?: error("HEAD SHA tidak ditemukan untuk branch '$branch'.")
        }
    }

    private fun getCommitTreeSha(token: String, owner: String, repo: String, commitSha: String): String {
        val url = repoUrl(owner, repo, "git", "commits", commitSha)
        val req = baseRequest(token, url).get().build()
        OkHttpProvider.apiClient.newCall(req).execute().use { resp ->
            val body = resp.body?.string().orEmpty()
            if (!resp.isSuccessful) {
                error("Gagal baca commit HEAD (${resp.code}): ${extractGitHubError(body)}")
            }
            val obj = OkHttpProvider.json.parseToJsonElement(body).jsonObject
            return obj["tree"]?.jsonObject?.get("sha")?.jsonPrimitive?.contentOrNull
                ?: error("Base tree SHA tidak ditemukan.")
        }
    }

    private fun createBlob(token: String, owner: String, repo: String, bytes: ByteArray): String {
        val url = repoUrl(owner, repo, "git", "blobs")
        val encoded = Base64.encodeToString(bytes, Base64.NO_WRAP)
        val payload = buildJsonObject {
            put("content", JsonPrimitive(encoded))
            put("encoding", JsonPrimitive("base64"))
        }.toString()

        val req = baseRequest(token, url)
            .post(payload.toRequestBody(JSON_MEDIA_TYPE))
            .build()

        OkHttpProvider.apiClient.newCall(req).execute().use { resp ->
            val body = resp.body?.string().orEmpty()
            if (!resp.isSuccessful) {
                error("Upload blob gagal (${resp.code}): ${extractGitHubError(body)}")
            }
            val obj = OkHttpProvider.json.parseToJsonElement(body).jsonObject
            return obj["sha"]?.jsonPrimitive?.contentOrNull
                ?: error("Blob SHA kosong dari GitHub.")
        }
    }

    private fun createTree(
        token: String,
        owner: String,
        repo: String,
        baseTreeSha: String,
        entries: List<Triple<String, String, String>>
    ): String {
        val url = repoUrl(owner, repo, "git", "trees")
        val payload = buildJsonObject {
            put("base_tree", JsonPrimitive(baseTreeSha))
            put("tree", buildJsonArray {
                entries.forEach { (path, mode, sha) ->
                    add(buildJsonObject {
                        put("path", JsonPrimitive(path))
                        put("mode", JsonPrimitive(mode))
                        put("type", JsonPrimitive("blob"))
                        put("sha", JsonPrimitive(sha))
                    })
                }
            })
        }.toString()

        val req = baseRequest(token, url)
            .post(payload.toRequestBody(JSON_MEDIA_TYPE))
            .build()

        OkHttpProvider.apiClient.newCall(req).execute().use { resp ->
            val body = resp.body?.string().orEmpty()
            if (!resp.isSuccessful) {
                error("Create Tree gagal (${resp.code}): ${extractGitHubError(body)}")
            }
            val obj = OkHttpProvider.json.parseToJsonElement(body).jsonObject
            return obj["sha"]?.jsonPrimitive?.contentOrNull
                ?: error("Tree SHA kosong dari GitHub.")
        }
    }

    private fun createCommit(
        token: String,
        owner: String,
        repo: String,
        message: String,
        treeSha: String,
        parentSha: String
    ): String {
        val url = repoUrl(owner, repo, "git", "commits")
        val payload = buildJsonObject {
            put("message", JsonPrimitive(message))
            put("tree", JsonPrimitive(treeSha))
            put("parents", buildJsonArray { add(JsonPrimitive(parentSha)) })
        }.toString()

        val req = baseRequest(token, url)
            .post(payload.toRequestBody(JSON_MEDIA_TYPE))
            .build()

        OkHttpProvider.apiClient.newCall(req).execute().use { resp ->
            val body = resp.body?.string().orEmpty()
            if (!resp.isSuccessful) {
                error("Create Commit gagal (${resp.code}): ${extractGitHubError(body)}")
            }
            val obj = OkHttpProvider.json.parseToJsonElement(body).jsonObject
            return obj["sha"]?.jsonPrimitive?.contentOrNull
                ?: error("Commit SHA kosong dari GitHub.")
        }
    }

    private fun updateBranchRef(
        token: String,
        owner: String,
        repo: String,
        branch: String,
        newCommitSha: String
    ) {
        val url = repoUrl(owner, repo, "git", "refs", "heads", branch)
        val payload = buildJsonObject {
            put("sha", JsonPrimitive(newCommitSha))
            put("force", JsonPrimitive(false))
        }.toString()

        val req = baseRequest(token, url)
            .patch(payload.toRequestBody(JSON_MEDIA_TYPE))
            .build()

        OkHttpProvider.apiClient.newCall(req).execute().use { resp ->
            val body = resp.body?.string().orEmpty()
            if (!resp.isSuccessful) {
                error("Update Ref gagal (${resp.code}): ${extractGitHubError(body)}")
            }
        }
    }

    private fun extractGitHubError(rawBody: String): String {
        val parsed = runCatching {
            val obj = OkHttpProvider.json.parseToJsonElement(rawBody).jsonObject
            obj["message"]?.jsonPrimitive?.contentOrNull
        }.getOrNull()
        return parsed?.take(140) ?: rawBody.take(120).ifBlank { "Error tidak diketahui" }
    }
}
