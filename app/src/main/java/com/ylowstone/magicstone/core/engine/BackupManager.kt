package com.ylowstone.magicstone.core.engine

import com.ylowstone.magicstone.core.model.PlaylistEntry
import com.ylowstone.magicstone.core.model.WorkspaceConfig
import com.ylowstone.magicstone.core.network.OkHttpProvider
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.time.ZoneId
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter

data class RestoredBackup(
    val playlists: List<PlaylistEntry>,
    val defaultUserAgent: String?,
    val adminPin: String?,
    val userPin: String?,
    val sourceFormat: String
)

object BackupManager {

    private val WIB_ZONE: ZoneId = ZoneId.of("Asia/Jakarta")
    private val FILE_FMT: DateTimeFormatter = DateTimeFormatter.ofPattern("yyyyMMdd_HHmm")
    private val DISPLAY_FMT: DateTimeFormatter = DateTimeFormatter.ofPattern("dd MMM yyyy, HH:mm 'WIB'")

    fun nowWibDisplay(): String = ZonedDateTime.now(WIB_ZONE).format(DISPLAY_FMT)

    fun buildBackupFilename(): String {
        val stamp = ZonedDateTime.now(WIB_ZONE).format(FILE_FMT)
        return "ylowstone_backup_${stamp}_WIB.json"
    }

    fun exportJson(config: WorkspaceConfig): String {
        val playlistsArray = OkHttpProvider.json.parseToJsonElement(
            PlaylistEntry.encodeList(config.playlists)
        )
        val root = buildJsonObject {
            put("app", JsonPrimitive("Magicstone"))
            put("exportedAtWib", JsonPrimitive(nowWibDisplay()))
            put("defaultUserAgent", JsonPrimitive(config.defaultUserAgent))
            put("adminPin", JsonPrimitive(config.adminPin))
            put("userPin", JsonPrimitive(config.userPin))
            put("playlists", playlistsArray)
        }
        return OkHttpProvider.json.encodeToString(JsonObject.serializer(), root)
    }

    fun parseBackupJson(rawText: String): Result<RestoredBackup> = runCatching {
        val trimmed = rawText.trim()
        require(trimmed.isNotEmpty()) { "File JSON kosong." }
        val root = OkHttpProvider.json.parseToJsonElement(trimmed)
        when (root) {
            is JsonArray -> {
                val list = root.map { PlaylistEntry.fromJsonObject(it.jsonObject) }
                require(list.isNotEmpty()) { "Array PLAYLISTS_JSON kosong." }
                RestoredBackup(
                    playlists = list,
                    defaultUserAgent = null,
                    adminPin = null,
                    userPin = null,
                    sourceFormat = "Raw PLAYLISTS_JSON (${list.size} item)"
                )
            }
            is JsonObject -> {
                val arr = root["playlists"]?.jsonArray
                    ?: root["PLAYLISTS_JSON"]?.jsonArray
                    ?: error("Key 'playlists' tidak ditemukan di JSON.")
                val list = arr.map { PlaylistEntry.fromJsonObject(it.jsonObject) }
                RestoredBackup(
                    playlists = list,
                    defaultUserAgent = root["defaultUserAgent"]?.jsonPrimitive?.contentOrNull,
                    adminPin = root["adminPin"]?.jsonPrimitive?.contentOrNull,
                    userPin = root["userPin"]?.jsonPrimitive?.contentOrNull,
                    sourceFormat = "Magicstone Backup (${list.size} item)"
                )
            }
            else -> error("Format JSON tidak valid (harus objek atau array).")
        }
    }
}
