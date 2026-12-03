package com.ylowstone.magicstone.core.network

import android.os.SystemClock
import com.ylowstone.magicstone.core.model.MediaKind
import com.ylowstone.magicstone.core.model.PlaylistEntry
import com.ylowstone.magicstone.core.model.SlotHealthStatus
import com.ylowstone.magicstone.core.model.XtreamCategory
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.concurrent.TimeUnit

object XtreamHubClient {

    private val probeClient: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .connectTimeout(8, TimeUnit.SECONDS)
            .readTimeout(12, TimeUnit.SECONDS)
            .writeTimeout(8, TimeUnit.SECONDS)
            .followRedirects(true)
            .retryOnConnectionFailure(false)
            .build()
    }

    private val WIB_DATE_FMT = DateTimeFormatter.ofPattern("dd MMM yyyy")
        .withZone(ZoneId.of("Asia/Jakarta"))

    private fun buildCandidateUAs(slot: PlaylistEntry, defaultUa: String): List<String> {
        return buildList {
            if (slot.userAgent.isNotBlank()) add(slot.userAgent.trim())
            if (defaultUa.isNotBlank()) add(defaultUa.trim())
            addAll(PlaylistEntry.PRESET_USER_AGENTS)
        }.distinct()
    }

    private fun buildPlayerApiUrl(
        slot: PlaylistEntry,
        action: String? = null,
        extraParams: Map<String, String> = emptyMap()
    ): String? {
        val base = slot.url.trim().trimEnd('/')
        if (base.isEmpty()) return null
        val endpoint = if (base.endsWith("player_api.php", ignoreCase = true)) {
            base
        } else {
            "$base/player_api.php"
        }
        val parsed = endpoint.toHttpUrlOrNull() ?: return null
        val builder = parsed.newBuilder()
            .addQueryParameter("username", slot.username.trim())
            .addQueryParameter("password", slot.password.trim())
        if (!action.isNullOrBlank()) {
            builder.addQueryParameter("action", action)
        }
        extraParams.forEach { (k, v) -> builder.addQueryParameter(k, v) }
        return builder.build().toString()
    }

    suspend fun probeAllParallel(
        slots: List<PlaylistEntry>,
        defaultUa: String
    ): Map<String, SlotHealthStatus> = coroutineScope {
        val semaphore = Semaphore(6)
        slots.map { slot ->
            async(Dispatchers.IO) {
                semaphore.withPermit {
                    slot.name to probeSlot(slot, defaultUa)
                }
            }
        }.awaitAll().toMap()
    }

    suspend fun probeSlot(
        slot: PlaylistEntry,
        defaultUa: String
    ): SlotHealthStatus = withContext(Dispatchers.IO) {
        val apiUrl = buildPlayerApiUrl(slot)
            ?: return@withContext SlotHealthStatus(
                slotName = slot.name,
                isOnline = false,
                statusText = "URL Invalid",
                detail = "Host '${slot.url}' tidak valid"
            )

        val candidates = buildCandidateUAs(slot, defaultUa)
        var lastError = "Timeout / tidak merespons"
        var lastLatency = 0L

        for (ua in candidates) {
            val req = Request.Builder()
                .url(apiUrl)
                .header("User-Agent", ua)
                .header("Accept", "*/*")
                .get()
                .build()

            val start = SystemClock.elapsedRealtime()
            var resolved: SlotHealthStatus? = null
            try {
                probeClient.newCall(req).execute().use { resp ->
                    val elapsed = SystemClock.elapsedRealtime() - start
                    lastLatency = elapsed
                    val body = resp.body?.string().orEmpty()

                    if (resp.code in setOf(403, 451, 458, 520)) {
                        lastError = "HTTP ${resp.code} (UA ditolak)"
                    } else if (!resp.isSuccessful) {
                        lastError = "HTTP ${resp.code}"
                    } else {
                        val root = runCatching {
                            OkHttpProvider.json.parseToJsonElement(body).jsonObject
                        }.getOrNull()
                        val userInfo = root?.get("user_info") as? JsonObject
                        if (userInfo == null) {
                            lastError = "Respon bukan JSON Xtream"
                        } else {
                            val status = userInfo["status"]?.jsonPrimitive?.contentOrNull ?: "Unknown"
                            val activeCons = userInfo["active_cons"]?.jsonPrimitive?.contentOrNull ?: "0"
                            val maxCons = userInfo["max_connections"]?.jsonPrimitive?.contentOrNull ?: "?"
                            val expRaw = userInfo["exp_date"]?.jsonPrimitive?.contentOrNull
                            val expLabel = formatExpiry(expRaw)
                            val isActive = status.equals("Active", ignoreCase = true)

                            resolved = SlotHealthStatus(
                                slotName = slot.name,
                                isOnline = isActive,
                                statusText = status,
                                activeCons = activeCons,
                                maxCons = maxCons,
                                expDateLabel = expLabel,
                                latencyMs = elapsed,
                                workingUserAgent = ua,
                                detail = if (ua != slot.userAgent && slot.userAgent.isNotBlank()) {
                                    "Auto-UA tembus: $ua"
                                } else {
                                    "Exp: $expLabel"
                                }
                            )
                        }
                    }
                }
            } catch (e: Exception) {
                lastLatency = SystemClock.elapsedRealtime() - start
                lastError = e.message?.take(60) ?: "Network error"
            }

            if (resolved != null) {
                return@withContext resolved!!
            }
        }

        SlotHealthStatus(
            slotName = slot.name,
            isOnline = false,
            statusText = "Offline",
            latencyMs = lastLatency,
            detail = lastError
        )
    }

    suspend fun fetchCategories(
        slot: PlaylistEntry,
        kind: MediaKind,
        defaultUa: String
    ): Result<List<XtreamCategory>> = withContext(Dispatchers.IO) {
        runCatching {
            val apiUrl = buildPlayerApiUrl(slot, action = kind.xtreamAction)
                ?: error("URL slot '${slot.name}' tidak valid.")

            val candidates = buildCandidateUAs(slot, defaultUa)
            var lastErr = "Gagal mengambil kategori dari server."
            var fetched: List<XtreamCategory>? = null

            for (ua in candidates) {
                val req = Request.Builder()
                    .url(apiUrl)
                    .header("User-Agent", ua)
                    .header("Accept", "*/*")
                    .get()
                    .build()

                try {
                    probeClient.newCall(req).execute().use { resp ->
                        if (resp.code in setOf(403, 451, 458, 520)) {
                            lastErr = "HTTP ${resp.code} (UA ditolak)"
                        } else if (!resp.isSuccessful) {
                            lastErr = "HTTP ${resp.code}"
                        } else {
                            val body = resp.body?.string().orEmpty().trim()
                            if (body.isEmpty() || body == "[]") {
                                fetched = emptyList()
                            } else {
                                val arr = runCatching {
                                    OkHttpProvider.json.parseToJsonElement(body) as? JsonArray
                                }.getOrNull()
                                if (arr == null) {
                                    lastErr = "Respon bukan array kategori."
                                } else {
                                    fetched = arr.mapNotNull { el ->
                                        val obj = el as? JsonObject ?: return@mapNotNull null
                                        val id = obj["category_id"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
                                        val name = obj["category_name"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
                                        if (name.isBlank()) null else XtreamCategory(id = id, name = name)
                                    }.distinctBy { it.name }
                                }
                            }
                        }
                    }
                } catch (e: Exception) {
                    lastErr = e.message ?: "Network error"
                }

                if (fetched != null) break
            }

            fetched ?: error(lastErr)
        }
    }

    suspend fun fetchSampleTitles(
        slot: PlaylistEntry,
        kind: MediaKind,
        categoryId: String,
        defaultUa: String,
        limit: Int = 12
    ): Result<List<String>> = withContext(Dispatchers.IO) {
        runCatching {
            val action = when (kind) {
                MediaKind.LIVE -> "get_live_streams"
                MediaKind.VOD -> "get_vod_streams"
                MediaKind.SERIES -> "get_series"
            }
            val apiUrl = buildPlayerApiUrl(
                slot = slot,
                action = action,
                extraParams = mapOf("category_id" to categoryId)
            ) ?: error("URL slot tidak valid.")

            val ua = buildCandidateUAs(slot, defaultUa).first()
            val req = Request.Builder()
                .url(apiUrl)
                .header("User-Agent", ua)
                .header("Accept", "*/*")
                .get()
                .build()

            probeClient.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) error("HTTP ${resp.code}")
                val body = resp.body?.string().orEmpty().trim()
                val arr = runCatching {
                    OkHttpProvider.json.parseToJsonElement(body) as? JsonArray
                }.getOrNull() ?: return@use emptyList()
                arr.take(limit).mapNotNull { el ->
                    val obj = el as? JsonObject ?: return@mapNotNull null
                    obj["name"]?.jsonPrimitive?.contentOrNull?.trim()
                        ?: obj["title"]?.jsonPrimitive?.contentOrNull?.trim()
                }
            }
        }
    }

    private fun formatExpiry(expRaw: String?): String {
        val epoch = expRaw?.trim()?.toLongOrNull() ?: return "Unlimited"
        if (epoch <= 0L) return "Unlimited"
        return runCatching {
            WIB_DATE_FMT.format(Instant.ofEpochSecond(epoch))
        }.getOrDefault(expRaw)
    }
}
