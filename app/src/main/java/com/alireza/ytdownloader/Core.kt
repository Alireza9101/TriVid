package com.alireza.ytdownloader

/**
 * Pure, unit-testable logic for v1.2: settings, download queue, formatting,
 * clipboard suggestion and storage checks. No Android APIs here.
 */

// ------------------------------------------------------------------ settings

enum class DefaultQuality(val id: String) {
    BEST("best"),
    HD720("720"),
    AUDIO("audio");

    fun label(lang: AppLanguage): String {
        val t = stringsOf(lang)
        return when (this) {
            BEST -> t.qualityBest
            HD720 -> t.quality720
            AUDIO -> t.qualityAudio
        }
    }

    companion object {
        fun fromId(id: String?): DefaultQuality = entries.firstOrNull { it.id == id } ?: BEST
    }
}

enum class AudioFormat(val id: String, val labelFa: String, val ytDlpValue: String) {
    MP3("mp3", "MP3", "mp3"),
    M4A("m4a", "M4A", "m4a"),
    OPUS("opus", "Opus", "opus"),
    WAV("wav", "WAV", "wav");

    companion object {
        fun fromId(id: String?): AudioFormat = entries.firstOrNull { it.id == id } ?: MP3
    }
}

data class AppSettings(
    val language: AppLanguage = AppLanguage.FA,
    val defaultQuality: DefaultQuality = DefaultQuality.BEST,
    val wifiOnly: Boolean = false,
    val audioFormat: AudioFormat = AudioFormat.MP3,
    val subtitles: Boolean = false,
    val thumbnail: Boolean = false,
    /** Optional user proxy for yt-dlp ("" = none). See [normalizeProxy]. */
    val proxy: String = "",
    /** YouTube route: direct, public mirror fallback, or mirror only. */
    val youtubeRoute: YoutubeRoute = YoutubeRoute.AUTO,
    /** Optional custom Piped/Invidious instance ("" = built-ins only). */
    val customMirror: String = ""
) {
    fun toMap(): Map<String, String> = mapOf(
        "language" to language.id,
        "defaultQuality" to defaultQuality.id,
        "wifiOnly" to wifiOnly.toString(),
        "audioFormat" to audioFormat.id,
        "subtitles" to subtitles.toString(),
        "thumbnail" to thumbnail.toString(),
        "proxy" to proxy,
        "youtubeRoute" to youtubeRoute.id,
        "customMirror" to customMirror
    )

    companion object {
        fun fromMap(map: Map<String, String?>): AppSettings = AppSettings(
            language = AppLanguage.fromId(map["language"]),
            defaultQuality = DefaultQuality.fromId(map["defaultQuality"]),
            wifiOnly = map["wifiOnly"] == "true",
            audioFormat = AudioFormat.fromId(map["audioFormat"]),
            subtitles = map["subtitles"] == "true",
            thumbnail = map["thumbnail"] == "true",
            proxy = normalizeProxy(map["proxy"]) ?: "",
            youtubeRoute = YoutubeRoute.fromId(map["youtubeRoute"]),
            customMirror = map["customMirror"]?.trim().orEmpty()
                .takeIf { isValidCustomMirrorInput(it) } ?: ""
        )
    }
}

// ------------------------------------------------------------------ proxy

private val proxyRegex = Regex(
    """(?i)^(https?|socks5h?)://(?:([^:@/\s]+)(?::([^@/\s]*))?@)?""" +
        """([A-Za-z0-9.\-]+|\[[0-9a-fA-F:]+\])(?::(\d{1,5}))?/?$"""
)

/**
 * Validates and normalises a user-supplied proxy for yt-dlp's --proxy.
 * Accepts http/https/socks5/socks5h, optional user:password@ and port.
 * Returns "" for blank input (no proxy) and null for invalid input.
 * The app ships no proxy of its own; this only uses the user's own proxy.
 */
fun normalizeProxy(raw: String?): String? {
    val text = raw?.trim().orEmpty()
    if (text.isEmpty()) return ""
    val match = proxyRegex.matchEntire(text) ?: return null
    val (scheme, user, password, host, port) = match.destructured
    val cleanHost = host.lowercase()
    val hostOk = cleanHost == "localhost" || cleanHost.startsWith("[") ||
        (cleanHost.contains('.') && !cleanHost.startsWith(".") && !cleanHost.endsWith(".") &&
            cleanHost.split('.').all { it.isNotBlank() })
    if (!hostOk) return null
    val portNumber = port.takeIf { it.isNotBlank() }?.toIntOrNull()
    if (port.isNotBlank() && (portNumber == null || portNumber !in 1..65535)) return null
    return buildString {
        append(scheme.lowercase()).append("://")
        if (user.isNotBlank()) {
            append(user)
            if (password.isNotBlank()) append(':').append(password)
            append('@')
        }
        append(cleanHost)
        if (portNumber != null) append(':').append(portNumber)
    }
}

/** True when the settings proxy field holds blank or a usable proxy. */
fun isValidProxyInput(raw: String): Boolean = normalizeProxy(raw) != null

/** Picks the option matching the user's default-quality setting. */
fun pickDefaultOption(options: List<QualityOption>, setting: DefaultQuality): QualityOption? {
    if (options.isEmpty()) return null
    return when (setting) {
        DefaultQuality.AUDIO ->
            options.firstOrNull { it.audioOnly } ?: options.first()
        DefaultQuality.HD720 ->
            options.firstOrNull { !it.audioOnly && it.label.startsWith("720") }
                ?: options.firstOrNull { it.recommended }
                ?: options.firstOrNull { !it.audioOnly }
                ?: options.first()
        DefaultQuality.BEST ->
            options.firstOrNull { it.recommended }
                ?: options.firstOrNull { !it.audioOnly }
                ?: options.first()
    }
}

// ------------------------------------------------------------------ queue

enum class QueueStatus { WAITING, RUNNING, DONE, FAILED, CANCELLED }

data class QueueItem(
    val id: String,
    val url: String,
    val title: String,
    val platform: Platform,
    val optionId: String,
    val optionLabel: String,
    val selector: String,
    val audioOnly: Boolean,
    val estimatedBytes: Long = 0,
    val status: QueueStatus = QueueStatus.WAITING,
    val percent: Float = 0f,
    val etaSec: Long = -1,
    val speedBytesPerSec: Long = 0,
    val downloadedBytes: Long = 0,
    val error: String? = null,
    val fileName: String? = null,
    val durationSec: Int = 0,
    val thumbnailUrl: String = ""
) {
    val isActive: Boolean get() = status == QueueStatus.WAITING || status == QueueStatus.RUNNING
}

/** Immutable queue transitions, kept pure so they can be unit-tested. */
object QueueLogic {
    /** Adds [item] unless the same URL+option is already waiting/running. */
    fun enqueue(items: List<QueueItem>, item: QueueItem): List<QueueItem> {
        val duplicate = items.any {
            it.isActive && it.url == item.url && it.optionId == item.optionId
        }
        if (duplicate) return items
        // Keep the list bounded; finished entries beyond 30 are dropped oldest-first.
        val trimmed = items.filter { it.isActive } +
            items.filter { !it.isActive }.takeLast(29)
        return trimmed + item
    }

    fun nextWaiting(items: List<QueueItem>): QueueItem? =
        items.firstOrNull { it.status == QueueStatus.WAITING }

    fun update(items: List<QueueItem>, id: String, change: (QueueItem) -> QueueItem): List<QueueItem> =
        items.map { if (it.id == id) change(it) else it }

    fun remove(items: List<QueueItem>, id: String): List<QueueItem> =
        items.filterNot { it.id == id && it.status == QueueStatus.WAITING }

    /** Failed/cancelled items go back to WAITING (retry), keeping their place at the end. */
    fun retry(items: List<QueueItem>, id: String): List<QueueItem> {
        val item = items.firstOrNull { it.id == id } ?: return items
        if (item.status != QueueStatus.FAILED && item.status != QueueStatus.CANCELLED) return items
        val reset = item.copy(
            status = QueueStatus.WAITING, percent = 0f, etaSec = -1,
            speedBytesPerSec = 0, downloadedBytes = 0, error = null
        )
        return items.filterNot { it.id == id } + reset
    }

    fun clearFinished(items: List<QueueItem>): List<QueueItem> = items.filter { it.isActive }

    fun activeCount(items: List<QueueItem>): Int = items.count { it.isActive }

    /** 1-based position among active items, or 0 when not active. */
    fun positionOf(items: List<QueueItem>, id: String): Int {
        var pos = 0
        for (item in items) {
            if (item.isActive) pos++
            if (item.id == id) return if (item.isActive) pos else 0
        }
        return 0
    }
}

// ------------------------------------------------------------------ formatting

/** "۱۲٫۴ MB/s" style speed, localised digits; empty when unknown. */
fun formatSpeed(bytesPerSec: Long, lang: AppLanguage = AppLanguage.FA): String {
    if (bytesPerSec <= 0) return ""
    val text = when {
        bytesPerSec < 1024 -> "$bytesPerSec B/s"
        bytesPerSec < 1024 * 1024 -> "%.0f KB/s".format(bytesPerSec / 1024.0)
        else -> "%.1f MB/s".format(bytesPerSec / 1048576.0)
    }
    return localDigits(text, lang)
}

/** Human ETA: "کمتر از یک دقیقه" / "less than a minute", "حدود ۳ دقیقه" / "about 3 min". */
fun formatEta(etaSec: Long, lang: AppLanguage = AppLanguage.FA): String {
    val t = stringsOf(lang)
    return when {
        etaSec < 0 -> ""
        etaSec < 45 -> t.etaLessThanMinute
        etaSec < 3600 -> t.fmt(t.etaMinutes, localDigits(((etaSec + 30) / 60).toString(), lang))
        else -> {
            val h = etaSec / 3600
            val m = (etaSec % 3600) / 60
            if (m == 0L) t.fmt(t.etaHours, localDigits(h.toString(), lang))
            else t.fmt(
                t.etaHoursMinutes,
                localDigits(h.toString(), lang), localDigits(m.toString(), lang)
            )
        }
    }
}

/** Smoothed speed estimate from percent progress of a known-size download. */
class SpeedMeter(private val totalBytes: Long) {
    private var lastPercent = 0f
    private var lastTimeMs = 0L
    private var smoothed = 0.0

    /** Returns bytes/sec (0 when it cannot be estimated yet). */
    fun sample(percent: Float, nowMs: Long): Long {
        if (totalBytes <= 0) return 0
        if (lastTimeMs == 0L) {
            lastPercent = percent; lastTimeMs = nowMs; return 0
        }
        val dt = (nowMs - lastTimeMs) / 1000.0
        val dBytes = (percent - lastPercent) / 100f * totalBytes
        if (dt >= 0.4 && dBytes >= 0) {
            val instant = dBytes / dt
            smoothed = if (smoothed == 0.0) instant else smoothed * 0.65 + instant * 0.35
            lastPercent = percent; lastTimeMs = nowMs
        }
        return smoothed.toLong()
    }

    fun downloadedBytes(percent: Float): Long =
        if (totalBytes <= 0) 0 else (percent.coerceIn(0f, 100f) / 100f * totalBytes).toLong()
}

// ------------------------------------------------------------------ clipboard / storage

/**
 * Should we offer to download the clipboard link? Only when it is a supported
 * link, different from what is already in the field, and not just dismissed.
 */
fun clipboardSuggestion(
    clipboardText: String?,
    currentFieldUrl: String,
    lastDismissedUrl: String?
): PlatformLink? {
    val link = Links.extract(clipboardText) ?: return null
    if (link.url == currentFieldUrl.trim()) return null
    if (link.url == lastDismissedUrl) return null
    return link
}

/** True when [estimatedBytes] (plus a safety margin) fits in [availableBytes]. */
fun hasEnoughSpace(estimatedBytes: Long, availableBytes: Long): Boolean {
    if (estimatedBytes <= 0) return availableBytes > 50L * 1024 * 1024
    val margin = maxOf(20L * 1024 * 1024, estimatedBytes / 10)
    return availableBytes > estimatedBytes + margin
}

// ------------------------------------------------------------------ library

/** A media file found in Downloads/YTDownloader/<Platform> via MediaStore. */
data class ScannedFile(
    val uri: String,
    val fileName: String,
    val platform: Platform,
    val audioOnly: Boolean,
    val sizeBytes: Long,
    val durationMs: Long,
    val dateMs: Long
)

/**
 * One row of the in-app library: a completed download that lives in
 * Downloads (visible in Files) and is playable/deletable inside the app.
 * History-backed rows keep their source link for re-download; scanned-only
 * rows are files that exist on disk without a history entry. A history row
 * whose file is gone is [missing] and can be removed or re-downloaded.
 */
data class LibraryItem(
    val key: String,
    val title: String,
    val fileName: String,
    val uri: String,
    val platform: Platform,
    val audioOnly: Boolean,
    val sizeBytes: Long,
    val durationMs: Long,
    val dateMs: Long,
    val missing: Boolean,
    val inHistory: Boolean,
    val historyAt: Long = 0,
    val url: String = "",
    val selector: String = "",
    val optionId: String = "",
    val optionLabel: String = "",
    val thumbnailUrl: String = ""
)

enum class LibrarySort { NEWEST, OLDEST, LARGEST, TITLE }

/** Title for a scanned file: file name without extension and [id] suffix. */
fun libraryTitleFromFileName(fileName: String): String =
    fileName.substringBeforeLast('.', fileName)
        .replace(Regex("""\s*\[[^\]]*]\s*$"""), "")
        .trim()
        .ifBlank { fileName }

/**
 * Merges history entries with files actually present in Downloads.
 * A history entry matches a scanned file by stored Uri first, then by
 * file name within the same platform folder. Unmatched history entries
 * become missing rows; unmatched files become scanned-only rows.
 */
fun mergeLibrary(history: List<HistoryItem>, scanned: List<ScannedFile>): List<LibraryItem> {
    val remaining = scanned.toMutableList()
    val items = mutableListOf<LibraryItem>()
    for (entry in history) {
        val match = remaining.firstOrNull { it.uri == entry.uri && entry.uri.isNotBlank() }
            ?: remaining.firstOrNull {
                it.fileName == entry.fileName && it.platform == entry.platform
            }
        if (match != null) remaining.remove(match)
        items += LibraryItem(
            key = "h-${entry.at}-${entry.fileName}",
            title = entry.title.ifBlank { libraryTitleFromFileName(entry.fileName) },
            fileName = entry.fileName,
            uri = match?.uri ?: entry.uri,
            platform = entry.platform,
            audioOnly = entry.audioOnly,
            sizeBytes = match?.sizeBytes?.takeIf { it > 0 } ?: entry.sizeBytes,
            durationMs = match?.durationMs?.takeIf { it > 0 }
                ?: entry.durationSec * 1000L,
            dateMs = entry.at,
            missing = match == null,
            inHistory = true,
            historyAt = entry.at,
            url = entry.url,
            selector = entry.selector,
            optionId = entry.optionId,
            optionLabel = entry.optionLabel,
            thumbnailUrl = entry.thumbnailUrl
        )
    }
    for (file in remaining) {
        items += LibraryItem(
            key = "f-${file.uri}",
            title = libraryTitleFromFileName(file.fileName),
            fileName = file.fileName,
            uri = file.uri,
            platform = file.platform,
            audioOnly = file.audioOnly,
            sizeBytes = file.sizeBytes,
            durationMs = file.durationMs,
            dateMs = file.dateMs,
            missing = false,
            inHistory = false
        )
    }
    return items
}

/** Search (title / file name / platform) + sort for the library list. */
fun filterLibrary(
    items: List<LibraryItem>, query: String, sort: LibrarySort
): List<LibraryItem> {
    val q = query.trim().lowercase()
    val filtered = if (q.isEmpty()) items else items.filter {
        q in it.title.lowercase() || q in it.fileName.lowercase() ||
            q in it.platform.id || q in it.platform.folder.lowercase()
    }
    return when (sort) {
        LibrarySort.NEWEST -> filtered.sortedByDescending { it.dateMs }
        LibrarySort.OLDEST -> filtered.sortedBy { it.dateMs }
        LibrarySort.LARGEST -> filtered.sortedByDescending { it.sizeBytes }
        LibrarySort.TITLE -> filtered.sortedBy { it.title.lowercase() }
    }
}

/** Player clock: "3:25" / "1:02:03", localised digits. */
fun formatClock(ms: Long, lang: AppLanguage = AppLanguage.FA): String {
    val totalSec = (ms.coerceAtLeast(0) / 1000).toInt()
    val h = totalSec / 3600; val m = (totalSec % 3600) / 60; val s = totalSec % 60
    val text = if (h > 0) "%d:%02d:%02d".format(h, m, s) else "%d:%02d".format(m, s)
    return localDigits(text, lang)
}
