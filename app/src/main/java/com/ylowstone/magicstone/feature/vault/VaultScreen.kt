package com.ylowstone.magicstone.feature.vault

import android.app.Activity
import android.view.WindowManager
import androidx.compose.foundation.background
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
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.Done
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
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
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.ylowstone.magicstone.core.crypto.VaultConfig
import com.ylowstone.magicstone.core.network.ConnectionResult
import com.ylowstone.magicstone.core.network.ConnectionTester
import com.ylowstone.magicstone.core.ui.GeminiWaveDotsLoader
import com.ylowstone.magicstone.core.ui.MagicCard
import com.ylowstone.magicstone.core.ui.MagicColors
import com.ylowstone.magicstone.core.ui.StatusPill
import kotlinx.coroutines.launch

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun VaultScreen(
    initialConfig: VaultConfig,
    onSave: (VaultConfig) -> Unit,
    onClearSecrets: () -> Unit,
    onClose: () -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val snackbarHostState = remember { SnackbarHostState() }

    // Kunci layar dari screenshot & recent apps selama di Vault
    DisposableEffect(Unit) {
        val window = (context as? Activity)?.window
        window?.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        onDispose {
            window?.clearFlags(WindowManager.LayoutParams.FLAG_SECURE)
        }
    }

    var vercelToken by remember(initialConfig) { mutableStateOf(initialConfig.vercelToken) }
    var vercelProjectId by remember(initialConfig) { mutableStateOf(initialConfig.vercelProjectId) }
    var vercelTeamId by remember(initialConfig) { mutableStateOf(initialConfig.vercelTeamId) }
    var showVercelToken by remember { mutableStateOf(false) }

    var githubToken by remember(initialConfig) { mutableStateOf(initialConfig.githubToken) }
    var githubOwner by remember(initialConfig) { mutableStateOf(initialConfig.githubOwner) }
    var githubRepo by remember(initialConfig) { mutableStateOf(initialConfig.githubRepo) }
    var githubBranch by remember(initialConfig) { mutableStateOf(initialConfig.githubBranch) }
    var showGithubToken by remember { mutableStateOf(false) }

    var testingVercel by remember { mutableStateOf(false) }
    var vercelResult by remember { mutableStateOf<ConnectionResult?>(null) }

    var testingGitHub by remember { mutableStateOf(false) }
    var githubResult by remember { mutableStateOf<ConnectionResult?>(null) }

    var showClearDialog by remember { mutableStateOf(false) }

    fun currentDraft() = VaultConfig(
        vercelToken = vercelToken,
        vercelProjectId = vercelProjectId,
        vercelTeamId = vercelTeamId,
        githubToken = githubToken,
        githubOwner = githubOwner,
        githubRepo = githubRepo,
        githubBranch = githubBranch
    )

    Scaffold(
        containerColor = MagicColors.AmoledBlack,
        snackbarHost = { SnackbarHost(snackbarHostState) },
        topBar = {
            TopAppBar(
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = MagicColors.AmoledBlack,
                    titleContentColor = MagicColors.TextPrimary
                ),
                title = {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(
                            imageVector = Icons.Rounded.Lock,
                            contentDescription = null,
                            tint = MagicColors.AmberAccent
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        Column {
                            Text(
                                text = "Token Vault",
                                fontWeight = FontWeight.Bold,
                                fontSize = 18.sp
                            )
                            Text(
                                text = "AES-256-GCM • Anti-SS Aktif",
                                color = MagicColors.EmeraldOk,
                                fontSize = 11.sp
                            )
                        }
                    }
                },
                actions = {
                    IconButton(onClick = onClose) {
                        Icon(
                            imageVector = Icons.Rounded.Close,
                            contentDescription = "Tutup Vault",
                            tint = MagicColors.TextSecondary
                        )
                    }
                }
            )
        }
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            // Card Vercel API
            MagicCard {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = "Vercel REST API",
                        color = MagicColors.TextPrimary,
                        fontWeight = FontWeight.Bold,
                        fontSize = 15.sp
                    )
                    StatusPill(
                        text = if (vercelToken.isNotBlank()) "Token Terisi" else "Kosong",
                        accentColor = if (vercelToken.isNotBlank()) MagicColors.EmeraldOk else MagicColors.AmberAccent,
                        backgroundColor = if (vercelToken.isNotBlank()) MagicColors.EmeraldSoft else MagicColors.AmberSoft
                    )
                }

                SecretField(
                    value = vercelToken,
                    onValueChange = { vercelToken = it },
                    label = "Vercel Access Token",
                    placeholder = "Tempel token dari vercel.com/account/tokens",
                    visible = showVercelToken,
                    onToggleVisible = { showVercelToken = !showVercelToken }
                )

                PlainField(
                    value = vercelProjectId,
                    onValueChange = { vercelProjectId = it },
                    label = "Project Name / ID",
                    placeholder = "ylowstonetv"
                )

                PlainField(
                    value = vercelTeamId,
                    onValueChange = { vercelTeamId = it },
                    label = "Team ID (Opsional, kosongkan untuk akun personal)",
                    placeholder = "team_..."
                )

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    OutlinedButton(
                        onClick = {
                            if (!testingVercel) {
                                testingVercel = true
                                vercelResult = null
                                scope.launch {
                                    vercelResult = ConnectionTester.testVercel(currentDraft())
                                    testingVercel = false
                                }
                            }
                        },
                        enabled = !testingVercel,
                        shape = RoundedCornerShape(12.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Refresh,
                            contentDescription = null,
                            tint = MagicColors.AmberAccent
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                        Text("Tes Koneksi Vercel", color = MagicColors.TextPrimary)
                    }

                    if (testingVercel) {
                        GeminiWaveDotsLoader(dotSize = 7.dp)
                    }
                }

                vercelResult?.let { res ->
                    ConnectionResultBanner(res)
                }
            }

            // Card GitHub API
            MagicCard {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = "GitHub API (Target Patch)",
                        color = MagicColors.TextPrimary,
                        fontWeight = FontWeight.Bold,
                        fontSize = 15.sp
                    )
                    StatusPill(
                        text = if (githubToken.isNotBlank()) "PAT Terisi" else "Kosong",
                        accentColor = if (githubToken.isNotBlank()) MagicColors.EmeraldOk else MagicColors.AmberAccent,
                        backgroundColor = if (githubToken.isNotBlank()) MagicColors.EmeraldSoft else MagicColors.AmberSoft
                    )
                }

                SecretField(
                    value = githubToken,
                    onValueChange = { githubToken = it },
                    label = "GitHub Fine-Grained PAT (Contents: Read & Write)",
                    placeholder = "github_pat_...",
                    visible = showGithubToken,
                    onToggleVisible = { showGithubToken = !showGithubToken }
                )

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    PlainField(
                        modifier = Modifier.weight(1f),
                        value = githubOwner,
                        onValueChange = { githubOwner = it },
                        label = "Owner",
                        placeholder = "liveforever24"
                    )
                    PlainField(
                        modifier = Modifier.weight(1f),
                        value = githubRepo,
                        onValueChange = { githubRepo = it },
                        label = "Repo Target",
                        placeholder = "ylowstonetv"
                    )
                }

                PlainField(
                    value = githubBranch,
                    onValueChange = { githubBranch = it },
                    label = "Branch",
                    placeholder = "main"
                )

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    OutlinedButton(
                        onClick = {
                            if (!testingGitHub) {
                                testingGitHub = true
                                githubResult = null
                                scope.launch {
                                    githubResult = ConnectionTester.testGitHub(currentDraft())
                                    testingGitHub = false
                                }
                            }
                        },
                        enabled = !testingGitHub,
                        shape = RoundedCornerShape(12.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Refresh,
                            contentDescription = null,
                            tint = MagicColors.SkyInfo
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                        Text("Tes Koneksi GitHub", color = MagicColors.TextPrimary)
                    }

                    if (testingGitHub) {
                        GeminiWaveDotsLoader(dotSize = 7.dp, color = MagicColors.SkyInfo)
                    }
                }

                githubResult?.let { res ->
                    ConnectionResultBanner(res)
                }
            }

            // Save & Clear Buttons
            Button(
                onClick = {
                    onSave(currentDraft())
                    scope.launch {
                        snackbarHostState.showSnackbar("Vault tersimpan terenkripsi AES-256-GCM")
                    }
                },
                modifier = Modifier
                    .fillMaxWidth()
                    .height(50.dp),
                shape = RoundedCornerShape(14.dp),
                colors = ButtonDefaults.buttonColors(
                    containerColor = MagicColors.AmberAccent,
                    contentColor = Color.Black
                )
            ) {
                Icon(imageVector = Icons.Rounded.Done, contentDescription = null)
                Spacer(modifier = Modifier.width(8.dp))
                Text(
                    text = "Simpan ke Vault Lokal",
                    fontWeight = FontWeight.Bold,
                    fontSize = 15.sp
                )
            }

            OutlinedButton(
                onClick = { showClearDialog = true },
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(14.dp),
                colors = ButtonDefaults.outlinedButtonColors(contentColor = MagicColors.DangerRed)
            ) {
                Icon(imageVector = Icons.Rounded.Delete, contentDescription = null)
                Spacer(modifier = Modifier.width(8.dp))
                Text("Hapus Token Tersimpan")
            }

            Spacer(modifier = Modifier.height(16.dp))
        }
    }

    if (showClearDialog) {
        AlertDialog(
            onDismissRequest = { showClearDialog = false },
            containerColor = MagicColors.CardElevated,
            title = { Text("Hapus Semua Token?", color = MagicColors.TextPrimary) },
            text = {
                Text(
                    "Token Vercel dan GitHub akan dihapus permanen dari penyimpanan terenkripsi perangkat ini.",
                    color = MagicColors.TextSecondary
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        showClearDialog = false
                        vercelToken = ""
                        githubToken = ""
                        vercelResult = null
                        githubResult = null
                        onClearSecrets()
                        scope.launch {
                            snackbarHostState.showSnackbar("Semua token dibersihkan")
                        }
                    }
                ) {
                    Text("Hapus", color = MagicColors.DangerRed, fontWeight = FontWeight.Bold)
                }
            },
            dismissButton = {
                TextButton(onClick = { showClearDialog = false }) {
                    Text("Batal", color = MagicColors.TextSecondary)
                }
            }
        )
    }
}

@Composable
private fun ConnectionResultBanner(result: ConnectionResult) {
    val bg = if (result.ok) MagicColors.EmeraldSoft else MagicColors.DangerSoft
    val fg = if (result.ok) MagicColors.EmeraldOk else MagicColors.DangerRed
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .background(bg, RoundedCornerShape(10.dp))
            .padding(10.dp),
        verticalArrangement = Arrangement.spacedBy(2.dp)
    ) {
        Text(
            text = result.title,
            color = fg,
            fontWeight = FontWeight.Bold,
            fontSize = 13.sp
        )
        Text(
            text = result.detail,
            color = MagicColors.TextPrimary,
            fontSize = 12.sp
        )
    }
}

@Composable
private fun PlainField(
    value: String,
    onValueChange: (String) -> Unit,
    label: String,
    placeholder: String,
    modifier: Modifier = Modifier
) {
    OutlinedTextField(
        value = value,
        onValueChange = onValueChange,
        modifier = modifier.fillMaxWidth(),
        singleLine = true,
        label = { Text(label, fontSize = 12.sp) },
        placeholder = { Text(placeholder, color = MagicColors.TextMuted, fontSize = 13.sp) },
        shape = RoundedCornerShape(12.dp),
        colors = OutlinedTextFieldDefaults.colors(
            focusedBorderColor = MagicColors.AmberAccent,
            unfocusedBorderColor = MagicColors.BorderSubtle,
            focusedLabelColor = MagicColors.AmberAccent,
            unfocusedLabelColor = MagicColors.TextSecondary,
            cursorColor = MagicColors.AmberAccent,
            focusedTextColor = MagicColors.TextPrimary,
            unfocusedTextColor = MagicColors.TextPrimary
        )
    )
}

@Composable
private fun SecretField(
    value: String,
    onValueChange: (String) -> Unit,
    label: String,
    placeholder: String,
    visible: Boolean,
    onToggleVisible: () -> Unit
) {
    OutlinedTextField(
        value = value,
        onValueChange = onValueChange,
        modifier = Modifier.fillMaxWidth(),
        singleLine = true,
        visualTransformation = if (visible) VisualTransformation.None else PasswordVisualTransformation(),
        label = { Text(label, fontSize = 12.sp) },
        placeholder = { Text(placeholder, color = MagicColors.TextMuted, fontSize = 13.sp) },
        trailingIcon = {
            TextButton(onClick = onToggleVisible) {
                Text(
                    text = if (visible) "Tutup" else "Lihat",
                    color = MagicColors.AmberAccent,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.SemiBold
                )
            }
        },
        shape = RoundedCornerShape(12.dp),
        colors = OutlinedTextFieldDefaults.colors(
            focusedBorderColor = MagicColors.AmberAccent,
            unfocusedBorderColor = MagicColors.BorderSubtle,
            focusedLabelColor = MagicColors.AmberAccent,
            unfocusedLabelColor = MagicColors.TextSecondary,
            cursorColor = MagicColors.AmberAccent,
            focusedTextColor = MagicColors.TextPrimary,
            unfocusedTextColor = MagicColors.TextPrimary
        )
    )
}
