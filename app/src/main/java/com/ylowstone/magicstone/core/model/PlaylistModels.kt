package com.ylowstone.magicstone.core.model

import com.ylowstone.magicstone.core.network.OkHttpProvider
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

enum class MediaKind(val label: String, val xtreamAction: String) {
    LIVE("Live TV", "get_live_categories"),
    VOD("Film VOD", "get_vod_categories"),
    SERIES("Seri", "get_series_categories")
}

/**
 * Representasi 1 item di PLAYLISTS_JSON.
 * extraFields menjaga semua field kustom backend (liveTitles, movieTitles, seriesTitles, dll.)
 * tetap 100% utuh saat edit dan serialisasi ulang.
 */
data class PlaylistEntry(
    val name: String,
    val type: String = "XTREAM",
    val url: String = "",
    val username: String = "",
    val password: String = "",
    val userAgent: String = "",
    val mergeInto: String = "",
    val liveCategories: List<String> = listOf(NONE_MARKER),
    val movieCategories: List<String> = listOf(NONE_MARKER),
    val seriesCategories: List<String> = listOf(NONE_MARKER),
    val extraFields: Map<String, JsonElement> = emptyMap()
) {
    val isVirtualHub: Boolean
        get() = mergeInto.isBlank() && (
            url.contains("/api/hub", ignoreCase = true) ||
                (liveCategories.isNoneOnly() && movieCategories.isNoneOnly() && seriesCategories.isNoneOnly())
            )

    val isChildSlot: Boolean
        get() = mergeInto.isNotBlank()

    fun categoriesFor(kind: MediaKind): List<String> = when (kind) {
        MediaKind.LIVE -> liveCategories
        MediaKind.VOD -> movieCategories
        MediaKind.SERIES -> seriesCategories
    }

    fun activeCount(kind: MediaKind): Int {
        val list = categoriesFor(kind)
        return if (list.isNoneOnly()) 0 else list.count { it != NONE_MARKER && it.isNotBlank() }
    }

    fun withCategories(kind: MediaKind, selected: List<String>): PlaylistEntry {
        val normalized = selected
            .map { it.trim() }
            .filter { it.isNotBlank() && it != NONE_MARKER }
            .distinct()
            .ifEmpty { listOf(NONE_MARKER) }
        return when (kind) {
            MediaKind.LIVE -> copy(liveCategories = normalized)
            MediaKind.VOD -> copy(movieCategories = normalized)
            MediaKind.SERIES -> copy(seriesCategories = normalized)
        }
    }

    fun toJsonObject(): JsonObject = buildJsonObject {
        put("name", JsonPrimitive(name.trim()))
        put("type", JsonPrimitive(type.trim().ifBlank { "XTREAM" }))
        put("url", JsonPrimitive(url.trim()))
        if (username.isNotBlank()) put("username", JsonPrimitive(username.trim()))
        if (password.isNotBlank()) put("password", JsonPrimitive(password.trim()))
        if (userAgent.isNotBlank()) put("userAgent", JsonPrimitive(userAgent.trim()))
        if (mergeInto.isNotBlank()) put("mergeInto", JsonPrimitive(mergeInto.trim()))

        put("liveCategories", buildJsonArray {
            liveCategories.ifEmpty { listOf(NONE_MARKER) }.forEach { add(JsonPrimitive(it)) }
        })
        put("movieCategories", buildJsonArray {
            movieCategories.ifEmpty { listOf(NONE_MARKER) }.forEach { add(JsonPrimitive(it)) }
        })
        put("seriesCategories", buildJsonArray {
            seriesCategories.ifEmpty { listOf(NONE_MARKER) }.forEach { add(JsonPrimitive(it)) }
        })

        extraFields.forEach { (k, v) ->
            if (k !in MANAGED_KEYS) put(k, v)
        }
    }

    companion object {
        const val NONE_MARKER = "__NONE__"
        const val VIRTUAL_HUB_URL = "https://ylowstonetv.vercel.app/api/hub"

        val PRESET_USER_AGENTS = listOf(
            "VLC/3.0.20 LibVLC/3.0.20",
            "IPTVSmartersPro",
            "TiviMate/5.1.0 (Android 14)",
            "Lavf/60.16.100"
        )

        private val MANAGED_KEYS = setOf(
            "name", "type", "url", "username", "password", "userAgent",
            "mergeInto", "liveCategories", "movieCategories", "seriesCategories"
        )

        fun createVirtualHub(name: String): PlaylistEntry = PlaylistEntry(
            name = name.trim().ifBlank { "BANGKIT" },
            type = "XTREAM",
            url = VIRTUAL_HUB_URL,
            username = "hub",
            password = "hub",
            userAgent = PRESET_USER_AGENTS.first(),
            mergeInto = "",
            liveCategories = listOf(NONE_MARKER),
            movieCategories = listOf(NONE_MARKER),
            seriesCategories = listOf(NONE_MARKER)
        )

        fun fromJsonObject(obj: JsonObject): PlaylistEntry {
            fun str(key: String): String =
                obj[key]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()

            fun strList(key: String): List<String> {
                val arr = obj[key] as? JsonArray ?: return listOf(NONE_MARKER)
                val items = arr.mapNotNull { it.jsonPrimitive.contentOrNull?.trim() }
                    .filter { it.isNotBlank() }
                return items.ifEmpty { listOf(NONE_MARKER) }
            }

            val extras = obj.filterKeys { it !in MANAGED_KEYS }
            return PlaylistEntry(
                name = str("name").ifBlank { "UNNAMED" },
                type = str("type").ifBlank { "XTREAM" },
                url = str("url"),
                username = str("username"),
                password = str("password"),
                userAgent = str("userAgent"),
                mergeInto = str("mergeInto"),
                liveCategories = strList("liveCategories"),
                movieCategories = strList("movieCategories"),
                seriesCategories = strList("seriesCategories"),
                extraFields = extras
            )
        }

        fun parseList(rawJson: String): List<PlaylistEntry> {
            val trimmed = rawJson.trim()
            if (trimmed.isEmpty()) return emptyList()
            val root = OkHttpProvider.json.parseToJsonElement(trimmed)
            val array = when (root) {
                is JsonArray -> root
                is JsonObject -> root["playlists"]?.jsonArray ?: JsonArray(emptyList())
                else -> JsonArray(emptyList())
            }
            return array.mapNotNull { el ->
                runCatching { fromJsonObject(el.jsonObject) }.getOrNull()
            }
        }

        fun encodeList(entries: List<PlaylistEntry>): String {
            val array = buildJsonArray {
                entries.forEach { add(it.toJsonObject()) }
            }
            return OkHttpProvider.json.encodeToString(JsonArray.serializer(), array)
        }
    }
}

fun List<String>.isNoneOnly(): Boolean =
    isEmpty() || (size == 1 && first() == PlaylistEntry.NONE_MARKER)

data class VercelEnvMeta(
    val id: String,
    val key: String,
    val target: List<String> = listOf("production", "preview", "development"),
    val type: String = "encrypted"
)

data class WorkspaceConfig(
    val playlists: List<PlaylistEntry> = emptyList(),
    val backupPlaylistsRaw: String = "",
    val adminPin: String = "",
    val userPin: String = "",
    val defaultUserAgent: String = PlaylistEntry.PRESET_USER_AGENTS.first(),
    val envMetaByKey: Map<String, VercelEnvMeta> = emptyMap(),
    val lastSyncedWib: String = ""
)

data class XtreamCategory(
    val id: String,
    val name: String
)

data class SlotHealthStatus(
    val slotName: String,
    val isOnline: Boolean,
    val statusText: String,
    val activeCons: String = "?",
    val maxCons: String = "?",
    val expDateLabel: String = "-",
    val latencyMs: Long = 0L,
    val workingUserAgent: String = "",
    val detail: String = ""
)
