package com.elderly.assistant.elder

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.elderly.assistant.app.AppContainer
import com.elderly.assistant.core.network.ApiResult
import com.elderly.assistant.core.network.NewsItemDto
import com.elderly.assistant.core.network.safeApiCall
import com.elderly.assistant.core.ui.ElderColors
import com.elderly.assistant.core.ui.ElderDimens
import com.elderly.assistant.core.ui.ElderPrimaryButton
import com.elderly.assistant.core.ui.ElderTopBar
import com.elderly.assistant.core.ui.debouncedClickable
import kotlinx.coroutines.delay

/**
 * Elder News Reading & Paragraph TTS Screen (P1, spec §3.8, ticket 021).
 * - Fetches GET /api/v1/news with category filtering and local offline cache fallback.
 * - Detail screen features giant [语音读给我听 / 暂停朗读] button and highlights active paragraph.
 */
@Composable
fun ElderNewsScreen(
    container: AppContainer,
    onBack: () -> Unit,
) {
    val context = LocalContext.current
    val newsStore = remember(context) { ElderNewsStore(context) }

    var selectedCategory by remember { mutableStateOf(ElderNewsStore.CATEGORY_ALL) }
    var articles by remember { mutableStateOf(newsStore.loadCachedOrFallback()) }
    var isOfflineFallback by remember { mutableStateOf(false) }
    var isLoading by remember { mutableStateOf(false) }
    var selectedArticle by remember { mutableStateOf<NewsItemDto?>(null) }

    LaunchedEffect(selectedCategory) {
        isLoading = true
        val queryCat = selectedCategory.takeIf { it != ElderNewsStore.CATEGORY_ALL }
        val result = safeApiCall { container.apiService.listNews(category = queryCat, limit = 30) }
        isLoading = false
        when (result) {
            is ApiResult.Success -> {
                if (result.data.items.isNotEmpty()) {
                    articles = result.data.items
                    if (queryCat == null) {
                        newsStore.saveCachedNews(result.data.items)
                    }
                    isOfflineFallback = false
                } else {
                    articles = newsStore.loadCachedOrFallback(selectedCategory)
                    isOfflineFallback = false
                }
            }
            else -> {
                articles = newsStore.loadCachedOrFallback(selectedCategory)
                isOfflineFallback = true
            }
        }
    }

    val currentDetail = selectedArticle
    if (currentDetail != null) {
        ElderNewsDetailScreen(
            article = currentDetail,
            container = container,
            onBack = {
                container.ttsManager.stop()
                selectedArticle = null
            },
        )
        return
    }

    Scaffold(
        containerColor = ElderColors.Background,
        topBar = { ElderTopBar(title = "听新闻 · 大字资讯", onBack = onBack) },
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .padding(ElderDimens.ScreenPadding)
                .verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(ElderDimens.StandardSpacing),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                ElderNewsStore.CATEGORIES.forEach { category ->
                    val selected = category == selectedCategory
                    Surface(
                        modifier = Modifier
                            .weight(1f)
                            .defaultMinSize(minHeight = ElderDimens.MinTouchTarget)
                            .debouncedClickable(role = Role.Tab) { selectedCategory = category },
                        shape = RoundedCornerShape(14.dp),
                        color = if (selected) ElderColors.Primary else ElderColors.Surface,
                        border = BorderStroke(2.dp, if (selected) ElderColors.Primary else ElderColors.Border),
                    ) {
                        Column(
                            modifier = Modifier.padding(vertical = 16.dp, horizontal = 4.dp),
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.Center,
                        ) {
                            Text(
                                text = category,
                                style = MaterialTheme.typography.bodyLarge.copy(fontWeight = FontWeight.Bold),
                                color = if (selected) ElderColors.OnPrimary else ElderColors.TextPrimary,
                            )
                        }
                    }
                }
            }

            if (isOfflineFallback) {
                Card(
                    modifier = Modifier.fillMaxWidth(),
                    colors = CardDefaults.cardColors(containerColor = ElderColors.GuideContainer),
                    border = BorderStroke(2.dp, ElderColors.GuideOrange),
                ) {
                    Text(
                        text = "当前网络不佳，已为您展示离线缓存资讯，可正常阅读和语音朗读。",
                        style = MaterialTheme.typography.bodyMedium,
                        color = ElderColors.TextPrimary,
                        modifier = Modifier.padding(16.dp),
                    )
                }
            }

            if (isLoading && articles.isEmpty()) {
                Text(
                    text = "正在加载最新大字资讯…",
                    style = MaterialTheme.typography.titleMedium,
                )
            } else if (articles.isEmpty()) {
                Card(
                    modifier = Modifier.fillMaxWidth(),
                    colors = CardDefaults.cardColors(containerColor = ElderColors.Surface),
                ) {
                    Text(
                        text = "该分类暂时没有新闻，点上方按钮看看其他分类吧。",
                        style = MaterialTheme.typography.bodyLarge,
                        modifier = Modifier.padding(20.dp),
                    )
                }
            } else {
                articles.forEach { item ->
                    Card(
                        modifier = Modifier
                            .fillMaxWidth()
                            .defaultMinSize(minHeight = 110.dp)
                            .debouncedClickable(role = Role.Button) { selectedArticle = item },
                        shape = RoundedCornerShape(ElderDimens.CardCornerRadius),
                        colors = CardDefaults.cardColors(containerColor = ElderColors.Surface),
                        border = BorderStroke(2.dp, ElderColors.Border),
                    ) {
                        Column(
                            modifier = Modifier.padding(20.dp),
                            verticalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            Surface(
                                shape = RoundedCornerShape(8.dp),
                                color = ElderColors.PrimaryContainer,
                            ) {
                                Text(
                                    text = item.category,
                                    style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.Bold),
                                    color = ElderColors.Primary,
                                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 4.dp),
                                )
                            }
                            Text(
                                text = item.title,
                                style = MaterialTheme.typography.titleMedium,
                                color = ElderColors.TextPrimary,
                            )
                            Text(
                                text = item.summary,
                                style = MaterialTheme.typography.bodyMedium,
                                color = ElderColors.TextSecondary,
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun ElderNewsDetailScreen(
    article: NewsItemDto,
    container: AppContainer,
    onBack: () -> Unit,
) {
    val lifecycleOwner = LocalLifecycleOwner.current
    val paragraphs = remember(article.id, article.content) {
        ElderNewsStore.splitParagraphs(article.content).ifEmpty { listOf(article.summary) }
    }

    var isReading by remember { mutableStateOf(false) }
    var currentParagraphIndex by remember { mutableIntStateOf(-1) }
    val ttsSpeaking by container.ttsManager.isSpeaking.collectAsState()

    // Stop TTS automatically when leaving screen or backgrounded (e.g. incoming call).
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_PAUSE || event == Lifecycle.Event.ON_STOP) {
                isReading = false
                container.ttsManager.stop()
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
            container.ttsManager.stop()
        }
    }

    // Paragraph-by-paragraph TTS driver with active paragraph highlighting.
    LaunchedEffect(isReading, paragraphs) {
        if (!isReading) {
            container.ttsManager.stop()
            return@LaunchedEffect
        }
        val startIndex = if (currentParagraphIndex in paragraphs.indices) currentParagraphIndex else 0
        for (idx in startIndex until paragraphs.size) {
            if (!isReading) break
            currentParagraphIndex = idx
            val text = paragraphs[idx]
            container.ttsManager.speak(text, interrupt = true)
            // Wait for TTS to start speaking (up to 600ms), then wait until finished or estimated duration.
            var waitedStart = 0L
            while (!container.ttsManager.isSpeaking.value && waitedStart < 600L && isReading) {
                delay(100L)
                waitedStart += 100L
            }
            if (container.ttsManager.isSpeaking.value) {
                while (container.ttsManager.isSpeaking.value && isReading) {
                    delay(200L)
                }
            } else {
                // Fallback timing when TTS engine is unavailable (e.g. emulator without voice pack).
                val estimatedMs = (text.length * 220L).coerceIn(1_500L, 12_000L)
                delay(estimatedMs)
            }
            delay(350L)
        }
        isReading = false
        currentParagraphIndex = -1
    }

    Scaffold(
        containerColor = ElderColors.Background,
        topBar = { ElderTopBar(title = article.category, onBack = onBack) },
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .padding(ElderDimens.ScreenPadding)
                .verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(ElderDimens.StandardSpacing),
        ) {
            ElderPrimaryButton(
                text = if (isReading || ttsSpeaking) "暂停朗读" else "语音读给我听",
                onClick = {
                    if (isReading) {
                        isReading = false
                        container.ttsManager.stop()
                    } else {
                        isReading = true
                    }
                },
                containerColor = if (isReading) ElderColors.GuideOrange else ElderColors.SafeGreen,
            )

            Text(
                text = article.title,
                style = MaterialTheme.typography.headlineMedium,
                color = ElderColors.TextPrimary,
            )

            paragraphs.forEachIndexed { idx, para ->
                val isActive = isReading && idx == currentParagraphIndex
                Card(
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(14.dp),
                    colors = CardDefaults.cardColors(
                        containerColor = if (isActive) ElderColors.GuideContainer else ElderColors.Surface,
                    ),
                    border = if (isActive) {
                        BorderStroke(3.dp, ElderColors.GuideOrange)
                    } else {
                        BorderStroke(1.dp, ElderColors.Border)
                    },
                ) {
                    Text(
                        text = para,
                        style = MaterialTheme.typography.bodyLarge.copy(
                            fontWeight = if (isActive) FontWeight.Bold else FontWeight.Normal,
                        ),
                        color = ElderColors.TextPrimary,
                        modifier = Modifier.padding(18.dp),
                    )
                }
            }
        }
    }
}
