package com.alireza.ytdownloader

import android.app.Application
import android.content.ContentValues
import android.content.Context
import android.os.Environment
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.Uri
import android.os.StatFs
import android.provider.MediaStore
import com.yausername.ffmpeg.FFmpeg
import com.yausername.youtubedl_android.YoutubeDL
import com.yausername.youtubedl_android.YoutubeDLRequest
import com.yausername.youtubedl_android.mapper.VideoInfo
import kotlinx.coroutines.flow.MutableStateFlow
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.net.URL

class App : Application() {
    override fun onCreate() {
        super.onCreate()
        CrashLog.install(this)
        // Deliberately NO engine warm-up here: yt-dlp/FFmpeg initialise lazily
        // on first real use (background thread, errors shown in-app), so
        // nothing heavy or native can endanger the first screen.
    }
}

/** Persists the last uncaught crash so the next launch can show it in-app. */
object CrashLog {
    private const val FILE = "last_crash.txt"

    fun install(context: Context) {
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, error ->
            runCatching {
                val text = buildString {
                    appendLine("time=" + System.currentTimeMillis())
                    appendLine("thread=" + thread.name)
                    append(error.stackTraceToString().take(6000))
                }
                File(context.filesDir, FILE).writeText(text)
            }
            previous?.uncaughtException(thread, error)
        }
    }

    /** Short one-line summary of the previous crash, or null. Clears the record. */
    fun consumeSummary(context: Context): String? = runCatching {
        val file = File(context.filesDir, FILE)
        if (!file.exists()) return@runCatching null
        val lines = file.readLines()
        file.delete()
        val head = lines.firstOrNull { it.isNotBlank() && !it.startsWith("time=") && !it.startsWith("thread=") }
        head?.take(180)
    }.getOrNull()
}

/** The three supported platforms. [folder] is the sub-folder under Downloads/YTDownloader. */
enum class Platform(val id: String, val folder: String) {
    YOUTUBE("youtube", "YouTube"),
    INSTAGRAM("instagram", "Instagram"),
    TIKTOK("tiktok", "TikTok");

    companion object {
        fun fromId(id: String?): Platform = entries.firstOrNull { it.id == id } ?: YOUTUBE
    }
}

data class PlatformLink(val platform: Platform, val url: String)

/**
 * Link detection / normalisation for YouTube, Instagram and TikTok.
 * Kept pure (no Android APIs) so it is unit-testable.
 */
object Links {
    private val urlRegex = Regex("""https?://[^\s<>"']+""")

    private val youtubeHosts = setOf(
        "youtube.com", "www.youtube.com", "m.youtube.com", "music.youtube.com",
        "youtu.be", "www.youtu.be", "youtube-nocookie.com", "www.youtube-nocookie.com"
    )
    private val instagramHosts = setOf(
        "instagram.com", "www.instagram.com", "m.instagram.com"
    )
    private val tiktokHosts = setOf(
        "tiktok.com", "www.tiktok.com", "m.tiktok.com"
    )
    private val tiktokShortHosts = setOf("vm.tiktok.com", "vt.tiktok.com")

    /** Finds the first supported link inside free text (share sheet, clipboard, …). */
    fun extract(text: String?): PlatformLink? {
        if (text.isNullOrBlank()) return null
        val trimmed = text.trim()
        for (match in urlRegex.findAll(trimmed)) {
            val candidate = match.value.trimEnd('.', ',', ')', ']', '}', '»', '"', '\'', '!', '?', ';', ':')
            platformOf(candidate)?.let { return PlatformLink(it, candidate) }
        }
        // Bare domain without scheme, e.g. "youtu.be/abc123" or "instagram.com/reel/xyz"
        val bare = trimmed.substringBefore(' ').substringBefore('\n')
        if (bare.contains('.') && !bare.contains(' ')) {
            val candidate = "https://$bare"
            platformOf(candidate)?.let { return PlatformLink(it, candidate) }
        }
        return null
    }

    /** Which platform a URL belongs to, or null when unsupported / not a media link. */
    fun platformOf(url: String): Platform? = runCatching {
        val u = URL(url)
        if (u.protocol != "https" && u.protocol != "http") return@runCatching null
        val host = u.host.lowercase()
        val path = u.path.orEmpty()
        val segments = path.split('/').filter { it.isNotBlank() }
        when (host) {
            in youtubeHosts -> Platform.YOUTUBE.takeIf {
                segments.isNotEmpty() || !u.query.isNullOrBlank()
            }
            in instagramHosts -> Platform.INSTAGRAM.takeIf { isInstagramMediaPath(segments) }
            in tiktokHosts -> Platform.TIKTOK.takeIf { isTikTokMediaPath(segments) }
            in tiktokShortHosts -> Platform.TIKTOK.takeIf { segments.isNotEmpty() }
            else -> null
        }
    }.getOrNull()

    fun isSupported(url: String): Boolean = platformOf(url) != null

    fun isSupported(url: String, platform: Platform): Boolean = platformOf(url) == platform

    /** /p/CODE, /reel/CODE, /reels/CODE, /tv/CODE — optionally prefixed with a username. */
    private fun isInstagramMediaPath(segments: List<String>): Boolean {
        val kinds = setOf("p", "reel", "reels", "tv")
        return when {
            segments.size >= 2 && segments[0] in kinds -> true
            segments.size >= 3 && segments[1] in kinds -> true
            else -> false
        }
    }

    /** /@user/video/ID, /@user/photo/ID, /video/ID, /v/ID.html, /t/CODE */
    private fun isTikTokMediaPath(segments: List<String>): Boolean = when {
        segments.size >= 3 && segments[0].startsWith("@") &&
            (segments[1] == "video" || segments[1] == "photo") -> true
        segments.size >= 2 && (segments[0] == "video" || segments[0] == "t") -> true
        segments.size >= 2 && segments[0] == "v" -> true
        else -> false
    }

    fun videoId(url: String): String? = runCatching {
        val u = URL(url)
        val segments = u.path.orEmpty().split('/').filter { it.isNotBlank() }
        when (platformOf(url)) {
            Platform.YOUTUBE -> when {
                u.host.contains("youtu.be") -> segments.firstOrNull()
                segments.firstOrNull() in setOf("shorts", "live", "embed", "v") -> segments.getOrNull(1)
                else -> u.query?.split('&')?.firstOrNull { it.startsWith("v=") }?.substringAfter('=')
            }
            Platform.INSTAGRAM -> {
                val kinds = setOf("p", "reel", "reels", "tv")
                val idx = segments.indexOfFirst { it in kinds }
                if (idx >= 0) segments.getOrNull(idx + 1) else null
            }
            Platform.TIKTOK -> segments.lastOrNull()?.removeSuffix(".html")
            null -> null
        }?.takeIf { it.isNotBlank() }
    }.getOrNull()
}

data class QualityOption(
    val id: String,
    val label: String,
    val detail: String,
    val selector: String,
    val audioOnly: Boolean,
    val estimatedBytes: Long = 0,
    val recommended: Boolean = false
)

/**
 * What the UI shows after fetching a link: either yt-dlp's VideoInfo
 * (direct route) or a MirrorVideo (public Piped/Invidious instance).
 */
data class FetchedVideo(
    val title: String,
    val uploader: String,
    val durationSec: Int,
    val thumbnailUrl: String,
    val views: Long,
    val likes: Long,
    val description: String = "",
    val directInfo: VideoInfo? = null,
    val mirrorVideo: MirrorVideo? = null
) {
    val sourceLabel: String? get() = mirrorVideo?.instance?.displayName

    companion object {
        fun fromDirect(info: VideoInfo): FetchedVideo = FetchedVideo(
            title = info.title?.trim().orEmpty(),
            uploader = info.uploader?.trim()?.takeIf { it.isNotBlank() }
                ?: info.uploaderId?.trim().orEmpty(),
            durationSec = info.duration,
            thumbnailUrl = info.thumbnail ?: "",
            views = info.viewCount?.toLongOrNull() ?: 0,
            likes = info.likeCount?.toLongOrNull() ?: 0,
            description = info.description ?: "",
            directInfo = info
        )

        fun fromMirror(video: MirrorVideo): FetchedVideo = FetchedVideo(
            title = video.title,
            uploader = video.uploader,
            durationSec = video.durationSec,
            thumbnailUrl = video.thumbnailUrl,
            views = video.views,
            likes = video.likes,
            mirrorVideo = video
        )
    }
}

data class HistoryItem(
    val title: String,
    val fileName: String,
    val at: Long,
    val sizeBytes: Long,
    val audioOnly: Boolean,
    val platform: Platform = Platform.YOUTUBE,
    val url: String = "",
    val uri: String = "",
    val optionId: String = "",
    val optionLabel: String = "",
    val selector: String = "",
    val durationSec: Int = 0,
    val thumbnailUrl: String = ""
)

sealed interface DlState {
    data object Idle : DlState
    data class Running(
        val title: String, val percent: Float, val etaSec: Long,
        val audioOnly: Boolean, val platform: Platform,
        val speedBytesPerSec: Long = 0, val downloadedBytes: Long = 0,
        val totalBytes: Long = 0
    ) : DlState
    data class Done(val title: String, val fileName: String, val platform: Platform) : DlState
    data class Failed(val message: String, val platform: Platform) : DlState
    data class Cancelled(val platform: Platform) : DlState
}

object DownloadState { val flow = MutableStateFlow<DlState>(DlState.Idle) }

/** Live download queue shown in the UI; mutated only by DownloadService. */
object QueueState { val flow = MutableStateFlow<List<QueueItem>>(emptyList()) }

/** Persisted user settings (SharedPreferences backed). */
object SettingsStore {
    private const val PREFS = "settings"
    fun load(context: Context): AppSettings {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        return AppSettings.fromMap(
            listOf("language", "defaultQuality", "wifiOnly", "audioFormat", "subtitles", "thumbnail", "proxy", "youtubeRoute", "customMirror")
                .associateWith { prefs.getString(it, null) }
        )
    }
    fun save(context: Context, settings: AppSettings) {
        val editor = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
        settings.toMap().forEach { (k, v) -> editor.putString(k, v) }
        editor.apply()
    }
}

object Engine {
    @Volatile private var ready = false

    /** Last engine-init failure, shown in the UI instead of crashing. */
    @Volatile var initError: String? = null
        private set

    @Synchronized
    fun ensureInit(context: Context) {
        if (ready) return
        try {
            YoutubeDL.getInstance().init(context.applicationContext)
            FFmpeg.getInstance().init(context.applicationContext)
            ready = true
            initError = null
        } catch (e: Throwable) {
            initError = e.message ?: e.javaClass.simpleName
            throw e
        }
    }

    /**
     * YouTube extraction attempts, in order. The first entry keeps yt-dlp's own
     * maintained defaults; the rest pin other official Innertube clients.
     * YouTube sometimes answers one client with a bot check / sign-in / age
     * gate for a perfectly public video while another client serves it
     * normally, so a retryable failure moves on to the next client set
     * instead of reporting a misleading error. No sign-in, cookies or age
     * faking is involved: every client here is a public, unauthenticated one.
     */
    val youtubeClientChain: List<String?> = listOf(
        null,
        "youtube:player_client=mweb,android_vr,ios",
        "youtube:player_client=web_embedded,tv_simply,visionos",
        "youtube:player_client=tv,web_safari"
    )

    /** Passes the user's own proxy (if set and valid) to yt-dlp. */
    private fun YoutubeDLRequest.applyProxy(settings: AppSettings) {
        normalizeProxy(settings.proxy)?.takeIf { it.isNotEmpty() }?.let {
            addOption("--proxy", it)
        }
    }

    private fun YoutubeDLRequest.applyClientArgs(platform: Platform, clientArgs: String?) {
        if (platform == Platform.YOUTUBE && clientArgs != null) {
            addOption("--extractor-args", clientArgs)
        }
    }

    /**
     * Fetches link info. For YouTube in AUTO mode a blocked direct
     * connection falls back to public Piped/Invidious mirrors; MIRROR mode
     * skips direct entirely. Instagram/TikTok always use yt-dlp directly.
     */
    fun fetchInfo(
        context: Context, url: String,
        settings: AppSettings = SettingsStore.load(context)
    ): FetchedVideo {
        val platform = Links.platformOf(url) ?: Platform.YOUTUBE
        if (platform != Platform.YOUTUBE || settings.youtubeRoute == YoutubeRoute.DIRECT) {
            return FetchedVideo.fromDirect(fetchInfoDirect(context, url, settings))
        }
        val videoId = Links.videoId(url)
        if (settings.youtubeRoute == YoutubeRoute.MIRROR) {
            if (videoId.isNullOrBlank()) throw MirrorAllFailedException()
            if (!hasNetwork(context)) throw IllegalStateException("network: no connection")
            val video = MirrorClient.fetchVideo(videoId, settings)
            MirrorClient.rememberLastUsed(context)
            return FetchedVideo.fromMirror(video)
        }
        // AUTO: direct first; mirror only when the network cut the way.
        try {
            return FetchedVideo.fromDirect(fetchInfoDirect(context, url, settings))
        } catch (e: Throwable) {
            val kind = classifyError(e)
            if (videoId.isNullOrBlank() ||
                (kind != ErrorKind.BLOCKED_NETWORK && kind != ErrorKind.NETWORK)
            ) throw e
            val video = MirrorClient.fetchVideo(videoId, settings)
            MirrorClient.rememberLastUsed(context)
            return FetchedVideo.fromMirror(video)
        }
    }

    /** Quality options for either route, in the current UI language. */
    fun qualityOptions(
        fetched: FetchedVideo, platform: Platform, lang: AppLanguage = AppLanguage.FA
    ): List<QualityOption> =
        fetched.mirrorVideo?.let { mirrorQualityOptions(it, lang) }
            ?: fetched.directInfo?.let { qualityOptions(it, platform, lang) }
            ?: emptyList()

    private fun fetchInfoDirect(
        context: Context, url: String,
        settings: AppSettings = SettingsStore.load(context)
    ): VideoInfo {
        ensureInit(context)
        if (!hasNetwork(context)) {
            throw IllegalStateException("network: no connection")
        }
        val platform = Links.platformOf(url) ?: Platform.YOUTUBE
        val attempts: List<String?> =
            if (platform == Platform.YOUTUBE) youtubeClientChain else listOf(null)
        var lastError: Throwable? = null
        var networkRetried = false
        var index = 0
        while (index < attempts.size) {
            val clientArgs = attempts[index]
            try {
                val request = YoutubeDLRequest(url).apply {
                    addOption("--no-playlist")
                    addOption("--no-warnings")
                    addOption("--socket-timeout", "20")
                    addOption("--retries", "3")
                    applyProxy(settings)
                    applyClientArgs(platform, clientArgs)
                }
                return YoutubeDL.getInstance().getInfo(request)
            } catch (e: Throwable) {
                lastError = e
                val kind = classifyError(e)
                // One short network retry: a reset/timeout is often transient,
                // and when it is not, the blocked-network message explains why.
                if (kind == ErrorKind.BLOCKED_NETWORK && !networkRetried &&
                    !(platform == Platform.YOUTUBE &&
                        settings.youtubeRoute == YoutubeRoute.AUTO &&
                        normalizeProxy(settings.proxy).isNullOrEmpty())
                ) {
                    networkRetried = true
                    Thread.sleep(1200)
                    continue
                }
                val retryable = e !is YoutubeDL.CanceledException &&
                    kind in RETRYABLE_WITH_NEXT_CLIENT
                if (!retryable || index == attempts.lastIndex) throw e
                index++
            }
        }
        throw lastError ?: IllegalStateException("fetch failed")
    }

    /**
     * Quality choices tuned per platform: YouTube gets the full height ladder,
     * Instagram/TikTok (usually one main format) get a clean short list.
     */
    fun qualityOptions(info: VideoInfo, platform: Platform, lang: AppLanguage = AppLanguage.FA): List<QualityOption> {
        val t = stringsOf(lang)
        val formats = info.formats.orEmpty()
        val bestAudioBytes = formats.filter { it.vcodec == "none" && it.acodec != "none" }
            .maxOfOrNull { maxOf(it.fileSize, it.fileSizeApproximate) } ?: 0
        val heights = formats.filter { it.vcodec != "none" && it.height > 0 }
            .groupBy { it.height }
            .entries.sortedByDescending { it.key }

        val bestSelector = if (platform == Platform.YOUTUBE) "bv*+ba/b" else "b/bv*+ba"
        val options = mutableListOf(
            QualityOption(
                id = "vbest", label = t.bestQuality,
                detail = if (platform == Platform.YOUTUBE) t.bestQualityDetailYoutube
                         else t.bestQualityDetailOther,
                selector = bestSelector, audioOnly = false,
                estimatedBytes = heights.firstOrNull()?.let { (_, group) ->
                    (group.maxOfOrNull { maxOf(it.fileSize, it.fileSizeApproximate) } ?: 0) + bestAudioBytes
                } ?: maxOf(info.fileSize, info.fileSizeApproximate),
                recommended = true
            )
        )

        val heightOptions = heights.map { (height, group) ->
            val best = group.maxByOrNull { it.tbr }
            val bytes = (group.maxOfOrNull { maxOf(it.fileSize, it.fileSizeApproximate) } ?: 0) + bestAudioBytes
            val fps = best?.fps?.takeIf { it > 30 }?.let { " • ${it}fps" } ?: ""
            val tag = when {
                height >= 2160 -> "4K"
                height >= 1440 -> "2K"
                height >= 720 -> "HD"
                else -> ""
            }
            QualityOption(
                id = "v$height",
                label = "${height}p${if (tag.isNotEmpty()) "  $tag" else ""}",
                detail = t.videoPlusAudio + fps,
                selector = if (platform == Platform.YOUTUBE)
                    "bv*[height<=$height]+ba/b[height<=$height]/bv*+ba/b"
                else
                    "b[height<=$height]/bv*[height<=$height]+ba/b",
                audioOnly = false,
                estimatedBytes = bytes
            )
        }

        options += when (platform) {
            // Full ladder, but drop sub-240p clutter when better options exist.
            Platform.YOUTUBE -> heightOptions
                .filter { it.id.removePrefix("v").toIntOrNull()?.let { h -> h >= 240 } == true }
                .ifEmpty { heightOptions }
                .take(7)
            // Only show a ladder when there is a real choice; otherwise keep it clean.
            else -> if (heightOptions.size >= 3) heightOptions.take(3) else emptyList()
        }

        options += QualityOption(
            id = "audio", label = t.audioOnlyLabel,
            detail = t.fmt(t.audioOnlyDetail, "MP3"),
            selector = "ba/b", audioOnly = true, estimatedBytes = bestAudioBytes
        )
        return options
    }

    data class DownloadResult(
        val fileName: String, val uri: String, val sizeBytes: Long,
        val extraFiles: List<String> = emptyList()
    )

    /** Available bytes on the volume that holds Downloads / app external files. */
    fun availableBytes(context: Context): Long = runCatching {
        val dir = context.getExternalFilesDir(null) ?: context.filesDir
        StatFs(dir.absolutePath).availableBytes
    }.getOrDefault(Long.MAX_VALUE)

    fun isOnWifi(context: Context): Boolean = runCatching {
        val cm = context.getSystemService(ConnectivityManager::class.java) ?: return@runCatching false
        val caps = cm.getNetworkCapabilities(cm.activeNetwork) ?: return@runCatching false
        caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) ||
            caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET)
    }.getOrDefault(false)

    fun hasNetwork(context: Context): Boolean = runCatching {
        val cm = context.getSystemService(ConnectivityManager::class.java) ?: return@runCatching false
        val caps = cm.getNetworkCapabilities(cm.activeNetwork) ?: return@runCatching false
        caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
    }.getOrDefault(false)

    /**
     * Downloads into a per-process temp dir, then publishes the media file
     * (plus subtitle/thumbnail sidecars when requested) to
     * Downloads/YTDownloader/<Platform> via MediaStore.
     */
    fun download(
        context: Context, url: String, option: QualityOption, platform: Platform,
        processId: String, settings: AppSettings = AppSettings(),
        onProgress: (Float, Long) -> Unit
    ): DownloadResult {
        ensureInit(context)
        if (!hasNetwork(context)) {
            throw IllegalStateException("network: no connection")
        }
        if (settings.wifiOnly && !isOnWifi(context)) {
            throw IllegalStateException("wifi-only: not on wifi")
        }
        if (!hasEnoughSpace(option.estimatedBytes, availableBytes(context))) {
            throw IllegalStateException("no space left on device")
        }
        val safeId = processId.replace(Regex("[^A-Za-z0-9_-]"), "_")
        val dir = File(context.getExternalFilesDir(null), "tmp-$safeId").apply {
            deleteRecursively(); mkdirs()
        }
        // Mirror route: chosen at fetch time (selector), forced in settings,
        // or as AUTO fallback below when the direct download is cut off.
        val useMirror = platform == Platform.YOUTUBE &&
            (isMirrorSelector(option.selector) || settings.youtubeRoute == YoutubeRoute.MIRROR)
        if (useMirror) {
            try {
                return downloadViaMirror(context, url, option, platform, processId, settings, dir, onProgress)
            } finally {
                dir.deleteRecursively()
            }
        }
        try {
            val attempts: List<String?> =
                if (platform == Platform.YOUTUBE) youtubeClientChain else listOf(null)
            var lastError: Throwable? = null
            var downloaded = false
            for ((index, clientArgs) in attempts.withIndex()) {
              try {
                dir.listFiles()?.forEach { it.delete() }
                val request = YoutubeDLRequest(url).apply {
                applyClientArgs(platform, clientArgs)
                addOption("--no-playlist")
                addOption("--no-warnings")
                addOption("--no-mtime")
                addOption("--socket-timeout", "30")
                addOption("--retries", "5")
                addOption("--fragment-retries", "5")
                addOption("--concurrent-fragments", "4")
                applyProxy(settings)
                addOption("-f", option.selector)
                addOption("-o", File(dir, "%(title).80B [%(id)s].%(ext)s").absolutePath)
                if (option.audioOnly) {
                    addOption("-x")
                    addOption("--audio-format", settings.audioFormat.ytDlpValue)
                    addOption("--audio-quality", "0")
                } else {
                    addOption("--merge-output-format", "mp4")
                }
                if (settings.subtitles && platform == Platform.YOUTUBE && !option.audioOnly) {
                    addOption("--write-subs")
                    addOption("--write-auto-subs")
                    addOption("--sub-langs", "fa.*,en.*")
                    addOption("--convert-subs", "srt")
                }
                if (settings.thumbnail && !option.audioOnly) {
                    addOption("--write-thumbnail")
                    addOption("--convert-thumbnails", "jpg")
                }
                }
                YoutubeDL.getInstance().execute(request, processId) { progress, eta, _ ->
                    onProgress(progress.coerceIn(0f, 100f), eta)
                }
                downloaded = true
                break
              } catch (e: Throwable) {
                lastError = e
                val kind = classifyError(e)
                if (platform == Platform.YOUTUBE &&
                    settings.youtubeRoute == YoutubeRoute.AUTO &&
                    (kind == ErrorKind.BLOCKED_NETWORK || kind == ErrorKind.NETWORK)
                ) {
                    // Direct route cut by the network: finish via mirrors.
                    dir.listFiles()?.forEach { it.delete() }
                    return downloadViaMirror(
                        context, url, option, platform, processId, settings, dir, onProgress
                    )
                }
                val retryable = e !is YoutubeDL.CanceledException &&
                    kind in RETRYABLE_WITH_NEXT_CLIENT
                if (!retryable || index == attempts.lastIndex) throw e
              }
            }
            if (!downloaded) throw lastError ?: IllegalStateException("download failed")
            val files = dir.listFiles()?.filter {
                it.isFile && !it.name.endsWith(".part") && !it.name.endsWith(".ytdl")
            }.orEmpty()
            val mediaExt = setOf("mp4", "mkv", "webm", "mov", "mp3", "m4a", "opus", "wav", "ogg", "flac")
            val main = files.filter { it.extension.lowercase() in mediaExt }
                .maxByOrNull { it.length() }
                ?: files.maxByOrNull { it.length() }
                ?: throw IllegalStateException(stringsOf(settings.language).errFileNotProduced)
            val sidecars = files.filter { it != main }
            val published = publishToDownloads(context, main, platform, settings.language)
            val extras = sidecars.mapNotNull { side ->
                runCatching { publishToDownloads(context, side, platform, settings.language).first }.getOrNull()
            }
            return DownloadResult(published.first, published.second, main.length(), extras)
        } finally {
            dir.deleteRecursively()
        }
    }

    /**
     * Downloads a YouTube video through public mirrors and publishes it to
     * the same Downloads folder/library as the direct route. The title is
     * re-fetched from the serving instance, so the file name stays correct
     * even on the AUTO fallback path.
     */
    private fun downloadViaMirror(
        context: Context, url: String, option: QualityOption, platform: Platform,
        processId: String, settings: AppSettings, dir: File,
        onProgress: (Float, Long) -> Unit
    ): DownloadResult {
        val videoId = Links.videoId(url) ?: throw MirrorAllFailedException()
        if (settings.wifiOnly && !isOnWifi(context)) {
            throw IllegalStateException("wifi-only: not on wifi")
        }
        val file = MirrorClient.download(
            videoId = videoId, title = null,
            targetHeight = mirrorTargetHeight(option.selector, option.id),
            audioOnly = option.audioOnly,
            settings = settings, dir = dir, processId = processId,
            onProgress = onProgress
        )
        MirrorClient.rememberLastUsed(context)
        val published = publishToDownloads(context, file, platform, settings.language)
        return DownloadResult(published.first, published.second, file.length())
    }

    private fun publishToDownloads(context: Context, file: File, platform: Platform, lang: AppLanguage): Pair<String, String> {
        val mime = when (file.extension.lowercase()) {
            "mp4" -> "video/mp4"; "mkv" -> "video/x-matroska"; "webm" -> "video/webm"
            "mov" -> "video/quicktime"
            "mp3" -> "audio/mpeg"; "m4a" -> "audio/mp4"; "opus" -> "audio/opus"
            "wav" -> "audio/wav"; "ogg" -> "audio/ogg"; "flac" -> "audio/flac"
            "srt" -> "application/x-subrip"; "vtt" -> "text/vtt"
            "jpg", "jpeg" -> "image/jpeg"; "png" -> "image/png"; "webp" -> "image/webp"
            else -> "application/octet-stream"
        }
        val values = ContentValues().apply {
            put(MediaStore.Downloads.DISPLAY_NAME, file.name)
            put(MediaStore.Downloads.MIME_TYPE, mime)
            put(
                MediaStore.Downloads.RELATIVE_PATH,
                Environment.DIRECTORY_DOWNLOADS + "/YTDownloader/" + platform.folder
            )
            put(MediaStore.Downloads.IS_PENDING, 1)
        }
        val resolver = context.contentResolver
        val uri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
            ?: throw IllegalStateException(stringsOf(lang).errSaveFailed)
        resolver.openOutputStream(uri)?.use { out -> file.inputStream().use { it.copyTo(out) } }
            ?: throw IllegalStateException(stringsOf(lang).errWriteFailed)
        values.clear(); values.put(MediaStore.Downloads.IS_PENDING, 0)
        resolver.update(uri, values, null, null)
        return file.name to uri.toString()
    }

    fun cancel(processId: String) {
        MirrorClient.cancel(processId)
        runCatching { YoutubeDL.getInstance().destroyProcessById(processId) }
    }

    fun updateYtDlp(context: Context, lang: AppLanguage = AppLanguage.FA): String {
        ensureInit(context)
        val t = stringsOf(lang)
        return when (YoutubeDL.getInstance().updateYoutubeDL(context.applicationContext)) {
            YoutubeDL.UpdateStatus.DONE -> t.ytDlpUpdated
            YoutubeDL.UpdateStatus.ALREADY_UP_TO_DATE -> t.ytDlpUpToDate
            else -> t.ytDlpUpdateDone
        }
    }

    fun ytDlpVersion(context: Context): String =
        runCatching { ensureInit(context); YoutubeDL.getInstance().version(context) ?: "—" }.getOrDefault("—")

    /** What actually went wrong, classified from the yt-dlp error text. */
    enum class ErrorKind {
        NO_SPACE, WIFI_ONLY, NO_CONNECTION, BOT_CHECK, AGE_GATE, PRIVATE,
        LOGIN, MEMBERS_ONLY, REGION, REMOVED, RATE_LIMIT, UNSUPPORTED,
        FORMAT, NETWORK, BLOCKED_NETWORK, MIRROR_ALL_FAILED, GENERIC
    }

    /**
     * Failures where another official YouTube client may serve the same
     * public video normally. YouTube answers some clients with a bot check,
     * a sign-in demand or an age gate even for public videos; that is not an
     * age restriction imposed by this app, and the next client often works.
     */
    val RETRYABLE_WITH_NEXT_CLIENT: Set<ErrorKind> = setOf(
        ErrorKind.BOT_CHECK, ErrorKind.AGE_GATE, ErrorKind.LOGIN,
        ErrorKind.FORMAT, ErrorKind.GENERIC
    )

    fun classifyError(e: Throwable): ErrorKind {
        if (e is MirrorAllFailedException) return ErrorKind.MIRROR_ALL_FAILED
        val msg = (e.message ?: "").lowercase()
        return when {
            "no space" in msg || "space left" in msg -> ErrorKind.NO_SPACE
            "wifi-only" in msg -> ErrorKind.WIFI_ONLY
            "network: no connection" in msg -> ErrorKind.NO_CONNECTION
            "confirm you're not a bot" in msg || "confirm you’re not a bot" in msg ||
                "not a bot" in msg || "unusual traffic" in msg || "captcha" in msg ->
                ErrorKind.BOT_CHECK
            "members-only" in msg || "members only" in msg ||
                "join this channel" in msg -> ErrorKind.MEMBERS_ONLY
            "age-restricted" in msg || "age restricted" in msg ||
                "confirm your age" in msg || "inappropriate for some users" in msg ||
                "age gate" in msg || "age verification" in msg -> ErrorKind.AGE_GATE
            "private video" in msg || "this video is private" in msg ||
                "private" in msg -> ErrorKind.PRIVATE
            "available in your country" in msg || "in your country" in msg ||
                "blocked in your country" in msg || "geo-restricted" in msg ||
                "geo restricted" in msg || "region" in msg && "not available" in msg ->
                ErrorKind.REGION
            "sign in" in msg || "log in" in msg || "login" in msg ||
                "authentication" in msg || "checkpoint" in msg || "cookies" in msg ||
                "registered users" in msg -> ErrorKind.LOGIN
            ("rate" in msg && "limit" in msg) || "429" in msg ||
                "too many requests" in msg -> ErrorKind.RATE_LIMIT
            "requested format" in msg -> ErrorKind.FORMAT
            "video unavailable" in msg || "unavailable" in msg || "removed" in msg ||
                "not available" in msg || "does not exist" in msg || "404" in msg ->
                ErrorKind.REMOVED
            "unsupported url" in msg || "no video" in msg || "no formats" in msg ->
                ErrorKind.UNSUPPORTED
            // Connection cut on the way: DNS failure, reset/refused, TLS
            // interception, unreachable host. On a filtered network this is
            // what a blocked platform looks like; say so plainly.
            "failed to resolve" in msg || "name or service not known" in msg ||
                "temporary failure in name resolution" in msg ||
                "nodename nor servname" in msg || "getaddrinfo" in msg ||
                "connection reset" in msg || "connection refused" in msg ||
                "econnreset" in msg || "network is unreachable" in msg ||
                "no route to host" in msg || "connection aborted" in msg ||
                "remote end closed" in msg || "ssl" in msg ||
                "certificate" in msg || "timed out" in msg || "timeout" in msg ->
                ErrorKind.BLOCKED_NETWORK
            "unable to download" in msg || "unable to extract" in msg ||
                "network" in msg || "connection" in msg || "403" in msg ->
                ErrorKind.NETWORK
            else -> ErrorKind.GENERIC
        }
    }

    /**
     * Clear localised error, tuned per platform. The app itself imposes no
     * age restriction; an age-gate message is only shown when YouTube really
     * keeps the video behind adult-account sign-in after every public
     * client has been tried. Login/private/DRM is never bypassed.
     */
    fun friendlyError(
        e: Throwable, platform: Platform, lang: AppLanguage = AppLanguage.FA
    ): String {
        val t = stringsOf(lang)
        val name = platform.label(lang)
        return when (classifyError(e)) {
            ErrorKind.NO_SPACE -> t.errNoSpace
            ErrorKind.WIFI_ONLY -> t.errWifiOnly
            ErrorKind.NO_CONNECTION -> t.errNoConnection
            ErrorKind.BOT_CHECK -> t.fmt(t.errBotCheck, name)
            ErrorKind.AGE_GATE -> t.errAgeGate
            ErrorKind.PRIVATE -> t.fmt(t.errPrivate, name)
            ErrorKind.LOGIN -> t.fmt(t.errLogin, name)
            ErrorKind.MEMBERS_ONLY -> t.errMembersOnly
            ErrorKind.REGION -> t.fmt(t.errRegion, name)
            ErrorKind.REMOVED -> t.fmt(t.errRemoved, name)
            ErrorKind.RATE_LIMIT -> t.fmt(t.errRateLimit, name)
            ErrorKind.UNSUPPORTED -> t.errUnsupported
            ErrorKind.FORMAT -> t.errFormat
            ErrorKind.NETWORK -> t.fmt(t.errNetwork, name)
            ErrorKind.BLOCKED_NETWORK -> t.fmt(t.errBlockedNetwork, name)
            ErrorKind.MIRROR_ALL_FAILED -> t.errMirrorAllFailed
            ErrorKind.GENERIC -> t.errGeneric
        }
    }
}

object History {
    private const val KEY = "items"
    fun load(context: Context): List<HistoryItem> {
        val raw = context.getSharedPreferences("history", Context.MODE_PRIVATE).getString(KEY, "[]") ?: "[]"
        val arr = runCatching { JSONArray(raw) }.getOrDefault(JSONArray())
        return (0 until arr.length()).mapNotNull { i ->
            val o = arr.optJSONObject(i) ?: return@mapNotNull null
            HistoryItem(
                o.optString("t"), o.optString("f"), o.optLong("at"),
                o.optLong("s"), o.optBoolean("a"),
                Platform.fromId(o.optString("p").takeIf { it.isNotBlank() }),
                url = o.optString("u"), uri = o.optString("uri"),
                optionId = o.optString("oid"), optionLabel = o.optString("ol"),
                selector = o.optString("sel"),
                durationSec = o.optInt("dur"), thumbnailUrl = o.optString("thumb")
            )
        }
    }

    fun add(context: Context, item: HistoryItem) {
        save(context, (listOf(item) + load(context)).take(100))
    }

    fun remove(context: Context, item: HistoryItem) {
        save(context, load(context).filterNot {
            it.at == item.at && it.fileName == item.fileName
        })
    }

    private fun save(context: Context, items: List<HistoryItem>) {
        val arr = JSONArray()
        items.forEach {
            arr.put(
                JSONObject().put("t", it.title).put("f", it.fileName).put("at", it.at)
                    .put("s", it.sizeBytes).put("a", it.audioOnly).put("p", it.platform.id)
                    .put("u", it.url).put("uri", it.uri).put("oid", it.optionId)
                    .put("ol", it.optionLabel).put("sel", it.selector)
                    .put("dur", it.durationSec).put("thumb", it.thumbnailUrl)
            )
        }
        context.getSharedPreferences("history", Context.MODE_PRIVATE).edit()
            .putString(KEY, arr.toString()).apply()
    }

    /**
     * Resolves a history file to a MediaStore Uri: stored uri first, then a
     * lookup by display name inside Downloads/YTDownloader/<Platform>.
     */
    fun resolveUri(context: Context, item: HistoryItem): Uri? {
        if (item.uri.isNotBlank()) {
            val uri = runCatching { Uri.parse(item.uri) }.getOrNull()
            if (uri != null && runCatching {
                    context.contentResolver.openFileDescriptor(uri, "r")?.close(); true
                }.getOrDefault(false)) return uri
        }
        val collection = MediaStore.Downloads.EXTERNAL_CONTENT_URI
        val projection = arrayOf(MediaStore.Downloads._ID)
        val selection = "${MediaStore.Downloads.DISPLAY_NAME}=? AND " +
            "${MediaStore.Downloads.RELATIVE_PATH} LIKE ?"
        val args = arrayOf(item.fileName, "%YTDownloader/${item.platform.folder}%")
        return runCatching {
            context.contentResolver.query(collection, projection, selection, args, null)?.use { c ->
                if (c.moveToFirst()) {
                    android.content.ContentUris.withAppendedId(collection, c.getLong(0))
                } else null
            }
        }.getOrNull()
    }

    /**
     * Files actually present in Downloads/YTDownloader/<Platform>, read from
     * the video/audio MediaStore collections (own files, no permission).
     * Sidecars (subtitles/thumbnails) are not library rows.
     */
    fun scanDownloads(context: Context): List<ScannedFile> {
        val found = mutableListOf<ScannedFile>()
        val collections = listOf(
            MediaStore.Video.Media.EXTERNAL_CONTENT_URI to false,
            MediaStore.Audio.Media.EXTERNAL_CONTENT_URI to true
        )
        for ((collection, audioOnly) in collections) {
            val projection = arrayOf(
                MediaStore.MediaColumns._ID,
                MediaStore.MediaColumns.DISPLAY_NAME,
                MediaStore.MediaColumns.SIZE,
                MediaStore.MediaColumns.DATE_MODIFIED,
                MediaStore.MediaColumns.RELATIVE_PATH,
                MediaStore.MediaColumns.DURATION
            )
            runCatching {
                context.contentResolver.query(
                    collection, projection,
                    "${MediaStore.MediaColumns.RELATIVE_PATH} LIKE ?",
                    arrayOf("%YTDownloader%"), null
                )?.use { c ->
                    val idIdx = c.getColumnIndexOrThrow(MediaStore.MediaColumns._ID)
                    val nameIdx = c.getColumnIndexOrThrow(MediaStore.MediaColumns.DISPLAY_NAME)
                    val sizeIdx = c.getColumnIndexOrThrow(MediaStore.MediaColumns.SIZE)
                    val dateIdx = c.getColumnIndexOrThrow(MediaStore.MediaColumns.DATE_MODIFIED)
                    val pathIdx = c.getColumnIndexOrThrow(MediaStore.MediaColumns.RELATIVE_PATH)
                    val durIdx = c.getColumnIndex(MediaStore.MediaColumns.DURATION)
                    while (c.moveToNext()) {
                        val path = c.getString(pathIdx).orEmpty()
                        val platform = Platform.entries.firstOrNull {
                            path.contains("YTDownloader/${it.folder}")
                        } ?: continue
                        val uri = android.content.ContentUris.withAppendedId(
                            collection, c.getLong(idIdx)
                        )
                        found += ScannedFile(
                            uri = uri.toString(),
                            fileName = c.getString(nameIdx).orEmpty(),
                            platform = platform,
                            audioOnly = audioOnly,
                            sizeBytes = c.getLong(sizeIdx),
                            durationMs = if (durIdx >= 0) c.getLong(durIdx) else 0,
                            dateMs = c.getLong(dateIdx) * 1000
                        )
                    }
                }
            }
        }
        return found
    }

    /** Full library: history merged with files present in Downloads. */
    fun library(context: Context): List<LibraryItem> =
        mergeLibrary(load(context), scanDownloads(context))

    /** Deletes the media file itself. History is left untouched. */
    fun deleteFile(context: Context, item: LibraryItem): Boolean {
        if (item.missing || item.uri.isBlank()) return false
        return runCatching {
            context.contentResolver.delete(Uri.parse(item.uri), null, null) > 0
        }.getOrDefault(false)
    }

    fun clear(context: Context) =
        context.getSharedPreferences("history", Context.MODE_PRIVATE).edit().remove(KEY).apply()
}

fun formatBytes(bytes: Long): String = when {
    bytes <= 0 -> ""
    bytes < 1024 * 1024 -> "${bytes / 1024} KB"
    bytes < 1024L * 1024 * 1024 -> "%.1f MB".format(bytes / 1048576.0)
    else -> "%.2f GB".format(bytes / 1073741824.0)
}

fun formatDuration(sec: Int): String {
    if (sec <= 0) return ""
    val h = sec / 3600; val m = (sec % 3600) / 60; val s = sec % 60
    return if (h > 0) "%d:%02d:%02d".format(h, m, s) else "%d:%02d".format(m, s)
}

/** Persian digits for UI numbers (percent, counts). */
fun faDigits(text: String): String = text.map { c ->
    if (c in '0'..'9') '۰' + (c - '0') else c
}.joinToString("")

fun faCount(value: Long): String = faDigits("%,d".format(value))
