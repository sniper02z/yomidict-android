package com.yomidict.app.ui

import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.ArrowDownward
import androidx.compose.material.icons.filled.ArrowUpward
import androidx.compose.material.icons.filled.Bookmark
import androidx.compose.material.icons.filled.BookmarkBorder
import androidx.compose.material.icons.filled.Clear
import androidx.compose.material.icons.filled.CloudDownload
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.History
import androidx.compose.material.icons.filled.MenuBook
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Switch
import androidx.compose.material3.Tab
import androidx.compose.material3.TabRow
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.viewmodel.compose.viewModel
import com.yomidict.app.db.DictInfo
import com.yomidict.app.importer.DictCatalog
import com.yomidict.app.importer.DownloadableDict
import com.yomidict.app.render.HtmlRenderer

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val sharedText = if (intent?.action == Intent.ACTION_SEND) {
            intent.getStringExtra(Intent.EXTRA_TEXT)?.trim()
        } else null

        setContent {
            val dark = isSystemInDarkTheme()
            MaterialTheme(colorScheme = if (dark) darkColorScheme() else lightColorScheme()) {
                YomiDictApp(initialQuery = sharedText, darkMode = dark)
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun YomiDictApp(
    initialQuery: String?,
    darkMode: Boolean,
    vm: MainViewModel = viewModel()
) {
    val tab by vm.tab.collectAsState()
    val queryText by vm.queryText.collectAsState()
    val suggestions by vm.suggestions.collectAsState()
    val showSuggestions by vm.showSuggestions.collectAsState()
    val currentResult by vm.currentResult.collectAsState()
    val renderedHtml by vm.renderedHtml.collectAsState()
    val selectedTokenIndex by vm.selectedTokenIndex.collectAsState()
    val isSearching by vm.isSearching.collectAsState()
    val kanjiSheetHtml by vm.kanjiSheetHtml.collectAsState()
    val isBookmarked by vm.isBookmarked.collectAsState()
    val dictionaries by vm.dictionaries.collectAsState()
    val history by vm.history.collectAsState()
    val bookmarks by vm.bookmarks.collectAsState()
    val importProgress by vm.importProgress.collectAsState()
    val statusMessage by vm.statusMessage.collectAsState()

    val snackbarHostState = remember { SnackbarHostState() }
    val keyboard = LocalSoftwareKeyboardController.current
    var showDownloadDialog by remember { mutableStateOf(false) }

    val pickZipLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenMultipleDocuments()
    ) { uris ->
        if (uris.isNotEmpty()) vm.importDictionaries(uris)
    }

    LaunchedEffect(darkMode) {
        vm.setDarkMode(darkMode)
    }

    LaunchedEffect(initialQuery) {
        if (!initialQuery.isNullOrBlank()) {
            vm.search(initialQuery)
        }
    }

    LaunchedEffect(statusMessage) {
        statusMessage?.let {
            snackbarHostState.showSnackbar(it)
            vm.clearStatus()
        }
    }

    BackHandler(enabled = tab == AppTab.SEARCH && vm.canNavigateBack()) {
        vm.navigateBack()
    }

    Scaffold(
        snackbarHost = { SnackbarHost(snackbarHostState) },
        bottomBar = {
            NavigationBar {
                NavigationBarItem(
                    selected = tab == AppTab.SEARCH,
                    onClick = { vm.selectTab(AppTab.SEARCH) },
                    icon = { Icon(Icons.Default.Search, contentDescription = null) },
                    label = { Text("Поиск") }
                )
                NavigationBarItem(
                    selected = tab == AppTab.DICTIONARIES,
                    onClick = { vm.selectTab(AppTab.DICTIONARIES) },
                    icon = { Icon(Icons.Default.MenuBook, contentDescription = null) },
                    label = { Text("Словари (${dictionaries.size})") }
                )
                NavigationBarItem(
                    selected = tab == AppTab.HISTORY,
                    onClick = { vm.selectTab(AppTab.HISTORY) },
                    icon = { Icon(Icons.Default.History, contentDescription = null) },
                    label = { Text("История") }
                )
            }
        },
        floatingActionButton = {
            if (tab == AppTab.DICTIONARIES && importProgress == null) {
                FloatingActionButton(
                    onClick = { pickZipLauncher.launch(arrayOf("application/zip", "text/plain", "application/octet-stream", "*/*")) }
                ) {
                    Icon(Icons.Default.Add, contentDescription = "Добавить словарь")
                }
            }
        }
    ) { padding ->
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
        ) {
            when (tab) {
                AppTab.SEARCH -> {
                    Column(modifier = Modifier.fillMaxSize()) {
                        // Search bar row
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 10.dp, vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            if (vm.canNavigateBack()) {
                                IconButton(onClick = { vm.navigateBack() }) {
                                    Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Назад")
                                }
                            }
                            OutlinedTextField(
                                value = queryText,
                                onValueChange = { vm.onQueryChanged(it) },
                                modifier = Modifier.weight(1f),
                                singleLine = true,
                                placeholder = { Text("Поиск (日本語 / romaji / рус)...") },
                                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                                keyboardActions = KeyboardActions(
                                    onSearch = {
                                        keyboard?.hide()
                                        vm.search(queryText)
                                    }
                                ),
                                trailingIcon = {
                                    Row {
                                        if (queryText.isNotEmpty()) {
                                            IconButton(onClick = { vm.onQueryChanged("") }) {
                                                Icon(Icons.Default.Clear, contentDescription = "Очистить")
                                            }
                                        }
                                        IconButton(onClick = {
                                            keyboard?.hide()
                                            vm.search(queryText)
                                        }) {
                                            Icon(Icons.Default.Search, contentDescription = "Искать")
                                        }
                                    }
                                }
                            )
                            if (currentResult != null && currentResult!!.query.isNotEmpty()) {
                                IconButton(onClick = { vm.toggleBookmark() }) {
                                    Icon(
                                        if (isBookmarked) Icons.Default.Bookmark else Icons.Default.BookmarkBorder,
                                        contentDescription = "Закладка"
                                    )
                                }
                            }
                        }

                        if (isSearching) {
                            LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                        }

                        // Token ribbon when a multi-word sentence is analyzed (words + particles)
                        val tokens = currentResult?.sentenceTokens.orEmpty()
                        if (tokens.size >= 2 && !showSuggestions) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .horizontalScroll(rememberScrollState())
                                    .padding(horizontal = 10.dp, vertical = 2.dp),
                                horizontalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                FilterChip(
                                    selected = selectedTokenIndex == null,
                                    onClick = { vm.selectToken(null) },
                                    label = { Text("Всё предложение") }
                                )
                                tokens.forEachIndexed { idx, tok ->
                                    FilterChip(
                                        selected = selectedTokenIndex == idx,
                                        onClick = { vm.selectToken(idx) },
                                        label = { Text(tok.surface) }
                                    )
                                }
                            }
                        } else {
                            // Character offset fallback for single long strings
                            val qTrim = queryText.trim()
                            if (qTrim.length > 4 && !showSuggestions) {
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .horizontalScroll(rememberScrollState())
                                        .padding(horizontal = 10.dp, vertical = 2.dp),
                                    horizontalArrangement = Arrangement.spacedBy(4.dp)
                                ) {
                                    qTrim.forEachIndexed { idx, ch ->
                                        if (!ch.isWhitespace()) {
                                            AssistChip(
                                                onClick = { vm.search(qTrim.substring(idx)) },
                                                label = { Text(ch.toString()) }
                                            )
                                        }
                                    }
                                }
                            }
                        }

                        if (dictionaries.isEmpty()) {
                            Column(
                                modifier = Modifier
                                    .fillMaxSize()
                                    .padding(24.dp),
                                verticalArrangement = Arrangement.Center,
                                horizontalAlignment = Alignment.CenterHorizontally
                            ) {
                                Text(
                                    "Словари ещё не добавлены",
                                    style = MaterialTheme.typography.titleMedium,
                                    fontWeight = FontWeight.Bold
                                )
                                Spacer(Modifier.height(8.dp))
                                Text(
                                    "Импортируйте .zip-словари формата Yomitan (JMdict-RU, JMnedict-RU, KANJIDIC2-RU) или оригинальный warodai.txt.",
                                    style = MaterialTheme.typography.bodyMedium
                                )
                                Spacer(Modifier.height(16.dp))
                                Button(onClick = { showDownloadDialog = true }) {
                                    Icon(Icons.Default.CloudDownload, contentDescription = null)
                                    Spacer(Modifier.width(6.dp))
                                    Text("Скачать готовые словари")
                                }
                                Spacer(Modifier.height(10.dp))
                                OutlinedButton(onClick = {
                                    vm.selectTab(AppTab.DICTIONARIES)
                                    pickZipLauncher.launch(arrayOf("application/zip", "text/plain", "application/octet-stream", "*/*"))
                                }) {
                                    Icon(Icons.Default.Add, contentDescription = null)
                                    Spacer(Modifier.width(6.dp))
                                    Text("Импортировать с устройства")
                                }
                            }
                        } else if (showSuggestions && suggestions.isNotEmpty()) {
                            LazyColumn(modifier = Modifier.fillMaxSize()) {
                                items(suggestions) { item ->
                                    Column(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .clickable {
                                                keyboard?.hide()
                                                vm.search(item.expression)
                                            }
                                            .padding(horizontal = 16.dp, vertical = 10.dp)
                                    ) {
                                        Row(verticalAlignment = Alignment.CenterVertically) {
                                            Text(
                                                item.expression,
                                                style = MaterialTheme.typography.titleMedium,
                                                fontWeight = FontWeight.SemiBold
                                            )
                                            if (item.reading.isNotEmpty() && item.reading != item.expression) {
                                                Spacer(Modifier.width(8.dp))
                                                Text(
                                                    item.reading,
                                                    style = MaterialTheme.typography.bodyMedium,
                                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                                )
                                            }
                                        }
                                        if (item.preview.isNotEmpty()) {
                                            Text(
                                                item.preview,
                                                style = MaterialTheme.typography.bodySmall,
                                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis
                                            )
                                        }
                                    }
                                    HorizontalDivider()
                                }
                            }
                        } else {
                            val emptyHtml = remember(darkMode) {
                                HtmlRenderer.renderLookup(
                                    com.yomidict.app.search.LookupResult("", emptyList(), emptyList(), emptyMap()),
                                    darkMode
                                )
                            }
                            val html = renderedHtml ?: emptyHtml
                            DictWebView(
                                html = html,
                                modifier = Modifier.fillMaxSize(),
                                onQueryClick = { q -> vm.search(q) },
                                onKanjiClick = { ch -> vm.openKanji(ch, darkMode) }
                            )
                        }
                    }
                }

                AppTab.DICTIONARIES -> {
                    DictionariesScreen(
                        dictionaries = dictionaries,
                        importProgress = importProgress,
                        onOpenCatalog = { showDownloadDialog = true },
                        onToggle = { vm.toggleDictionary(it) },
                        onMoveUp = { idx -> vm.moveDictionary(idx, -1) },
                        onMoveDown = { idx -> vm.moveDictionary(idx, 1) },
                        onDelete = { vm.deleteDictionary(it) }
                    )
                }

                AppTab.HISTORY -> {
                    HistoryScreen(
                        history = history,
                        bookmarks = bookmarks,
                        onSelect = { vm.search(it) },
                        onClearHistory = { vm.clearHistory() }
                    )
                }
            }
        }
    }

    if (showDownloadDialog) {
        DownloadCatalogDialog(
            installedTitles = dictionaries.map { it.title }.toSet(),
            onDismiss = { showDownloadDialog = false },
            onDownload = { selected ->
                showDownloadDialog = false
                vm.selectTab(AppTab.DICTIONARIES)
                vm.downloadAndImport(selected)
            }
        )
    }

    if (kanjiSheetHtml != null) {
        ModalBottomSheet(onDismissRequest = { vm.closeKanjiSheet() }) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(420.dp)
            ) {
                DictWebView(
                    html = kanjiSheetHtml!!,
                    modifier = Modifier.fillMaxSize(),
                    onQueryClick = { q ->
                        vm.closeKanjiSheet()
                        vm.search(q)
                    },
                    onKanjiClick = { ch -> vm.openKanji(ch, darkMode) }
                )
            }
        }
    }
}

@Composable
private fun DownloadCatalogDialog(
    installedTitles: Set<String>,
    onDismiss: () -> Unit,
    onDownload: (List<DownloadableDict>) -> Unit
) {
    val checked = remember {
        mutableStateMapOf<String, Boolean>().apply {
            for (d in DictCatalog.BUILTIN) {
                val installed = d.matchTitle in installedTitles
                put(d.id, !installed && d.id != "jmnedict_ru")
            }
        }
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Скачать словари") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    "Словари загрузятся напрямую из релиза GitHub и автоматически добавятся в базу:",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                for (item in DictCatalog.BUILTIN) {
                    val installed = item.matchTitle in installedTitles
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable { checked[item.id] = !(checked[item.id] ?: false) }
                            .padding(vertical = 4.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Checkbox(
                            checked = checked[item.id] ?: false,
                            onCheckedChange = { checked[item.id] = it }
                        )
                        Column(modifier = Modifier.weight(1f)) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Text(item.title, fontWeight = FontWeight.Bold)
                                Spacer(Modifier.width(6.dp))
                                Text(
                                    item.sizeLabel,
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                                if (installed) {
                                    Spacer(Modifier.width(6.dp))
                                    Text(
                                        "установлен",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.primary
                                    )
                                }
                            }
                            Text(
                                item.subtitle,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                }
            }
        },
        confirmButton = {
            val selected = DictCatalog.BUILTIN.filter { checked[it.id] == true }
            Button(
                onClick = { onDownload(selected) },
                enabled = selected.isNotEmpty()
            ) {
                Text("Скачать (${selected.size})")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("Отмена") }
        }
    )
}

@Composable
private fun DictionariesScreen(
    dictionaries: List<DictInfo>,
    importProgress: com.yomidict.app.importer.ImportProgress?,
    onOpenCatalog: () -> Unit,
    onToggle: (DictInfo) -> Unit,
    onMoveUp: (Int) -> Unit,
    onMoveDown: (Int) -> Unit,
    onDelete: (DictInfo) -> Unit
) {
    var pendingDelete by remember { mutableStateOf<DictInfo?>(null) }

    Column(modifier = Modifier.fillMaxSize()) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                "Словари",
                style = MaterialTheme.typography.titleLarge,
                fontWeight = FontWeight.Bold,
                modifier = Modifier.weight(1f)
            )
            if (importProgress == null) {
                OutlinedButton(onClick = onOpenCatalog) {
                    Icon(Icons.Default.CloudDownload, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(6.dp))
                    Text("Скачать")
                }
            }
        }

        if (importProgress != null) {
            Card(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 8.dp),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.secondaryContainer)
            ) {
                Column(modifier = Modifier.padding(14.dp)) {
                    Text(
                        importProgress.dictTitle,
                        fontWeight = FontWeight.Bold
                    )
                    val detail = importProgress.statusText
                        ?: "${importProgress.fileName} — терминов: ${importProgress.termsImported}, кандзи: ${importProgress.kanjiImported}"
                    Text(detail, style = MaterialTheme.typography.bodySmall)
                    Spacer(Modifier.height(8.dp))
                    val frac = importProgress.downloadFraction
                    if (frac != null) {
                        LinearProgressIndicator(progress = { frac }, modifier = Modifier.fillMaxWidth())
                    } else {
                        LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                    }
                }
            }
        }

        if (dictionaries.isEmpty() && importProgress == null) {
            Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                Text("Нажмите «Скачать» или «+» чтобы добавить словарь")
            }
        } else {
            LazyColumn(
                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 4.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                itemsIndexed(dictionaries, key = { _, d -> d.id }) { idx, dict ->
                    Card(modifier = Modifier.fillMaxWidth()) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(12.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(dict.title, fontWeight = FontWeight.Bold)
                                val stats = buildList {
                                    if (dict.termCount > 0) add("слов: ${dict.termCount}")
                                    if (dict.kanjiCount > 0) add("кандзи: ${dict.kanjiCount}")
                                    if (dict.hasMeta) add("частотность/акцент")
                                }.joinToString(" • ")
                                if (stats.isNotEmpty()) {
                                    Text(
                                        stats,
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                                if (dict.revision.isNotEmpty()) {
                                    Text(
                                        dict.revision,
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                            }
                            IconButton(
                                onClick = { onMoveUp(idx) },
                                enabled = idx > 0
                            ) {
                                Icon(Icons.Default.ArrowUpward, contentDescription = "Выше", modifier = Modifier.size(20.dp))
                            }
                            IconButton(
                                onClick = { onMoveDown(idx) },
                                enabled = idx < dictionaries.lastIndex
                            ) {
                                Icon(Icons.Default.ArrowDownward, contentDescription = "Ниже", modifier = Modifier.size(20.dp))
                            }
                            Switch(checked = dict.enabled, onCheckedChange = { onToggle(dict) })
                            IconButton(onClick = { pendingDelete = dict }) {
                                Icon(Icons.Default.Delete, contentDescription = "Удалить")
                            }
                        }
                    }
                }
                item { Spacer(Modifier.height(72.dp)) }
            }
        }
    }

    pendingDelete?.let { d ->
        AlertDialog(
            onDismissRequest = { pendingDelete = null },
            title = { Text("Удалить словарь?") },
            text = { Text("Удалить «${d.title}» из базы приложения?") },
            confirmButton = {
                TextButton(onClick = {
                    onDelete(d)
                    pendingDelete = null
                }) { Text("Удалить") }
            },
            dismissButton = {
                TextButton(onClick = { pendingDelete = null }) { Text("Отмена") }
            }
        )
    }
}

@Composable
private fun HistoryScreen(
    history: List<String>,
    bookmarks: List<String>,
    onSelect: (String) -> Unit,
    onClearHistory: () -> Unit
) {
    var subTab by remember { mutableIntStateOf(0) }
    Column(modifier = Modifier.fillMaxSize()) {
        TabRow(selectedTabIndex = subTab) {
            Tab(selected = subTab == 0, onClick = { subTab = 0 }, text = { Text("История (${history.size})") })
            Tab(selected = subTab == 1, onClick = { subTab = 1 }, text = { Text("Закладки (${bookmarks.size})") })
        }
        val list = if (subTab == 0) history else bookmarks
        if (subTab == 0 && history.isNotEmpty()) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp, vertical = 4.dp),
                horizontalArrangement = Arrangement.End
            ) {
                TextButton(onClick = onClearHistory) { Text("Очистить историю") }
            }
        }
        if (list.isEmpty()) {
            Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                Text(if (subTab == 0) "История пуста" else "Закладок пока нет")
            }
        } else {
            LazyColumn(modifier = Modifier.fillMaxSize()) {
                items(list) { q ->
                    Text(
                        q,
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable { onSelect(q) }
                            .padding(horizontal = 16.dp, vertical = 14.dp),
                        style = MaterialTheme.typography.bodyLarge
                    )
                    HorizontalDivider()
                }
            }
        }
    }
}
