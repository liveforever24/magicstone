package com.ylowstone.magicstone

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
import androidx.compose.material.icons.rounded.Build
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.Menu
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.ylowstone.magicstone.core.crypto.TokenVault
import com.ylowstone.magicstone.core.crypto.VaultConfig
import com.ylowstone.magicstone.core.state.WorkspaceStore
import com.ylowstone.magicstone.core.ui.MagicCard
import com.ylowstone.magicstone.core.ui.MagicColors
import com.ylowstone.magicstone.core.ui.StatusPill
import com.ylowstone.magicstone.feature.hub.CategoryFilterScreen
import com.ylowstone.magicstone.feature.hub.HubScreen
import com.ylowstone.magicstone.feature.scanner.ScannerScreen
import com.ylowstone.magicstone.feature.scanner.ScannerStateHolder
import com.ylowstone.magicstone.feature.vault.VaultScreen
import kotlinx.coroutines.launch

enum class MagicTab(
    val label: String,
    val title: String,
    val icon: ImageVector,
    val phaseBadge: String,
    val summary: String,
    val checklist: List<String>
) {
    SCANNER(
        label = "Scanner",
        title = "Xtream Scanner",
        icon = Icons.Rounded.Search,
        phaseBadge = "Aktif",
        summary = "Scanner paralel pengganti ylowstone.sh + Stealth Byte-Level Stream Tester + 1-Tap ke Hub.",
        checklist = emptyList()
    ),
    HUB(
        label = "Hub",
        title = "Virtual Hub & Filter",
        icon = Icons.Rounded.Menu,
        phaseBadge = "Aktif",
        summary = "Kendali penuh Wadah Induk (BANGKIT), anak mergeInto, 2 Filter Pemecah Ketat, UA/PIN & Backup WIB.",
        checklist = emptyList()
    ),
    DEPLOY(
        label = "Deploy",
        title = "Vercel 1-Klik Deploy",
        icon = Icons.Rounded.PlayArrow,
        phaseBadge = "Push di Fase 4",
        summary = "Preview diff perubahan Staging Draft sudah aktif. Eksekusi PATCH Env Var & Redeploy Production turun di Fase 4.",
        checklist = listOf(
            "Diff Viewer real-time dari semua editan di Tab Hub & Scanner",
            "Validasi struktur JSON + auto-snapshot WIB sebelum menimpa env lama",
            "Update env var & pantau status build Vercel (BUILDING -> READY)"
        )
    ),
    PATCHER(
        label = "Patcher",
        title = "GitHub ZIP Patcher",
        icon = Icons.Rounded.Build,
        phaseBadge = "Siap di Fase 4",
        summary = "Lempar ZIP patch ke liveforever24/ylowstonetv lewat GitHub Git Data API.",
        checklist = listOf(
            "Pilih .zip dari Download, ekstrak 100% di memori RAM (anti Zip-Slip)",
            "Preview daftar file yang berubah + Smart CI Detector",
            "Toggle [skip ci] untuk edit backend Vercel (0 kuota build APK)",
            "Commit atomik: 1 ZIP = 1 Commit = 1x Build (atau 0 Build)"
        )
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun MagicstoneApp(vault: TokenVault) {
    val scope = rememberCoroutineScope()
    val snackbarHostState = remember { SnackbarHostState() }
    val store = remember { WorkspaceStore() }
    val scannerState = remember { ScannerStateHolder() }

    var vaultConfig by remember { mutableStateOf(vault.load()) }
    var activeTab by remember { mutableStateOf(MagicTab.SCANNER) }
    var showVault by remember { mutableStateOf(false) }
    var filterSlotIndex by remember { mutableStateOf<Int?>(null) }

    fun showMessage(msg: String) {
        scope.launch { snackbarHostState.showSnackbar(msg) }
    }

    if (showVault) {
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
            MagicTab.DEPLOY -> DeployPreviewBody(
                store = store,
                vaultConfig = vaultConfig,
                onOpenVault = { showVault = true },
                modifier = Modifier
                    .fillMaxSize()
                    .padding(innerPadding)
            )
            MagicTab.PATCHER -> TabRoadmapBody(
                tab = activeTab,
                vaultConfig = vaultConfig,
                onOpenVault = { showVault = true },
                scrollable = true,
                modifier = Modifier
                    .fillMaxSize()
                    .padding(innerPadding)
            )
        }
    }
}

@Composable
private fun DeployPreviewBody(
    store: WorkspaceStore,
    vaultConfig: VaultConfig,
    onOpenVault: () -> Unit,
    modifier: Modifier = Modifier
) {
    val diffs = store.computeDiffLines()
    Column(
        modifier = modifier
            .verticalScroll(rememberScrollState())
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        MagicCard(
            borderColor = if (diffs.isNotEmpty()) MagicColors.AmberAccent.copy(alpha = 0.5f) else MagicColors.BorderSubtle
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = "Staging Draft Diff",
                    color = MagicColors.TextPrimary,
                    fontWeight = FontWeight.Bold,
                    fontSize = 16.sp
                )
                StatusPill(
                    text = "${diffs.size} Perubahan",
                    accentColor = if (diffs.isNotEmpty()) MagicColors.AmberAccent else MagicColors.EmeraldOk,
                    backgroundColor = if (diffs.isNotEmpty()) MagicColors.AmberSoft else MagicColors.EmeraldSoft
                )
            }

            if (!store.hasLoadedRemote) {
                Text(
                    text = "Tarik data dulu di Tab Hub (Sync Pull Vercel) untuk melihat diff terhadap production.",
                    color = MagicColors.TextSecondary,
                    fontSize = 13.sp
                )
            } else if (diffs.isEmpty()) {
                Text(
                    text = "Draft lokal 100% sama dengan production Vercel (${vaultConfig.vercelProjectId}).",
                    color = MagicColors.EmeraldOk,
                    fontSize = 13.sp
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
        }

        TabRoadmapBody(
            tab = MagicTab.DEPLOY,
            vaultConfig = vaultConfig,
            onOpenVault = onOpenVault,
            scrollable = false
        )
    }
}

@Composable
private fun TabRoadmapBody(
    tab: MagicTab,
    vaultConfig: VaultConfig,
    onOpenVault: () -> Unit,
    scrollable: Boolean,
    modifier: Modifier = Modifier
) {
    val finalModifier = if (scrollable) {
        modifier
            .verticalScroll(rememberScrollState())
            .padding(16.dp)
    } else {
        modifier
    }

    Column(
        modifier = finalModifier,
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        MagicCard {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = tab.title,
                    color = MagicColors.TextPrimary,
                    fontWeight = FontWeight.Bold,
                    fontSize = 16.sp
                )
                StatusPill(
                    text = tab.phaseBadge,
                    accentColor = MagicColors.SkyInfo,
                    backgroundColor = Color(0x2638BDF8)
                )
            }

            Text(
                text = tab.summary,
                color = MagicColors.TextSecondary,
                fontSize = 13.sp,
                lineHeight = 19.sp
            )

            tab.checklist.forEach { item ->
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.Top
                ) {
                    Text(
                        text = "•",
                        color = MagicColors.AmberAccent,
                        fontWeight = FontWeight.Bold,
                        modifier = Modifier.padding(end = 8.dp)
                    )
                    Text(
                        text = item,
                        color = MagicColors.TextPrimary,
                        fontSize = 13.sp,
                        lineHeight = 18.sp
                    )
                }
            }

            if (!vaultConfig.isFullyReady) {
                Spacer(modifier = Modifier.height(4.dp))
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
                    Text("Buka Token Vault", fontWeight = FontWeight.Bold)
                }
            }
        }
    }
}
