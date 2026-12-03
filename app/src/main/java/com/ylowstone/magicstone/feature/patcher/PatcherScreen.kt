package com.ylowstone.magicstone.feature.patcher

import android.provider.OpenableColumns
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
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
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Build
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Clear
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CheckboxDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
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
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.ylowstone.magicstone.core.crypto.VaultConfig
import com.ylowstone.magicstone.core.engine.BackupManager
import com.ylowstone.magicstone.core.engine.ParsedZipPatch
import com.ylowstone.magicstone.core.engine.ZipPatchEngine
import com.ylowstone.magicstone.core.network.GitHubCommitOutcome
import com.ylowstone.magicstone.core.network.GitHubGitApiClient
import com.ylowstone.magicstone.core.ui.GeminiWaveDotsLoader
import com.ylowstone.magicstone.core.ui.MagicCard
import com.ylowstone.magicstone.core.ui.MagicColors
import com.ylowstone.magicstone.core.ui.StatusPill
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class PatcherStateHolder {
    var parsedPatch: ParsedZipPatch? by mutableStateOf(null)
    var stripWrapperFolder: Boolean by mutableStateOf(true)
    var commitMessage: String by mutableStateOf("")
    var appendSkipCi: Boolean by mutableStateOf(false)
    var isExtracting: Boolean by mutableStateOf(false)
    var isPushing: Boolean by mutableStateOf(false)
    var progressLogs: List<String> by mutableStateOf(emptyList())
    var lastOutcome: GitHubCommitOutcome? by mutableStateOf(null)
}

@Composable
fun PatcherScreen(
    patcherState: PatcherStateHolder,
    vaultConfig: VaultConfig,
    onOpenVault: () -> Unit,
    onShowMessage: (String) -> Unit,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var showConfirmPush by remember { mutableStateOf(false) }

    val zipPickerLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        patcherState.isExtracting = true
        patcherState.lastOutcome = null
        patcherState.progressLogs = emptyList()

        scope.launch {
            val fileName = withContext(Dispatchers.IO) {
                var resolved = "patch.zip"
                context.contentResolver.query(uri, null, null, null, null)?.use { cursor ->
                    val nameIdx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                    if (nameIdx >= 0 && cursor.moveToFirst()) {
                        resolved = cursor.getString(nameIdx) ?: resolved
                    }
                }
                resolved
            }

            val result = withContext(Dispatchers.IO) {
                context.contentResolver.openInputStream(uri)?.use { stream ->
                    ZipPatchEngine.extractInMemory(fileName, stream)
                } ?: Result.failure(IllegalStateException("Gagal membuka file ZIP."))
            }

            patcherState.isExtracting = false
            result.onSuccess { parsed ->
                patcherState.parsedPatch = parsed
                patcherState.stripWrapperFolder = parsed.detectedWrapperFolder != null
                val backendOnly = parsed.isBackendOrDocsOnly(patcherState.stripWrapperFolder)
                patcherState.appendSkipCi = backendOnly
                val baseName = fileName.removeSuffix(".zip")
                patcherState.commitMessage = if (backendOnly) {
                    "chore(backend): apply $baseName"
                } else {
                    "feat: apply $baseName"
                }
                onShowMessage("ZIP terbaca di RAM: ${parsed.entries.size} file (${ZipPatchEngine.formatSize(parsed.totalBytes)}).")
            }.onFailure { err ->
                onShowMessage("Gagal ekstrak ZIP: ${err.message}")
            }
        }
    }

    fun executeAtomicPush() {
        val patch = patcherState.parsedPatch ?: return
        if (patcherState.isPushing) return
        if (!vaultConfig.isGitHubReady) {
            onOpenVault()
            return
        }

        patcherState.isPushing = true
        patcherState.lastOutcome = null
        patcherState.progressLogs = listOf(
            "[${BackupManager.nowWibDisplay()}] Memulai atomic commit ke ${vaultConfig.githubOwner}/${vaultConfig.githubRepo} (${vaultConfig.githubBranch})..."
        )

        scope.launch {
            val outcome = GitHubGitApiClient.commitZipPatchAtomically(
                config = vaultConfig,
                patch = patch,
                stripWrapperFolder = patcherState.stripWrapperFolder,
                commitMessage = patcherState.commitMessage,
                appendSkipCi = patcherState.appendSkipCi,
                onProgress = { line ->
                    scope.launch(Dispatchers.Main) {
                        patcherState.progressLogs = patcherState.progressLogs + line
                    }
                }
            )
            patcherState.lastOutcome = outcome
            patcherState.isPushing = false
            onShowMessage(if (outcome.ok) outcome.message else "Push gagal: ${outcome.message}")
        }
    }

    val currentPatch = patcherState.parsedPatch
    val isBackendOnly = currentPatch?.isBackendOrDocsOnly(patcherState.stripWrapperFolder) ?: false

    Column(
        modifier = modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        // 1. Target Repo & Picker Card
        MagicCard(
            borderColor = if (currentPatch != null) MagicColors.SkyInfo.copy(alpha = 0.5f)
            else MagicColors.BorderSubtle
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "Lempar ZIP Patch (Git Data API)",
                        color = MagicColors.TextPrimary,
                        fontWeight = FontWeight.Bold,
                        fontSize = 15.sp
                    )
                    Text(
                        text = "Target: ${vaultConfig.githubOwner}/${vaultConfig.githubRepo} • branch ${vaultConfig.githubBranch}",
                        color = MagicColors.TextSecondary,
                        fontSize = 11.sp
                    )
                }
                StatusPill(
                    text = if (vaultConfig.isGitHubReady) "PAT OK" else "Setup PAT",
                    accentColor = if (vaultConfig.isGitHubReady) MagicColors.EmeraldOk else MagicColors.AmberAccent,
                    backgroundColor = if (vaultConfig.isGitHubReady) MagicColors.EmeraldSoft else MagicColors.AmberSoft,
                    onClick = onOpenVault
                )
            }

            if (!vaultConfig.isGitHubReady) {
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
                    Text("Isi GitHub PAT di Vault", fontWeight = FontWeight.Bold)
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Button(
                    onClick = {
                        zipPickerLauncher.launch(arrayOf("application/zip", "application/x-zip-compressed", "application/octet-stream", "*/*"))
                    },
                    enabled = !patcherState.isExtracting && !patcherState.isPushing,
                    modifier = Modifier.weight(1f),
                    shape = RoundedCornerShape(12.dp),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = MagicColors.CardElevated,
                        contentColor = MagicColors.SkyInfo
                    ),
                    border = BorderStroke(1.dp, MagicColors.SkyInfo.copy(alpha = 0.55f))
                ) {
                    if (patcherState.isExtracting) {
                        GeminiWaveDotsLoader(dotSize = 6.dp, color = MagicColors.SkyInfo)
                    } else {
                        Icon(Icons.Rounded.Add, contentDescription = null)
                        Spacer(modifier = Modifier.width(6.dp))
                        Text(
                            text = if (currentPatch == null) "Pilih .zip dari Download" else "Ganti File .zip",
                            fontWeight = FontWeight.Bold,
                            fontSize = 13.sp
                        )
                    }
                }

                if (currentPatch != null && !patcherState.isPushing) {
                    OutlinedButton(
                        onClick = {
                            patcherState.parsedPatch = null
                            patcherState.progressLogs = emptyList()
                            patcherState.lastOutcome = null
                        },
                        shape = RoundedCornerShape(12.dp)
                    ) {
                        Icon(Icons.Rounded.Clear, contentDescription = null, tint = MagicColors.TextSecondary)
                    }
                }
            }
        }

        // 2. Preview Isi ZIP & Smart CI Detector
        if (currentPatch != null) {
            MagicCard(
                borderColor = if (isBackendOnly) MagicColors.EmeraldOk.copy(alpha = 0.55f)
                else MagicColors.AmberAccent.copy(alpha = 0.55f)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = currentPatch.zipFileName,
                            color = MagicColors.TextPrimary,
                            fontWeight = FontWeight.Bold,
                            fontSize = 14.sp,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        Text(
                            text = "${currentPatch.entries.size} file • ${ZipPatchEngine.formatSize(currentPatch.totalBytes)} di RAM",
                            color = MagicColors.TextSecondary,
                            fontSize = 11.sp
                        )
                    }
                    StatusPill(
                        text = if (isBackendOnly) "0 Build APK" else "1x Build APK",
                        accentColor = if (isBackendOnly) MagicColors.EmeraldOk else MagicColors.AmberAccent,
                        backgroundColor = if (isBackendOnly) MagicColors.EmeraldSoft else MagicColors.AmberSoft
                    )
                }

                Text(
                    text = if (isBackendOnly) {
                        "Smart CI: Semua file hanya menyentuh backend/docs (api/, lib/, public/, docs/, vercel.json, *.md). Disarankan aktifkan [skip ci] agar 0 kuota build APK."
                    } else {
                        "Smart CI: Terdeteksi perubahan kode Android/Gradle. 1 ZIP = 1 Commit Atomik = tepat 1x build GitHub Actions."
                    },
                    color = if (isBackendOnly) MagicColors.EmeraldOk else MagicColors.AmberAccent,
                    fontSize = 11.sp,
                    lineHeight = 16.sp
                )

                if (currentPatch.detectedWrapperFolder != null) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable(enabled = !patcherState.isPushing) {
                                patcherState.stripWrapperFolder = !patcherState.stripWrapperFolder
                            },
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Checkbox(
                            checked = patcherState.stripWrapperFolder,
                            onCheckedChange = { patcherState.stripWrapperFolder = it },
                            enabled = !patcherState.isPushing,
                            colors = CheckboxDefaults.colors(
                                checkedColor = MagicColors.SkyInfo,
                                checkmarkColor = Color.Black
                            )
                        )
                        Text(
                            text = "Buang folder pembungkus '${currentPatch.detectedWrapperFolder}/' otomatis",
                            color = MagicColors.TextPrimary,
                            fontSize = 12.sp
                        )
                    }
                }

                HorizontalDivider(color = MagicColors.BorderSubtle)

                val prefix = if (patcherState.stripWrapperFolder) currentPatch.detectedWrapperFolder else null
                val previewLimit = 30
                currentPatch.entries.take(previewLimit).forEach { entry ->
                    val targetPath = entry.resolvedPath(prefix)
                    val ignored = ZipPatchEngine.isIgnoredByAndroidCi(targetPath)
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = targetPath,
                            color = if (ignored) MagicColors.EmeraldOk else MagicColors.TextPrimary,
                            fontFamily = FontFamily.Monospace,
                            fontSize = 11.sp,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f)
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(
                            text = ZipPatchEngine.formatSize(entry.sizeBytes.toLong()),
                            color = MagicColors.TextMuted,
                            fontSize = 10.sp
                        )
                    }
                }

                if (currentPatch.entries.size > previewLimit) {
                    Text(
                        text = "... dan ${currentPatch.entries.size - previewLimit} file lainnya.",
                        color = MagicColors.TextMuted,
                        fontSize = 11.sp
                    )
                }
            }

            // 3. Commit Message + [skip ci] + Push Atomik
            MagicCard {
                Text(
                    text = "Pesan Commit & Opsi CI",
                    color = MagicColors.TextPrimary,
                    fontWeight = FontWeight.Bold,
                    fontSize = 15.sp
                )

                OutlinedTextField(
                    value = patcherState.commitMessage,
                    onValueChange = { patcherState.commitMessage = it },
                    modifier = Modifier.fillMaxWidth(),
                    singleLine = true,
                    enabled = !patcherState.isPushing,
                    label = { Text("Commit Message", fontSize = 12.sp) },
                    placeholder = { Text("feat: update patch", color = MagicColors.TextMuted) },
                    shape = RoundedCornerShape(12.dp),
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedBorderColor = MagicColors.AmberAccent,
                        unfocusedBorderColor = MagicColors.BorderSubtle,
                        focusedLabelColor = MagicColors.AmberAccent,
                        unfocusedLabelColor = MagicColors.TextSecondary,
                        focusedTextColor = MagicColors.TextPrimary,
                        unfocusedTextColor = MagicColors.TextPrimary
                    )
                )

                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable(enabled = !patcherState.isPushing) {
                            patcherState.appendSkipCi = !patcherState.appendSkipCi
                        },
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Checkbox(
                        checked = patcherState.appendSkipCi,
                        onCheckedChange = { patcherState.appendSkipCi = it },
                        enabled = !patcherState.isPushing,
                        colors = CheckboxDefaults.colors(
                            checkedColor = MagicColors.EmeraldOk,
                            checkmarkColor = Color.Black
                        )
                    )
                    Column {
                        Text(
                            text = "Tambahkan [skip ci] (0 Kuota Build APK)",
                            color = MagicColors.TextPrimary,
                            fontSize = 13.sp,
                            fontWeight = FontWeight.SemiBold
                        )
                        Text(
                            text = "Aktifkan saat patch khusus backend Vercel / dokumentasi",
                            color = MagicColors.TextMuted,
                            fontSize = 11.sp
                        )
                    }
                }

                if (patcherState.isPushing) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(vertical = 8.dp),
                        horizontalArrangement = Arrangement.Center,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        GeminiWaveDotsLoader(color = MagicColors.SkyInfo)
                        Spacer(modifier = Modifier.width(10.dp))
                        Text(
                            text = "Mengirim Commit Atomik ke GitHub...",
                            color = MagicColors.SkyInfo,
                            fontWeight = FontWeight.Bold,
                            fontSize = 13.sp
                        )
                    }
                } else {
                    Button(
                        onClick = { showConfirmPush = true },
                        enabled = vaultConfig.isGitHubReady && patcherState.commitMessage.isNotBlank(),
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(50.dp),
                        shape = RoundedCornerShape(12.dp),
                        colors = ButtonDefaults.buttonColors(
                            containerColor = MagicColors.AmberAccent,
                            contentColor = Color.Black
                        )
                    ) {
                        Icon(Icons.Rounded.Build, contentDescription = null)
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(
                            text = "Commit & Push 1x Atomik (${currentPatch.entries.size} File)",
                            fontWeight = FontWeight.Bold,
                            fontSize = 14.sp
                        )
                    }
                }
            }
        } else {
            MagicCard {
                Text(
                    text = "Tanpa Termux, Tanpa Git CLI",
                    color = MagicColors.TextPrimary,
                    fontWeight = FontWeight.Bold,
                    fontSize = 14.sp
                )
                Text(
                    text = "1. Pilih file .zip patch dari folder Download.\n2. Ekstraksi 100% di memori RAM (aman Zip-Slip, auto-strip folder pembungkus).\n3. Smart CI Detector otomatis bedakan patch backend Vercel (0 build) vs kode Android (1x build).\n4. Commit via GitHub Git Data API: berapapun jumlah file di ZIP = tepat 1 Commit Atomik.",
                    color = MagicColors.TextSecondary,
                    fontSize = 12.sp,
                    lineHeight = 18.sp
                )
            }
        }

        // 4. Outcome Banner + Progress Logs
        patcherState.lastOutcome?.let { out ->
            val bg = if (out.ok) MagicColors.EmeraldSoft else MagicColors.DangerSoft
            val fg = if (out.ok) MagicColors.EmeraldOk else MagicColors.DangerRed
            Surface(
                shape = RoundedCornerShape(14.dp),
                color = bg,
                border = BorderStroke(1.dp, fg.copy(alpha = 0.5f))
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(14.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        Icon(Icons.Rounded.CheckCircle, contentDescription = null, tint = fg)
                        Text(
                            text = if (out.ok) "PUSH ATOMIK SUKSES (${out.commitSha.take(7)})" else "PUSH GAGAL",
                            color = fg,
                            fontWeight = FontWeight.Bold,
                            fontSize = 13.sp
                        )
                    }
                    Text(text = out.message, color = MagicColors.TextPrimary, fontSize = 12.sp)
                    if (out.ok) {
                        Text(
                            text = "Pesan: ${out.finalCommitMessage}",
                            color = MagicColors.TextSecondary,
                            fontSize = 11.sp
                        )
                        Text(
                            text = out.commitUrl,
                            color = MagicColors.SkyInfo,
                            fontSize = 11.sp
                        )
                    }
                }
            }
        }

        if (patcherState.progressLogs.isNotEmpty()) {
            MagicCard {
                Text(
                    text = "Log Git Data API",
                    color = MagicColors.TextPrimary,
                    fontWeight = FontWeight.Bold,
                    fontSize = 14.sp
                )
                patcherState.progressLogs.forEach { log ->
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

    // Dialog Konfirmasi Push
    if (showConfirmPush && currentPatch != null) {
        val previewMsg = if (patcherState.appendSkipCi && !patcherState.commitMessage.contains("[skip ci]", ignoreCase = true)) {
            "${patcherState.commitMessage.trim()} [skip ci]"
        } else {
            patcherState.commitMessage.trim()
        }
        AlertDialog(
            onDismissRequest = { showConfirmPush = false },
            containerColor = MagicColors.CardElevated,
            title = {
                Text(
                    text = "Push Patch ke GitHub?",
                    color = MagicColors.TextPrimary,
                    fontWeight = FontWeight.Bold
                )
            },
            text = {
                Text(
                    text = "Repo: ${vaultConfig.githubOwner}/${vaultConfig.githubRepo} (${vaultConfig.githubBranch})\nTotal file: ${currentPatch.entries.size} file (1 commit atomik)\nPesan: $previewMsg",
                    color = MagicColors.TextSecondary,
                    fontSize = 13.sp
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        showConfirmPush = false
                        executeAtomicPush()
                    }
                ) {
                    Text("Push Sekarang", color = MagicColors.AmberAccent, fontWeight = FontWeight.Bold)
                }
            },
            dismissButton = {
                TextButton(onClick = { showConfirmPush = false }) {
                    Text("Batal", color = MagicColors.TextSecondary)
                }
            }
        )
    }
}
