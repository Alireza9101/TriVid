package com.alireza.ytdownloader

import android.Manifest
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.os.Build
import android.net.Uri
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.net.URL
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

private data class IncomingLink(val link: PlatformLink, val nonce: Long)

class MainActivity : ComponentActivity() {
    private val sharedLink = mutableStateOf<IncomingLink?>(null)
    private val notifPermission =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) {}

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        runCatching { enableEdgeToEdge() }
        sharedLink.value = runCatching { linkFromIntent(intent) }.getOrNull()
        setContent {
            MaterialTheme(
                colorScheme = darkColorScheme(
                    primary = Color(0xFFFF3B47), onPrimary = Color.White,
                    background = Color(0xFF0A0A0E), surface = Color(0xFF16161C),
                    onBackground = InkPrimary, onSurface = InkPrimary
                )
            ) {
                Screen(sharedLink.value, onRequestNotif = ::requestNotifPermission)
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        linkFromIntent(intent)?.let { sharedLink.value = it }
    }

    private fun linkFromIntent(intent: Intent?): IncomingLink? {
        val raw = when (intent?.action) {
            Intent.ACTION_SEND -> intent.getStringExtra(Intent.EXTRA_TEXT)
            Intent.ACTION_VIEW -> intent.dataString
            else -> null
        }
        return Links.extract(raw)?.let { IncomingLink(it, System.currentTimeMillis()) }
    }

    private fun requestNotifPermission() {
        if (Build.VERSION.SDK_INT >= 33 &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) !=
            PackageManager.PERMISSION_GRANTED
        ) notifPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
    }
}

/** Per-tab UI state, preserved while switching tabs. */
private class TabUiState(val platform: Platform) {
    var url by mutableStateOf("")
    var loading by mutableStateOf(false)
    var error by mutableStateOf<String?>(null)
    var info by mutableStateOf<FetchedVideo?>(null)
    var options by mutableStateOf<List<QualityOption>>(emptyList())
    var selected by mutableStateOf<QualityOption?>(null)
}

private fun placeholderOf(platform: Platform): String = when (platform) {
    Platform.YOUTUBE -> "https://www.youtube.com/watch?v=…"
    Platform.INSTAGRAM -> "https://www.instagram.com/reel/…"
    Platform.TIKTOK -> "https://www.tiktok.com/@user/video/…"
}

@Composable
private fun Screen(sharedLink: IncomingLink?, onRequestNotif: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val haptics = LocalHapticFeedback.current
    val tabs = remember { Platform.entries.associateWith { TabUiState(it) } }
    var selectedTab by remember { mutableStateOf(Platform.YOUTUBE) }
    var library by remember { mutableStateOf<List<LibraryItem>>(emptyList()) }
    var playingItem by remember { mutableStateOf<LibraryItem?>(null) }
    var confirmDelete by remember { mutableStateOf<LibraryItem?>(null) }
    var ytVersion by remember { mutableStateOf("…") }
    var updating by remember { mutableStateOf(false) }
    var notice by remember { mutableStateOf<String?>(null) }
    var lastCrash by remember { mutableStateOf<String?>(null) }
    var settings by remember { mutableStateOf(SettingsStore.load(context)) }
    var clipboardLink by remember { mutableStateOf<PlatformLink?>(null) }
    var dismissedClipboard by remember { mutableStateOf<String?>(null) }
    val queue by QueueState.flow.collectAsState()
    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                runCatching {
                    val clip = (context.getSystemService(Context.CLIPBOARD_SERVICE)
                        as ClipboardManager).primaryClip
                    val text = clip?.takeIf { it.itemCount > 0 }
                        ?.getItemAt(0)?.coerceToText(context)?.toString()
                    val current = tabs.getValue(selectedTab).url
                    clipboardLink = clipboardSuggestion(text, current, dismissedClipboard)
                }
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }
    LaunchedEffect(Unit) {
        lastCrash = withContext(Dispatchers.IO) { CrashLog.consumeSummary(context) }
    }
    val dlState by DownloadState.flow.collectAsState()

    fun fetch(state: TabUiState) {
        val found = Links.extract(state.url)
        if (found == null) {
            state.error = stringsOf(settings.language).invalidLink(state.platform)
            return
        }
        if (found.platform != state.platform) {
            // Wrong tab: route to the right one automatically.
            selectedTab = found.platform
            val target = tabs.getValue(found.platform)
            target.url = found.url
            fetch(target)
            return
        }
        state.url = found.url
        state.loading = true; state.error = null; state.info = null; notice = null
        scope.launch {
            try {
                val result = withContext(Dispatchers.IO) { Engine.fetchInfo(context, found.url, settings) }
                state.info = result
                result.sourceLabel?.let { source ->
                    notice = stringsOf(settings.language).fmt(
                        stringsOf(settings.language).mirrorUsedNotice, source
                    )
                }
                state.options = Engine.qualityOptions(result, state.platform, settings.language)
                state.selected = pickDefaultOption(state.options, settings.defaultQuality)
            } catch (e: Throwable) {
                state.error = Engine.friendlyError(e, state.platform, settings.language)
            } finally {
                state.loading = false
            }
        }
    }

    fun route(link: PlatformLink) {
        selectedTab = link.platform
        val target = tabs.getValue(link.platform)
        target.url = link.url
        fetch(target)
    }

    LaunchedEffect(sharedLink) { sharedLink?.let { route(it.link) } }
    LaunchedEffect(Unit) {
        ytVersion = withContext(Dispatchers.IO) { Engine.ytDlpVersion(context) }
    }
    fun refreshLibrary() {
        scope.launch {
            library = withContext(Dispatchers.IO) { History.library(context) }
        }
    }
    LaunchedEffect(Unit) { refreshLibrary() }
    LaunchedEffect(dlState) {
        if (dlState is DlState.Done) refreshLibrary()
    }

    val palette = paletteOf(selectedTab)
    val state = tabs.getValue(selectedTab)
    val lang = settings.language
    val t = stringsOf(lang)

    CompositionLocalProvider(
        LocalStrings provides t,
        LocalLayoutDirection provides
            if (lang == AppLanguage.EN) LayoutDirection.Ltr else LayoutDirection.Rtl
    ) {
    Box(Modifier.fillMaxSize().background(Color(0xFF060608))) {
        PlatformBackground(selectedTab, Modifier.fillMaxSize())
        Column(
            Modifier.fillMaxSize().statusBarsPadding().navigationBarsPadding()
        ) {
            Header()
            PlatformTabBar(selectedTab) { platform ->
                if (platform != selectedTab) {
                    haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                    selectedTab = platform
                }
            }
            val running = dlState as? DlState.Running
            if (running != null && running.platform != selectedTab) {
                RunningElsewhereBanner(running) { selectedTab = running.platform }
            }
            Column(
                Modifier.weight(1f).imePadding().verticalScroll(rememberScrollState())
                    .padding(horizontal = 20.dp),
                verticalArrangement = Arrangement.spacedBy(18.dp)
            ) {
                Spacer(Modifier.height(2.dp))
                Hero(selectedTab)
                LinkCard(
                    state = state,
                    palette = palette,
                    onFetch = { fetch(state) },
                    onPaste = {
                        val clip = (context.getSystemService(Context.CLIPBOARD_SERVICE)
                            as ClipboardManager).primaryClip
                        val text = clip?.takeIf { it.itemCount > 0 }
                            ?.getItemAt(0)?.coerceToText(context)?.toString()
                        val link = Links.extract(text)
                        if (link != null) route(link)
                        else state.error = t.clipboardNoLink
                    }
                )
                clipboardLink?.let { suggestion ->
                    ClipboardSuggestionBanner(
                        suggestion = suggestion,
                        palette = paletteOf(suggestion.platform),
                        onAccept = {
                            clipboardLink = null
                            route(suggestion)
                        },
                        onDismiss = {
                            dismissedClipboard = suggestion.url
                            clipboardLink = null
                        }
                    )
                }
                AnimatedVisibility(
                    visible = state.error != null,
                    enter = fadeIn(tween(250)) + slideInVertically(tween(250)) { it / 3 },
                    exit = fadeOut(tween(180))
                ) {
                    state.error?.let { Banner(it, BannerKind.ERROR) }
                }
                notice?.let { Banner(it, BannerKind.SUCCESS) }
                lastCrash?.let { crash ->
                    Banner(t.fmt(t.crashBanner, crash), BannerKind.ERROR)
                }

                when {
                    state.loading -> LoadingSkeleton(selectedTab)
                    state.info != null -> {
                        val info = state.info!!
                        VideoCard(info, selectedTab, palette)
                        QualityCard(
                            state = state, palette = palette,
                            queueActive = QueueLogic.activeCount(queue),
                            onDownload = {
                                val option = state.selected ?: return@QualityCard
                                onRequestNotif()
                                haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                                DownloadService.enqueue(
                                    context, state.url,
                                    displayTitle(info, selectedTab, settings.language).take(90),
                                    option, selectedTab,
                                    durationSec = info.durationSec,
                                    thumbnailUrl = info.thumbnailUrl
                                )
                                notice = if (QueueLogic.activeCount(queue) > 0)
                                    t.queuedNotice
                                else null
                            }
                        )
                    }
                    state.error == null -> EmptyState(selectedTab, palette)
                }

                DownloadStatusCard(dlState, selectedTab, palette) {
                    DownloadService.cancelCurrent(context)
                }

                if (queue.isNotEmpty()) {
                    QueueSection(
                        queue = queue,
                        onCancel = { DownloadService.cancelCurrent(context, it) },
                        onRemove = { DownloadService.remove(context, it) },
                        onRetry = { DownloadService.retry(context, it) },
                        onClearFinished = { DownloadService.clearFinished(context) }
                    )
                }

                SettingsSection(settings, palette) { updated ->
                    val languageChanged = updated.language != settings.language
                    settings = updated
                    SettingsStore.save(context, updated)
                    if (languageChanged) {
                        // Relabel already-fetched quality options in the new language.
                        tabs.values.forEach { tab ->
                            val info = tab.info ?: return@forEach
                            val selectedId = tab.selected?.id
                            tab.options = Engine.qualityOptions(
                                info, tab.platform, updated.language
                            )
                            tab.selected = tab.options.firstOrNull { it.id == selectedId }
                                ?: pickDefaultOption(tab.options, updated.defaultQuality)
                            tab.error = null
                        }
                        notice = null
                    }
                }

                LibrarySection(
                    library = library,
                    onPlay = { item -> playingItem = item },
                    onOpen = { item -> openLibraryFile(context, item) { notice = it } },
                    onShare = { item -> shareLibraryFile(context, item) { notice = it } },
                    onDeleteFile = { item -> confirmDelete = item },
                    onRemoveHistory = { item ->
                        History.remove(
                            context,
                            HistoryItem(
                                title = item.title, fileName = item.fileName,
                                at = item.historyAt, sizeBytes = item.sizeBytes,
                                audioOnly = item.audioOnly, platform = item.platform
                            )
                        )
                        notice = t.removedFromHistory
                        refreshLibrary()
                    },
                    onRedownload = { item ->
                        if (item.url.isNotBlank() && item.selector.isNotBlank()) {
                            onRequestNotif()
                            DownloadService.enqueue(
                                context, item.url, item.title,
                                QualityOption(
                                    id = item.optionId.ifBlank { "vbest" },
                                    label = item.optionLabel, detail = "",
                                    selector = item.selector,
                                    audioOnly = item.audioOnly
                                ),
                                item.platform,
                                durationSec = (item.durationMs / 1000).toInt(),
                                thumbnailUrl = item.thumbnailUrl
                            )
                            notice = t.fmt(t.redownloadQueued, item.title)
                        }
                    }
                )
                EngineFooter(
                    version = ytVersion, updating = updating, palette = palette,
                    onUpdate = {
                        updating = true; state.error = null
                        scope.launch {
                            try {
                                notice = withContext(Dispatchers.IO) { Engine.updateYtDlp(context, settings.language) }
                                ytVersion = withContext(Dispatchers.IO) { Engine.ytDlpVersion(context) }
                            } catch (e: Throwable) {
                                state.error = t.updateFailed
                            } finally {
                                updating = false
                            }
                        }
                    }
                )
                Spacer(Modifier.height(14.dp))
            }
        }
        confirmDelete?.let { item ->
            ConfirmDeleteDialog(
                item = item,
                onDismiss = { confirmDelete = null },
                onConfirm = {
                    confirmDelete = null
                    scope.launch {
                        val deleted = withContext(Dispatchers.IO) {
                            History.deleteFile(context, item)
                        }
                        notice = if (deleted) t.fileDeleted else t.deleteFailed
                        refreshLibrary()
                    }
                }
            )
        }
        playingItem?.let { item ->
            PlayerScreen(item) { playingItem = null }
        }
    }
    }
}

// ---------------------------------------------------------------- header / tabs

@Composable
private fun Header() {
    val t = LocalStrings.current
    Row(
        Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        BrandMark(Modifier.size(44.dp).shadow(10.dp, RoundedCornerShape(13.dp), clip = false))
        Column(Modifier.weight(1f)) {
            Text(t.appName, fontSize = 20.sp, fontWeight = FontWeight.ExtraBold, color = InkPrimary)
            Text(
                t.brandSubtitle,
                fontSize = 12.5.sp, color = InkMuted
            )
        }
        Box(
            Modifier.clip(RoundedCornerShape(50))
                .background(Color.White.copy(alpha = 0.07f))
                .border(1.dp, Color.White.copy(alpha = 0.12f), RoundedCornerShape(50))
                .padding(horizontal = 11.dp, vertical = 5.dp)
        ) {
            Text(t.fmt(t.versionLabel, localDigits("1.4.0", t.lang)), fontSize = 11.5.sp, color = InkSecondary)
        }
    }
}

@Composable
private fun PlatformTabBar(selected: Platform, onSelect: (Platform) -> Unit) {
    val t = LocalStrings.current
    GlassCard(
        Modifier.fillMaxWidth().padding(horizontal = 20.dp),
        corner = 22.dp, fillAlpha = 0.07f
    ) {
        Row(Modifier.padding(6.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            Platform.entries.forEach { platform ->
                val isSelected = platform == selected
                val palette = paletteOf(platform)
                val scale by animateFloatAsState(
                    if (isSelected) 1f else 0.97f, spring(dampingRatio = 0.7f), label = "tabScale"
                )
                Box(
                    Modifier.weight(1f).scale(scale)
                        .shadow(
                            if (isSelected) 14.dp else 0.dp, RoundedCornerShape(17.dp),
                            clip = false, spotColor = palette.accent.copy(alpha = 0.8f),
                            ambientColor = palette.accent.copy(alpha = 0.5f)
                        )
                        .clip(RoundedCornerShape(17.dp))
                        .background(
                            if (isSelected) Brush.linearGradient(palette.tabGradient)
                            else Brush.linearGradient(
                                listOf(Color.Transparent, Color.Transparent)
                            )
                        )
                        .border(
                            1.dp,
                            if (isSelected) Color.White.copy(alpha = 0.35f)
                            else Color.White.copy(alpha = 0.05f),
                            RoundedCornerShape(17.dp)
                        )
                        .semantics {
                            contentDescription = t.fmt(t.tabDescription, platform.label(t.lang))
                            role = Role.Tab
                            this.selected = isSelected
                        }
                        .clickable { onSelect(platform) }
                        .padding(vertical = 10.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        PlatformIcon(
                            platform, Modifier.size(26.dp),
                            // White glyph on the coloured selected pill (TikTok keeps
                            // its chromatic note); muted glyph when unselected.
                            tint = when {
                                isSelected && platform == Platform.TIKTOK -> null
                                isSelected -> Color.White
                                else -> InkMuted
                            }
                        )
                        Text(
                            platform.label(t.lang), fontSize = 13.sp,
                            fontWeight = if (isSelected) FontWeight.ExtraBold else FontWeight.Medium,
                            color = if (isSelected) Color.White else InkMuted
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun RunningElsewhereBanner(running: DlState.Running, onClick: () -> Unit) {
    val t = LocalStrings.current
    val palette = paletteOf(running.platform)
    Row(
        Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 10.dp)
            .clip(RoundedCornerShape(16.dp))
            .background(palette.accent.copy(alpha = 0.14f))
            .border(1.dp, palette.accent.copy(alpha = 0.4f), RoundedCornerShape(16.dp))
            .clickable { onClick() }
            .padding(horizontal = 14.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        PlatformIcon(running.platform, Modifier.size(20.dp))
        Text(
            t.fmt(
                t.runningElsewhere, running.platform.label(t.lang),
                percentText(running.percent.toInt(), t.lang)
            ),
            fontSize = 13.sp, color = InkPrimary, modifier = Modifier.weight(1f)
        )
        Text(t.view, fontSize = 13.sp, fontWeight = FontWeight.Bold, color = palette.accentSoft)
    }
}

@Composable
private fun Hero(platform: Platform) {
    val t = LocalStrings.current
    AnimatedContent(
        targetState = platform,
        transitionSpec = {
            (fadeIn(tween(350)) + slideInVertically(tween(350)) { it / 4 })
                .togetherWith(fadeOut(tween(200)))
        },
        label = "hero"
    ) { p ->
        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(14.dp)
            ) {
                GlassCard(corner = 20.dp, fillAlpha = 0.09f) {
                    Box(Modifier.size(64.dp), contentAlignment = Alignment.Center) {
                        PlatformIcon(p, Modifier.size(38.dp))
                    }
                }
                Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
                    Text(
                        t.fmt(t.heroTitle, p.label(t.lang)), fontSize = 27.sp,
                        fontWeight = FontWeight.ExtraBold, color = InkPrimary
                    )
                    Text(t.tagline(p), fontSize = 14.sp, color = InkSecondary)
                }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                t.hints(p).forEach { hint ->
                    Box(
                        Modifier.clip(RoundedCornerShape(50))
                            .background(Color.White.copy(alpha = 0.06f))
                            .border(1.dp, Color.White.copy(alpha = 0.10f), RoundedCornerShape(50))
                            .padding(horizontal = 12.dp, vertical = 6.dp)
                    ) {
                        Text(hint, fontSize = 12.sp, color = InkSecondary)
                    }
                }
            }
        }
    }
}

// ---------------------------------------------------------------- link input

@Composable
private fun LinkCard(
    state: TabUiState, palette: PlatformPalette,
    onFetch: () -> Unit, onPaste: () -> Unit
) {
    val t = LocalStrings.current
    GlassCard(Modifier.fillMaxWidth(), corner = 26.dp) {
        Column(
            Modifier.padding(18.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                GlyphIcon(Glyph.LINK, palette.accentSoft, Modifier.size(18.dp))
                Text(
                    t.fmt(t.linkTitle, state.platform.label(t.lang)), fontSize = 15.5.sp,
                    fontWeight = FontWeight.Bold, color = InkPrimary,
                    modifier = Modifier.weight(1f)
                )
                Text(t.autoDetect, fontSize = 11.5.sp, color = InkMuted)
            }
            // URL field (always LTR)
            CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
                Row(
                    Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp))
                        .background(Color.Black.copy(alpha = 0.35f))
                        .border(
                            1.dp,
                            Brush.linearGradient(
                                listOf(
                                    palette.accent.copy(alpha = 0.45f),
                                    Color.White.copy(alpha = 0.10f)
                                )
                            ),
                            RoundedCornerShape(16.dp)
                        )
                        .padding(horizontal = 14.dp, vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    BasicTextField(
                        value = state.url,
                        onValueChange = { state.url = it },
                        modifier = Modifier.weight(1f).padding(vertical = 12.dp),
                        singleLine = true,
                        enabled = !state.loading,
                        keyboardOptions = KeyboardOptions(
                            keyboardType = KeyboardType.Uri,
                            imeAction = ImeAction.Search
                        ),
                        keyboardActions = KeyboardActions(onSearch = { onFetch() }),
                        textStyle = TextStyle(color = InkPrimary, fontSize = 14.5.sp),
                        cursorBrush = SolidColor(palette.accent),
                        decorationBox = { inner ->
                            if (state.url.isEmpty()) {
                                Text(
                                    placeholderOf(state.platform), fontSize = 14.5.sp,
                                    color = InkMuted, maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                            inner()
                        }
                    )
                    if (state.url.isNotEmpty() && !state.loading) {
                        Box(
                            Modifier.size(48.dp)
                                .semantics { contentDescription = t.clearLink; role = Role.Button }
                                .clickable { state.url = "" },
                            contentAlignment = Alignment.Center
                        ) {
                            Box(
                                Modifier.size(30.dp).clip(CircleShape)
                                    .background(Color.White.copy(alpha = 0.08f)),
                                contentAlignment = Alignment.Center
                            ) {
                                GlyphIcon(Glyph.CLEAR, InkSecondary, Modifier.size(14.dp))
                            }
                        }
                    }
                }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                GradientButton(
                    text = if (state.loading) t.fetchingInfo else t.fetchInfo,
                    palette = palette,
                    enabled = !state.loading && state.url.isNotBlank(),
                    loading = state.loading,
                    modifier = Modifier.weight(1f),
                    onClick = onFetch
                )
                GlassButton(onClick = onPaste, enabled = !state.loading) {
                    GlyphIcon(Glyph.PASTE, InkPrimary, Modifier.size(18.dp))
                    Spacer(Modifier.width(7.dp))
                    Text(t.paste, fontSize = 14.5.sp, fontWeight = FontWeight.Bold, color = InkPrimary)
                }
            }
            Text(
                t.fmt(t.shareHint, state.platform.label(t.lang)),
                fontSize = 12.5.sp, color = InkMuted, lineHeight = 19.sp
            )
        }
    }
}

@Composable
private fun GradientButton(
    text: String, palette: PlatformPalette, enabled: Boolean,
    loading: Boolean = false, modifier: Modifier = Modifier, onClick: () -> Unit
) {
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    val scale by animateFloatAsState(if (pressed && enabled) 0.97f else 1f, label = "btnScale")
    Box(
        modifier.scale(scale).height(54.dp)
            .shadow(
                if (enabled) 16.dp else 0.dp, RoundedCornerShape(17.dp), clip = false,
                spotColor = palette.accent.copy(alpha = 0.85f),
                ambientColor = palette.accent.copy(alpha = 0.55f)
            )
            .clip(RoundedCornerShape(17.dp))
            .background(
                if (enabled) Brush.linearGradient(palette.ctaGradient)
                else Brush.linearGradient(
                    listOf(Color.White.copy(alpha = 0.10f), Color.White.copy(alpha = 0.06f))
                )
            )
            .border(1.dp, Color.White.copy(alpha = if (enabled) 0.30f else 0.08f), RoundedCornerShape(17.dp))
            .clickable(interactionSource = interaction, indication = null, enabled = enabled) { onClick() },
        contentAlignment = Alignment.Center
    ) {
        // top gloss
        Box(
            Modifier.fillMaxWidth().height(27.dp).align(Alignment.TopCenter)
                .background(
                    Brush.verticalGradient(
                        listOf(Color.White.copy(alpha = 0.22f), Color.Transparent)
                    )
                )
        )
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(9.dp)
        ) {
            if (loading) {
                CircularProgressIndicator(Modifier.size(19.dp), strokeWidth = 2.2.dp, color = Color.White)
            }
            Text(
                text, fontSize = 15.5.sp, fontWeight = FontWeight.ExtraBold,
                color = if (enabled) Color.White else InkMuted
            )
        }
    }
}

@Composable
private fun GlassButton(
    onClick: () -> Unit, enabled: Boolean = true,
    content: @Composable () -> Unit
) {
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    val scale by animateFloatAsState(if (pressed && enabled) 0.96f else 1f, label = "glassScale")
    Box(
        Modifier.scale(scale).height(54.dp).clip(RoundedCornerShape(17.dp))
            .background(Color.White.copy(alpha = 0.07f))
            .border(1.dp, Color.White.copy(alpha = 0.14f), RoundedCornerShape(17.dp))
            .clickable(interactionSource = interaction, indication = null, enabled = enabled) { onClick() }
            .padding(horizontal = 18.dp),
        contentAlignment = Alignment.Center
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) { content() }
    }
}

// ---------------------------------------------------------------- states

private enum class BannerKind { ERROR, SUCCESS, INFO }

@Composable
private fun Banner(text: String, kind: BannerKind) {
    val color = when (kind) {
        BannerKind.ERROR -> Color(0xFFFF5C6C)
        BannerKind.SUCCESS -> Color(0xFF34D399)
        BannerKind.INFO -> InkSecondary
    }
    Row(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(18.dp))
            .background(color.copy(alpha = 0.12f))
            .border(1.dp, color.copy(alpha = 0.38f), RoundedCornerShape(18.dp))
            .padding(15.dp),
        horizontalArrangement = Arrangement.spacedBy(11.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Box(
            Modifier.size(34.dp).clip(CircleShape).background(color.copy(alpha = 0.20f)),
            contentAlignment = Alignment.Center
        ) {
            GlyphIcon(
                if (kind == BannerKind.SUCCESS) Glyph.CHECK else Glyph.ALERT,
                color, Modifier.size(17.dp)
            )
        }
        Text(text, fontSize = 13.5.sp, color = InkPrimary, lineHeight = 20.sp, modifier = Modifier.weight(1f))
    }
}

@Composable
private fun EmptyState(platform: Platform, palette: PlatformPalette) {
    val t = LocalStrings.current
    GlassCard(Modifier.fillMaxWidth(), corner = 26.dp, fillAlpha = 0.04f) {
        Column(
            Modifier.fillMaxWidth().padding(horizontal = 26.dp, vertical = 34.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Box(contentAlignment = Alignment.Center) {
                Canvas(Modifier.size(118.dp)) {
                    for (i in 0..2) {
                        drawCircle(
                            palette.accent.copy(alpha = 0.20f - i * 0.055f),
                            radius = size.minDimension * (0.30f + i * 0.13f),
                            style = Stroke(width = 1.4f)
                        )
                    }
                    drawCircle(
                        Brush.radialGradient(
                            listOf(palette.accent.copy(alpha = 0.20f), Color.Transparent)
                        ),
                        radius = size.minDimension * 0.42f
                    )
                }
                PlatformIcon(platform, Modifier.size(46.dp))
            }
            Text(
                t.emptyTitle, fontSize = 16.5.sp,
                fontWeight = FontWeight.Bold, color = InkPrimary
            )
            Text(
                t.emptyText(platform),
                fontSize = 13.5.sp, color = InkMuted,
                textAlign = TextAlign.Center, lineHeight = 21.sp
            )
        }
    }
}

@Composable
private fun LoadingSkeleton(platform: Platform) {
    val t = LocalStrings.current
    val transition = rememberInfiniteTransition(label = "shimmer")
    val shift by transition.animateFloat(
        initialValue = -1f, targetValue = 2f,
        animationSpec = infiniteRepeatable(tween(1300), RepeatMode.Restart),
        label = "shimmerShift"
    )
    val shimmer = Brush.linearGradient(
        listOf(
            Color.White.copy(alpha = 0.05f),
            Color.White.copy(alpha = 0.13f),
            Color.White.copy(alpha = 0.05f)
        ),
        start = Offset(shift * 600f, 0f), end = Offset(shift * 600f + 500f, 300f)
    )
    GlassCard(Modifier.fillMaxWidth(), corner = 26.dp) {
        Column(Modifier.padding(18.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
            Box(
                Modifier.fillMaxWidth()
                    .aspectRatio(if (platform == Platform.YOUTUBE) 16f / 9f else 4f / 3f)
                    .clip(RoundedCornerShape(18.dp)).background(shimmer)
            )
            Box(Modifier.fillMaxWidth(0.85f).height(17.dp).clip(RoundedCornerShape(8.dp)).background(shimmer))
            Box(Modifier.fillMaxWidth(0.55f).height(14.dp).clip(RoundedCornerShape(7.dp)).background(shimmer))
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp, color = paletteOf(platform).accentSoft)
                Text(
                    t.fmt(t.loadingFrom, platform.label(t.lang)),
                    fontSize = 13.5.sp, color = InkSecondary
                )
            }
        }
    }
}

// ---------------------------------------------------------------- video / quality

private fun displayTitle(info: FetchedVideo, platform: Platform, lang: AppLanguage): String {
    val title = info.title.trim()
    if (title.isNotBlank()) return title
    val desc = info.description.lineSequence()?.firstOrNull { it.isNotBlank() }?.trim().orEmpty()
    if (desc.isNotBlank()) return desc
    return stringsOf(lang).fmt(stringsOf(lang).fallbackTitle, platform.label(lang))
}

private fun displayUploader(info: FetchedVideo, platform: Platform): String? {
    val name = info.uploader.trim().takeIf { it.isNotBlank() } ?: return null
    return if (platform != Platform.YOUTUBE && !name.startsWith("@") && !name.contains(' '))
        "@$name" else name
}

@Composable
private fun VideoCard(info: FetchedVideo, platform: Platform, palette: PlatformPalette) {
    val t = LocalStrings.current
    var thumb by remember(info.thumbnailUrl) { mutableStateOf<Bitmap?>(null) }
    LaunchedEffect(info.thumbnailUrl) {
        val url = info.thumbnailUrl.takeIf { it.isNotBlank() } ?: return@LaunchedEffect
        thumb = withContext(Dispatchers.IO) {
            runCatching {
                val conn = URL(url).openConnection().apply {
                    setRequestProperty("User-Agent", "Mozilla/5.0 (Linux; Android 14)")
                    connectTimeout = 10000; readTimeout = 10000
                }
                conn.getInputStream().use { BitmapFactory.decodeStream(it) }
            }.getOrNull()
        }
    }
    GlassCard(Modifier.fillMaxWidth(), corner = 26.dp, fillAlpha = 0.045f) {
        Column {
            Box(
                Modifier.fillMaxWidth()
                    .aspectRatio(
                        when (platform) {
                            Platform.YOUTUBE -> 16f / 9f
                            Platform.INSTAGRAM -> 1f
                            Platform.TIKTOK -> 4f / 5f
                        }
                    )
                    .heightIn(max = 400.dp)
                    .background(
                        Brush.linearGradient(
                            listOf(palette.accent.copy(alpha = 0.25f), Color.Black.copy(alpha = 0.4f))
                        )
                    ),
                contentAlignment = Alignment.Center
            ) {
                val bmp = thumb
                if (bmp != null) {
                    Image(
                        bmp.asImageBitmap(), contentDescription = displayTitle(info, platform, t.lang),
                        modifier = Modifier.fillMaxSize(), contentScale = ContentScale.Crop
                    )
                } else {
                    PlatformIcon(platform, Modifier.size(64.dp))
                }
                // bottom fade into card
                Box(
                    Modifier.fillMaxWidth().height(90.dp).align(Alignment.BottomCenter)
                        .background(
                            Brush.verticalGradient(
                                listOf(Color.Transparent, Color.Black.copy(alpha = 0.55f))
                            )
                        )
                )
                // platform badge
                Row(
                    Modifier.align(Alignment.TopStart).padding(12.dp)
                        .clip(RoundedCornerShape(50))
                        .background(Color.Black.copy(alpha = 0.55f))
                        .border(1.dp, Color.White.copy(alpha = 0.22f), RoundedCornerShape(50))
                        .padding(horizontal = 10.dp, vertical = 5.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    PlatformIcon(platform, Modifier.size(15.dp))
                    Text(platform.label(t.lang), fontSize = 11.5.sp, fontWeight = FontWeight.Bold, color = Color.White)
                }
                val duration = formatDuration(info.durationSec)
                if (duration.isNotBlank()) {
                    Box(
                        Modifier.align(Alignment.BottomStart).padding(12.dp)
                            .clip(RoundedCornerShape(9.dp))
                            .background(Color.Black.copy(alpha = 0.72f))
                            .padding(horizontal = 9.dp, vertical = 4.dp)
                    ) {
                        CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
                            Text(duration, color = Color.White, fontSize = 12.sp, fontWeight = FontWeight.Bold)
                        }
                    }
                }
            }
            Column(
                Modifier.padding(18.dp),
                verticalArrangement = Arrangement.spacedBy(9.dp)
            ) {
                Text(
                    displayTitle(info, platform, t.lang), fontSize = 16.5.sp,
                    fontWeight = FontWeight.Bold, color = InkPrimary,
                    maxLines = 3, overflow = TextOverflow.Ellipsis, lineHeight = 24.sp
                )
                val uploader = displayUploader(info, platform)
                val views = info.views.takeIf { it > 0 }
                val likes = info.likes.takeIf { it > 0 }
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(9.dp)
                ) {
                    if (uploader != null) {
                        Box(
                            Modifier.size(30.dp).clip(CircleShape)
                                .background(Brush.linearGradient(palette.tabGradient)),
                            contentAlignment = Alignment.Center
                        ) {
                            Text(
                                uploader.trimStart('@').take(1).uppercase(),
                                fontSize = 13.sp, fontWeight = FontWeight.ExtraBold, color = Color.White
                            )
                        }
                        Text(
                            uploader, fontSize = 13.5.sp, fontWeight = FontWeight.Medium,
                            color = InkSecondary, maxLines = 1, overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f, fill = false)
                        )
                    }
                    val meta = listOfNotNull(
                        views?.let { t.fmt(t.views, localCount(it, t.lang)) },
                        likes?.let { t.fmt(t.likes, localCount(it, t.lang)) }
                    ).joinToString(" • ")
                    if (meta.isNotBlank()) {
                        Text(meta, fontSize = 12.5.sp, color = InkMuted)
                    }
                }
                info.sourceLabel?.let { source ->
                    Text(
                        t.fmt(t.mirrorUsedNotice, source),
                        fontSize = 12.sp, color = palette.accentSoft, lineHeight = 18.sp
                    )
                }
            }
        }
    }
}

@Composable
private fun QualityCard(
    state: TabUiState, palette: PlatformPalette,
    queueActive: Int, onDownload: () -> Unit
) {
    val t = LocalStrings.current
    GlassCard(Modifier.fillMaxWidth(), corner = 26.dp) {
        Column(
            Modifier.padding(18.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                GlyphIcon(Glyph.FILM, palette.accentSoft, Modifier.size(19.dp))
                Text(
                    t.qualityTitle, fontSize = 15.5.sp,
                    fontWeight = FontWeight.Bold, color = InkPrimary
                )
            }
            state.options.forEach { option ->
                QualityRow(option, state.selected?.id == option.id, palette) {
                    state.selected = option
                }
            }
            Spacer(Modifier.height(2.dp))
            GradientButton(
                text = when {
                    queueActive > 0 -> t.addToQueue
                    state.selected?.audioOnly == true -> t.downloadAudio
                    else -> t.startDownload
                },
                palette = palette,
                enabled = state.selected != null,
                modifier = Modifier.fillMaxWidth(),
                onClick = onDownload
            )
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                GlyphIcon(Glyph.DOWNLOAD, InkMuted, Modifier.size(14.dp))
                CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
                    Text(
                        "Downloads/YTDownloader/${state.platform.folder}",
                        fontSize = 12.sp, color = InkMuted
                    )
                }
                Text(t.savedTo, fontSize = 12.sp, color = InkMuted)
            }
        }
    }
}

@Composable
private fun QualityRow(
    option: QualityOption, selected: Boolean,
    palette: PlatformPalette, onClick: () -> Unit
) {
    val t = LocalStrings.current
    val dotScale by animateFloatAsState(
        if (selected) 1f else 0f, spring(dampingRatio = 0.55f), label = "radioDot"
    )
    Row(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(17.dp))
            .background(
                if (selected) Brush.linearGradient(
                    listOf(palette.accent.copy(alpha = 0.20f), palette.accent.copy(alpha = 0.07f))
                ) else Brush.linearGradient(
                    listOf(Color.White.copy(alpha = 0.045f), Color.White.copy(alpha = 0.03f))
                )
            )
            .border(
                1.dp,
                if (selected) Brush.linearGradient(palette.ctaGradient)
                else Brush.linearGradient(
                    listOf(Color.White.copy(alpha = 0.10f), Color.White.copy(alpha = 0.05f))
                ),
                RoundedCornerShape(17.dp)
            )
            .semantics {
                contentDescription = t.fmt(t.qualityDescription, option.label)
                role = Role.RadioButton
                this.selected = selected
            }
            .clickable { onClick() }
            .padding(horizontal = 14.dp, vertical = 13.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Box(
            Modifier.size(22.dp).clip(CircleShape)
                .border(
                    2.dp,
                    if (selected) palette.accent else Color.White.copy(alpha = 0.28f),
                    CircleShape
                ),
            contentAlignment = Alignment.Center
        ) {
            Box(
                Modifier.size(11.dp).scale(dotScale).clip(CircleShape)
                    .background(Brush.linearGradient(palette.ctaGradient))
            )
        }
        if (option.audioOnly) {
            GlyphIcon(Glyph.MUSIC, palette.accentSoft, Modifier.size(19.dp))
        }
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Text(
                    option.label, fontSize = 15.sp, fontWeight = FontWeight.Bold,
                    color = InkPrimary
                )
                if (option.recommended) {
                    Box(
                        Modifier.clip(RoundedCornerShape(50))
                            .background(Brush.linearGradient(palette.ctaGradient))
                            .padding(horizontal = 8.dp, vertical = 2.dp)
                    ) {
                        Text(
                            t.recommended, fontSize = 10.5.sp,
                            fontWeight = FontWeight.ExtraBold, color = Color.White
                        )
                    }
                }
            }
            Text(option.detail, fontSize = 12.5.sp, color = InkMuted)
        }
        val size = formatBytes(option.estimatedBytes)
        if (size.isNotBlank()) {
            Box(
                Modifier.clip(RoundedCornerShape(9.dp))
                    .background(Color.Black.copy(alpha = 0.30f))
                    .padding(horizontal = 8.dp, vertical = 4.dp)
            ) {
                CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
                    Text("≈ $size", fontSize = 11.5.sp, color = InkSecondary)
                }
            }
        }
    }
}

// ---------------------------------------------------------------- download status

@Composable
private fun DownloadStatusCard(
    dlState: DlState, tab: Platform, palette: PlatformPalette, onCancel: () -> Unit
) {
    val t = LocalStrings.current
    when (val state = dlState) {
        is DlState.Running -> if (state.platform == tab) {
            val animatedPercent by animateFloatAsState(
                state.percent, tween(450), label = "dlPercent"
            )
            GlassCard(Modifier.fillMaxWidth(), corner = 26.dp, fillAlpha = 0.07f) {
                Row(
                    Modifier.padding(18.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(16.dp)
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        Canvas(Modifier.size(78.dp)) {
                            val stroke = 7.dp.toPx()
                            val inset = stroke / 2
                            drawArc(
                                Color.White.copy(alpha = 0.10f), -90f, 360f, false,
                                topLeft = Offset(inset, inset),
                                size = Size(size.width - stroke, size.height - stroke),
                                style = Stroke(width = stroke, cap = StrokeCap.Round)
                            )
                            drawArc(
                                Brush.sweepGradient(
                                    listOf(palette.accentSoft, palette.accent, palette.accentSoft)
                                ),
                                -90f, 360f * (animatedPercent / 100f).coerceIn(0f, 1f), false,
                                topLeft = Offset(inset, inset),
                                size = Size(size.width - stroke, size.height - stroke),
                                style = Stroke(width = stroke, cap = StrokeCap.Round)
                            )
                        }
                        Text(
                            percentText(state.percent.toInt(), t.lang),
                            fontSize = 16.sp, fontWeight = FontWeight.ExtraBold, color = InkPrimary
                        )
                    }
                    Column(
                        Modifier.weight(1f),
                        verticalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        Text(
                            if (state.audioOnly) t.runningAudio else t.runningVideo,
                            fontSize = 15.sp, fontWeight = FontWeight.Bold, color = InkPrimary
                        )
                        Text(
                            state.title, fontSize = 13.sp, color = InkSecondary,
                            maxLines = 1, overflow = TextOverflow.Ellipsis
                        )
                        Text(
                            when {
                                state.percent <= 0f -> t.preparing
                                else -> listOf(
                                    formatSpeed(state.speedBytesPerSec, t.lang),
                                    if (state.totalBytes > 0)
                                        t.fmt(
                                            t.ofTotal, formatBytes(state.downloadedBytes),
                                            formatBytes(state.totalBytes)
                                        )
                                    else "",
                                    if (state.etaSec > 0)
                                        t.fmt(t.remaining, formatEta(state.etaSec, t.lang))
                                    else ""
                                ).filter { it.isNotBlank() }
                                    .joinToString(" • ")
                                    .ifBlank { t.backgroundContinues }
                            },
                            fontSize = 12.sp, color = InkMuted
                        )
                    }
                    Box(
                        Modifier.heightIn(min = 48.dp).clip(RoundedCornerShape(50))
                            .background(Color(0xFFFF5C6C).copy(alpha = 0.14f))
                            .border(1.dp, Color(0xFFFF5C6C).copy(alpha = 0.45f), RoundedCornerShape(50))
                            .semantics { contentDescription = t.cancelDownload; role = Role.Button }
                            .clickable { onCancel() }
                            .padding(horizontal = 14.dp, vertical = 8.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        Text(t.cancel, fontSize = 13.sp, fontWeight = FontWeight.Bold, color = Color(0xFFFF8A94))
                    }
                }
            }
        }
        is DlState.Done -> if (state.platform == tab) {
            Banner(
                t.fmt(t.doneBanner, state.title, state.platform.folder, state.fileName),
                BannerKind.SUCCESS
            )
        }
        is DlState.Failed -> if (state.platform == tab) Banner(state.message, BannerKind.ERROR)
        is DlState.Cancelled -> if (state.platform == tab) Banner(t.downloadCancelled, BannerKind.INFO)
        DlState.Idle -> {}
    }
}

// ---------------------------------------------------------------- library / footer

/**
 * In-app library of completed downloads. Files stay in
 * Downloads/YTDownloader/<Platform> (visible in Files); here they can be
 * played with the built-in player, opened elsewhere, shared, deleted, or
 * kept/removed in history. Missing files are shown cleanly.
 */
@Composable
private fun LibrarySection(
    library: List<LibraryItem>,
    onPlay: (LibraryItem) -> Unit,
    onOpen: (LibraryItem) -> Unit,
    onShare: (LibraryItem) -> Unit,
    onDeleteFile: (LibraryItem) -> Unit,
    onRemoveHistory: (LibraryItem) -> Unit,
    onRedownload: (LibraryItem) -> Unit
) {
    val t = LocalStrings.current
    var query by remember { mutableStateOf("") }
    var sort by remember { mutableStateOf(LibrarySort.NEWEST) }
    val shown = remember(library, query, sort) { filterLibrary(library, query, sort) }
    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            GlyphIcon(Glyph.FILM, InkSecondary, Modifier.size(18.dp))
            Column(Modifier.weight(1f)) {
                Text(
                    t.libraryTitle, fontSize = 15.5.sp,
                    fontWeight = FontWeight.Bold, color = InkPrimary
                )
                Text(t.librarySubtitle, fontSize = 11.5.sp, color = InkMuted)
            }
            if (library.isNotEmpty()) {
                Box(
                    Modifier.clip(RoundedCornerShape(50))
                        .background(Color.White.copy(alpha = 0.07f))
                        .border(1.dp, Color.White.copy(alpha = 0.12f), RoundedCornerShape(50))
                        .padding(horizontal = 11.dp, vertical = 5.dp)
                ) {
                    Text(
                        localDigits(library.size.toString(), t.lang),
                        fontSize = 11.5.sp, color = InkSecondary
                    )
                }
            }
        }
        if (library.isEmpty()) {
            GlassCard(Modifier.fillMaxWidth(), corner = 24.dp, fillAlpha = 0.04f) {
                Text(
                    t.libraryEmpty,
                    Modifier.padding(18.dp),
                    fontSize = 13.sp, color = InkMuted, lineHeight = 20.sp
                )
            }
            return@Column
        }
        // Search
        Row(
            Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp))
                .background(Color.Black.copy(alpha = 0.30f))
                .border(1.dp, Color.White.copy(alpha = 0.12f), RoundedCornerShape(16.dp))
                .padding(horizontal = 14.dp, vertical = 2.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            GlyphIcon(Glyph.SEARCH, InkMuted, Modifier.size(17.dp))
            BasicTextField(
                value = query,
                onValueChange = { query = it },
                modifier = Modifier.weight(1f).padding(vertical = 11.dp),
                singleLine = true,
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                textStyle = TextStyle(color = InkPrimary, fontSize = 14.sp),
                cursorBrush = SolidColor(InkPrimary),
                decorationBox = { inner ->
                    if (query.isEmpty()) {
                        Text(t.librarySearchHint, fontSize = 14.sp, color = InkMuted)
                    }
                    inner()
                }
            )
            if (query.isNotEmpty()) {
                Box(
                    Modifier.size(48.dp)
                        .semantics { contentDescription = t.clear; role = Role.Button }
                        .clickable { query = "" },
                    contentAlignment = Alignment.Center
                ) {
                    GlyphIcon(Glyph.CLEAR, InkSecondary, Modifier.size(14.dp))
                }
            }
        }
        // Sort chips
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            val sorts = listOf(
                LibrarySort.NEWEST to t.sortNewest,
                LibrarySort.OLDEST to t.sortOldest,
                LibrarySort.LARGEST to t.sortLargest,
                LibrarySort.TITLE to t.sortTitle
            )
            sorts.forEach { (value, label) ->
                val selected = sort == value
                Box(
                    Modifier.weight(1f).heightIn(min = 44.dp)
                        .clip(RoundedCornerShape(13.dp))
                        .background(
                            if (selected) Color.White.copy(alpha = 0.16f)
                            else Color.White.copy(alpha = 0.05f)
                        )
                        .border(
                            1.dp,
                            if (selected) Color.White.copy(alpha = 0.35f)
                            else Color.White.copy(alpha = 0.10f),
                            RoundedCornerShape(13.dp)
                        )
                        .semantics {
                            contentDescription = label
                            role = Role.RadioButton
                            this.selected = selected
                        }
                        .clickable { sort = value }
                        .padding(horizontal = 4.dp, vertical = 9.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        label, fontSize = 12.sp, fontWeight = FontWeight.Bold,
                        color = if (selected) InkPrimary else InkMuted, maxLines = 1
                    )
                }
            }
        }
        if (shown.isEmpty()) {
            GlassCard(Modifier.fillMaxWidth(), corner = 24.dp, fillAlpha = 0.04f) {
                Text(
                    t.libraryNoResults,
                    Modifier.padding(18.dp),
                    fontSize = 13.sp, color = InkMuted
                )
            }
            return@Column
        }
        GlassCard(Modifier.fillMaxWidth(), corner = 24.dp, fillAlpha = 0.04f) {
            Column(Modifier.padding(horizontal = 14.dp, vertical = 6.dp)) {
                shown.forEachIndexed { index, item ->
                    LibraryRow(
                        item = item,
                        onPlay = { onPlay(item) },
                        onOpen = { onOpen(item) },
                        onShare = { onShare(item) },
                        onDeleteFile = { onDeleteFile(item) },
                        onRemoveHistory = { onRemoveHistory(item) },
                        onRedownload = { onRedownload(item) }
                    )
                    if (index < shown.size - 1) {
                        Box(
                            Modifier.fillMaxWidth().height(1.dp)
                                .background(Color.White.copy(alpha = 0.06f))
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun LibraryRow(
    item: LibraryItem,
    onPlay: () -> Unit,
    onOpen: () -> Unit,
    onShare: () -> Unit,
    onDeleteFile: () -> Unit,
    onRemoveHistory: () -> Unit,
    onRedownload: () -> Unit
) {
    val t = LocalStrings.current
    val context = LocalContext.current
    val itemPalette = paletteOf(item.platform)
    var thumb by remember(item.key) { mutableStateOf<Bitmap?>(null) }
    LaunchedEffect(item.key) {
        if (!item.missing) {
            thumb = withContext(Dispatchers.IO) {
                runCatching {
                    context.contentResolver.loadThumbnail(
                        Uri.parse(item.uri), android.util.Size(320, 320), null
                    )
                }.getOrNull() ?: item.thumbnailUrl.takeIf { it.isNotBlank() }?.let { url ->
                    runCatching {
                        URL(url).openStream().use { BitmapFactory.decodeStream(it) }
                    }.getOrNull()
                }
            }
        }
    }
    Column(Modifier.fillMaxWidth().padding(vertical = 12.dp)) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Box(
                Modifier.size(width = 86.dp, height = 56.dp)
                    .clip(RoundedCornerShape(14.dp))
                    .background(itemPalette.accent.copy(alpha = 0.16f))
                    .border(
                        1.dp, itemPalette.accent.copy(alpha = 0.30f),
                        RoundedCornerShape(14.dp)
                    )
                    .semantics {
                        contentDescription = t.playInApp; role = Role.Button
                    }
                    .clickable(enabled = !item.missing) { onPlay() },
                contentAlignment = Alignment.Center
            ) {
                val art = thumb
                if (art != null) {
                    Image(
                        art.asImageBitmap(), contentDescription = null,
                        modifier = Modifier.fillMaxSize(),
                        contentScale = ContentScale.Crop
                    )
                } else {
                    PlatformIcon(item.platform, Modifier.size(26.dp))
                }
                if (!item.missing) {
                    Box(
                        Modifier.size(30.dp).clip(CircleShape)
                            .background(Color.Black.copy(alpha = 0.45f)),
                        contentAlignment = Alignment.Center
                    ) {
                        GlyphIcon(Glyph.PLAY, Color.White, Modifier.size(15.dp))
                    }
                }
                if (item.durationMs > 0) {
                    Box(
                        Modifier.align(Alignment.BottomEnd)
                            .padding(4.dp).clip(RoundedCornerShape(6.dp))
                            .background(Color.Black.copy(alpha = 0.65f))
                            .padding(horizontal = 5.dp, vertical = 2.dp)
                    ) {
                        Text(
                            formatClock(item.durationMs, t.lang),
                            fontSize = 10.5.sp, fontWeight = FontWeight.Bold,
                            color = Color.White
                        )
                    }
                }
            }
            Column(
                Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(3.dp)
            ) {
                Text(
                    item.title, fontSize = 13.5.sp, fontWeight = FontWeight.Bold,
                    color = if (item.missing) InkMuted else InkPrimary,
                    maxLines = 2, overflow = TextOverflow.Ellipsis
                )
                Text(
                    listOf(
                        item.platform.label(t.lang),
                        if (item.audioOnly) t.audioWord else t.videoWord,
                        SimpleDateFormat("yyyy/MM/dd HH:mm", Locale.US)
                            .format(Date(item.dateMs)),
                        formatBytes(item.sizeBytes)
                    ).filter { it.isNotBlank() }.joinToString(" • "),
                    fontSize = 11.5.sp, color = InkMuted
                )
                if (item.missing) {
                    Text(
                        t.missingFileBadge, fontSize = 11.5.sp,
                        fontWeight = FontWeight.Bold, color = Color(0xFFFF8A94)
                    )
                    Text(
                        t.missingFileNote, fontSize = 11.5.sp,
                        color = InkMuted, lineHeight = 17.sp
                    )
                }
            }
        }
        Row(
            Modifier.padding(top = 9.dp),
            horizontalArrangement = Arrangement.spacedBy(7.dp)
        ) {
            if (!item.missing) {
                LibraryAction(t.playInApp, Glyph.PLAY, itemPalette) { onPlay() }
                LibraryAction(t.openInFiles, Glyph.FILM, itemPalette) { onOpen() }
                LibraryAction(t.share, Glyph.SHARE, itemPalette) { onShare() }
                LibraryAction(t.deleteFile, Glyph.TRASH, itemPalette, danger = true) {
                    onDeleteFile()
                }
            }
            if (item.url.isNotBlank() && item.selector.isNotBlank()) {
                LibraryAction(t.redownload, Glyph.REFRESH, itemPalette) { onRedownload() }
            }
            if (item.inHistory) {
                LibraryAction(t.removeFromHistory, Glyph.CLOCK, itemPalette) {
                    onRemoveHistory()
                }
            }
        }
    }
}

@Composable
private fun LibraryAction(
    label: String, glyph: Glyph, palette: PlatformPalette,
    danger: Boolean = false, onClick: () -> Unit
) {
    val color = if (danger) Color(0xFFFF8A94) else palette.accentSoft
    Box(
        Modifier.heightIn(min = 44.dp).clip(RoundedCornerShape(50))
            .background(color.copy(alpha = 0.10f))
            .border(1.dp, color.copy(alpha = 0.32f), RoundedCornerShape(50))
            .semantics { contentDescription = label; role = Role.Button }
            .clickable { onClick() }
            .padding(horizontal = 11.dp, vertical = 7.dp),
        contentAlignment = Alignment.Center
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(5.dp)
        ) {
            GlyphIcon(glyph, color, Modifier.size(14.dp))
            Text(label, fontSize = 11.5.sp, fontWeight = FontWeight.Bold, color = color)
        }
    }
}

@Composable
private fun ConfirmDeleteDialog(
    item: LibraryItem,
    onDismiss: () -> Unit,
    onConfirm: () -> Unit
) {
    val t = LocalStrings.current
    Box(
        Modifier.fillMaxSize().background(Color.Black.copy(alpha = 0.62f))
            .clickable { onDismiss() }
            .padding(horizontal = 28.dp),
        contentAlignment = Alignment.Center
    ) {
        GlassCard(
            Modifier.fillMaxWidth().clickable(enabled = false) {},
            corner = 26.dp, fillAlpha = 0.10f
        ) {
            Column(
                Modifier.padding(20.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    GlyphIcon(Glyph.TRASH, Color(0xFFFF8A94), Modifier.size(20.dp))
                    Text(
                        t.confirmDeleteFileTitle, fontSize = 16.sp,
                        fontWeight = FontWeight.ExtraBold, color = InkPrimary
                    )
                }
                Text(
                    t.fmt(t.confirmDeleteFileBody, item.title),
                    fontSize = 13.5.sp, color = InkSecondary, lineHeight = 21.sp
                )
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    Box(
                        Modifier.weight(1f).heightIn(min = 50.dp)
                            .clip(RoundedCornerShape(15.dp))
                            .background(Color.White.copy(alpha = 0.08f))
                            .border(
                                1.dp, Color.White.copy(alpha = 0.16f),
                                RoundedCornerShape(15.dp)
                            )
                            .semantics {
                                contentDescription = t.keepFile; role = Role.Button
                            }
                            .clickable { onDismiss() },
                        contentAlignment = Alignment.Center
                    ) {
                        Text(
                            t.keepFile, fontSize = 14.sp,
                            fontWeight = FontWeight.Bold, color = InkPrimary
                        )
                    }
                    Box(
                        Modifier.weight(1f).heightIn(min = 50.dp)
                            .clip(RoundedCornerShape(15.dp))
                            .background(
                                Brush.linearGradient(
                                    listOf(Color(0xFFFF5C6C), Color(0xFFE11D48))
                                )
                            )
                            .semantics {
                                contentDescription = t.confirmDelete; role = Role.Button
                            }
                            .clickable { onConfirm() },
                        contentAlignment = Alignment.Center
                    ) {
                        Text(
                            t.confirmDelete, fontSize = 14.sp,
                            fontWeight = FontWeight.ExtraBold, color = Color.White
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun HistoryAction(
    label: String, palette: PlatformPalette,
    danger: Boolean = false, onClick: () -> Unit
) {
    val color = if (danger) Color(0xFFFF8A94) else palette.accentSoft
    Box(
        Modifier.heightIn(min = 48.dp).clip(RoundedCornerShape(50))
            .background(color.copy(alpha = 0.10f))
            .border(1.dp, color.copy(alpha = 0.32f), RoundedCornerShape(50))
            .semantics { contentDescription = label; role = Role.Button }
            .clickable { onClick() }
            .padding(horizontal = 13.dp, vertical = 7.dp),
        contentAlignment = Alignment.Center
    ) {
        Text(label, fontSize = 12.sp, fontWeight = FontWeight.Bold, color = color)
    }
}

private fun mimeOf(fileName: String, audioOnly: Boolean): String =
    when (fileName.substringAfterLast('.', "").lowercase()) {
        "mp4" -> "video/mp4"; "mkv" -> "video/x-matroska"; "webm" -> "video/webm"
        "mov" -> "video/quicktime"; "mp3" -> "audio/mpeg"; "m4a" -> "audio/mp4"
        "opus" -> "audio/opus"; "wav" -> "audio/wav"; "ogg" -> "audio/ogg"
        else -> if (audioOnly) "audio/*" else "video/*"
    }

private fun openLibraryFile(context: Context, item: LibraryItem, onError: (String) -> Unit) {
    val t = stringsOf(SettingsStore.load(context).language)
    if (item.missing || item.uri.isBlank()) {
        onError(t.fmt(t.fileNotFound, item.fileName))
        return
    }
    runCatching {
        context.startActivity(
            Intent(Intent.ACTION_VIEW).apply {
                setDataAndType(Uri.parse(item.uri), mimeOf(item.fileName, item.audioOnly))
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
        )
    }.onFailure { onError(t.noAppToOpen) }
}

private fun shareLibraryFile(context: Context, item: LibraryItem, onError: (String) -> Unit) {
    val t = stringsOf(SettingsStore.load(context).language)
    if (item.missing || item.uri.isBlank()) {
        onError(t.fmt(t.fileNotFound, item.fileName))
        return
    }
    runCatching {
        val send = Intent(Intent.ACTION_SEND).apply {
            type = mimeOf(item.fileName, item.audioOnly)
            putExtra(Intent.EXTRA_STREAM, Uri.parse(item.uri))
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        context.startActivity(Intent.createChooser(send, t.shareChooser))
    }.onFailure { onError(t.shareFailed) }
}

// ---------------------------------------------------------------- clipboard / queue / settings

@Composable
private fun ClipboardSuggestionBanner(
    suggestion: PlatformLink, palette: PlatformPalette,
    onAccept: () -> Unit, onDismiss: () -> Unit
) {
    val t = LocalStrings.current
    GlassCard(Modifier.fillMaxWidth(), corner = 22.dp, fillAlpha = 0.08f) {
        Row(
            Modifier.padding(15.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            PlatformIcon(suggestion.platform, Modifier.size(30.dp))
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(
                    t.fmt(t.clipboardFound, suggestion.platform.label(t.lang)),
                    fontSize = 14.sp, fontWeight = FontWeight.Bold, color = InkPrimary
                )
                CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
                    Text(
                        suggestion.url, fontSize = 11.5.sp, color = InkMuted,
                        maxLines = 1, overflow = TextOverflow.Ellipsis
                    )
                }
            }
            Box(
                Modifier.heightIn(min = 48.dp).clip(RoundedCornerShape(50))
                    .background(Brush.linearGradient(palette.ctaGradient))
                    .semantics { contentDescription = t.clipboardDownloadDesc; role = Role.Button }
                    .clickable { onAccept() }
                    .padding(horizontal = 15.dp, vertical = 9.dp),
                contentAlignment = Alignment.Center
            ) {
                Text(t.clipboardDownload, fontSize = 13.sp, fontWeight = FontWeight.ExtraBold, color = Color.White)
            }
            Box(
                Modifier.size(48.dp)
                    .semantics { contentDescription = t.dismissSuggestion; role = Role.Button }
                    .clickable { onDismiss() },
                contentAlignment = Alignment.Center
            ) {
                GlyphIcon(Glyph.CLEAR, InkMuted, Modifier.size(15.dp))
            }
        }
    }
}

@Composable
private fun QueueSection(
    queue: List<QueueItem>,
    onCancel: (String) -> Unit,
    onRemove: (String) -> Unit,
    onRetry: (String) -> Unit,
    onClearFinished: () -> Unit
) {
    val t = LocalStrings.current
    val active = QueueLogic.activeCount(queue)
    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            GlyphIcon(Glyph.DOWNLOAD, InkSecondary, Modifier.size(18.dp))
            Text(
                if (active > 0)
                    t.fmt(t.queueTitleActive, localDigits(active.toString(), t.lang))
                else t.queueTitle,
                fontSize = 15.5.sp, fontWeight = FontWeight.Bold, color = InkPrimary,
                modifier = Modifier.weight(1f)
            )
            if (queue.any { !it.isActive }) {
                Box(
                    Modifier.heightIn(min = 48.dp).clip(RoundedCornerShape(50))
                        .background(Color.White.copy(alpha = 0.06f))
                        .semantics { contentDescription = t.clearFinishedDesc; role = Role.Button }
                        .clickable { onClearFinished() }
                        .padding(horizontal = 12.dp, vertical = 6.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Text(t.clearFinished, fontSize = 12.sp, color = InkSecondary)
                }
            }
        }
        GlassCard(Modifier.fillMaxWidth(), corner = 24.dp, fillAlpha = 0.04f) {
            Column(Modifier.padding(horizontal = 16.dp, vertical = 6.dp)) {
                queue.forEachIndexed { index, item ->
                    val itemPalette = paletteOf(item.platform)
                    Column(Modifier.fillMaxWidth().padding(vertical = 11.dp)) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(12.dp)
                        ) {
                            Box(
                                Modifier.size(42.dp).clip(RoundedCornerShape(13.dp))
                                    .background(itemPalette.accent.copy(alpha = 0.16f))
                                    .border(
                                        1.dp, itemPalette.accent.copy(alpha = 0.30f),
                                        RoundedCornerShape(13.dp)
                                    ),
                                contentAlignment = Alignment.Center
                            ) {
                                PlatformIcon(item.platform, Modifier.size(22.dp))
                            }
                            Column(
                                Modifier.weight(1f),
                                verticalArrangement = Arrangement.spacedBy(3.dp)
                            ) {
                                Text(
                                    item.title, fontSize = 13.5.sp, color = InkPrimary,
                                    maxLines = 1, overflow = TextOverflow.Ellipsis
                                )
                                Text(
                                    queueStatusText(queue, item, t),
                                    fontSize = 11.5.sp,
                                    color = when (item.status) {
                                        QueueStatus.FAILED -> Color(0xFFFF8A94)
                                        QueueStatus.DONE -> Color(0xFF34D399)
                                        else -> InkMuted
                                    },
                                    maxLines = 2, overflow = TextOverflow.Ellipsis
                                )
                            }
                            when (item.status) {
                                QueueStatus.RUNNING ->
                                    HistoryAction(t.cancel, itemPalette, danger = true) { onCancel(item.id) }
                                QueueStatus.WAITING ->
                                    HistoryAction(t.removeFromQueue, itemPalette, danger = true) { onRemove(item.id) }
                                QueueStatus.FAILED, QueueStatus.CANCELLED ->
                                    HistoryAction(t.retry, itemPalette) { onRetry(item.id) }
                                QueueStatus.DONE -> GlyphIcon(
                                    Glyph.CHECK, Color(0xFF34D399), Modifier.size(18.dp)
                                )
                            }
                        }
                        if (item.status == QueueStatus.RUNNING) {
                            val animated by animateFloatAsState(
                                item.percent, tween(450), label = "queuePercent"
                            )
                            Box(
                                Modifier.fillMaxWidth().padding(top = 10.dp).height(6.dp)
                                    .clip(RoundedCornerShape(50))
                                    .background(Color.White.copy(alpha = 0.09f))
                            ) {
                                Box(
                                    Modifier.fillMaxWidth(
                                        (animated / 100f).coerceIn(0.02f, 1f)
                                    ).height(6.dp).clip(RoundedCornerShape(50))
                                        .background(Brush.linearGradient(itemPalette.ctaGradient))
                                )
                            }
                        }
                    }
                    if (index < queue.size - 1) {
                        Box(
                            Modifier.fillMaxWidth().height(1.dp)
                                .background(Color.White.copy(alpha = 0.06f))
                        )
                    }
                }
            }
        }
    }
}

private fun queueStatusText(
    queue: List<QueueItem>, item: QueueItem, t: Strings
): String = when (item.status) {
    QueueStatus.WAITING -> t.fmt(
        t.queueWaiting,
        localDigits(QueueLogic.positionOf(queue, item.id).toString(), t.lang),
        item.platform.label(t.lang)
    )
    QueueStatus.RUNNING -> listOf(
        percentText(item.percent.toInt(), t.lang),
        formatSpeed(item.speedBytesPerSec, t.lang),
        if (item.estimatedBytes > 0)
            t.fmt(t.ofTotal, formatBytes(item.downloadedBytes), formatBytes(item.estimatedBytes))
        else "",
        if (item.etaSec > 0) t.fmt(t.remaining, formatEta(item.etaSec, t.lang)) else ""
    ).filter { it.isNotBlank() }.joinToString(" • ")
    QueueStatus.DONE -> t.fmt(t.queueDone, item.fileName ?: "")
    QueueStatus.FAILED -> item.error ?: t.queueFailed
    QueueStatus.CANCELLED -> t.queueCancelled
}

@Composable
private fun SettingsSection(
    settings: AppSettings, palette: PlatformPalette,
    onChange: (AppSettings) -> Unit
) {
    val t = LocalStrings.current
    GlassCard(Modifier.fillMaxWidth(), corner = 24.dp, fillAlpha = 0.04f) {
        Column(
            Modifier.padding(18.dp),
            verticalArrangement = Arrangement.spacedBy(15.dp)
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                GlyphIcon(Glyph.FILM, palette.accentSoft, Modifier.size(18.dp))
                Text(
                    t.settingsTitle, fontSize = 15.5.sp,
                    fontWeight = FontWeight.Bold, color = InkPrimary
                )
            }
            SettingLabel(t.languageLabel)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                AppLanguage.entries.forEach { language ->
                    SettingChip(
                        label = language.label,
                        selected = settings.language == language,
                        palette = palette,
                        modifier = Modifier.weight(1f)
                    ) { onChange(settings.copy(language = language)) }
                }
            }
            SettingLabel(t.defaultQualityLabel)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                DefaultQuality.entries.forEach { quality ->
                    SettingChip(
                        label = quality.label(t.lang),
                        selected = settings.defaultQuality == quality,
                        palette = palette,
                        modifier = Modifier.weight(1f)
                    ) { onChange(settings.copy(defaultQuality = quality)) }
                }
            }
            SettingLabel(t.audioFormatLabel)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                AudioFormat.entries.forEach { format ->
                    SettingChip(
                        label = format.labelFa,
                        selected = settings.audioFormat == format,
                        palette = palette,
                        modifier = Modifier.weight(1f)
                    ) { onChange(settings.copy(audioFormat = format)) }
                }
            }
            SettingToggle(
                title = t.wifiOnlyTitle,
                subtitle = t.wifiOnlySubtitle,
                checked = settings.wifiOnly, palette = palette
            ) { onChange(settings.copy(wifiOnly = it)) }
            SettingToggle(
                title = t.subtitlesTitle,
                subtitle = t.subtitlesSubtitle,
                checked = settings.subtitles, palette = palette
            ) { onChange(settings.copy(subtitles = it)) }
            SettingToggle(
                title = t.thumbnailTitle,
                subtitle = t.thumbnailSubtitle,
                checked = settings.thumbnail, palette = palette
            ) { onChange(settings.copy(thumbnail = it)) }
            SettingLabel(t.routeLabel)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                YoutubeRoute.entries.forEach { route ->
                    SettingChip(
                        label = route.label(t.lang),
                        selected = settings.youtubeRoute == route,
                        palette = palette,
                        modifier = Modifier.weight(1f)
                    ) { onChange(settings.copy(youtubeRoute = route)) }
                }
            }
            Text(t.mirrorNote, fontSize = 12.sp, color = InkMuted, lineHeight = 19.sp)
            Text(t.mirrorPrivacyNote, fontSize = 12.sp, color = InkMuted, lineHeight = 19.sp)
            MirrorSettingsBlock(settings, palette, onChange)
            SettingLabel(t.proxyLabel)
            var proxyText by remember { mutableStateOf(settings.proxy) }
            val proxyValid = isValidProxyInput(proxyText)
            CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
                Row(
                    Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp))
                        .background(Color.Black.copy(alpha = 0.30f))
                        .border(
                            1.dp,
                            if (proxyValid) Color.White.copy(alpha = 0.14f)
                            else Color(0xFFFF5C6C).copy(alpha = 0.65f),
                            RoundedCornerShape(16.dp)
                        )
                        .padding(horizontal = 14.dp, vertical = 2.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    BasicTextField(
                        value = proxyText,
                        onValueChange = { value ->
                            proxyText = value
                            normalizeProxy(value)?.let { normalized ->
                                if (normalized != settings.proxy) {
                                    onChange(settings.copy(proxy = normalized))
                                }
                            }
                        },
                        modifier = Modifier.weight(1f).padding(vertical = 11.dp),
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(
                            keyboardType = KeyboardType.Uri,
                            imeAction = ImeAction.Done
                        ),
                        textStyle = TextStyle(color = InkPrimary, fontSize = 13.5.sp),
                        cursorBrush = SolidColor(palette.accent),
                        decorationBox = { inner ->
                            if (proxyText.isEmpty()) {
                                Text(
                                    t.proxyHint, fontSize = 13.5.sp, color = InkMuted,
                                    maxLines = 1, overflow = TextOverflow.Ellipsis
                                )
                            }
                            inner()
                        }
                    )
                    if (proxyText.isNotEmpty()) {
                        Box(
                            Modifier.size(48.dp)
                                .semantics {
                                    contentDescription = t.clear; role = Role.Button
                                }
                                .clickable {
                                    proxyText = ""
                                    onChange(settings.copy(proxy = ""))
                                },
                            contentAlignment = Alignment.Center
                        ) {
                            GlyphIcon(Glyph.CLEAR, InkSecondary, Modifier.size(14.dp))
                        }
                    }
                }
            }
            Text(
                if (proxyValid) t.proxyNote else t.proxyInvalid,
                fontSize = 12.sp,
                color = if (proxyValid) InkMuted else Color(0xFFFF8A94),
                lineHeight = 19.sp
            )
            Text(
                t.storageNote,
                fontSize = 12.sp, color = InkMuted, lineHeight = 19.sp
            )
        }
    }
}


@Composable
private fun MirrorSettingsBlock(
    settings: AppSettings, palette: PlatformPalette,
    onChange: (AppSettings) -> Unit
) {
    val t = LocalStrings.current
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var customText by remember { mutableStateOf(settings.customMirror) }
    val customValid = isValidCustomMirrorInput(customText)
    var testing by remember { mutableStateOf(false) }
    var results by remember { mutableStateOf<List<MirrorClient.InstanceHealth>>(emptyList()) }
    var lastUsed by remember { mutableStateOf(MirrorClient.lastUsed(context)) }

    SettingLabel(t.customMirrorLabel)
    CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
        Row(
            Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp))
                .background(Color.Black.copy(alpha = 0.30f))
                .border(
                    1.dp,
                    if (customValid) Color.White.copy(alpha = 0.14f)
                    else Color(0xFFFF5C6C).copy(alpha = 0.65f),
                    RoundedCornerShape(16.dp)
                )
                .padding(horizontal = 14.dp, vertical = 2.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            BasicTextField(
                value = customText,
                onValueChange = { value ->
                    customText = value
                    if (isValidCustomMirrorInput(value) &&
                        value.trim() != settings.customMirror
                    ) {
                        onChange(settings.copy(customMirror = value.trim()))
                    }
                },
                modifier = Modifier.weight(1f).padding(vertical = 11.dp),
                singleLine = true,
                keyboardOptions = KeyboardOptions(
                    keyboardType = KeyboardType.Uri,
                    imeAction = ImeAction.Done
                ),
                textStyle = TextStyle(color = InkPrimary, fontSize = 13.5.sp),
                cursorBrush = SolidColor(palette.accent),
                decorationBox = { inner ->
                    if (customText.isEmpty()) {
                        Text(
                            t.customMirrorHint, fontSize = 13.5.sp, color = InkMuted,
                            maxLines = 1, overflow = TextOverflow.Ellipsis
                        )
                    }
                    inner()
                }
            )
            if (customText.isNotEmpty()) {
                Box(
                    Modifier.size(48.dp)
                        .semantics {
                            contentDescription = t.clear; role = Role.Button
                        }
                        .clickable {
                            customText = ""
                            onChange(settings.copy(customMirror = ""))
                        },
                    contentAlignment = Alignment.Center
                ) {
                    GlyphIcon(Glyph.CLEAR, InkSecondary, Modifier.size(14.dp))
                }
            }
        }
    }
    if (!customValid) {
        Text(
            t.customMirrorInvalid, fontSize = 12.sp,
            color = Color(0xFFFF8A94), lineHeight = 19.sp
        )
    }
    lastUsed?.let { name ->
        Text(
            t.fmt(t.mirrorLastUsed, name),
            fontSize = 12.sp, color = InkMuted, lineHeight = 19.sp
        )
    }
    Box(
        Modifier.clip(RoundedCornerShape(13.dp))
            .background(Color.White.copy(alpha = 0.07f))
            .border(1.dp, Color.White.copy(alpha = 0.16f), RoundedCornerShape(13.dp))
            .clickable(enabled = !testing) {
                testing = true
                scope.launch {
                    results = withContext(Dispatchers.IO) {
                        MirrorClient.testInstances(settings)
                    }
                    lastUsed = MirrorClient.lastUsed(context)
                    testing = false
                }
            }
            .padding(horizontal = 15.dp, vertical = 10.dp)
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(7.dp)
        ) {
            if (testing) {
                CircularProgressIndicator(
                    Modifier.size(14.dp), strokeWidth = 2.dp, color = InkPrimary
                )
            }
            Text(
                if (testing) t.mirrorTesting else t.mirrorTestButton,
                fontSize = 13.sp, fontWeight = FontWeight.Bold, color = InkPrimary
            )
        }
    }
    results.forEach { health ->
        Row(
            Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Text(
                if (health.ok) "✓" else "✗",
                fontSize = 13.sp, fontWeight = FontWeight.Bold,
                color = if (health.ok) Color(0xFF7BE3A8) else Color(0xFFFF8A94)
            )
            CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
                Text(
                    health.instance.displayName,
                    fontSize = 12.sp, color = InkSecondary,
                    modifier = Modifier.weight(1f),
                    maxLines = 1, overflow = TextOverflow.Ellipsis
                )
            }
            Text(
                if (health.ok) t.fmt(
                    t.mirrorTestOk, localDigits(health.latencyMs.toString(), t.lang)
                ) else t.mirrorTestFail,
                fontSize = 12.sp, color = InkMuted
            )
        }
    }
}

@Composable
private fun SettingLabel(text: String) {
    Text(text, fontSize = 13.sp, fontWeight = FontWeight.Bold, color = InkSecondary)
}

@Composable
private fun SettingChip(
    label: String, selected: Boolean, palette: PlatformPalette,
    modifier: Modifier = Modifier, onClick: () -> Unit
) {
    Box(
        modifier.heightIn(min = 48.dp).clip(RoundedCornerShape(14.dp))
            .background(
                if (selected) Brush.linearGradient(palette.ctaGradient)
                else Brush.linearGradient(
                    listOf(Color.White.copy(alpha = 0.06f), Color.White.copy(alpha = 0.04f))
                )
            )
            .border(
                1.dp,
                if (selected) Color.White.copy(alpha = 0.30f)
                else Color.White.copy(alpha = 0.10f),
                RoundedCornerShape(14.dp)
            )
            .semantics {
                contentDescription = label; role = Role.RadioButton; this.selected = selected
            }
            .clickable { onClick() }
            .padding(horizontal = 6.dp, vertical = 10.dp),
        contentAlignment = Alignment.Center
    ) {
        Text(
            label, fontSize = 12.5.sp, fontWeight = FontWeight.Bold,
            color = if (selected) Color.White else InkSecondary,
            textAlign = TextAlign.Center, maxLines = 1
        )
    }
}

@Composable
private fun SettingToggle(
    title: String, subtitle: String, checked: Boolean,
    palette: PlatformPalette, onChange: (Boolean) -> Unit
) {
    Row(
        Modifier.fillMaxWidth().heightIn(min = 52.dp)
            .semantics {
                contentDescription = title; role = Role.Switch; selected = checked
            }
            .clickable { onChange(!checked) }
            .padding(vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(title, fontSize = 14.sp, fontWeight = FontWeight.Bold, color = InkPrimary)
            Text(subtitle, fontSize = 12.sp, color = InkMuted)
        }
        val knob by animateFloatAsState(if (checked) 1f else 0f, tween(220), label = "toggleKnob")
        Box(
            Modifier.width(54.dp).height(32.dp).clip(RoundedCornerShape(50))
                .background(
                    if (checked) Brush.linearGradient(palette.ctaGradient)
                    else Brush.linearGradient(
                        listOf(Color.White.copy(alpha = 0.14f), Color.White.copy(alpha = 0.08f))
                    )
                )
                .border(1.dp, Color.White.copy(alpha = 0.16f), RoundedCornerShape(50))
                .padding(3.dp)
        ) {
            Box(
                Modifier.size(26.dp)
                    .align(if (knob > 0.5f) Alignment.CenterEnd else Alignment.CenterStart)
                    .clip(CircleShape).background(Color.White)
                    .shadow(4.dp, CircleShape, clip = false)
            )
        }
    }
}

@Composable
private fun EngineFooter(
    version: String, updating: Boolean,
    palette: PlatformPalette, onUpdate: () -> Unit
) {
    val t = LocalStrings.current
    GlassCard(Modifier.fillMaxWidth(), corner = 24.dp, fillAlpha = 0.04f) {
        Column(
            Modifier.padding(18.dp),
            verticalArrangement = Arrangement.spacedBy(11.dp)
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Box(
                    Modifier.size(42.dp).clip(RoundedCornerShape(13.dp))
                        .background(Color.White.copy(alpha = 0.07f))
                        .border(1.dp, Color.White.copy(alpha = 0.12f), RoundedCornerShape(13.dp)),
                    contentAlignment = Alignment.Center
                ) {
                    GlyphIcon(Glyph.REFRESH, palette.accentSoft, Modifier.size(20.dp))
                }
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text(
                        t.engineTitle, fontSize = 14.5.sp,
                        fontWeight = FontWeight.Bold, color = InkPrimary
                    )
                    CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
                        Text(version, fontSize = 12.sp, color = InkMuted)
                    }
                }
                Box(
                    Modifier.clip(RoundedCornerShape(13.dp))
                        .background(Color.White.copy(alpha = 0.07f))
                        .border(1.dp, Color.White.copy(alpha = 0.16f), RoundedCornerShape(13.dp))
                        .clickable(enabled = !updating) { onUpdate() }
                        .padding(horizontal = 15.dp, vertical = 10.dp)
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(7.dp)
                    ) {
                        if (updating) {
                            CircularProgressIndicator(
                                Modifier.size(14.dp), strokeWidth = 2.dp, color = InkPrimary
                            )
                        }
                        Text(
                            if (updating) t.updating else t.update,
                            fontSize = 13.sp, fontWeight = FontWeight.Bold, color = InkPrimary
                        )
                    }
                }
            }
            Text(
                t.engineNote,
                fontSize = 12.sp, color = InkMuted, lineHeight = 19.sp
            )
        }
    }
}
