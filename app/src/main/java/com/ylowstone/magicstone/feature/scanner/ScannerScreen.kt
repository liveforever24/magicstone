package com.ylowstone.magicstone.feature.scanner

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Clear
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CheckboxDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.ylowstone.magicstone.core.engine.XtreamInputParser
import com.ylowstone.magicstone.core.model.PlaylistEntry
import com.ylowstone.magicstone.core.model.SlotHealthStatus
import com.ylowstone.magicstone.core.network.ScanAccountResult
import com.ylowstone.magicstone.core.network.StreamProbeResult
import com.ylowstone.magicstone.core.network.XtreamScannerEngine
import com.ylowstone.magicstone.core.state.WorkspaceStore
import com.ylowstone.magicstone.core.ui.GeminiWaveDotsLoader
import com.ylowstone.magicstone.core.ui.MagicCard
import com.ylowstone.magicstone.core.ui.MagicColors
import com.ylowstone.magicstone.core.ui.StatusPill
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext

enum class ScannerFilterMode(val label: String) {
    ALL("Semua"),
    ACTIVE_ONLY("Active Saja"),
    FREE_SLOT("Slot Longgar")
}

class ScannerStateHolder {
    var rawInput: String by mutableStateOf("")
    var results: List<ScanAccountResult> by mutableStateOf(emptyList())
    var isScanning: Boolean by mutableStateOf(false)
    var completedCount: Int by mutableIntStateOf(0)
    var totalCount: Int by mutableIntStateOf(0)
    var filterMode: ScannerFilterMode by mutableStateOf(ScannerFilterMode.ALL)
    var sortByFastest: Boolean by mutableStateOf(true)
    var activeJob: Job? = null

    fun stopScan() {
        activeJob?.cancel()
        activeJob = null
        isScanning = false
    }

    fun updateSingleResult(accountId: String, transform: (ScanAccountResult) -> ScanAccountResult) {
        results = results.map { item ->
            if (item.candidate.id == accountId) transform(item) else item
        }
    }
}

@Composable
fun ScannerScreen(
    scannerState: ScannerStateHolder,
    store: WorkspaceStore,
    onOpenCategoryFilter: (Int) -> Unit,
    onShowMessage: (String) -> Unit,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()

    val parsedPreview = remember(scannerState.rawInput) {
        XtreamInputParser.parseAll(scannerState.rawInput)
    }

    var sendToHubTarget by remember { mutableStateOf<ScanAccountResult?>(null) }
    var swapChildTarget by remember { mutableStateOf<ScanAccountResult?>(null) }

    val importTxtLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        runCatching {
            context.contentResolver.openInputStream(uri)?.use { input ->
                input.bufferedReader(Charsets.UTF_8).readText()
            } ?: error("Gagal membaca file .txt")
        }.onSuccess { text ->
            val merged = if (scannerState.rawInput.isBlank()) text else "${scannerState.rawInput}\n$text"
            scannerState.rawInput = merged
            val count = XtreamInputParser.parseAll(merged).size
            onShowMessage("Impor sukses • $count akun unik terdeteksi.")
        }.onFailure { err ->
            onShowMessage("Gagal impor .txt: ${err.message}")
        }
    }

    val activeCount = remember(scannerState.results) {
        scannerState.results.count { it.isActive }
    }

    val displayedResults = remember(
        scannerState.results,
        scannerState.filterMode,
        scannerState.sortByFastest
    ) {
        val filtered = when (scannerState.filterMode) {
            ScannerFilterMode.ALL -> scannerState.results
            ScannerFilterMode.ACTIVE_ONLY -> scannerState.results.filter { it.isActive }
            ScannerFilterMode.FREE_SLOT -> scannerState.results.filter { it.hasFreeSlot }
        }
        if (scannerState.sortByFastest) {
            filtered.sortedWith(
                compareByDescending<ScanAccountResult> { it.isActive }
                    .thenBy { if (it.pingMs > 0L) it.pingMs else Long.MAX_VALUE }
            )
        } else {
            filtered
        }
    }

    fun startParallelScan() {
        val candidates = parsedPreview
        if (candidates.isEmpty()) {
            onShowMessage("Paste link Xtream atau impor file .txt dulu pren.")
            return
        }
        scannerState.stopScan()
        scannerState.results = emptyList()
        scannerState.completedCount = 0
        scannerState.totalCount = candidates.size
        scannerState.isScanning = true

        val defaultUa = store.draft.defaultUserAgent
        scannerState.activeJob = scope.launch {
            try {
                val semaphore = Semaphore(8)
                val jobs = candidates.map { candidate ->
                    async(Dispatchers.IO) {
                        semaphore.withPermit {
                            val res = XtreamScannerEngine.scanCandidate(candidate, defaultUa)
                            withContext(Dispatchers.Main) {
                                scannerState.results = scannerState.results + res
                                scannerState.completedCount += 1
                            }
                        }
                    }
                }
                jobs.awaitAll()
                val okTotal = scannerState.results.count { it.isActive }
                onShowMessage("Scan selesai: $okTotal Active dari ${candidates.size} akun.")
            } finally {
                scannerState.isScanning = false
                scannerState.activeJob = null
            }
        }
    }

    fun runStreamProbe(account: ScanAccountResult) {
        if (account.isTestingStream) return
        val id = account.candidate.id
        scannerState.updateSingleResult(id) { it.copy(isTestingStream = true, streamProbe = null) }
        scope.launch {
            val probe = XtreamScannerEngine.probeRealVideoStream(account)
            scannerState.updateSingleResult(id) {
                it.copy(isTestingStream = false, streamProbe = probe)
            }
            if (probe.ok) {
                onShowMessage("Stream OK: ${probe.formatLabel} (${probe.ttfbMs}ms • ${probe.speedKbps} KB/s)")
            } else {
                onShowMessage("Stream gagal: ${probe.detail}")
            }
        }
    }

    LazyColumn(
        modifier = modifier
            .fillMaxSize()
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        item(key = "scanner_input_card") {
            MagicCard(
                borderColor = if (scannerState.isScanning) MagicColors.AmberAccent.copy(alpha = 0.65f)
                else MagicColors.BorderSubtle
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "Paste Link Xtream / Impor .txt",
                            color = MagicColors.TextPrimary,
                            fontWeight = FontWeight.Bold,
                            fontSize = 15.sp
                        )
                        Text(
                            text = "Auto-deteksi get.php, player_api.php, host|user|pass, & blok berlabel",
                            color = MagicColors.TextMuted,
                            fontSize = 11.sp
                        )
                    }
                    StatusPill(
                        text = "${parsedPreview.size} Akun",
                        accentColor = if (parsedPreview.isNotEmpty()) MagicColors.EmeraldOk else MagicColors.TextMuted,
                        backgroundColor = if (parsedPreview.isNotEmpty()) MagicColors.EmeraldSoft else Color(0x226B7280)
                    )
                }

                OutlinedTextField(
                    value = scannerState.rawInput,
                    onValueChange = { scannerState.rawInput = it },
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(126.dp),
                    placeholder = {
                        Text(
                            text = "Tempel 1 atau banyak link Xtream di sini...\nContoh:\nhttp://host:8080/get.php?username=u&password=p\nhttp://host:8080|user|pass",
                            color = MagicColors.TextMuted,
                            fontSize = 12.sp
                        )
                    },
                    shape = RoundedCornerShape(12.dp),
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedBorderColor = MagicColors.AmberAccent,
                        unfocusedBorderColor = MagicColors.BorderSubtle,
                        focusedTextColor = MagicColors.TextPrimary,
                        unfocusedTextColor = MagicColors.TextPrimary,
                        cursorColor = MagicColors.AmberAccent
                    )
                )

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    OutlinedButton(
                        onClick = { importTxtLauncher.launch(arrayOf("text/plain", "text/*", "*/*")) },
                        enabled = !scannerState.isScanning,
                        modifier = Modifier.weight(1f),
                        shape = RoundedCornerShape(12.dp)
                    ) {
                        Icon(Icons.Rounded.Add, contentDescription = null, tint = MagicColors.SkyInfo)
                        Spacer(modifier = Modifier.width(6.dp))
                        Text("Impor .txt", color = MagicColors.TextPrimary, fontSize = 12.sp)
                    }

                    OutlinedButton(
                        onClick = {
                            scannerState.stopScan()
                            scannerState.rawInput = ""
                            scannerState.results = emptyList()
                            scannerState.completedCount = 0
                            scannerState.totalCount = 0
                        },
                        shape = RoundedCornerShape(12.dp)
                    ) {
                        Icon(Icons.Rounded.Clear, contentDescription = null, tint = MagicColors.TextSecondary)
                        Spacer(modifier = Modifier.width(4.dp))
                        Text("Bersihkan", color = MagicColors.TextSecondary, fontSize = 12.sp)
                    }
                }

                if (scannerState.isScanning) {
                    val progress = if (scannerState.totalCount > 0) {
                        scannerState.completedCount.toFloat() / scannerState.totalCount.toFloat()
                    } else 0f

                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                text = "Scanning paralel: ${scannerState.completedCount}/${scannerState.totalCount} • Active: $activeCount",
                                color = MagicColors.AmberAccent,
                                fontSize = 12.sp,
                                fontWeight = FontWeight.SemiBold
                            )
                            GeminiWaveDotsLoader(dotSize = 6.dp)
                        }
                        LinearProgressIndicator(
                            progress = { progress },
                            modifier = Modifier.fillMaxWidth(),
                            color = MagicColors.AmberAccent,
                            trackColor = MagicColors.CardElevated
                        )
                    }

                    OutlinedButton(
                        onClick = {
                            scannerState.stopScan()
                            onShowMessage("Scan dihentikan.")
                        },
                        modifier = Modifier.fillMaxWidth(),
                        shape = RoundedCornerShape(12.dp),
                        colors = ButtonDefaults.outlinedButtonColors(contentColor = MagicColors.DangerRed)
                    ) {
                        Icon(Icons.Rounded.Close, contentDescription = null)
                        Spacer(modifier = Modifier.width(6.dp))
                        Text("Stop Scan", fontWeight = FontWeight.Bold)
                    }
                } else {
                    Button(
                        onClick = { startParallelScan() },
                        enabled = parsedPreview.isNotEmpty(),
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(48.dp),
                        shape = RoundedCornerShape(12.dp),
                        colors = ButtonDefaults.buttonColors(
                            containerColor = MagicColors.AmberAccent,
                            contentColor = Color.Black
                        )
                    ) {
                        Icon(Icons.Rounded.Search, contentDescription = null)
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(
                            text = "Scan Paralel (${parsedPreview.size} Akun)",
                            fontWeight = FontWeight.Bold,
                            fontSize = 14.sp
                        )
                    }
                }
            }
        }

        if (scannerState.results.isNotEmpty()) {
            item(key = "scanner_filter_bar") {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = "Hasil Scan (${displayedResults.size} tampil • $activeCount Active)",
                            color = MagicColors.TextPrimary,
                            fontWeight = FontWeight.Bold,
                            fontSize = 14.sp
                        )
                    }

                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        ScannerFilterMode.entries.forEach { mode ->
                            FilterChip(
                                selected = scannerState.filterMode == mode,
                                onClick = { scannerState.filterMode = mode },
                                label = { Text(mode.label, fontSize = 11.sp) },
                                colors = FilterChipDefaults.filterChipColors(
                                    selectedContainerColor = MagicColors.AmberSoft,
                                    selectedLabelColor = MagicColors.AmberAccent
                                )
                            )
                        }
                        FilterChip(
                            selected = scannerState.sortByFastest,
                            onClick = { scannerState.sortByFastest = !scannerState.sortByFastest },
                            label = { Text("Urut Ping Tercepat", fontSize = 11.sp) },
                            colors = FilterChipDefaults.filterChipColors(
                                selectedContainerColor = MagicColors.EmeraldSoft,
                                selectedLabelColor = MagicColors.EmeraldOk
                            )
                        )
                    }
                }
            }

            items(displayedResults, key = { it.candidate.id }) { account ->
                ScanResultCard(
                    account = account,
                    onTestStream = { runStreamProbe(account) },
                    onAddAsChild = { sendToHubTarget = account },
                    onSwapChild = { swapChildTarget = account }
                )
            }
        } else if (!scannerState.isScanning) {
            item(key = "scanner_empty_hint") {
                MagicCard {
                    Text(
                        text = "Siap Tempur Pengganti ylowstone.sh",
                        color = MagicColors.TextPrimary,
                        fontWeight = FontWeight.Bold,
                        fontSize = 14.sp
                    )
                    Text(
                        text = "1. Paste link Xtream / impor file .txt dari Download.\n2. Scan paralel cek status Active, slot, TTFB ping & jumlah kategori.\n3. Klik 'Tes Stream' untuk uji video asli (MPEG-TS 0x47 / HLS) secara Stealth Anti-Kick.\n4. 1-Tap langsung kirim jadi anak mergeInto atau tukar anak bermasalah di Virtual Hub.",
                        color = MagicColors.TextSecondary,
                        fontSize = 12.sp,
                        lineHeight = 18.sp
                    )
                }
            }
        }

        item(key = "scanner_bottom_spacer") {
            Spacer(modifier = Modifier.height(12.dp))
        }
    }

    sendToHubTarget?.let { acc ->
        val hubNames = store.draft.playlists.filter { it.isVirtualHub }.map { it.name }.ifEmpty { listOf("BANGKIT") }
        SendToHubDialog(
            account = acc,
            availableHubs = hubNames,
            onDismiss = { sendToHubTarget = null },
            onConfirm = { slotName, hubName, applyAutoFilter, openFilterAfter ->
                val newEntry = acc.toPlaylistEntry(
                    slotName = slotName,
                    mergeInto = hubName,
                    applyAutoFilter = applyAutoFilter,
                    includeAdult = true
                )
                val newIdx = store.addSlotReturningIndex(newEntry)
                sendToHubTarget = null
                if (openFilterAfter) {
                    onOpenCategoryFilter(newIdx)
                } else {
                    onShowMessage("Anak '${newEntry.name}' -> $hubName masuk Staging Draft!")
                }
            }
        )
    }

    swapChildTarget?.let { acc ->
        val childList = store.draft.playlists.withIndex().filter { !it.value.isVirtualHub }
        SwapChildDialog(
            children = childList,
            healthMap = store.healthMap,
            onDismiss = { swapChildTarget = null },
            onConfirmSwap = { targetIndex, targetName, reFilterCategories ->
                if (reFilterCategories) {
                    val temp = acc.toPlaylistEntry(
                        slotName = targetName,
                        mergeInto = store.draft.playlists.getOrNull(targetIndex)?.mergeInto.orEmpty(),
                        applyAutoFilter = true,
                        includeAdult = true
                    )
                    store.swapChildSlot(
                        targetIndex = targetIndex,
                        newUrl = acc.candidate.url,
                        newUsername = acc.candidate.username,
                        newPassword = acc.candidate.password,
                        newUserAgent = acc.workingUserAgent,
                        overrideLive = temp.liveCategories,
                        overrideVod = temp.movieCategories,
                        overrideSeries = temp.seriesCategories
                    )
                } else {
                    store.swapChildSlot(
                        targetIndex = targetIndex,
                        newUrl = acc.candidate.url,
                        newUsername = acc.candidate.username,
                        newPassword = acc.candidate.password,
                        newUserAgent = acc.workingUserAgent
                    )
                }
                swapChildTarget = null
                onShowMessage("Slot '$targetName' berhasil ditukar ke server sehat (masuk Staging Draft)!")
            }
        )
    }
}

@Composable
private fun ScanResultCard(
    account: ScanAccountResult,
    onTestStream: () -> Unit,
    onAddAsChild: () -> Unit,
    onSwapChild: () -> Unit
) {
    val borderColor = if (account.isActive) {
        MagicColors.EmeraldOk.copy(alpha = 0.5f)
    } else {
        MagicColors.DangerRed.copy(alpha = 0.4f)
    }

    MagicCard(borderColor = borderColor) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = account.candidate.url.removePrefix("http://").removePrefix("https://"),
                    color = MagicColors.TextPrimary,
                    fontWeight = FontWeight.Bold,
                    fontSize = 14.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    text = "User: ${account.candidate.username}",
                    color = MagicColors.TextSecondary,
                    fontSize = 11.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }

            StatusPill(
                text = if (account.isActive) "${account.statusText} • ${account.pingMs}ms" else account.statusText,
                accentColor = if (account.isActive) MagicColors.EmeraldOk else MagicColors.DangerRed,
                backgroundColor = if (account.isActive) MagicColors.EmeraldSoft else MagicColors.DangerSoft
            )
        }

        if (account.isActive) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                MiniMetricChip(
                    label = "Slot ${account.slotLabel}",
                    highlight = account.hasFreeSlot
                )
                MiniMetricChip(
                    label = "Exp ${account.expDateLabel}",
                    highlight = false
                )
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                MiniMetricChip("Live: ${account.liveCategories.size}", account.liveCategories.isNotEmpty())
                MiniMetricChip("VOD: ${account.vodCategories.size}", account.vodCategories.isNotEmpty())
                MiniMetricChip("Seri: ${account.seriesCategories.size}", account.seriesCategories.isNotEmpty())
            }

            account.streamProbe?.let { probe ->
                StreamProbeBanner(probe)
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                OutlinedButton(
                    onClick = onTestStream,
                    enabled = !account.isTestingStream,
                    shape = RoundedCornerShape(10.dp),
                    modifier = Modifier.weight(1f)
                ) {
                    if (account.isTestingStream) {
                        GeminiWaveDotsLoader(dotSize = 6.dp, color = MagicColors.SkyInfo)
                    } else {
                        Icon(Icons.Rounded.PlayArrow, contentDescription = null, tint = MagicColors.SkyInfo)
                        Spacer(modifier = Modifier.width(4.dp))
                        Text("Tes Stream", color = MagicColors.TextPrimary, fontSize = 11.sp, maxLines = 1)
                    }
                }

                Button(
                    onClick = onAddAsChild,
                    shape = RoundedCornerShape(10.dp),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = MagicColors.AmberAccent,
                        contentColor = Color.Black
                    ),
                    modifier = Modifier.weight(1f)
                ) {
                    Icon(Icons.Rounded.Add, contentDescription = null)
                    Spacer(modifier = Modifier.width(2.dp))
                    Text("Anak Hub", fontWeight = FontWeight.Bold, fontSize = 11.sp, maxLines = 1)
                }

                OutlinedButton(
                    onClick = onSwapChild,
                    shape = RoundedCornerShape(10.dp),
                    modifier = Modifier.weight(0.95f)
                ) {
                    Icon(Icons.Rounded.Refresh, contentDescription = null, tint = MagicColors.AmberAccent)
                    Spacer(modifier = Modifier.width(4.dp))
                    Text("Tukar", color = MagicColors.AmberAccent, fontSize = 11.sp, maxLines = 1)
                }
            }
        } else {
            Text(
                text = "${account.detail} • Ping ${account.pingMs}ms",
                color = MagicColors.DangerRed,
                fontSize = 11.sp
            )
        }
    }
}

@Composable
private fun StreamProbeBanner(probe: StreamProbeResult) {
    val bg = if (probe.ok) MagicColors.EmeraldSoft else MagicColors.DangerSoft
    val fg = if (probe.ok) MagicColors.EmeraldOk else MagicColors.DangerRed
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .background(bg, RoundedCornerShape(10.dp))
            .padding(horizontal = 10.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(2.dp)
    ) {
        Text(
            text = if (probe.ok) {
                "VIDEO OK • ${probe.formatLabel} • TTFB ${probe.ttfbMs}ms • ${probe.speedKbps} KB/s"
            } else {
                "VIDEO GAGAL • ${probe.formatLabel} • ${probe.detail}"
            },
            color = fg,
            fontWeight = FontWeight.Bold,
            fontSize = 11.sp
        )
        Text(
            text = "Sampel: ${probe.channelName} • ${probe.detail}",
            color = MagicColors.TextPrimary,
            fontSize = 11.sp,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
    }
}

@Composable
private fun MiniMetricChip(label: String, highlight: Boolean) {
    Text(
        text = label,
        color = if (highlight) MagicColors.TextPrimary else MagicColors.TextSecondary,
        fontSize = 11.sp,
        fontWeight = if (highlight) FontWeight.SemiBold else FontWeight.Normal,
        modifier = Modifier
            .background(
                color = if (highlight) MagicColors.CardElevated else Color(0xFF0A0A0C),
                shape = RoundedCornerShape(8.dp)
            )
            .padding(horizontal = 8.dp, vertical = 4.dp)
    )
}

@Composable
private fun SendToHubDialog(
    account: ScanAccountResult,
    availableHubs: List<String>,
    onDismiss: () -> Unit,
    onConfirm: (slotName: String, hubName: String, applyAutoFilter: Boolean, openFilterAfter: Boolean) -> Unit
) {
    var slotName by remember { mutableStateOf(account.candidate.suggestedSlotName) }
    var hubName by remember { mutableStateOf(availableHubs.firstOrNull() ?: "BANGKIT") }
    var applyAutoFilter by remember { mutableStateOf(true) }

    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = MagicColors.CardElevated,
        title = {
            Text(
                text = "Kirim Jadi Anak Virtual Hub",
                color = MagicColors.TextPrimary,
                fontWeight = FontWeight.Bold,
                fontSize = 16.sp
            )
        },
        text = {
            Column(
                modifier = Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Text(
                    text = "${account.candidate.url} (${account.candidate.username})",
                    color = MagicColors.TextSecondary,
                    fontSize = 11.sp
                )
                OutlinedTextField(
                    value = slotName,
                    onValueChange = { slotName = it },
                    singleLine = true,
                    label = { Text("Nama Slot Anak") },
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedBorderColor = MagicColors.AmberAccent,
                        unfocusedBorderColor = MagicColors.BorderSubtle,
                        focusedLabelColor = MagicColors.AmberAccent,
                        unfocusedLabelColor = MagicColors.TextSecondary,
                        focusedTextColor = MagicColors.TextPrimary,
                        unfocusedTextColor = MagicColors.TextPrimary
                    )
                )
                OutlinedTextField(
                    value = hubName,
                    onValueChange = { hubName = it },
                    singleLine = true,
                    label = { Text("Wadah Induk (mergeInto)") },
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedBorderColor = MagicColors.AmberAccent,
                        unfocusedBorderColor = MagicColors.BorderSubtle,
                        focusedLabelColor = MagicColors.AmberAccent,
                        unfocusedLabelColor = MagicColors.TextSecondary,
                        focusedTextColor = MagicColors.TextPrimary,
                        unfocusedTextColor = MagicColors.TextPrimary
                    )
                )

                if (availableHubs.size > 1) {
                    Row(
                        modifier = Modifier.horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        availableHubs.forEach { h ->
                            FilterChip(
                                selected = hubName == h,
                                onClick = { hubName = h },
                                label = { Text(h, fontSize = 11.sp) }
                            )
                        }
                    }
                }

                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable { applyAutoFilter = !applyAutoFilter },
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Checkbox(
                        checked = applyAutoFilter,
                        onCheckedChange = { applyAutoFilter = it },
                        colors = CheckboxDefaults.colors(
                            checkedColor = MagicColors.AmberAccent,
                            checkmarkColor = Color.Black
                        )
                    )
                    Column {
                        Text(
                            text = "Auto-terapkan 2 Filter Ketat",
                            color = MagicColors.TextPrimary,
                            fontWeight = FontWeight.SemiBold,
                            fontSize = 12.sp
                        )
                        Text(
                            text = "Otomatis saring UK/US/ID/MY + Broadcaster EN + Adult (anti-region luar)",
                            color = MagicColors.TextMuted,
                            fontSize = 11.sp
                        )
                    }
                }
            }
        },
        confirmButton = {
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                TextButton(
                    onClick = { onConfirm(slotName, hubName, applyAutoFilter, true) }
                ) {
                    Text("Tambah & Filter", color = MagicColors.SkyInfo, fontSize = 12.sp)
                }
                TextButton(
                    onClick = { onConfirm(slotName, hubName, applyAutoFilter, false) }
                ) {
                    Text("Simpan Draft", color = MagicColors.AmberAccent, fontWeight = FontWeight.Bold)
                }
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
private fun SwapChildDialog(
    children: List<IndexedValue<PlaylistEntry>>,
    healthMap: Map<String, SlotHealthStatus>,
    onDismiss: () -> Unit,
    onConfirmSwap: (targetIndex: Int, targetName: String, reFilterCategories: Boolean) -> Unit
) {
    var reFilterCategories by remember { mutableStateOf(true) }

    val sortedChildren = remember(children, healthMap) {
        children.sortedBy { (_, entry) ->
            val h = healthMap[entry.name]
            when {
                h != null && !h.isOnline -> 0
                h == null -> 1
                else -> 2
            }
        }
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = MagicColors.CardElevated,
        title = {
            Column {
                Text(
                    text = "Tukar Anak Bermasalah",
                    color = MagicColors.TextPrimary,
                    fontWeight = FontWeight.Bold,
                    fontSize = 16.sp
                )
                Text(
                    text = "Wadah induk tetap utuh • Hanya tukar 1 anak terpilih",
                    color = MagicColors.TextMuted,
                    fontSize = 11.sp
                )
            }
        },
        text = {
            Column(
                modifier = Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                if (sortedChildren.isEmpty()) {
                    Text(
                        text = "Belum ada anak mergeInto di Workspace. Tarik dulu via Sync Pull Vercel di Tab Hub, atau pakai tombol '+ Anak Hub'.",
                        color = MagicColors.TextSecondary,
                        fontSize = 12.sp
                    )
                } else {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable { reFilterCategories = !reFilterCategories },
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Checkbox(
                            checked = reFilterCategories,
                            onCheckedChange = { reFilterCategories = it },
                            colors = CheckboxDefaults.colors(
                                checkedColor = MagicColors.AmberAccent,
                                checkmarkColor = Color.Black
                            )
                        )
                        Text(
                            text = "Auto-filter ulang kategori dari server baru (uncheck jika ingin pakai daftar kategori lama)",
                            color = MagicColors.TextSecondary,
                            fontSize = 11.sp
                        )
                    }

                    HorizontalDivider(color = MagicColors.BorderSubtle)

                    sortedChildren.forEach { (idx, entry) ->
                        val h = healthMap[entry.name]
                        val isDown = h != null && !h.isOnline
                        Surface(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable { onConfirmSwap(idx, entry.name, reFilterCategories) },
                            shape = RoundedCornerShape(10.dp),
                            color = MagicColors.CardDark,
                            border = BorderStroke(
                                1.dp,
                                if (isDown) MagicColors.DangerRed.copy(alpha = 0.65f) else MagicColors.BorderSubtle
                            )
                        ) {
                            Row(
                                modifier = Modifier.padding(10.dp),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = entry.name,
                                        color = MagicColors.TextPrimary,
                                        fontWeight = FontWeight.Bold,
                                        fontSize = 13.sp
                                    )
                                    Text(
                                        text = entry.url.removePrefix("http://").removePrefix("https://"),
                                        color = MagicColors.TextMuted,
                                        fontSize = 11.sp,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                                StatusPill(
                                    text = when {
                                        h == null -> "Tukar"
                                        h.isOnline -> "OK ${h.latencyMs}ms"
                                        else -> "OFFLINE"
                                    },
                                    accentColor = if (isDown) MagicColors.DangerRed else MagicColors.AmberAccent,
                                    backgroundColor = if (isDown) MagicColors.DangerSoft else MagicColors.AmberSoft
                                )
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {},
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text("Tutup", color = MagicColors.TextSecondary)
            }
        }
    )
}
