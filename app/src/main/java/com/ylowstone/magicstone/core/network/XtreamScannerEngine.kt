package com.ylowstone.magicstone.core.network

import android.os.SystemClock
import com.ylowstone.magicstone.core.engine.CategoryFilterEngine
import com.ylowstone.magicstone.core.engine.XtreamCandidate
import com.ylowstone.magicstone.core.model.MediaKind
import com.ylowstone.magicstone.core.model.PlaylistEntry
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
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
import kotlin.math.max

data class StreamProbeResult(
    val ok: Boolean,
    val formatLabel: String,
    val channelName: String,
    val ttfbMs: Long,
    val speedKbps: Int,
    val bytesRead: Int,
    val detail: String
)

data class ScanAccountResult(
    val candidate: XtreamCandidate,
    val isActive: Boolean,
    val statusText: String,
    val activeCons: Int,
    val maxCons: Int,
    val expDateLabel: String,
    val pingMs: Long,
    val workingUserAgent: String,
    val liveCategories: List<String> = emptyList(),
    val vodCategories: List<String> = emptyList(),
    val seriesCategories: List<String> = emptyList(),
    val detail: String = "",
    val streamProbe: StreamProbeResult? = null,
    val isTestingStream: Boolean = false
) {
    val hasFreeSlot: Boolean
        get() = isActive && (maxCons <= 0 || activeCons < maxCons)

    val slotLabel: String
        get() = if (maxCons > 0) "$activeCons/$maxCons" else "$activeCons/?"

    fun toPlaylistEntry(
        slotName: String,
        mergeInto: String,
        applyAutoFilter: Boolean,
        includeAdult: Boolean = true
    ): PlaylistEntry {
        val live = if (applyAutoFilter && liveCategories.isNotEmpty()) {
            liveCategories.filter { CategoryFilterEngine.evaluateLiveCategory(it, includeAdult).matched }
                .ifEmpty { listOf(PlaylistEntry.NONE_MARKER) }
        } else {
            listOf(PlaylistEntry.NONE_MARKER)
        }

        val vod = if (applyAutoFilter && vodCategories.isNotEmpty()) {
            vodCategories.filter { CategoryFilterEngine.evaluateVodOrSeriesCategory(it, includeAdult).matched }
                .ifEmpty { listOf(PlaylistEntry.NONE_MARKER) }
        } else {
            listOf(PlaylistEntry.NONE_MARKER)
        }

        val series = if (applyAutoFilter && seriesCategories.isNotEmpty()) {
            seriesCategories.filter { CategoryFilterEngine.evaluateVodOrSeriesCategory(it, includeAdult).matched }
                .ifEmpty { listOf(PlaylistEntry.NONE_MARKER) }
        } else {
            listOf(PlaylistEntry.NONE_MARKER)
        }

        return PlaylistEntry(
            name = slotName.trim().ifBlank { candidate.suggestedSlotName },
            type = "XTREAM",
            url = candidate.url,
            username = candidate.username,
            password = candidate.password,
            userAgent = workingUserAgent.ifBlank { PlaylistEntry.PRESET_USER_AGENTS.first() },
            mergeInto = mergeInto.trim(),
            liveCategories = live,
            movieCategories = vod,
            seriesCategories = series
        )
    }
}

private data class LiveStreamSample(
    val streamId: String,
    val name: String
)

object XtreamScannerEngine {

    private val scanClient: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .connectTimeout(7, TimeUnit.SECONDS)
            .readTimeout(10, TimeUnit.SECONDS)
            .writeTimeout(7, TimeUnit.SECONDS)
            .followRedirects(true)
            .retryOnConnectionFailure(false)
            .build()
    }

    private val streamProbeClient: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .connectTimeout(8, TimeUnit.SECONDS)
            .readTimeout(9, TimeUnit.SECONDS)
            .followRedirects(true)
            .retryOnConnectionFailure(false)
            .build()
    }

    private val WIB_DATE_FMT = DateTimeFormatter.ofPattern("dd MMM yyyy")
        .withZone(ZoneId.of("Asia/Jakarta"))

    private fun buildApiUrl(
        candidate: XtreamCandidate,
        action: String? = null
    ): String? {
        val base = candidate.url.trim().trimEnd('/')
        val parsed = "$base/player_api.php".toHttpUrlOrNull() ?: return null
        val builder = parsed.newBuilder()
            .addQueryParameter("username", candidate.username)
            .addQueryParameter("password", candidate.password)
        if (!action.isNullOrBlank()) {
            builder.addQueryParameter("action", action)
        }
        return builder.build().toString()
    }

    suspend fun scanCandidate(
        candidate: XtreamCandidate,
        defaultUa: String
    ): ScanAccountResult = withContext(Dispatchers.IO) {
        val apiUrl = buildApiUrl(candidate)
            ?: return@withContext ScanAccountResult(
                candidate = candidate,
                isActive = false,
                statusText = "URL Invalid",
                activeCons = 0,
                maxCons = 0,
                expDateLabel = "-",
                pingMs = 0L,
                workingUserAgent = "",
                detail = "Host tidak valid"
            )

        val uaCandidates = buildList {
            if (defaultUa.isNotBlank()) add(defaultUa.trim())
            addAll(PlaylistEntry.PRESET_USER_AGENTS)
        }.distinct()

        var lastError = "Timeout / tidak merespons"
        var lastPing = 0L
        var authResult: ScanAccountResult? = null

        for (ua in uaCandidates) {
            val req = Request.Builder()
                .url(apiUrl)
                .header("User-Agent", ua)
                .header("Accept", "*/*")
                .get()
                .build()

            val start = SystemClock.elapsedRealtime()
            try {
                scanClient.newCall(req).execute().use { resp ->
                    val elapsed = SystemClock.elapsedRealtime() - start
                    lastPing = elapsed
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
                            lastError = "Bukan respon Xtream valid"
                        } else {
                            val status = userInfo["status"]?.jsonPrimitive?.contentOrNull?.trim() ?: "Unknown"
                            val authFlag = userInfo["auth"]?.jsonPrimitive?.contentOrNull?.trim() ?: "1"
                            val active = userInfo["active_cons"]?.jsonPrimitive?.contentOrNull?.toIntOrNull() ?: 0
                            val maxC = userInfo["max_connections"]?.jsonPrimitive?.contentOrNull?.toIntOrNull() ?: 0
                            val expLabel = formatExpiry(userInfo["exp_date"]?.jsonPrimitive?.contentOrNull)
                            val isAct = status.equals("Active", ignoreCase = true) && authFlag != "0"

                            authResult = ScanAccountResult(
                                candidate = candidate,
                                isActive = isAct,
                                statusText = if (authFlag == "0") "Auth Failed" else status,
                                activeCons = active,
                                maxCons = maxC,
                                expDateLabel = expLabel,
                                pingMs = elapsed,
                                workingUserAgent = ua,
                                detail = if (isAct) "UA: ${ua.substringBefore(" ")}" else "Status: $status"
                            )
                        }
                    }
                }
            } catch (e: Exception) {
                lastPing = SystemClock.elapsedRealtime() - start
                lastError = e.message?.take(60) ?: "Network error"
            }

            if (authResult != null) break
        }

        val resolved = authResult ?: return@withContext ScanAccountResult(
            candidate = candidate,
            isActive = false,
            statusText = "Offline",
            activeCons = 0,
            maxCons = 0,
            expDateLabel = "-",
            pingMs = lastPing,
            workingUserAgent = "",
            detail = lastError
        )

        if (!resolved.isActive) return@withContext resolved

        val (liveCats, vodCats, seriesCats) = coroutineScope {
            val liveJob = async(Dispatchers.IO) { fetchCategoryNames(candidate, MediaKind.LIVE, resolved.workingUserAgent) }
            val vodJob = async(Dispatchers.IO) { fetchCategoryNames(candidate, MediaKind.VOD, resolved.workingUserAgent) }
            val seriesJob = async(Dispatchers.IO) { fetchCategoryNames(candidate, MediaKind.SERIES, resolved.workingUserAgent) }
            Triple(liveJob.await(), vodJob.await(), seriesJob.await())
        }

        resolved.copy(
            liveCategories = liveCats,
            vodCategories = vodCats,
            seriesCategories = seriesCats
        )
    }

    private fun fetchCategoryNames(
        candidate: XtreamCandidate,
        kind: MediaKind,
        ua: String
    ): List<String> {
        val url = buildApiUrl(candidate, action = kind.xtreamAction) ?: return emptyList()
        val req = Request.Builder()
            .url(url)
            .header("User-Agent", ua)
            .header("Accept", "*/*")
            .get()
            .build()

        return runCatching {
            scanClient.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return@use emptyList()
                val body = resp.body?.string().orEmpty().trim()
                if (body.isEmpty() || body == "[]") return@use emptyList()
                val arr = OkHttpProvider.json.parseToJsonElement(body) as? JsonArray ?: return@use emptyList()
                arr.mapNotNull { el ->
                    val obj = el as? JsonObject ?: return@mapNotNull null
                    obj["category_name"]?.jsonPrimitive?.contentOrNull?.trim()?.takeIf { it.isNotBlank() }
                }.distinct()
            }
        }.getOrDefault(emptyList())
    }

    /**
     * Stealth Byte-Level Stream Probe (TANPA ExoPlayer):
     * - Ambil sampel Live channel asli dari akun.
     * - Tes direct MPEG-TS (.ts), auto-fallback ke HLS (.m3u8 -> segmen pertama).
     * - Baca 64 KB pertama, validasi sync byte 0x47 / container video, ukur TTFB & speed KB/s.
     * - Langsung call.cancel() bersih agar anti-kick & slot tidak nyangkut.
     */
    suspend fun probeRealVideoStream(
        account: ScanAccountResult
    ): StreamProbeResult = withContext(Dispatchers.IO) {
        val ua = account.workingUserAgent.ifBlank { PlaylistEntry.PRESET_USER_AGENTS.first() }
        val samples = fetchLiveSamples(account.candidate, ua)
        if (samples.isEmpty()) {
            return@withContext StreamProbeResult(
                ok = false,
                formatLabel = "NO LIVE",
                channelName = "-",
                ttfbMs = 0L,
                speedKbps = 0,
                bytesRead = 0,
                detail = "Daftar Live stream kosong / gagal diakses"
            )
        }

        val base = account.candidate.url.trimEnd('/')
        val user = account.candidate.username
        val pass = account.candidate.password

        var lastFail = StreamProbeResult(
            ok = false,
            formatLabel = "GAGAL",
            channelName = samples.first().name,
            ttfbMs = 0L,
            speedKbps = 0,
            bytesRead = 0,
            detail = "Tidak ada stream yang merespons"
        )

        for (sample in samples.take(2)) {
            val tsUrl = "$base/live/$user/$pass/${sample.streamId}.ts"
            val tsRes = probeByteStream(tsUrl, ua, sample.name, "MPEG-TS")
            if (tsRes.ok) return@withContext tsRes
            lastFail = tsRes

            val hlsUrl = "$base/live/$user/$pass/${sample.streamId}.m3u8"
            val hlsRes = probeHlsPlaylist(hlsUrl, ua, sample.name)
            if (hlsRes.ok) return@withContext hlsRes
            lastFail = hlsRes
        }

        lastFail
    }

    private fun fetchLiveSamples(
        candidate: XtreamCandidate,
        ua: String
    ): List<LiveStreamSample> {
        val url = buildApiUrl(candidate, action = "get_live_streams") ?: return emptyList()
        val req = Request.Builder()
            .url(url)
            .header("User-Agent", ua)
            .header("Accept", "*/*")
            .get()
            .build()

        return runCatching {
            scanClient.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return@use emptyList()
                val body = resp.body?.string().orEmpty().trim()
                val arr = OkHttpProvider.json.parseToJsonElement(body) as? JsonArray ?: return@use emptyList()

                val allSamples = ArrayList<LiveStreamSample>(64)
                for (el in arr) {
                    val obj = el as? JsonObject ?: continue
                    val sid = obj["stream_id"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
                    val name = obj["name"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
                    if (sid.isNotBlank() && name.isNotBlank()) {
                        allSamples.add(LiveStreamSample(sid, name))
                    }
                    if (allSamples.size >= 80) break
                }

                val preferred = allSamples.filter { s ->
                    val u = s.name.uppercase()
                    u.contains("UK") || u.contains("US") || u.contains("ID") || u.contains("INDO") ||
                        u.contains("MY") || u.contains("SKY") || u.contains("BBC") || u.contains("ESPN") ||
                        u.contains("HBO") || u.contains("CNN") || u.contains("ASTRO")
                }
                (preferred + allSamples).distinctBy { it.streamId }.take(4)
            }
        }.getOrDefault(emptyList())
    }

    private fun probeByteStream(
        streamUrl: String,
        ua: String,
        channelName: String,
        expectedFormat: String
    ): StreamProbeResult {
        val req = Request.Builder()
            .url(streamUrl)
            .header("User-Agent", ua)
            .header("Accept", "*/*")
            .get()
            .build()

        val call = streamProbeClient.newCall(req)
        val start = SystemClock.elapsedRealtime()
        return try {
            call.execute().use { resp ->
                val ttfb = SystemClock.elapsedRealtime() - start
                if (!resp.isSuccessful) {
                    call.cancel()
                    return@use StreamProbeResult(
                        ok = false,
                        formatLabel = expectedFormat,
                        channelName = channelName,
                        ttfbMs = ttfb,
                        speedKbps = 0,
                        bytesRead = 0,
                        detail = "HTTP ${resp.code}"
                    )
                }

                val body = resp.body ?: run {
                    call.cancel()
                    return@use StreamProbeResult(
                        ok = false,
                        formatLabel = expectedFormat,
                        channelName = channelName,
                        ttfbMs = ttfb,
                        speedKbps = 0,
                        bytesRead = 0,
                        detail = "Body kosong"
                    )
                }

                val targetBytes = 65536
                val buffer = ByteArray(targetBytes)
                var totalRead = 0
                val readStart = SystemClock.elapsedRealtime()
                val stream = body.byteStream()
                val chunk = ByteArray(8192)

                while (totalRead < targetBytes) {
                    val n = stream.read(chunk, 0, minOf(chunk.size, targetBytes - totalRead))
                    if (n <= 0) break
                    System.arraycopy(chunk, 0, buffer, totalRead, n)
                    totalRead += n
                    if (SystemClock.elapsedRealtime() - readStart > 3500L && totalRead >= 4096) break
                }

                call.cancel()

                val readDurationMs = max(1L, SystemClock.elapsedRealtime() - readStart)
                val speedKbps = ((totalRead.toDouble() / 1024.0) / (readDurationMs.toDouble() / 1000.0)).toInt()

                val hasTsSync = checkMpegTsSync(buffer, totalRead)
                val hasMp4Box = checkFmp4Signature(buffer, totalRead)
                val looksHtml = looksLikeHtmlOrError(buffer, totalRead)

                val validVideo = totalRead >= 1024 && !looksHtml && (hasTsSync || hasMp4Box || totalRead >= 16384)
                val detectedFormat = when {
                    hasTsSync -> "$expectedFormat (0x47)"
                    hasMp4Box -> "fMP4/HLS"
                    looksHtml -> "HTML/Blokir"
                    else -> expectedFormat
                }

                StreamProbeResult(
                    ok = validVideo,
                    formatLabel = detectedFormat,
                    channelName = channelName,
                    ttfbMs = ttfb,
                    speedKbps = speedKbps,
                    bytesRead = totalRead,
                    detail = if (validVideo) {
                        "${totalRead / 1024} KB dibaca bersih • Anti-Kick OK"
                    } else if (looksHtml) {
                        "Server kirim halaman HTML/blokir, bukan video"
                    } else {
                        "Data terlalu kecil ($totalRead B)"
                    }
                )
            }
        } catch (e: Exception) {
            call.cancel()
            StreamProbeResult(
                ok = false,
                formatLabel = expectedFormat,
                channelName = channelName,
                ttfbMs = SystemClock.elapsedRealtime() - start,
                speedKbps = 0,
                bytesRead = 0,
                detail = e.message?.take(60) ?: "Stream error"
            )
        }
    }

    private fun probeHlsPlaylist(
        hlsUrl: String,
        ua: String,
        channelName: String,
        depth: Int = 0
    ): StreamProbeResult {
        if (depth > 2) {
            return StreamProbeResult(
                ok = false,
                formatLabel = "HLS",
                channelName = channelName,
                ttfbMs = 0L,
                speedKbps = 0,
                bytesRead = 0,
                detail = "Redirect HLS terlalu dalam"
            )
        }

        val req = Request.Builder()
            .url(hlsUrl)
            .header("User-Agent", ua)
            .header("Accept", "*/*")
            .get()
            .build()

        val start = SystemClock.elapsedRealtime()
        return try {
            streamProbeClient.newCall(req).execute().use { resp ->
                val ttfb = SystemClock.elapsedRealtime() - start
                if (!resp.isSuccessful) {
                    return@use StreamProbeResult(
                        ok = false,
                        formatLabel = "HLS",
                        channelName = channelName,
                        ttfbMs = ttfb,
                        speedKbps = 0,
                        bytesRead = 0,
                        detail = "HLS HTTP ${resp.code}"
                    )
                }

                val text = resp.body?.string().orEmpty()
                if (!text.contains("#EXTM3U", ignoreCase = true)) {
                    return@use StreamProbeResult(
                        ok = false,
                        formatLabel = "HLS",
                        channelName = channelName,
                        ttfbMs = ttfb,
                        speedKbps = 0,
                        bytesRead = 0,
                        detail = "Respon bukan playlist #EXTM3U"
                    )
                }

                val nextUriLine = text.lineSequence()
                    .map { it.trim() }
                    .firstOrNull { it.isNotEmpty() && !it.startsWith("#") }

                if (nextUriLine.isNullOrBlank()) {
                    return@use StreamProbeResult(
                        ok = false,
                        formatLabel = "HLS",
                        channelName = channelName,
                        ttfbMs = ttfb,
                        speedKbps = 0,
                        bytesRead = 0,
                        detail = "Playlist HLS tidak punya segmen"
                    )
                }

                val resolvedNext = resp.request.url.resolve(nextUriLine)?.toString() ?: nextUriLine
                if (resolvedNext.contains(".m3u8", ignoreCase = true)) {
                    probeHlsPlaylist(resolvedNext, ua, channelName, depth + 1)
                } else {
                    probeByteStream(resolvedNext, ua, channelName, "HLS-TS")
                }
            }
        } catch (e: Exception) {
            StreamProbeResult(
                ok = false,
                formatLabel = "HLS",
                channelName = channelName,
                ttfbMs = SystemClock.elapsedRealtime() - start,
                speedKbps = 0,
                bytesRead = 0,
                detail = e.message?.take(60) ?: "HLS error"
            )
        }
    }

    private fun checkMpegTsSync(buf: ByteArray, len: Int): Boolean {
        if (len < 188) return false
        val limit = minOf(len - 188, 1024)
        for (i in 0 until limit) {
            if (buf[i] == 0x47.toByte() && buf[i + 188] == 0x47.toByte()) {
                return true
            }
        }
        return buf[0] == 0x47.toByte()
    }

    private fun checkFmp4Signature(buf: ByteArray, len: Int): Boolean {
        if (len < 12) return false
        val head = String(buf, 0, minOf(len, 64), Charsets.ISO_8859_1)
        return head.contains("ftyp") || head.contains("moof")
    }

    private fun looksLikeHtmlOrError(buf: ByteArray, len: Int): Boolean {
        if (len <= 0) return false
        val sample = String(buf, 0, minOf(len, 256), Charsets.UTF_8).trimStart().lowercase()
        return sample.startsWith("<!doctype") || sample.startsWith("<html") || sample.startsWith("<?xml")
    }

    private fun formatExpiry(expRaw: String?): String {
        val epoch = expRaw?.trim()?.toLongOrNull() ?: return "Unlimited"
        if (epoch <= 0L) return "Unlimited"
        return runCatching {
            WIB_DATE_FMT.format(Instant.ofEpochSecond(epoch))
        }.getOrDefault(expRaw)
    }
}
