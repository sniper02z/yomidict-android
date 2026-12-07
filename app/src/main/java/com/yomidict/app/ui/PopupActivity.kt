package com.yomidict.app.ui

import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.OpenInFull
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.yomidict.app.db.DictDbHelper
import com.yomidict.app.render.HtmlRenderer
import com.yomidict.app.search.LookupEngine
import com.yomidict.app.search.LookupResult
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Floating popup dictionary triggered via Android text-selection menu (ACTION_PROCESS_TEXT).
 * Supports single words AND full-sentence breakdown (words, particles, and grammar like Naminori).
 */
class PopupActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val initial = intent?.getCharSequenceExtra(Intent.EXTRA_PROCESS_TEXT)?.toString()?.trim().orEmpty()
        if (initial.isEmpty()) {
            finish()
            return
        }

        val db = DictDbHelper.getInstance(this)
        val engine = LookupEngine(db)

        setContent {
            val dark = isSystemInDarkTheme()
            MaterialTheme(colorScheme = if (dark) darkColorScheme() else lightColorScheme()) {
                var currentQuery by remember { mutableStateOf(initial) }
                var lookupRes by remember { mutableStateOf<LookupResult?>(null) }
                var selectedToken by remember { mutableStateOf<Int?>(null) }
                var html by remember { mutableStateOf("") }
                var loading by remember { mutableStateOf(true) }

                LaunchedEffect(currentQuery) {
                    loading = true
                    selectedToken = null
                    val res = withContext(Dispatchers.IO) {
                        db.addHistory(currentQuery)
                        engine.lookup(currentQuery)
                    }
                    lookupRes = res
                    html = withContext(Dispatchers.Default) {
                        HtmlRenderer.renderLookup(res, darkMode = dark, selectedTokenIndex = null)
                    }
                    loading = false
                }

                LaunchedEffect(selectedToken, dark) {
                    val res = lookupRes ?: return@LaunchedEffect
                    html = withContext(Dispatchers.Default) {
                        HtmlRenderer.renderLookup(res, darkMode = dark, selectedTokenIndex = selectedToken)
                    }
                }

                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .background(Color.Transparent)
                        .clickable(
                            indication = null,
                            interactionSource = remember { MutableInteractionSource() }
                        ) { finish() },
                    contentAlignment = Alignment.BottomCenter
                ) {
                    Surface(
                        modifier = Modifier
                            .fillMaxWidth()
                            .fillMaxHeight(0.76f)
                            .clickable(
                                indication = null,
                                interactionSource = remember { MutableInteractionSource() }
                            ) {},
                        shape = RoundedCornerShape(topStart = 18.dp, topEnd = 18.dp),
                        tonalElevation = 6.dp
                    ) {
                        Column(modifier = Modifier.fillMaxSize()) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 14.dp, vertical = 6.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(
                                    "YomiDict: $currentQuery",
                                    modifier = Modifier.weight(1f),
                                    style = MaterialTheme.typography.titleMedium,
                                    fontWeight = FontWeight.Bold,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                                IconButton(onClick = {
                                    val open = Intent(this@PopupActivity, MainActivity::class.java).apply {
                                        action = Intent.ACTION_SEND
                                        type = "text/plain"
                                        putExtra(Intent.EXTRA_TEXT, currentQuery)
                                    }
                                    startActivity(open)
                                    finish()
                                }) {
                                    Icon(Icons.Default.OpenInFull, contentDescription = "Открыть полностью")
                                }
                                IconButton(onClick = { finish() }) {
                                    Icon(Icons.Default.Close, contentDescription = "Закрыть")
                                }
                            }

                            if (loading) {
                                LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                            }

                            val tokens = lookupRes?.sentenceTokens.orEmpty()
                            if (tokens.size >= 2) {
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .horizontalScroll(rememberScrollState())
                                        .padding(horizontal = 10.dp, vertical = 2.dp),
                                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                                ) {
                                    FilterChip(
                                        selected = selectedToken == null,
                                        onClick = { selectedToken = null },
                                        label = { Text("Всё предложение") }
                                    )
                                    tokens.forEachIndexed { idx, tok ->
                                        FilterChip(
                                            selected = selectedToken == idx,
                                            onClick = { selectedToken = idx },
                                            label = { Text(tok.surface) }
                                        )
                                    }
                                }
                            }

                            DictWebView(
                                html = html,
                                modifier = Modifier.fillMaxSize(),
                                onQueryClick = { q -> currentQuery = q },
                                onKanjiClick = { ch -> currentQuery = ch }
                            )
                        }
                    }
                }
            }
        }
    }
}
