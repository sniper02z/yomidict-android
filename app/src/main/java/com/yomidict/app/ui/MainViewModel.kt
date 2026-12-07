package com.yomidict.app.ui

import android.app.Application
import android.net.Uri
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.yomidict.app.db.DictDbHelper
import com.yomidict.app.db.DictInfo
import com.yomidict.app.db.SuggestionItem
import com.yomidict.app.importer.DictCatalog
import com.yomidict.app.importer.DownloadableDict
import com.yomidict.app.importer.ImportProgress
import com.yomidict.app.importer.YomitanImporter
import com.yomidict.app.render.HtmlRenderer
import com.yomidict.app.search.LookupEngine
import com.yomidict.app.search.LookupResult
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

enum class AppTab { SEARCH, DICTIONARIES, HISTORY }

class MainViewModel(app: Application) : AndroidViewModel(app) {

    private val db = DictDbHelper.getInstance(app)
    private val engine = LookupEngine(db)
    private val importer = YomitanImporter(app, db)

    private val _tab = MutableStateFlow(AppTab.SEARCH)
    val tab: StateFlow<AppTab> = _tab.asStateFlow()

    private val _queryText = MutableStateFlow("")
    val queryText: StateFlow<String> = _queryText.asStateFlow()

    private val _suggestions = MutableStateFlow<List<SuggestionItem>>(emptyList())
    val suggestions: StateFlow<List<SuggestionItem>> = _suggestions.asStateFlow()

    private val _showSuggestions = MutableStateFlow(false)
    val showSuggestions: StateFlow<Boolean> = _showSuggestions.asStateFlow()

    private val _currentResult = MutableStateFlow<LookupResult?>(null)
    val currentResult: StateFlow<LookupResult?> = _currentResult.asStateFlow()

    private val _renderedHtml = MutableStateFlow<String?>(null)
    val renderedHtml: StateFlow<String?> = _renderedHtml.asStateFlow()

    private val _selectedTokenIndex = MutableStateFlow<Int?>(null)
    val selectedTokenIndex: StateFlow<Int?> = _selectedTokenIndex.asStateFlow()

    private val _isSearching = MutableStateFlow(false)
    val isSearching: StateFlow<Boolean> = _isSearching.asStateFlow()

    private var lastDarkMode: Boolean = false

    private val _kanjiSheetHtml = MutableStateFlow<String?>(null)
    val kanjiSheetHtml: StateFlow<String?> = _kanjiSheetHtml.asStateFlow()

    private val _isBookmarked = MutableStateFlow(false)
    val isBookmarked: StateFlow<Boolean> = _isBookmarked.asStateFlow()

    private val _dictionaries = MutableStateFlow<List<DictInfo>>(emptyList())
    val dictionaries: StateFlow<List<DictInfo>> = _dictionaries.asStateFlow()

    private val _history = MutableStateFlow<List<String>>(emptyList())
    val history: StateFlow<List<String>> = _history.asStateFlow()

    private val _bookmarks = MutableStateFlow<List<String>>(emptyList())
    val bookmarks: StateFlow<List<String>> = _bookmarks.asStateFlow()

    private val _importProgress = MutableStateFlow<ImportProgress?>(null)
    val importProgress: StateFlow<ImportProgress?> = _importProgress.asStateFlow()

    private val _statusMessage = MutableStateFlow<String?>(null)
    val statusMessage: StateFlow<String?> = _statusMessage.asStateFlow()

    private val navStack = ArrayDeque<String>()
    private var suggestJob: Job? = null
    private var lookupJob: Job? = null

    init {
        refreshAll()
    }

    fun selectTab(t: AppTab) {
        _tab.value = t
        if (t == AppTab.HISTORY) refreshHistoryAndBookmarks()
        if (t == AppTab.DICTIONARIES) refreshDictionaries()
    }

    fun clearStatus() {
        _statusMessage.value = null
    }

    fun closeKanjiSheet() {
        _kanjiSheetHtml.value = null
    }

    fun onQueryChanged(newText: String) {
        _queryText.value = newText
        suggestJob?.cancel()
        if (newText.isBlank()) {
            _suggestions.value = emptyList()
            _showSuggestions.value = false
            return
        }
        suggestJob = viewModelScope.launch {
            delay(140)
            val list = withContext(Dispatchers.IO) { engine.suggest(newText) }
            _suggestions.value = list
            _showSuggestions.value = list.isNotEmpty()
        }
    }

    fun setDarkMode(dark: Boolean) {
        if (lastDarkMode != dark) {
            lastDarkMode = dark
            val cur = _currentResult.value
            if (cur != null) {
                viewModelScope.launch {
                    _renderedHtml.value = withContext(Dispatchers.Default) {
                        HtmlRenderer.renderLookup(cur, dark, selectedTokenIndex = _selectedTokenIndex.value)
                    }
                }
            }
        }
    }

    fun selectToken(index: Int?) {
        val cur = _currentResult.value ?: return
        _selectedTokenIndex.value = index
        viewModelScope.launch {
            _renderedHtml.value = withContext(Dispatchers.Default) {
                HtmlRenderer.renderLookup(cur, lastDarkMode, selectedTokenIndex = index)
            }
        }
    }

    fun search(query: String, pushToStack: Boolean = true) {
        val q = query.trim()
        if (q.isEmpty()) return
        val prev = _currentResult.value?.query
        if (pushToStack && !prev.isNullOrEmpty() && prev != q) {
            navStack.addLast(prev)
            if (navStack.size > 50) navStack.removeFirst()
        }
        _queryText.value = q
        _showSuggestions.value = false
        _selectedTokenIndex.value = null
        _tab.value = AppTab.SEARCH

        lookupJob?.cancel()
        lookupJob = viewModelScope.launch {
            _isSearching.value = true
            try {
                val res = withContext(Dispatchers.IO) {
                    db.addHistory(q)
                    engine.lookup(q)
                }
                val html = withContext(Dispatchers.Default) {
                    HtmlRenderer.renderLookup(res, lastDarkMode, selectedTokenIndex = null)
                }
                _currentResult.value = res
                _renderedHtml.value = html
                _isBookmarked.value = withContext(Dispatchers.IO) { db.isBookmarked(q) }
                refreshHistoryAndBookmarks()
            } finally {
                _isSearching.value = false
            }
        }
    }

    fun canNavigateBack(): Boolean = navStack.isNotEmpty()

    fun navigateBack(): Boolean {
        if (navStack.isEmpty()) return false
        val prev = navStack.removeLast()
        search(prev, pushToStack = false)
        return true
    }

    fun openKanji(ch: String, darkMode: Boolean) {
        viewModelScope.launch {
            val html = withContext(Dispatchers.IO) {
                val ids = db.getDictionaries().filter { it.enabled }.map { it.id }
                val rows = db.findKanji(listOf(ch), ids)
                HtmlRenderer.renderKanjiOnly(rows, ch, darkMode)
            }
            _kanjiSheetHtml.value = html
        }
    }

    fun toggleBookmark() {
        val q = _currentResult.value?.query ?: _queryText.value.trim()
        if (q.isEmpty()) return
        viewModelScope.launch {
            val now = withContext(Dispatchers.IO) { db.toggleBookmark(q) }
            _isBookmarked.value = now
            refreshHistoryAndBookmarks()
        }
    }

    fun clearHistory() {
        viewModelScope.launch {
            withContext(Dispatchers.IO) { db.clearHistory() }
            refreshHistoryAndBookmarks()
        }
    }

    fun importDictionaries(uris: List<Uri>) {
        if (uris.isEmpty()) return
        viewModelScope.launch {
            var ok = 0
            for (uri in uris) {
                try {
                    val title = withContext(Dispatchers.IO) {
                        importer.importZip(uri) { prog ->
                            _importProgress.value = prog
                        }
                    }
                    ok++
                    _statusMessage.value = "Импортирован словарь: $title"
                } catch (e: Exception) {
                    _statusMessage.value = "Ошибка импорта: ${e.message}"
                }
            }
            _importProgress.value = null
            refreshDictionaries()
            if (ok > 0 && _currentResult.value != null) {
                search(_currentResult.value!!.query, pushToStack = false)
            }
        }
    }

    fun downloadAndImport(items: List<DownloadableDict>) {
        if (items.isEmpty()) return
        viewModelScope.launch {
            var ok = 0
            for (item in items) {
                var installedTitle: String? = null
                var lastErr: Exception? = null
                for ((idx, url) in item.urls.withIndex()) {
                    var tmpFile: java.io.File? = null
                    val sourceLabel = if (idx == 0) "Скачивание" else "Резервное зеркало"
                    try {
                        _importProgress.value = ImportProgress(
                            fileName = item.fileName,
                            dictTitle = item.title,
                            termsImported = 0,
                            kanjiImported = 0,
                            downloadFraction = 0f,
                            statusText = "$sourceLabel: подключение..."
                        )
                        val downloadedFile = withContext(Dispatchers.IO) {
                            DictCatalog.downloadUrlToCache(
                                getApplication(),
                                url,
                                "${item.id}_$idx"
                            ) { dl, tot ->
                                val dlMb = String.format(java.util.Locale.US, "%.1f", dl / 1048576.0)
                                val totText = if (tot > 0) {
                                    " / ${String.format(java.util.Locale.US, "%.1f", tot / 1048576.0)} МБ"
                                } else " МБ"
                                val frac = if (tot > 0) (dl.toFloat() / tot.toFloat()).coerceIn(0f, 1f) else null
                                _importProgress.value = ImportProgress(
                                    fileName = item.fileName,
                                    dictTitle = item.title,
                                    termsImported = 0,
                                    kanjiImported = 0,
                                    downloadFraction = frac,
                                    statusText = "$sourceLabel: $dlMb$totText"
                                )
                            }
                        }
                        tmpFile = downloadedFile
                        installedTitle = withContext(Dispatchers.IO) {
                            importer.importZip(DictCatalog.fileToUri(downloadedFile)) { prog ->
                                _importProgress.value = prog
                            }
                        }
                        break
                    } catch (e: Exception) {
                        lastErr = e
                        if (idx + 1 < item.urls.size) {
                            _importProgress.value = ImportProgress(
                                fileName = item.fileName,
                                dictTitle = item.title,
                                termsImported = 0,
                                kanjiImported = 0,
                                downloadFraction = null,
                                statusText = "Основной источник не сработал (${e.message}), пробую зеркало..."
                            )
                        }
                    } finally {
                        tmpFile?.delete()
                    }
                }
                if (installedTitle != null) {
                    ok++
                    _statusMessage.value = "Установлен словарь: $installedTitle"
                } else {
                    _statusMessage.value = "Ошибка (${item.title}): ${lastErr?.message}"
                }
            }
            _importProgress.value = null
            refreshDictionaries()
            if (ok > 0 && _currentResult.value != null) {
                search(_currentResult.value!!.query, pushToStack = false)
            }
        }
    }

    fun toggleDictionary(dict: DictInfo) {
        viewModelScope.launch {
            withContext(Dispatchers.IO) { db.setDictionaryEnabled(dict.id, !dict.enabled) }
            refreshDictionaries()
            refreshCurrentLookup()
        }
    }

    fun moveDictionary(index: Int, delta: Int) {
        val list = _dictionaries.value.toMutableList()
        val target = index + delta
        if (index !in list.indices || target !in list.indices) return
        val item = list.removeAt(index)
        list.add(target, item)
        val orderedIds = list.map { it.id }
        viewModelScope.launch {
            withContext(Dispatchers.IO) {
                db.reorderDictionaries(orderedIds)
            }
            refreshDictionaries()
            refreshCurrentLookup()
        }
    }

    private fun refreshCurrentLookup() {
        val cur = _currentResult.value?.query
        if (!cur.isNullOrBlank()) {
            viewModelScope.launch {
                val res = withContext(Dispatchers.IO) { engine.lookup(cur) }
                val tokIdx = _selectedTokenIndex.value?.takeIf { it in res.sentenceTokens.indices }
                val html = withContext(Dispatchers.Default) {
                    HtmlRenderer.renderLookup(res, lastDarkMode, selectedTokenIndex = tokIdx)
                }
                _currentResult.value = res
                _renderedHtml.value = html
            }
        }
    }

    fun deleteDictionary(dict: DictInfo) {
        viewModelScope.launch {
            withContext(Dispatchers.IO) { db.deleteDictionary(dict.id) }
            refreshDictionaries()
            _statusMessage.value = "Удалён словарь: ${dict.title}"
        }
    }

    private fun refreshAll() {
        refreshDictionaries()
        refreshHistoryAndBookmarks()
    }

    private fun refreshDictionaries() {
        viewModelScope.launch {
            _dictionaries.value = withContext(Dispatchers.IO) { db.getDictionaries() }
        }
    }

    private fun refreshHistoryAndBookmarks() {
        viewModelScope.launch {
            val (h, b) = withContext(Dispatchers.IO) {
                db.getHistory(100) to db.getBookmarks()
            }
            _history.value = h
            _bookmarks.value = b
        }
    }
}
