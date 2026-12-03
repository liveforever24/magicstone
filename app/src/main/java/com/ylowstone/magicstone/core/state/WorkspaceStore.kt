package com.ylowstone.magicstone.core.state

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.ylowstone.magicstone.core.crypto.VaultConfig
import com.ylowstone.magicstone.core.engine.BackupManager
import com.ylowstone.magicstone.core.engine.RestoredBackup
import com.ylowstone.magicstone.core.model.MediaKind
import com.ylowstone.magicstone.core.model.PlaylistEntry
import com.ylowstone.magicstone.core.model.SlotHealthStatus
import com.ylowstone.magicstone.core.model.VercelEnvMeta
import com.ylowstone.magicstone.core.model.WorkspaceConfig
import com.ylowstone.magicstone.core.network.VercelApiClient
import com.ylowstone.magicstone.core.network.XtreamHubClient

class WorkspaceStore {

    var remote: WorkspaceConfig? by mutableStateOf(null)
        private set

    var draft: WorkspaceConfig by mutableStateOf(WorkspaceConfig())
        private set

    var isSyncing: Boolean by mutableStateOf(false)
        private set

    var isDiagnosing: Boolean by mutableStateOf(false)
        private set

    var syncError: String? by mutableStateOf(null)
        private set

    var healthMap: Map<String, SlotHealthStatus> by mutableStateOf(emptyMap())
        private set

    val hasLoadedRemote: Boolean
        get() = remote != null

    fun computeDiffLines(): List<String> {
        val base = remote ?: return emptyList()
        val changes = mutableListOf<String>()

        if (draft.defaultUserAgent != base.defaultUserAgent) {
            changes.add("DEFAULT_USER_AGENT: '${base.defaultUserAgent}' -> '${draft.defaultUserAgent}'")
        }
        if (draft.adminPin != base.adminPin) {
            changes.add("ADMIN_PIN diperbarui")
        }
        if (draft.userPin != base.userPin) {
            changes.add("USER_PIN diperbarui")
        }

        val oldByName = base.playlists.associateBy { it.name }
        val newByName = draft.playlists.associateBy { it.name }

        for (entry in draft.playlists) {
            val prev = oldByName[entry.name]
            if (prev == null) {
                changes.add("+ Slot baru: ${entry.name}${if (entry.mergeInto.isNotBlank()) " -> ${entry.mergeInto}" else ""}")
            } else if (prev != entry) {
                val parts = mutableListOf<String>()
                if (prev.url != entry.url || prev.username != entry.username || prev.password != entry.password) {
                    parts.add("kredensial/host")
                }
                if (prev.userAgent != entry.userAgent) parts.add("UA")
                if (prev.mergeInto != entry.mergeInto) parts.add("hub=${entry.mergeInto}")
                if (prev.liveCategories != entry.liveCategories) {
                    parts.add("Live ${prev.activeCount(MediaKind.LIVE)}->${entry.activeCount(MediaKind.LIVE)}")
                }
                if (prev.movieCategories != entry.movieCategories) {
                    parts.add("VOD ${prev.activeCount(MediaKind.VOD)}->${entry.activeCount(MediaKind.VOD)}")
                }
                if (prev.seriesCategories != entry.seriesCategories) {
                    parts.add("Seri ${prev.activeCount(MediaKind.SERIES)}->${entry.activeCount(MediaKind.SERIES)}")
                }
                changes.add("~ ${entry.name}: ${parts.joinToString(", ").ifBlank { "diubah" }}")
            }
        }

        for (old in base.playlists) {
            if (old.name !in newByName) {
                changes.add("- Slot dihapus: ${old.name}")
            }
        }

        return changes
    }

    val pendingChangeCount: Int
        get() = computeDiffLines().size

    /**
     * Kembalikan map Env Var yang berubah (atau seluruh key utama jika forceAll = true).
     */
    fun buildEnvUpdates(forceAll: Boolean = false): Map<String, String> {
        val base = remote
        val updates = LinkedHashMap<String, String>()

        val draftPlaylistsJson = PlaylistEntry.encodeList(draft.playlists)
        if (forceAll || base == null || draft.playlists != base.playlists) {
            if (draft.playlists.isNotEmpty()) {
                updates["PLAYLISTS_JSON"] = draftPlaylistsJson
            }
        }
        if (forceAll || base == null || draft.defaultUserAgent != base.defaultUserAgent) {
            if (draft.defaultUserAgent.isNotBlank()) {
                updates["DEFAULT_USER_AGENT"] = draft.defaultUserAgent
            }
        }
        if (forceAll || base == null || draft.adminPin != base.adminPin) {
            if (draft.adminPin.isNotBlank()) {
                updates["ADMIN_PIN"] = draft.adminPin
            }
        }
        if (forceAll || base == null || draft.userPin != base.userPin) {
            if (draft.userPin.isNotBlank()) {
                updates["USER_PIN"] = draft.userPin
            }
        }
        return updates
    }

    fun markDraftAsSynced(updatedMeta: Map<String, VercelEnvMeta>) {
        val synced = draft.copy(
            envMetaByKey = updatedMeta,
            lastSyncedWib = BackupManager.nowWibDisplay()
        )
        draft = synced
        remote = synced
    }

    suspend fun syncFromVercel(vaultConfig: VaultConfig): Result<WorkspaceConfig> {
        isSyncing = true
        syncError = null
        val result = VercelApiClient.fetchWorkspace(vaultConfig)
        result.onSuccess { fetched ->
            remote = fetched
            draft = fetched
        }.onFailure { err ->
            syncError = err.message ?: "Gagal sync dari Vercel"
        }
        isSyncing = false
        return result
    }

    suspend fun diagnoseAllChildren() {
        val targets = draft.playlists.filter { !it.isVirtualHub && it.url.isNotBlank() }
        if (targets.isEmpty()) return
        isDiagnosing = true
        val results = XtreamHubClient.probeAllParallel(targets, draft.defaultUserAgent)
        healthMap = healthMap + results
        isDiagnosing = false
    }

    fun updateSlot(index: Int, updated: PlaylistEntry) {
        if (index !in draft.playlists.indices) return
        val mutable = draft.playlists.toMutableList()
        mutable[index] = updated
        draft = draft.copy(playlists = mutable)
    }

    fun addSlot(entry: PlaylistEntry) {
        draft = draft.copy(playlists = draft.playlists + entry)
    }

    fun addSlotReturningIndex(entry: PlaylistEntry): Int {
        val next = draft.playlists + entry
        draft = draft.copy(playlists = next)
        return next.lastIndex
    }

    fun swapChildSlot(
        targetIndex: Int,
        newUrl: String,
        newUsername: String,
        newPassword: String,
        newUserAgent: String,
        overrideLive: List<String>? = null,
        overrideVod: List<String>? = null,
        overrideSeries: List<String>? = null
    ) {
        val existing = draft.playlists.getOrNull(targetIndex) ?: return
        val swapped = existing.copy(
            url = newUrl.trim(),
            username = newUsername.trim(),
            password = newPassword.trim(),
            userAgent = newUserAgent.trim().ifBlank { existing.userAgent },
            liveCategories = overrideLive ?: existing.liveCategories,
            movieCategories = overrideVod ?: existing.movieCategories,
            seriesCategories = overrideSeries ?: existing.seriesCategories
        )
        updateSlot(targetIndex, swapped)
    }

    fun removeSlot(index: Int) {
        if (index !in draft.playlists.indices) return
        val mutable = draft.playlists.toMutableList()
        mutable.removeAt(index)
        draft = draft.copy(playlists = mutable)
    }

    fun updateGlobalSettings(
        defaultUserAgent: String,
        adminPin: String,
        userPin: String
    ) {
        draft = draft.copy(
            defaultUserAgent = defaultUserAgent.trim().ifBlank { PlaylistEntry.PRESET_USER_AGENTS.first() },
            adminPin = adminPin.trim(),
            userPin = userPin.trim()
        )
    }

    fun applyBackup(backup: RestoredBackup) {
        draft = draft.copy(
            playlists = backup.playlists,
            defaultUserAgent = backup.defaultUserAgent?.takeIf { it.isNotBlank() } ?: draft.defaultUserAgent,
            adminPin = backup.adminPin ?: draft.adminPin,
            userPin = backup.userPin ?: draft.userPin
        )
    }

    fun resetDraftToRemote() {
        remote?.let { draft = it }
    }
}
