package com.ylowstone.magicstone

import android.app.Activity
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Build
import androidx.compose.material.icons.rounded.Menu
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Warning
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationBarItemDefaults
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.ylowstone.magicstone.core.crypto.TokenVault
import com.ylowstone.magicstone.core.state.WorkspaceStore
import com.ylowstone.magicstone.core.ui.MagicColors
import com.ylowstone.magicstone.core.ui.StatusPill
import com.ylowstone.magicstone.feature.deploy.DeployScreen
import com.ylowstone.magicstone.feature.deploy.DeployStateHolder
import com.ylowstone.magicstone.feature.hub.CategoryFilterScreen
import com.ylowstone.magicstone.feature.hub.HubScreen
import com.ylowstone.magicstone.feature.patcher.PatcherScreen
import com.ylowstone.magicstone.feature.patcher.PatcherStateHolder
import com.ylowstone.magicstone.feature.scanner.ScannerScreen
import com.ylowstone.magicstone.feature.scanner.ScannerStateHolder
import com.ylowstone.magicstone.feature.vault.VaultScreen
import kotlinx.coroutines.launch

enum class MagicTab(
    val label: String,
    val title: String,
    val icon: ImageVector
) {
    SCANNER("Scanner", "Xtream Scanner", Icons.Rounded.Search),
    HUB("Hub", "Virtual Hub & Filter", Icons.Rounded.Menu),
    DEPLOY("Deploy", "Vercel 1-Klik Deploy", Icons.Rounded.PlayArrow),
    PATCHER("Patcher", "GitHub ZIP Patcher", Icons.Rounded.Build)
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun MagicstoneApp(
    vault: TokenVault,
    hasStoragePermission: Boolean = true,
    onRequestStoragePermission: () -> Unit = {}
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val snackbarHostState = remember { SnackbarHostState() }
    val store = remember { WorkspaceStore() }
    val scannerState = remember { ScannerStateHolder() }
    val deployState = remember { DeployStateHolder() }
    val patcherState = remember { PatcherStateHolder() }

    var vaultConfig by remember { mutableStateOf(vault.load()) }
    var activeTab by remember { mutableStateOf(MagicTab.SCANNER) }
    var showVault by remember { mutableStateOf(false) }
    var filterSlotIndex by remember { mutableStateOf<Int?>(null) }
    var showExitDraftGuard by remember { mutableStateOf(false) }
    var storagePromptDismissed by remember { mutableStateOf(false) }

    fun showMessage(msg: String) {
        scope.launch { snackbarHostState.showSnackbar(msg) }
    }

    if (showVault) {
        BackHandler { showVault = false }
        VaultScreen(
            initialConfig = vaultConfig,
            onSave = { updated ->
                vault.save(updated)
                vaultConfig = vault.load()
            },
            onClearSecrets = {
                vault.clearSecrets()
                vaultConfig = vault.load()
            },
            onClose = { showVault = false }
        )
        return
    }

    filterSlotIndex?.let { idx ->
        val slot = store.draft.playlists.getOrNull(idx)
        if (slot != null) {
            BackHandler { filterSlotIndex = null }
            CategoryFilterScreen(
                slot = slot,
                defaultUserAgent = store.draft.defaultUserAgent,
                onSave = { updatedSlot ->
                    store.updateSlot(idx, updatedSlot)
                    filterSlotIndex = null
                    showMessage("Filter kategori '${updatedSlot.name}' masuk Staging Draft.")
                },
                onClose = { filterSlotIndex = null }
            )
            return
        } else {
            filterSlotIndex = null
        }
    }

    val pendingCount = store.pendingChangeCount

    BackHandler(enabled = pendingCount > 0) {
        showExitDraftGuard = true
    }

    Scaffold(
        containerColor = MagicColors.AmoledBlack,
        snackbarHost = { SnackbarHost(snackbarHostState) },
        topBar = {
            Column {
                TopAppBar(
                    colors = TopAppBarDefaults.topAppBarColors(
                        containerColor = MagicColors.AmoledBlack,
                        titleContentColor = MagicColors.TextPrimary
                    ),
                    title = {
                        Column {
                            Text(
                                text = activeTab.title,
                                fontWeight = FontWeight.Bold,
                                fontSize = 18.sp
                            )
                            Text(
                                text = "Magicstone v${BuildConfig.VERSION_NAME} • YlowstoneTV Admin",
                                color = MagicColors.TextMuted,
                                fontSize = 11.sp
                            )
                        }
                    },
                    actions = {
                        if (pendingCount > 0) {
                            StatusPill(
                                text = "$pendingCount Draft",
                                accentColor = MagicColors.AmberAccent,
                                backgroundColor = MagicColors.AmberSoft,
                                onClick = { activeTab = MagicTab.DEPLOY }
                            )
                            Spacer(modifier = Modifier.width(6.dp))
                        }
                        if (vaultConfig.isVercelReady) {
                            IconButton(
                                onClick = {
                                    if (!store.isSyncing) {
                                        scope.launch {
                                            store.syncFromVercel(vaultConfig)
                                                .onSuccess { showMessage("Sync Vercel OK (${it.playlists.size} slot)") }
                                                .onFailure { showMessage(it.message ?: "Gagal sync Vercel") }
                                        }
                                    }
                                }
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.Refresh,
                                    contentDescription = "Sync Vercel",
                                    tint = MagicColors.SkyInfo
                                )
                            }
                        }
                        StatusPill(
                            text = if (vaultConfig.isFullyReady) "Vault" else "Setup",
                            accentColor = if (vaultConfig.isFullyReady) MagicColors.EmeraldOk else MagicColors.AmberAccent,
                            backgroundColor = if (vaultConfig.isFullyReady) MagicColors.EmeraldSoft else MagicColors.AmberSoft,
                            onClick = { showVault = true }
                        )
                        Spacer(modifier = Modifier.width(10.dp))
                    }
                )
                if (!hasStoragePermission) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .background(MagicColors.AmberSoft)
                            .clickable(onClick = onRequestStoragePermission)
                            .padding(horizontal = 14.dp, vertical = 8.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Row(
                            modifier = Modifier.weight(1f),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.Warning,
                                contentDescription = null,
                                tint = MagicColors.AmberAccent
                            )
                            Spacer(modifier = Modifier.width(8.dp))
                            Text(
                                text = "Izin penyimpanan belum aktif • Tap untuk buka akses file Download",
                                color = MagicColors.TextPrimary,
                                fontSize = 11.sp,
                                fontWeight = FontWeight.SemiBold
                            )
                        }
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(
                            text = "Izinkan",
                            color = MagicColors.AmberAccent,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.Bold
                        )
                    }
                }
                HorizontalDivider(color = MagicColors.BorderSubtle, thickness = 0.8.dp)
            }
        },
        bottomBar = {
            Column {
                HorizontalDivider(color = MagicColors.BorderSubtle, thickness = 0.8.dp)
                NavigationBar(
                    containerColor = MagicColors.AmoledBlack,
                    tonalElevation = 0.dp
                ) {
                    MagicTab.entries.forEach { tab ->
                        val selected = tab == activeTab
                        NavigationBarItem(
                            selected = selected,
                            onClick = { activeTab = tab },
                            icon = { Icon(imageVector = tab.icon, contentDescription = tab.label) },
                            label = {
                                Text(
                                    text = if (tab == MagicTab.DEPLOY && pendingCount > 0) "Deploy ($pendingCount)" else tab.label,
                                    fontSize = 11.sp,
                                    fontWeight = if (selected) FontWeight.Bold else FontWeight.Normal
                                )
                            },
                            colors = NavigationBarItemDefaults.colors(
                                selectedIconColor = MagicColors.AmberAccent,
                                selectedTextColor = MagicColors.AmberAccent,
                                indicatorColor = MagicColors.AmberSoft,
                                unselectedIconColor = MagicColors.TextMuted,
                                unselectedTextColor = MagicColors.TextMuted
                            )
                        )
                    }
                }
            }
        }
    ) { innerPadding ->
        when (activeTab) {
            MagicTab.SCANNER -> ScannerScreen(
                scannerState = scannerState,
                store = store,
                onOpenCategoryFilter = { idx -> filterSlotIndex = idx },
                onShowMessage = ::showMessage,
                modifier = Modifier.padding(innerPadding)
            )
            MagicTab.HUB -> HubScreen(
                store = store,
                vaultConfig = vaultConfig,
                onOpenVault = { showVault = true },
                onOpenCategoryFilter = { idx -> filterSlotIndex = idx },
                onShowMessage = ::showMessage,
                modifier = Modifier.padding(innerPadding)
            )
            MagicTab.DEPLOY -> DeployScreen(
                deployState = deployState,
                store = store,
                vaultConfig = vaultConfig,
                onOpenVault = { showVault = true },
                onShowMessage = ::showMessage,
                modifier = Modifier.padding(innerPadding)
            )
            MagicTab.PATCHER -> PatcherScreen(
                patcherState = patcherState,
                vaultConfig = vaultConfig,
                onOpenVault = { showVault = true },
                onShowMessage = ::showMessage,
                modifier = Modifier.padding(innerPadding)
            )
        }
    }

    // Dialog minta izin lokasi penyimpanan otomatis saat pertama dibuka jika belum diizinkan
    if (!hasStoragePermission && !storagePromptDismissed) {
        AlertDialog(
            onDismissRequest = { storagePromptDismissed = true },
            containerColor = MagicColors.CardElevated,
            title = {
                Text(
                    text = "Izin Lokasi Penyimpanan",
                    color = MagicColors.TextPrimary,
                    fontWeight = FontWeight.Bold
                )
            },
            text = {
                Text(
                    text = "Magicstone butuh izin akses penyimpanan agar bisa langsung membaca file .txt / .zip patch dari folder Download dan menyimpan Backup JSON WIB dengan lancar.",
                    color = MagicColors.TextSecondary,
                    fontSize = 13.sp
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        storagePromptDismissed = true
                        onRequestStoragePermission()
                    }
                ) {
                    Text("Izinkan Sekarang", color = MagicColors.AmberAccent, fontWeight = FontWeight.Bold)
                }
            },
            dismissButton = {
                TextButton(onClick = { storagePromptDismissed = true }) {
                    Text("Nanti", color = MagicColors.TextSecondary)
                }
            }
        )
    }

    if (showExitDraftGuard) {
        AlertDialog(
            onDismissRequest = { showExitDraftGuard = false },
            containerColor = MagicColors.CardElevated,
            title = {
                Text(
                    text = "Draft Belum Di-Deploy",
                    color = MagicColors.TextPrimary,
                    fontWeight = FontWeight.Bold
                )
            },
            text = {
                Text(
                    text = "Masih ada $pendingCount perubahan di Staging Draft yang belum dikirim ke Vercel. Yakin mau keluar?",
                    color = MagicColors.TextSecondary,
                    fontSize = 13.sp
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        showExitDraftGuard = false
                        (context as? Activity)?.finish()
                    }
                ) {
                    Text("Tetap Keluar", color = MagicColors.DangerRed, fontWeight = FontWeight.Bold)
                }
            },
            dismissButton = {
                TextButton(
                    onClick = {
                        showExitDraftGuard = false
                        activeTab = MagicTab.DEPLOY
                    }
                ) {
                    Text("Ke Tab Deploy", color = MagicColors.AmberAccent, fontWeight = FontWeight.Bold)
                }
            }
        )
    }
}
