package com.ylowstone.magicstone.feature.deploy

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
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
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CheckboxDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.OutlinedButton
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
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.ylowstone.magicstone.core.crypto.VaultConfig
import com.ylowstone.magicstone.core.engine.BackupManager
import com.ylowstone.magicstone.core.model.PlaylistEntry
import com.ylowstone.magicstone.core.network.VercelApiClient
import com.ylowstone.magicstone.core.network.VercelDeployOutcome
import com.ylowstone.magicstone.core.state.WorkspaceStore
import com.ylowstone.magicstone.core.ui.GeminiWaveDotsLoader
import com.ylowstone.magicstone.core.ui.MagicCard
import com.ylowstone.magicstone.core.ui.MagicColors
import com.ylowstone.magicstone.core.ui.StatusPill
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

class DeployStateHolder {
    var isDeploying: Boolean by mutableStateOf(false)
    var triggerRedeploy: Boolean by mutableStateOf(true)
    var forcePushAllEnv: Boolean by mutableStateOf(false)
    var progressLogs: List<String> by mutableStateOf(emptyList())
    var lastOutcome: VercelDeployOutcome? by mutableStateOf(null)
    var lastSnapshotName: String by mutableStateOf("")
}

@Composable
fun DeployScreen(
    deployState: DeployStateHolder,
    store: WorkspaceStore,
    vaultConfig: VaultConfig,
    onOpenVault: () -> Unit,
    onShowMessage: (String) -> Unit,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()

    val diffs = store.computeDiffLines()
    val pendingEnvMap = store.buildEnvUpdates(forceAll = deployState.forcePushAllEnv)

    var showConfirmDialog by remember { mutableStateOf(false) }
    var showJsonPreviewDialog by remember { mutableStateOf(false) }

    fun savePreDeploySnapshot(): String? {
        return runCatching {
            val baseConfig = store.remote ?: store.draft
            val backupDir = File(context.filesDir, "auto_backups").apply { mkdirs() }
            val filename = "predeploy_${BackupManager.buildBackupFilename()}"
            val targetFile = File(backupDir, filename)
            targetFile.writeText(BackupManager.exportJson(baseConfig), Charsets.UTF_8)
            // Jaga maksimal 10 snapshot terbaru agar storage tetap irit
            backupDir.listFiles()
                ?.sortedByDescending { it.lastModified() }
                ?.drop(10)
                ?.forEach { it.delete() }
            filename
        }.getOrNull()
    }

    fun executeDeploy() {
        if (deployState.isDeploying) return
        if (!vaultConfig.isVercelReady) {
            onOpenVault()
            return
        }

        val updates = store.buildEnvUpdates(forceAll = deployState.forcePushAllEnv)
        if (updates.isEmpty() && !deployState.triggerRedeploy) {
            onShowMessage("Tidak ada perubahan Env Var untuk dikirim.")
            return
        }

        deployState.isDeploying = true
        deployState.lastOutcome = null
        deployState.progressLogs = listOf("[${BackupManager.nowWibDisplay()}] Memulai proses 1-Klik Deploy...")

        scope.launch {
            val snapName = withContext(Dispatchers.IO) { savePreDeploySnapshot() }
            if (snapName != null) {
                deployState.lastSnapshotName = snapName
                deployState.progressLogs = deployState.progressLogs + "Auto-Snapshot aman: $snapName"
            }

            val outcome = VercelApiClient.deployWorkspaceChanges(
                config = vaultConfig,
                envUpdates = updates,
                existingMeta = store.draft.envMetaByKey,
                triggerRedeploy = deployState.triggerRedeploy,
                onProgress = { line ->
                    scope.launch(Dispatchers.Main) {
                        deployState.progressLogs = deployState.progressLogs + line
                    }
                }
            )

            deployState.lastOutcome = outcome
            deployState.isDeploying = false

            if (outcome.ok) {
                store.markDraftAsSynced(outcome.updatedMetaByKey)
                onShowMessage(outcome.message)
            } else {
                onShowMessage("Deploy gagal: ${outcome.message}")
            }
        }
    }

    Column(
        modifier = modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        // 1. Target Project & Status Card
        MagicCard(
            borderColor = if (diffs.isNotEmpty()) MagicColors.AmberAccent.copy(alpha = 0.55f)
            else MagicColors.EmeraldOk.copy(alpha = 0.45f)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "Vercel 1-Klik Production",
                        color = MagicColors.TextPrimary,
                        fontWeight = FontWeight.Bold,
                        fontSize = 16.sp
                    )
                    Text(
                        text = "Project: ${vaultConfig.vercelProjectId} • ${store.draft.playlists.size} slot di Draft",
                        color = MagicColors.TextSecondary,
                        fontSize = 12.sp
                    )
                }
                StatusPill(
                    text = if (diffs.isNotEmpty()) "${diffs.size} Perubahan" else "Sinkron",
                    accentColor = if (diffs.isNotEmpty()) MagicColors.AmberAccent else MagicColors.EmeraldOk,
                    backgroundColor = if (diffs.isNotEmpty()) MagicColors.AmberSoft else MagicColors.EmeraldSoft
                )
            }

            if (!vaultConfig.isVercelReady) {
                Button(
                    onClick = onOpenVault,
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(12.dp),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = MagicColors.AmberAccent,
                        contentColor = Color.Black
                    )
                ) {
                    Icon(Icons.Rounded.Lock, contentDescription = null)
                    Spacer(modifier = Modifier.width(8.dp))
                    Text("Isi Vercel Token di Vault", fontWeight = FontWeight.Bold)
                }
            } else if (!store.hasLoadedRemote) {
                OutlinedButton(
                    onClick = {
                        scope.launch {
                            store.syncFromVercel(vaultConfig)
                                .onSuccess { onShowMessage("Sync Pull sukses: ${it.playlists.size} slot dimuat.") }
                                .onFailure { onShowMessage(it.message ?: "Gagal sync Vercel") }
                        }
                    },
                    enabled = !store.isSyncing,
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(12.dp)
                ) {
                    Icon(Icons.Rounded.Refresh, contentDescription = null, tint = MagicColors.SkyInfo)
                    Spacer(modifier = Modifier.width(6.dp))
                    Text("Sync Pull dari Vercel Dulu (Disarankan)", color = MagicColors.TextPrimary, fontSize = 12.sp)
                }
            }
        }

        // 2. Staging Diff Viewer Card
        MagicCard {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = "Ringkasan Diff Staging Draft",
                    color = MagicColors.TextPrimary,
                    fontWeight = FontWeight.Bold,
                    fontSize = 15.sp
                )
                TextButton(onClick = { showJsonPreviewDialog = true }) {
                    Icon(Icons.Rounded.Info, contentDescription = null, tint = MagicColors.SkyInfo)
                    Spacer(modifier = Modifier.width(4.dp))
                    Text("Intip JSON", color = MagicColors.SkyInfo, fontSize = 12.sp)
                }
            }

            if (!store.hasLoadedRemote && store.draft.playlists.isEmpty()) {
                Text(
                    text = "Workspace masih kosong. Lakukan Sync Pull di Tab Hub atau tambah anak di Tab Scanner dulu.",
                    color = MagicColors.TextSecondary,
                    fontSize = 12.sp
                )
            } else if (diffs.isEmpty() && !deployState.forcePushAllEnv) {
                Text(
                    text = "Belum ada perubahan di Draft lokal. Kamu tetap bisa memicu Redeploy Production manual jika perlu.",
                    color = MagicColors.EmeraldOk,
                    fontSize = 12.sp
                )
            } else {
                diffs.forEach { line ->
                    Text(
                        text = line,
                        color = when {
                            line.startsWith("+") -> MagicColors.EmeraldOk
                            line.startsWith("-") -> MagicColors.DangerRed
                            else -> MagicColors.AmberAccent
                        },
                        fontSize = 12.sp,
                        lineHeight = 17.sp
                    )
                }
            }

            if (pendingEnvMap.isNotEmpty()) {
                HorizontalDivider(color = MagicColors.BorderSubtle)
                Text(
                    text = "Env Var yang akan di-PATCH: ${pendingEnvMap.keys.joinToString(", ")}",
                    color = MagicColors.SkyInfo,
                    fontSize = 11.sp,
                    fontWeight = FontWeight.SemiBold
                )
            }
        }

        // 3. Opsi Deploy & Tombol Eksekusi
        MagicCard {
            Text(
                text = "Kontrol Eksekusi Vercel",
                color = MagicColors.TextPrimary,
                fontWeight = FontWeight.Bold,
                fontSize = 15.sp
            )

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable(enabled = !deployState.isDeploying) {
                        deployState.triggerRedeploy = !deployState.triggerRedeploy
                    },
                verticalAlignment = Alignment.CenterVertically
            ) {
                Checkbox(
                    checked = deployState.triggerRedeploy,
                    onCheckedChange = { deployState.triggerRedeploy = it },
                    enabled = !deployState.isDeploying,
                    colors = CheckboxDefaults.colors(
                        checkedColor = MagicColors.AmberAccent,
                        checkmarkColor = Color.Black
                    )
                )
                Column {
                    Text(
                        text = "Otomatis Trigger Production Redeploy",
                        color = MagicColors.TextPrimary,
                        fontSize = 13.sp,
                        fontWeight = FontWeight.SemiBold
                    )
                    Text(
                        text = "Wajib aktif agar Env Var baru langsung terbaca di ylowstonetv.vercel.app",
                        color = MagicColors.TextMuted,
                        fontSize = 11.sp
                    )
                }
            }

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable(enabled = !deployState.isDeploying) {
                        deployState.forcePushAllEnv = !deployState.forcePushAllEnv
                    },
                verticalAlignment = Alignment.CenterVertically
            ) {
                Checkbox(
                    checked = deployState.forcePushAllEnv,
                    onCheckedChange = { deployState.forcePushAllEnv = it },
                    enabled = !deployState.isDeploying,
                    colors = CheckboxDefaults.colors(
                        checkedColor = MagicColors.AmberAccent,
                        checkmarkColor = Color.Black
                    )
                )
                Column {
                    Text(
                        text = "Force Push Semua Env Utama",
                        color = MagicColors.TextPrimary,
                        fontSize = 13.sp
                    )
                    Text(
                        text = "Kirim ulang PLAYLISTS_JSON, DEFAULT_USER_AGENT, ADMIN_PIN & USER_PIN sekaligus",
                        color = MagicColors.TextMuted,
                        fontSize = 11.sp
                    )
                }
            }

            if (deployState.isDeploying) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(vertical = 8.dp),
                    horizontalArrangement = Arrangement.Center,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    GeminiWaveDotsLoader()
                    Spacer(modifier = Modifier.width(10.dp))
                    Text(
                        text = "Mengirim ke Vercel Production...",
                        color = MagicColors.AmberAccent,
                        fontWeight = FontWeight.Bold,
                        fontSize = 13.sp
                    )
                }
            } else {
                Button(
                    onClick = { showConfirmDialog = true },
                    enabled = vaultConfig.isVercelReady && (pendingEnvMap.isNotEmpty() || deployState.triggerRedeploy),
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(50.dp),
                    shape = RoundedCornerShape(12.dp),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = MagicColors.AmberAccent,
                        contentColor = Color.Black
                    )
                ) {
                    Icon(Icons.Rounded.PlayArrow, contentDescription = null)
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(
                        text = if (deployState.triggerRedeploy) {
                            "1-Klik Update Env & Deploy Production"
                        } else {
                            "Update Env Var Saja"
                        },
                        fontWeight = FontWeight.Bold,
                        fontSize = 14.sp
                    )
                }
            }
        }

        // 4. Outcome Banner + Live Progress Log
        deployState.lastOutcome?.let { out ->
            val bg = if (out.ok) MagicColors.EmeraldSoft else MagicColors.DangerSoft
            val fg = if (out.ok) MagicColors.EmeraldOk else MagicColors.DangerRed
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(bg, RoundedCornerShape(14.dp))
                    .padding(14.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    Icon(Icons.Rounded.CheckCircle, contentDescription = null, tint = fg)
                    Text(
                        text = if (out.ok) "DEPLOY BERHASIL (${out.finalState})" else "DEPLOY GAGAL",
                        color = fg,
                        fontWeight = FontWeight.Bold,
                        fontSize = 13.sp
                    )
                }
                Text(text = out.message, color = MagicColors.TextPrimary, fontSize = 12.sp)
                if (out.deploymentUrl.isNotBlank()) {
                    Text(
                        text = "URL: https://${out.deploymentUrl.removePrefix("https://")}",
                        color = MagicColors.SkyInfo,
                        fontSize = 11.sp
                    )
                }
            }
        }

        if (deployState.progressLogs.isNotEmpty()) {
            MagicCard {
                Text(
                    text = "Log Proses Vercel",
                    color = MagicColors.TextPrimary,
                    fontWeight = FontWeight.Bold,
                    fontSize = 14.sp
                )
                deployState.progressLogs.forEach { log ->
                    Text(
                        text = "> $log",
                        color = MagicColors.TextSecondary,
                        fontFamily = FontFamily.Monospace,
                        fontSize = 11.sp,
                        lineHeight = 16.sp
                    )
                }
            }
        }

        Spacer(modifier = Modifier.height(12.dp))
    }

    // Dialog Konfirmasi Deploy
    if (showConfirmDialog) {
        AlertDialog(
            onDismissRequest = { showConfirmDialog = false },
            containerColor = MagicColors.CardElevated,
            title = {
                Text(
                    text = "Deploy ke Production?",
                    color = MagicColors.TextPrimary,
                    fontWeight = FontWeight.Bold
                )
            },
            text = {
                Text(
                    text = "Target: ${vaultConfig.vercelProjectId}\nEnv diperbarui: ${pendingEnvMap.keys.joinToString(", ").ifBlank { "(Redeploy saja)" }}\nAuto-Snapshot WIB akan dibuat lokal sebelum menimpa Env lama.",
                    color = MagicColors.TextSecondary,
                    fontSize = 13.sp
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        showConfirmDialog = false
                        executeDeploy()
                    }
                ) {
                    Text("Gas Deploy", color = MagicColors.AmberAccent, fontWeight = FontWeight.Bold)
                }
            },
            dismissButton = {
                TextButton(onClick = { showConfirmDialog = false }) {
                    Text("Batal", color = MagicColors.TextSecondary)
                }
            }
        )
    }

    // Dialog Intip JSON PLAYLISTS_JSON
    if (showJsonPreviewDialog) {
        val rawJson = remember(store.draft.playlists) {
            PlaylistEntry.encodeList(store.draft.playlists)
        }
        AlertDialog(
            onDismissRequest = { showJsonPreviewDialog = false },
            containerColor = MagicColors.CardElevated,
            title = {
                Text(
                    text = "Preview PLAYLISTS_JSON (${store.draft.playlists.size} slot)",
                    color = MagicColors.TextPrimary,
                    fontWeight = FontWeight.Bold,
                    fontSize = 15.sp
                )
            },
            text = {
                Column(modifier = Modifier.verticalScroll(rememberScrollState())) {
                    Text(
                        text = rawJson,
                        color = MagicColors.TextSecondary,
                        fontFamily = FontFamily.Monospace,
                        fontSize = 10.sp,
                        lineHeight = 14.sp
                    )
                }
            },
            confirmButton = {
                TextButton(onClick = { showJsonPreviewDialog = false }) {
                    Text("Tutup", color = MagicColors.AmberAccent, fontWeight = FontWeight.Bold)
                }
            }
        )
    }
}
