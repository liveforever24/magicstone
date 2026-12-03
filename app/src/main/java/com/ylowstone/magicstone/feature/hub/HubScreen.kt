package com.ylowstone.magicstone.feature.hub

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.Done
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material.icons.rounded.Warning
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.ylowstone.magicstone.core.crypto.VaultConfig
import com.ylowstone.magicstone.core.engine.BackupManager
import com.ylowstone.magicstone.core.engine.CategoryFilterEngine
import com.ylowstone.magicstone.core.model.MediaKind
import com.ylowstone.magicstone.core.model.PlaylistEntry
import com.ylowstone.magicstone.core.model.SlotHealthStatus
import com.ylowstone.magicstone.core.state.WorkspaceStore
import com.ylowstone.magicstone.core.ui.GeminiWaveDotsLoader
import com.ylowstone.magicstone.core.ui.MagicCard
import com.ylowstone.magicstone.core.ui.MagicColors
import com.ylowstone.magicstone.core.ui.StatusPill
import kotlinx.coroutines.launch

@Composable
fun HubScreen(
    store: WorkspaceStore,
    vaultConfig: VaultConfig,
    onOpenVault: () -> Unit,
    onOpenCategoryFilter: (Int) -> Unit,
    onShowMessage: (String) -> Unit,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()

    val draft = store.draft
    val virtualHubs = draft.playlists.withIndex().filter { it.value.isVirtualHub }
    val childSlots = draft.playlists.withIndex().filter { !it.value.isVirtualHub }
    val defaultHubName = virtualHubs.firstOrNull()?.value?.name ?: "BANGKIT"

    var editingSlotIndex by remember { mutableStateOf<Int?>(null) }
    var creatingNewChild by remember { mutableStateOf(false) }
    var showCreateHubDialog by remember { mutableStateOf(false) }
    var deletingSlotIndex by remember { mutableStateOf<Int?>(null) }
    var showAdultAuditDialog by remember { mutableStateOf(false) }

    var uaInput by remember(draft.defaultUserAgent) { mutableStateOf(draft.defaultUserAgent) }
    var adminPinInput by remember(draft.adminPin) { mutableStateOf(draft.adminPin) }
    var userPinInput by remember(draft.userPin) { mutableStateOf(draft.userPin) }
    var showPins by remember { mutableStateOf(false) }

    val exportLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.CreateDocument("application/json")
    ) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        runCatching {
            val payload = BackupManager.exportJson(store.draft)
            context.contentResolver.openOutputStream(uri)?.use { out ->
                out.write(payload.toByteArray(Charsets.UTF_8))
            } ?: error("Gagal membuka file tujuan.")
        }.onSuccess {
            onShowMessage("Backup JSON tersimpan (timestamp WIB).")
        }.onFailure { err ->
            onShowMessage("Gagal export backup: ${err.message}")
        }
    }

    val importLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        runCatching {
            val raw = context.contentResolver.openInputStream(uri)?.use { input ->
                input.bufferedReader(Charsets.UTF_8).readText()
            } ?: error("Gagal membaca file backup.")
            BackupManager.parseBackupJson(raw).getOrThrow()
        }.onSuccess { restored ->
            store.applyBackup(restored)
            onShowMessage("Restore masuk Draft: ${restored.sourceFormat}")
        }.onFailure { err ->
            onShowMessage("File backup tidak valid: ${err.message}")
        }
    }

    Column(
        modifier = modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        MagicCard(
            borderColor = if (store.hasLoadedRemote) MagicColors.EmeraldOk.copy(alpha = 0.45f)
            else MagicColors.AmberAccent.copy(alpha = 0.45f)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "Vercel Workspace (${vaultConfig.vercelProjectId})",
                        color = MagicColors.TextPrimary,
                        fontWeight = FontWeight.Bold,
                        fontSize = 15.sp
                    )
                    Text(
                        text = if (draft.lastSyncedWib.isNotBlank()) {
                            "Sync terakhir: ${draft.lastSyncedWib}"
                        } else {
                            "Belum tarik data dari Vercel Env Var"
                        },
                        color = MagicColors.TextSecondary,
                        fontSize = 11.sp
                    )
                }
                if (store.isSyncing) {
                    GeminiWaveDotsLoader(dotSize = 7.dp)
                } else {
                    StatusPill(
                        text = if (store.pendingChangeCount > 0) "${store.pendingChangeCount} Draft" else "Sinkron",
                        accentColor = if (store.pendingChangeCount > 0) MagicColors.AmberAccent else MagicColors.EmeraldOk,
                        backgroundColor = if (store.pendingChangeCount > 0) MagicColors.AmberSoft else MagicColors.EmeraldSoft
                    )
                }
            }

            store.syncError?.let { err ->
                Text(text = err, color = MagicColors.DangerRed, fontSize = 12.sp)
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Button(
                    onClick = {
                        if (!vaultConfig.isVercelReady) {
                            onOpenVault()
                            return@Button
                        }
                        scope.launch {
                            val res = store.syncFromVercel(vaultConfig)
                            res.onSuccess { cfg ->
                                onShowMessage("Tarik Vercel sukses: ${cfg.playlists.size} slot dimuat.")
                            }.onFailure { err ->
                                onShowMessage(err.message ?: "Gagal sync Vercel")
                            }
                        }
                    },
                    enabled = !store.isSyncing,
                    modifier = Modifier.weight(1f),
                    shape = RoundedCornerShape(12.dp),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = MagicColors.AmberAccent,
                        contentColor = Color.Black
                    )
                ) {
                    Icon(Icons.Rounded.Refresh, contentDescription = null)
                    Spacer(modifier = Modifier.width(6.dp))
                    Text(
                        text = if (vaultConfig.isVercelReady) "Sync Pull Vercel" else "Setup Token Vault",
                        fontWeight = FontWeight.Bold,
                        fontSize = 13.sp
                    )
                }

                if (store.pendingChangeCount > 0) {
                    OutlinedButton(
                        onClick = {
                            store.resetDraftToRemote()
                            onShowMessage("Draft dikembalikan ke kondisi live Vercel.")
                        },
                        shape = RoundedCornerShape(12.dp)
                    ) {
                        Text("Reset", color = MagicColors.TextSecondary, fontSize = 12.sp)
                    }
                }
            }
        }

        MagicCard {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = "Wadah Induk (Virtual Hub)",
                    color = MagicColors.TextPrimary,
                    fontWeight = FontWeight.Bold,
                    fontSize = 15.sp
                )
                TextButton(onClick = { showCreateHubDialog = true }) {
                    Icon(Icons.Rounded.Add, contentDescription = null, tint = MagicColors.AmberAccent)
                    Spacer(modifier = Modifier.width(4.dp))
                    Text("Wadah Baru", color = MagicColors.AmberAccent, fontSize = 12.sp)
                }
            }

            if (virtualHubs.isEmpty()) {
                Text(
                    text = "Belum ada Wadah Induk Virtual Hub (/api/hub). Tap 'Sync Pull Vercel' atau buat wadah baru (mis. BANGKIT).",
                    color = MagicColors.TextSecondary,
                    fontSize = 12.sp
                )
            } else {
                virtualHubs.forEach { (idx, hub) ->
                    val linkedChildren = draft.playlists.count { it.mergeInto.equals(hub.name, ignoreCase = true) }
                    Surface(
                        shape = RoundedCornerShape(12.dp),
                        color = MagicColors.CardElevated,
                        border = BorderStroke(1.dp, MagicColors.AmberAccent.copy(alpha = 0.4f))
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(12.dp),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    Text(
                                        text = hub.name,
                                        color = MagicColors.AmberAccent,
                                        fontWeight = FontWeight.Bold,
                                        fontSize = 15.sp
                                    )
                                    StatusPill(
                                        text = "$linkedChildren Anak",
                                        accentColor = MagicColors.EmeraldOk,
                                        backgroundColor = MagicColors.EmeraldSoft
                                    )
                                }
                                Text(
                                    text = hub.url.ifBlank { PlaylistEntry.VIRTUAL_HUB_URL },
                                    color = MagicColors.TextSecondary,
                                    fontSize = 11.sp,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                            IconButton(onClick = { editingSlotIndex = idx }) {
                                Icon(Icons.Rounded.Edit, contentDescription = "Edit Hub", tint = MagicColors.TextSecondary)
                            }
                        }
                    }
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                OutlinedButton(
                    onClick = {
                        scope.launch {
                            store.diagnoseAllChildren()
                            onShowMessage("Diagnosa paralel selesai untuk semua anak.")
                        }
                    },
                    enabled = !store.isDiagnosing && childSlots.isNotEmpty(),
                    modifier = Modifier.weight(1f),
                    shape = RoundedCornerShape(12.dp)
                ) {
                    if (store.isDiagnosing) {
                        GeminiWaveDotsLoader(dotSize = 6.dp)
                    } else {
                        Icon(Icons.Rounded.CheckCircle, contentDescription = null, tint = MagicColors.EmeraldOk)
                        Spacer(modifier = Modifier.width(6.dp))
                        Text("Diagnosa Semua Anak (${childSlots.size})", color = MagicColors.TextPrimary, fontSize = 12.sp)
                    }
                }

                OutlinedButton(
                    onClick = { creatingNewChild = true },
                    shape = RoundedCornerShape(12.dp)
                ) {
                    Icon(Icons.Rounded.Add, contentDescription = null, tint = MagicColors.AmberAccent)
                    Spacer(modifier = Modifier.width(4.dp))
                    Text("Anak", color = MagicColors.AmberAccent, fontSize = 12.sp)
                }
            }
        }

        if (childSlots.isNotEmpty()) {
            Text(
                text = "Akun Anak mergeInto (${childSlots.size})",
                color = MagicColors.TextPrimary,
                fontWeight = FontWeight.Bold,
                fontSize = 14.sp,
                modifier = Modifier.padding(top = 4.dp)
            )

            childSlots.forEach { (idx, slot) ->
                ChildSlotCard(
                    slot = slot,
                    health = store.healthMap[slot.name],
                    onOpenFilter = { onOpenCategoryFilter(idx) },
                    onEdit = { editingSlotIndex = idx },
                    onDelete = { deletingSlotIndex = idx },
                    onApplyWorkingUa = { workingUa ->
                        store.updateSlot(idx, slot.copy(userAgent = workingUa))
                        onShowMessage("UA '${slot.name}' diupdate ke $workingUa")
                    }
                )
            }
        }

        MagicCard {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Icon(Icons.Rounded.Settings, contentDescription = null, tint = MagicColors.AmberAccent)
                Text(
                    text = "Global UA, Dual PIN & Cek Adult",
                    color = MagicColors.TextPrimary,
                    fontWeight = FontWeight.Bold,
                    fontSize = 15.sp
                )
            }

            OutlinedTextField(
                value = uaInput,
                onValueChange = { uaInput = it },
                modifier = Modifier.fillMaxWidth(),
                singleLine = true,
                label = { Text("DEFAULT_USER_AGENT", fontSize = 12.sp) },
                shape = RoundedCornerShape(12.dp),
                colors = magicFieldColors()
            )

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                PlaylistEntry.PRESET_USER_AGENTS.forEach { preset ->
                    FilterChip(
                        selected = uaInput == preset,
                        onClick = { uaInput = preset },
                        label = { Text(preset.substringBefore(" "), fontSize = 11.sp) }
                    )
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                OutlinedTextField(
                    value = adminPinInput,
                    onValueChange = { adminPinInput = it },
                    modifier = Modifier.weight(1f),
                    singleLine = true,
                    visualTransformation = if (showPins) VisualTransformation.None else PasswordVisualTransformation(),
                    label = { Text("ADMIN_PIN", fontSize = 12.sp) },
                    shape = RoundedCornerShape(12.dp),
                    colors = magicFieldColors()
                )
                OutlinedTextField(
                    value = userPinInput,
                    onValueChange = { userPinInput = it },
                    modifier = Modifier.weight(1f),
                    singleLine = true,
                    visualTransformation = if (showPins) VisualTransformation.None else PasswordVisualTransformation(),
                    label = { Text("USER_PIN", fontSize = 12.sp) },
                    shape = RoundedCornerShape(12.dp),
                    colors = magicFieldColors()
                )
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                TextButton(onClick = { showPins = !showPins }) {
                    Icon(Icons.Rounded.Lock, contentDescription = null, tint = MagicColors.TextSecondary)
                    Spacer(modifier = Modifier.width(4.dp))
                    Text(if (showPins) "Sembunyikan PIN" else "Lihat PIN", color = MagicColors.TextSecondary, fontSize = 12.sp)
                }

                Button(
                    onClick = {
                        store.updateGlobalSettings(uaInput, adminPinInput, userPinInput)
                        onShowMessage("Global UA & Dual PIN masuk Staging Draft.")
                    },
                    shape = RoundedCornerShape(12.dp),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = MagicColors.AmberAccent,
                        contentColor = Color.Black
                    )
                ) {
                    Icon(Icons.Rounded.Done, contentDescription = null)
                    Spacer(modifier = Modifier.width(6.dp))
                    Text("Terapkan ke Draft", fontWeight = FontWeight.Bold, fontSize = 12.sp)
                }
            }

            HorizontalDivider(color = MagicColors.BorderSubtle)

            val audit = remember(draft.playlists) {
                CategoryFilterEngine.auditAdultCategories(draft.playlists)
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "Cek Filter Adult (Simulasi Dual Role)",
                        color = MagicColors.TextPrimary,
                        fontWeight = FontWeight.SemiBold,
                        fontSize = 13.sp
                    )
                    Text(
                        text = "${audit.adultCategoriesBlockedForUser.size} kategori Adult terdeteksi (otomatis tersembunyi di USER_PIN) • ${audit.safeCategoriesVisibleToUser} aman.",
                        color = MagicColors.TextSecondary,
                        fontSize = 11.sp
                    )
                }
                TextButton(onClick = { showAdultAuditDialog = true }) {
                    Text("Rincian", color = MagicColors.SkyInfo, fontWeight = FontWeight.Bold)
                }
            }
        }

        MagicCard {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Icon(Icons.Rounded.Share, contentDescription = null, tint = MagicColors.SkyInfo)
                Column {
                    Text(
                        text = "Backup & Restore JSON (WIB)",
                        color = MagicColors.TextPrimary,
                        fontWeight = FontWeight.Bold,
                        fontSize = 15.sp
                    )
                    Text(
                        text = "Format nama otomatis Asia/Jakarta • Support raw PLAYLISTS_JSON",
                        color = MagicColors.TextMuted,
                        fontSize = 11.sp
                    )
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                OutlinedButton(
                    onClick = { exportLauncher.launch(BackupManager.buildBackupFilename()) },
                    modifier = Modifier.weight(1f),
                    shape = RoundedCornerShape(12.dp)
                ) {
                    Text("Export WIB .json", color = MagicColors.TextPrimary, fontSize = 12.sp)
                }
                OutlinedButton(
                    onClick = { importLauncher.launch(arrayOf("application/json", "text/plain", "*/*")) },
                    modifier = Modifier.weight(1f),
                    shape = RoundedCornerShape(12.dp)
                ) {
                    Text("Restore .json", color = MagicColors.AmberAccent, fontSize = 12.sp)
                }
            }
        }

        Spacer(modifier = Modifier.height(12.dp))
    }

    if (showCreateHubDialog) {
        var hubName by remember { mutableStateOf("BANGKIT") }
        AlertDialog(
            onDismissRequest = { showCreateHubDialog = false },
            containerColor = MagicColors.CardElevated,
            title = { Text("Buat Wadah Induk Virtual Hub", color = MagicColors.TextPrimary, fontWeight = FontWeight.Bold) },
            text = {
                OutlinedTextField(
                    value = hubName,
                    onValueChange = { hubName = it },
                    singleLine = true,
                    label = { Text("Nama Wadah Induk") },
                    placeholder = { Text("BANGKIT") },
                    colors = magicFieldColors()
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        store.addSlot(PlaylistEntry.createVirtualHub(hubName))
                        showCreateHubDialog = false
                        onShowMessage("Wadah Induk '${hubName.trim()}' ditambahkan ke Draft.")
                    }
                ) {
                    Text("Buat", color = MagicColors.AmberAccent, fontWeight = FontWeight.Bold)
                }
            },
            dismissButton = {
                TextButton(onClick = { showCreateHubDialog = false }) {
                    Text("Batal", color = MagicColors.TextSecondary)
                }
            }
        )
    }

    val slotBeingEdited = editingSlotIndex?.let { idx -> draft.playlists.getOrNull(idx)?.let { idx to it } }
    if (slotBeingEdited != null || creatingNewChild) {
        val initial = slotBeingEdited?.second ?: PlaylistEntry(
            name = "ANAK_${childSlots.size + 1}",
            mergeInto = defaultHubName,
            userAgent = draft.defaultUserAgent
        )
        SlotEditorDialog(
            title = if (creatingNewChild) "Tambah Anak mergeInto" else "Edit Slot: ${initial.name}",
            initial = initial,
            onDismiss = {
                editingSlotIndex = null
                creatingNewChild = false
            },
            onSave = { updated ->
                if (creatingNewChild) {
                    store.addSlot(updated)
                    onShowMessage("Anak '${updated.name}' ditambahkan ke Draft.")
                } else if (slotBeingEdited != null) {
                    store.updateSlot(slotBeingEdited.first, updated)
                    onShowMessage("Slot '${updated.name}' diperbarui di Draft.")
                }
                editingSlotIndex = null
                creatingNewChild = false
            }
        )
    }

    deletingSlotIndex?.let { idx ->
        val target = draft.playlists.getOrNull(idx)
        if (target != null) {
            AlertDialog(
                onDismissRequest = { deletingSlotIndex = null },
                containerColor = MagicColors.CardElevated,
                title = { Text("Hapus Slot '${target.name}'?", color = MagicColors.TextPrimary) },
                text = {
                    Text(
                        "Slot ini akan dihapus dari Staging Draft (belum menimpa Vercel sampai kamu Deploy).",
                        color = MagicColors.TextSecondary
                    )
                },
                confirmButton = {
                    TextButton(
                        onClick = {
                            store.removeSlot(idx)
                            deletingSlotIndex = null
                            onShowMessage("Slot '${target.name}' dihapus dari Draft.")
                        }
                    ) {
                        Text("Hapus", color = MagicColors.DangerRed, fontWeight = FontWeight.Bold)
                    }
                },
                dismissButton = {
                    TextButton(onClick = { deletingSlotIndex = null }) {
                        Text("Batal", color = MagicColors.TextSecondary)
                    }
                }
            )
        }
    }

    if (showAdultAuditDialog) {
        val audit = CategoryFilterEngine.auditAdultCategories(draft.playlists)
        AlertDialog(
            onDismissRequest = { showAdultAuditDialog = false },
            containerColor = MagicColors.CardElevated,
            title = {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Icon(Icons.Rounded.Warning, contentDescription = null, tint = MagicColors.AmberAccent)
                    Text("Audit Filter Adult (Dual Role)", color = MagicColors.TextPrimary, fontWeight = FontWeight.Bold, fontSize = 15.sp)
                }
            },
            text = {
                Column(
                    modifier = Modifier.verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Text(
                        text = "Total kategori aktif: ${audit.totalActiveCategories}\nTerdeteksi Adult (disaring di USER_PIN): ${audit.adultCategoriesBlockedForUser.size}\nTerlihat di USER_PIN: ${audit.safeCategoriesVisibleToUser}",
                        color = MagicColors.TextSecondary,
                        fontSize = 12.sp
                    )
                    HorizontalDivider(color = MagicColors.BorderSubtle)
                    if (audit.adultCategoriesBlockedForUser.isEmpty()) {
                        Text("Tidak ada kategori Adult aktif di semua slot.", color = MagicColors.EmeraldOk, fontSize = 12.sp)
                    } else {
                        audit.adultCategoriesBlockedForUser.forEach { item ->
                            Text(
                                text = "• [${item.slotName} • ${item.mediaKind.label}] ${item.categoryName}",
                                color = MagicColors.DangerRed,
                                fontSize = 12.sp
                            )
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { showAdultAuditDialog = false }) {
                    Text("Tutup", color = MagicColors.AmberAccent, fontWeight = FontWeight.Bold)
                }
            }
        )
    }
}

@Composable
private fun ChildSlotCard(
    slot: PlaylistEntry,
    health: SlotHealthStatus?,
    onOpenFilter: () -> Unit,
    onEdit: () -> Unit,
    onDelete: () -> Unit,
    onApplyWorkingUa: (String) -> Unit
) {
    val borderColor = when {
        health == null -> MagicColors.BorderSubtle
        health.isOnline -> MagicColors.EmeraldOk.copy(alpha = 0.45f)
        else -> MagicColors.DangerRed.copy(alpha = 0.55f)
    }

    MagicCard(borderColor = borderColor) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = slot.name,
                    color = MagicColors.TextPrimary,
                    fontWeight = FontWeight.Bold,
                    fontSize = 15.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    text = if (slot.mergeInto.isNotBlank()) "mergeInto -> ${slot.mergeInto}" else "Standalone",
                    color = MagicColors.AmberAccent,
                    fontSize = 11.sp
                )
            }

            if (health != null) {
                StatusPill(
                    text = if (health.isOnline) "${health.statusText} • ${health.latencyMs}ms" else health.statusText,
                    accentColor = if (health.isOnline) MagicColors.EmeraldOk else MagicColors.DangerRed,
                    backgroundColor = if (health.isOnline) MagicColors.EmeraldSoft else MagicColors.DangerSoft
                )
            } else {
                StatusPill(
                    text = "Belum Dicek",
                    accentColor = MagicColors.TextMuted,
                    backgroundColor = Color(0x226B7280)
                )
            }
        }

        Text(
            text = "${slot.url}  (${slot.username})",
            color = MagicColors.TextSecondary,
            fontSize = 11.sp,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )

        if (health != null) {
            Text(
                text = "Slot: ${health.activeCons}/${health.maxCons} • Exp: ${health.expDateLabel} • ${health.detail}",
                color = if (health.isOnline) MagicColors.TextSecondary else MagicColors.DangerRed,
                fontSize = 11.sp
            )
            if (health.isOnline && health.workingUserAgent.isNotBlank() && health.workingUserAgent != slot.userAgent) {
                TextButton(onClick = { onApplyWorkingUa(health.workingUserAgent) }) {
                    Text(
                        text = "Pakai Auto-UA Tembus: ${health.workingUserAgent}",
                        color = MagicColors.SkyInfo,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.SemiBold
                    )
                }
            }
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            CategoryCountChip("Live", slot.activeCount(MediaKind.LIVE))
            CategoryCountChip("VOD", slot.activeCount(MediaKind.VOD))
            CategoryCountChip("Seri", slot.activeCount(MediaKind.SERIES))
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Button(
                onClick = onOpenFilter,
                modifier = Modifier.weight(1f),
                shape = RoundedCornerShape(10.dp),
                colors = ButtonDefaults.buttonColors(
                    containerColor = MagicColors.CardElevated,
                    contentColor = MagicColors.AmberAccent
                ),
                border = BorderStroke(1.dp, MagicColors.AmberAccent.copy(alpha = 0.45f))
            ) {
                Text("Filter Kategori", fontWeight = FontWeight.Bold, fontSize = 12.sp)
            }
            IconButton(onClick = onEdit) {
                Icon(Icons.Rounded.Edit, contentDescription = "Edit Slot", tint = MagicColors.TextSecondary)
            }
            IconButton(onClick = onDelete) {
                Icon(Icons.Rounded.Delete, contentDescription = "Hapus Slot", tint = MagicColors.DangerRed)
            }
        }
    }
}

@Composable
private fun CategoryCountChip(label: String, count: Int) {
    val active = count > 0
    Text(
        text = if (active) "$label: $count" else "$label: OFF",
        color = if (active) MagicColors.TextPrimary else MagicColors.TextMuted,
        fontSize = 11.sp,
        fontWeight = if (active) FontWeight.SemiBold else FontWeight.Normal,
        modifier = Modifier
            .background(
                color = if (active) MagicColors.CardElevated else Color(0xFF0A0A0C),
                shape = RoundedCornerShape(8.dp)
            )
            .padding(horizontal = 8.dp, vertical = 4.dp)
    )
}

@Composable
private fun SlotEditorDialog(
    title: String,
    initial: PlaylistEntry,
    onDismiss: () -> Unit,
    onSave: (PlaylistEntry) -> Unit
) {
    var name by remember { mutableStateOf(initial.name) }
    var url by remember { mutableStateOf(initial.url) }
    var username by remember { mutableStateOf(initial.username) }
    var password by remember { mutableStateOf(initial.password) }
    var userAgent by remember { mutableStateOf(initial.userAgent) }
    var mergeInto by remember { mutableStateOf(initial.mergeInto) }

    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = MagicColors.CardElevated,
        title = { Text(title, color = MagicColors.TextPrimary, fontWeight = FontWeight.Bold, fontSize = 16.sp) },
        text = {
            Column(
                modifier = Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                OutlinedTextField(value = name, onValueChange = { name = it }, singleLine = true, label = { Text("Nama Slot") }, colors = magicFieldColors())
                OutlinedTextField(value = mergeInto, onValueChange = { mergeInto = it }, singleLine = true, label = { Text("mergeInto (Kosong jika Wadah Induk)") }, colors = magicFieldColors())
                OutlinedTextField(value = url, onValueChange = { url = it }, singleLine = true, label = { Text("URL Host (http://host:port)") }, colors = magicFieldColors())
                OutlinedTextField(value = username, onValueChange = { username = it }, singleLine = true, label = { Text("Username") }, colors = magicFieldColors())
                OutlinedTextField(value = password, onValueChange = { password = it }, singleLine = true, label = { Text("Password") }, colors = magicFieldColors())
                OutlinedTextField(value = userAgent, onValueChange = { userAgent = it }, singleLine = true, label = { Text("User-Agent") }, colors = magicFieldColors())
            }
        },
        confirmButton = {
            TextButton(
                onClick = {
                    onSave(
                        initial.copy(
                            name = name.trim().ifBlank { initial.name },
                            url = url.trim(),
                            username = username.trim(),
                            password = password.trim(),
                            userAgent = userAgent.trim(),
                            mergeInto = mergeInto.trim()
                        )
                    )
                }
            ) {
                Text("Simpan", color = MagicColors.AmberAccent, fontWeight = FontWeight.Bold)
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text("Batal", color = MagicColors.TextSecondary)
            }
        }
    )
}

@Composable
private fun magicFieldColors() = OutlinedTextFieldDefaults.colors(
    focusedBorderColor = MagicColors.AmberAccent,
    unfocusedBorderColor = MagicColors.BorderSubtle,
    focusedLabelColor = MagicColors.AmberAccent,
    unfocusedLabelColor = MagicColors.TextSecondary,
    cursorColor = MagicColors.AmberAccent,
    focusedTextColor = MagicColors.TextPrimary,
    unfocusedTextColor = MagicColors.TextPrimary
)
