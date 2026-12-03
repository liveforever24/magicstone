package com.ylowstone.magicstone.feature.hub

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Clear
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Done
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CheckboxDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Tab
import androidx.compose.material3.TabRow
import androidx.compose.material3.TabRowDefaults
import androidx.compose.material3.TabRowDefaults.tabIndicatorOffset
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.ylowstone.magicstone.core.engine.CategoryFilterDecision
import com.ylowstone.magicstone.core.engine.CategoryFilterEngine
import com.ylowstone.magicstone.core.engine.FilterBadge
import com.ylowstone.magicstone.core.model.MediaKind
import com.ylowstone.magicstone.core.model.PlaylistEntry
import com.ylowstone.magicstone.core.model.XtreamCategory
import com.ylowstone.magicstone.core.network.XtreamHubClient
import com.ylowstone.magicstone.core.ui.GeminiWaveDotsLoader
import com.ylowstone.magicstone.core.ui.MagicColors
import com.ylowstone.magicstone.core.ui.StatusPill
import kotlinx.coroutines.launch

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun CategoryFilterScreen(
    slot: PlaylistEntry,
    defaultUserAgent: String,
    onSave: (PlaylistEntry) -> Unit,
    onClose: () -> Unit
) {
    val scope = rememberCoroutineScope()
    val snackbarHostState = remember { SnackbarHostState() }

    var activeKind by remember { mutableStateOf(MediaKind.LIVE) }
    var searchQuery by remember { mutableStateOf("") }
    var includeAdult by remember { mutableStateOf(true) }
    var strictVodTagOnly by remember { mutableStateOf(false) }
    var onlyShowSelected by remember { mutableStateOf(false) }
    var showMappingDialog by remember { mutableStateOf(false) }

    val selectedMap = remember(slot) {
        mutableStateMapOf(
            MediaKind.LIVE to slot.liveCategories.filter { it != PlaylistEntry.NONE_MARKER }.toSet(),
            MediaKind.VOD to slot.movieCategories.filter { it != PlaylistEntry.NONE_MARKER }.toSet(),
            MediaKind.SERIES to slot.seriesCategories.filter { it != PlaylistEntry.NONE_MARKER }.toSet()
        )
    }

    val serverCategoriesMap = remember {
        mutableStateMapOf<MediaKind, List<XtreamCategory>>()
    }
    var isFetchingServer by remember { mutableStateOf(false) }

    var inspectingCategory by remember { mutableStateOf<XtreamCategory?>(null) }
    var sampleTitles by remember { mutableStateOf<List<String>>(emptyList()) }
    var isFetchingSamples by remember { mutableStateOf(false) }

    val activeSelected = selectedMap[activeKind] ?: emptySet()
    val serverCats = serverCategoriesMap[activeKind] ?: emptyList()

    val combinedCategories: List<XtreamCategory> = remember(serverCats, activeSelected) {
        val byName = LinkedHashMap<String, XtreamCategory>()
        serverCats.forEach { byName[it.name] = it }
        activeSelected.forEach { name ->
            if (name !in byName) byName[name] = XtreamCategory(id = "", name = name)
        }
        byName.values.toList()
    }

    val evaluatedItems: List<Pair<XtreamCategory, CategoryFilterDecision>> = remember(
        combinedCategories,
        activeKind,
        includeAdult,
        strictVodTagOnly,
        searchQuery,
        onlyShowSelected,
        activeSelected
    ) {
        val q = searchQuery.trim()
        combinedCategories
            .filter { cat ->
                val matchesSearch = q.isEmpty() || cat.name.contains(q, ignoreCase = true)
                val matchesToggle = !onlyShowSelected || cat.name in activeSelected
                matchesSearch && matchesToggle
            }
            .map { cat ->
                cat to CategoryFilterEngine.evaluate(
                    kind = activeKind,
                    name = cat.name,
                    includeAdult = includeAdult,
                    strictVodTagOnly = strictVodTagOnly
                )
            }
    }

    fun fetchCategoriesFor(kind: MediaKind) {
        if (isFetchingServer) return
        isFetchingServer = true
        scope.launch {
            val res = XtreamHubClient.fetchCategories(slot, kind, defaultUserAgent)
            res.onSuccess { list ->
                serverCategoriesMap[kind] = list
                snackbarHostState.showSnackbar("Berhasil tarik ${list.size} kategori ${kind.label} dari server")
            }.onFailure { err ->
                snackbarHostState.showSnackbar("Gagal tarik ${kind.label}: ${err.message}")
            }
            isFetchingServer = false
        }
    }

    fun applyAutoFilter() {
        if (combinedCategories.isEmpty()) {
            scope.launch {
                snackbarHostState.showSnackbar("Tarik kategori dari server dulu biar preset bisa menyaring.")
            }
            return
        }
        val matched = combinedCategories
            .filter { cat ->
                CategoryFilterEngine.evaluate(
                    kind = activeKind,
                    name = cat.name,
                    includeAdult = includeAdult,
                    strictVodTagOnly = strictVodTagOnly
                ).matched
            }
            .map { it.name }
            .toSet()

        selectedMap[activeKind] = matched
        val blockedCount = combinedCategories.size - matched.size
        scope.launch {
            snackbarHostState.showSnackbar(
                "Preset ${activeKind.label}: ${matched.size} lolos, $blockedCount diblokir (anti-region luar)"
            )
        }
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
                                text = "Filter: ${slot.name}",
                                fontWeight = FontWeight.Bold,
                                fontSize = 17.sp,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            Text(
                                text = "Live ${selectedMap[MediaKind.LIVE]?.size ?: 0} • VOD ${selectedMap[MediaKind.VOD]?.size ?: 0} • Seri ${selectedMap[MediaKind.SERIES]?.size ?: 0}",
                                color = MagicColors.AmberAccent,
                                fontSize = 11.sp
                            )
                        }
                    },
                    actions = {
                        IconButton(onClick = { showMappingDialog = true }) {
                            Icon(
                                imageVector = Icons.Rounded.Info,
                                contentDescription = "Lihat Mapping Filter",
                                tint = MagicColors.SkyInfo
                            )
                        }
                        IconButton(onClick = onClose) {
                            Icon(
                                imageVector = Icons.Rounded.Close,
                                contentDescription = "Tutup",
                                tint = MagicColors.TextSecondary
                            )
                        }
                    }
                )

                TabRow(
                    selectedTabIndex = MediaKind.entries.indexOf(activeKind),
                    containerColor = MagicColors.AmoledBlack,
                    contentColor = MagicColors.AmberAccent,
                    indicator = { tabPositions ->
                        TabRowDefaults.SecondaryIndicator(
                            modifier = Modifier.tabIndicatorOffset(tabPositions[MediaKind.entries.indexOf(activeKind)]),
                            color = MagicColors.AmberAccent
                        )
                    }
                ) {
                    MediaKind.entries.forEach { kind ->
                        val count = selectedMap[kind]?.size ?: 0
                        Tab(
                            selected = activeKind == kind,
                            onClick = { activeKind = kind },
                            text = {
                                Text(
                                    text = "${kind.label} ($count)",
                                    fontSize = 12.sp,
                                    fontWeight = if (activeKind == kind) FontWeight.Bold else FontWeight.Normal,
                                    color = if (activeKind == kind) MagicColors.AmberAccent else MagicColors.TextSecondary
                                )
                            }
                        )
                    }
                }
            }
        },
        bottomBar = {
            Surface(
                color = MagicColors.CardDark,
                border = BorderStroke(0.8.dp, MagicColors.BorderSubtle)
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 10.dp),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "${activeSelected.size} dipilih (${activeKind.label})",
                            color = MagicColors.TextPrimary,
                            fontWeight = FontWeight.Bold,
                            fontSize = 13.sp
                        )
                        Text(
                            text = if (activeSelected.isEmpty()) "Akan ditulis [\"__NONE__\"]" else "Siap masuk Staging Draft",
                            color = MagicColors.TextMuted,
                            fontSize = 11.sp
                        )
                    }

                    Button(
                        onClick = {
                            val updated = slot
                                .withCategories(MediaKind.LIVE, (selectedMap[MediaKind.LIVE] ?: emptySet()).toList())
                                .withCategories(MediaKind.VOD, (selectedMap[MediaKind.VOD] ?: emptySet()).toList())
                                .withCategories(MediaKind.SERIES, (selectedMap[MediaKind.SERIES] ?: emptySet()).toList())
                            onSave(updated)
                        },
                        shape = RoundedCornerShape(12.dp),
                        colors = ButtonDefaults.buttonColors(
                            containerColor = MagicColors.AmberAccent,
                            contentColor = Color.Black
                        )
                    ) {
                        Icon(imageVector = Icons.Rounded.Done, contentDescription = null)
                        Spacer(modifier = Modifier.width(6.dp))
                        Text("Simpan Draft", fontWeight = FontWeight.Bold)
                    }
                }
            }
        }
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .padding(horizontal = 14.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                OutlinedButton(
                    onClick = { fetchCategoriesFor(activeKind) },
                    enabled = !isFetchingServer,
                    shape = RoundedCornerShape(12.dp),
                    modifier = Modifier.weight(1f)
                ) {
                    if (isFetchingServer) {
                        GeminiWaveDotsLoader(dotSize = 6.dp)
                    } else {
                        Icon(
                            imageVector = Icons.Rounded.Refresh,
                            contentDescription = null,
                            tint = MagicColors.SkyInfo
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                        Text(
                            text = if (serverCats.isEmpty()) "Tarik Server" else "Refresh (${serverCats.size})",
                            color = MagicColors.TextPrimary,
                            fontSize = 12.sp,
                            maxLines = 1
                        )
                    }
                }

                Button(
                    onClick = { applyAutoFilter() },
                    shape = RoundedCornerShape(12.dp),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = MagicColors.AmberAccent,
                        contentColor = Color.Black
                    ),
                    modifier = Modifier.weight(1.45f)
                ) {
                    Icon(imageVector = Icons.Rounded.Check, contentDescription = null)
                    Spacer(modifier = Modifier.width(6.dp))
                    Text(
                        text = if (activeKind == MediaKind.LIVE) {
                            "Filter 1: Live EN/4 Negara"
                        } else {
                            "Filter 2: VOD/Seri Ketat"
                        },
                        fontWeight = FontWeight.Bold,
                        fontSize = 12.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }

            OutlinedTextField(
                value = searchQuery,
                onValueChange = { searchQuery = it },
                modifier = Modifier.fillMaxWidth(),
                singleLine = true,
                placeholder = { Text("Cari cepat kategori ${activeKind.label}...", color = MagicColors.TextMuted, fontSize = 13.sp) },
                leadingIcon = { Icon(Icons.Rounded.Search, contentDescription = null, tint = MagicColors.TextSecondary) },
                trailingIcon = {
                    if (searchQuery.isNotEmpty()) {
                        IconButton(onClick = { searchQuery = "" }) {
                            Icon(Icons.Rounded.Clear, contentDescription = "Hapus", tint = MagicColors.TextSecondary)
                        }
                    }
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
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                FilterChip(
                    selected = includeAdult,
                    onClick = { includeAdult = !includeAdult },
                    label = { Text(if (includeAdult) "Adult: TARIK" else "Adult: SKIP", fontSize = 11.sp) },
                    colors = FilterChipDefaults.filterChipColors(
                        selectedContainerColor = MagicColors.DangerSoft,
                        selectedLabelColor = MagicColors.DangerRed
                    )
                )

                if (activeKind != MediaKind.LIVE) {
                    FilterChip(
                        selected = strictVodTagOnly,
                        onClick = { strictVodTagOnly = !strictVodTagOnly },
                        label = { Text(if (strictVodTagOnly) "Mode: Wajib Tag" else "Mode: 4 Negara+EN", fontSize = 11.sp) },
                        colors = FilterChipDefaults.filterChipColors(
                            selectedContainerColor = MagicColors.AmberSoft,
                            selectedLabelColor = MagicColors.AmberAccent
                        )
                    )
                }

                FilterChip(
                    selected = onlyShowSelected,
                    onClick = { onlyShowSelected = !onlyShowSelected },
                    label = { Text("Tercentang Saja", fontSize = 11.sp) },
                    colors = FilterChipDefaults.filterChipColors(
                        selectedContainerColor = MagicColors.EmeraldSoft,
                        selectedLabelColor = MagicColors.EmeraldOk
                    )
                )

                FilterChip(
                    selected = false,
                    onClick = {
                        val adultOnly = combinedCategories
                            .filter { CategoryFilterEngine.isAdultText(it.name) }
                            .map { it.name }
                            .toSet()
                        selectedMap[activeKind] = adultOnly
                    },
                    label = { Text("Adult Saja", fontSize = 11.sp, color = MagicColors.DangerRed) }
                )

                FilterChip(
                    selected = false,
                    onClick = {
                        selectedMap[activeKind] = combinedCategories.map { it.name }.toSet()
                    },
                    label = { Text("Pilih Semua", fontSize = 11.sp, color = MagicColors.TextPrimary) }
                )

                FilterChip(
                    selected = false,
                    onClick = { selectedMap[activeKind] = emptySet() },
                    label = { Text("Kosongkan (__NONE__)", fontSize = 11.sp, color = MagicColors.TextSecondary) }
                )
            }

            if (evaluatedItems.isEmpty()) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(vertical = 32.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Text(
                        text = if (combinedCategories.isEmpty()) {
                            "Belum ada daftar kategori ${activeKind.label}."
                        } else {
                            "Tidak ada kategori yang cocok dengan pencarian."
                        },
                        color = MagicColors.TextSecondary,
                        fontSize = 13.sp
                    )
                    if (combinedCategories.isEmpty()) {
                        Text(
                            text = "Tap tombol 'Tarik Server' di atas untuk memuat kategori asli Xtream.",
                            color = MagicColors.TextMuted,
                            fontSize = 12.sp
                        )
                    }
                }
            } else {
                LazyColumn(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    items(evaluatedItems, key = { it.first.name }) { (cat, decision) ->
                        val checked = cat.name in activeSelected
                        CategoryCheckRow(
                            category = cat,
                            decision = decision,
                            checked = checked,
                            canInspectTitles = cat.id.isNotBlank() && activeKind != MediaKind.LIVE,
                            onToggle = {
                                val next = activeSelected.toMutableSet()
                                if (checked) next.remove(cat.name) else next.add(cat.name)
                                selectedMap[activeKind] = next
                            },
                            onInspectTitles = {
                                inspectingCategory = cat
                                sampleTitles = emptyList()
                                isFetchingSamples = true
                                scope.launch {
                                    val res = XtreamHubClient.fetchSampleTitles(
                                        slot = slot,
                                        kind = activeKind,
                                        categoryId = cat.id,
                                        defaultUa = defaultUserAgent
                                    )
                                    sampleTitles = res.getOrDefault(emptyList())
                                    isFetchingSamples = false
                                }
                            }
                        )
                    }
                }
            }
        }
    }

    if (showMappingDialog) {
        AlertDialog(
            onDismissRequest = { showMappingDialog = false },
            containerColor = MagicColors.CardElevated,
            title = {
                Text(
                    text = "Mapping 2 Filter Pemecah",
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
                    MappingBlock(
                        title = "1. Region Wajib Lolos (4 Negara)",
                        body = CategoryFilterEngine.ALLOWED_REGIONS_DISPLAY.joinToString("\n")
                    )
                    MappingBlock(
                        title = "2. Filter Live TV - Broadcaster Populer EN",
                        body = CategoryFilterEngine.LIVE_EN_BROADCASTERS.joinToString(", ")
                    )
                    MappingBlock(
                        title = "3. Filter VOD & Seri - Katalog EN/ID",
                        body = CategoryFilterEngine.VOD_SERIES_EN_CATALOG_KEYWORDS.joinToString(", ")
                    )
                    MappingBlock(
                        title = "4. Pengecualian ADULT (Tarik Semua)",
                        body = CategoryFilterEngine.ADULT_KEYWORDS.joinToString(", ")
                    )
                    MappingBlock(
                        title = "5. Anti-Region Asing (Blokir Total)",
                        body = "Total ${CategoryFilterEngine.FOREIGN_REGION_TOKENS.size} token negara/bahasa asing (DE, GE, FR, ES, IT, NL, PT, BR, RU, PL, TR, AR, IN/Hindi/Tamil, KR, JP/Anime, CN, TH, VN, PH, LATAM, CA, AU, NZ, SG, Africa, Ex-YU, Nordic, dll.)"
                    )
                }
            },
            confirmButton = {
                TextButton(onClick = { showMappingDialog = false }) {
                    Text("Tutup", color = MagicColors.AmberAccent, fontWeight = FontWeight.Bold)
                }
            }
        )
    }

    inspectingCategory?.let { cat ->
        val catIsAdult = CategoryFilterEngine.isAdultText(cat.name)
        AlertDialog(
            onDismissRequest = { inspectingCategory = null },
            containerColor = MagicColors.CardElevated,
            title = {
                Column {
                    Text(
                        text = "Cek Isian: ${cat.name}",
                        color = MagicColors.TextPrimary,
                        fontWeight = FontWeight.Bold,
                        fontSize = 15.sp
                    )
                    Text(
                        text = "Verifikasi bahasa judul (EN/US/ID vs Asing)",
                        color = MagicColors.TextMuted,
                        fontSize = 11.sp
                    )
                }
            },
            text = {
                if (isFetchingSamples) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(vertical = 16.dp),
                        horizontalArrangement = Arrangement.Center
                    ) {
                        GeminiWaveDotsLoader()
                    }
                } else if (sampleTitles.isEmpty()) {
                    Text("Tidak ada sampel judul dari server.", color = MagicColors.TextSecondary, fontSize = 13.sp)
                } else {
                    Column(
                        modifier = Modifier.verticalScroll(rememberScrollState()),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        val passed = sampleTitles.count { CategoryFilterEngine.isAllowedVodOrSeriesTitle(it, catIsAdult) }
                        Text(
                            text = "Lolos EN/US/ID/Adult: $passed dari ${sampleTitles.size} sampel",
                            color = if (passed >= sampleTitles.size / 2) MagicColors.EmeraldOk else MagicColors.DangerRed,
                            fontWeight = FontWeight.Bold,
                            fontSize = 12.sp
                        )
                        HorizontalDivider(color = MagicColors.BorderSubtle)
                        sampleTitles.forEach { title ->
                            val ok = CategoryFilterEngine.isAllowedVodOrSeriesTitle(title, catIsAdult)
                            Text(
                                text = "${if (ok) "OK" else "ASING"} • $title",
                                color = if (ok) MagicColors.TextPrimary else MagicColors.DangerRed,
                                fontSize = 12.sp
                            )
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { inspectingCategory = null }) {
                    Text("Tutup", color = MagicColors.AmberAccent)
                }
            }
        )
    }
}

@Composable
private fun MappingBlock(title: String, body: String) {
    Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
        Text(text = title, color = MagicColors.AmberAccent, fontWeight = FontWeight.Bold, fontSize = 12.sp)
        Text(text = body, color = MagicColors.TextSecondary, fontSize = 11.sp, lineHeight = 16.sp)
    }
}

@Composable
private fun CategoryCheckRow(
    category: XtreamCategory,
    decision: CategoryFilterDecision,
    checked: Boolean,
    canInspectTitles: Boolean,
    onToggle: () -> Unit,
    onInspectTitles: () -> Unit
) {
    val (badgeColor, badgeBg) = when (decision.badge) {
        FilterBadge.ADULT -> MagicColors.DangerRed to MagicColors.DangerSoft
        FilterBadge.TARGET_REGION, FilterBadge.LANG_EN_ID -> MagicColors.EmeraldOk to MagicColors.EmeraldSoft
        FilterBadge.BROADCASTER_EN, FilterBadge.EN_CATALOG -> MagicColors.SkyInfo to Color(0x2638BDF8)
        FilterBadge.BLOCKED_FOREIGN -> MagicColors.DangerRed to Color(0x1AEF4444)
        FilterBadge.UNMATCHED -> MagicColors.TextMuted to Color(0x1F6B7280)
    }

    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onToggle),
        shape = RoundedCornerShape(12.dp),
        color = if (checked) MagicColors.CardElevated else MagicColors.CardDark,
        border = BorderStroke(
            width = 1.dp,
            color = if (checked) MagicColors.AmberAccent.copy(alpha = 0.5f) else MagicColors.BorderSubtle
        )
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 10.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Checkbox(
                checked = checked,
                onCheckedChange = { onToggle() },
                colors = CheckboxDefaults.colors(
                    checkedColor = MagicColors.AmberAccent,
                    checkmarkColor = Color.Black,
                    uncheckedColor = MagicColors.TextMuted
                )
            )
            Spacer(modifier = Modifier.width(4.dp))
            Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                Text(
                    text = category.name,
                    color = if (checked) MagicColors.TextPrimary else MagicColors.TextSecondary,
                    fontWeight = if (checked) FontWeight.SemiBold else FontWeight.Normal,
                    fontSize = 13.sp,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
                Row(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    StatusPill(
                        text = decision.badge.label,
                        accentColor = badgeColor,
                        backgroundColor = badgeBg
                    )
                    Text(
                        text = decision.reason,
                        color = MagicColors.TextMuted,
                        fontSize = 10.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
            if (canInspectTitles) {
                TextButton(onClick = onInspectTitles) {
                    Text("Cek Isi", color = MagicColors.SkyInfo, fontSize = 11.sp)
                }
            }
        }
    }
}
