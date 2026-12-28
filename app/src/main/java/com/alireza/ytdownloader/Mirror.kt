package com.alireza.ytdownloader

import android.content.Context
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMuxer
import com.fasterxml.jackson.databind.JsonNode
import com.fasterxml.jackson.databind.ObjectMapper
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.nio.ByteBuffer
import java.util.concurrent.ConcurrentHashMap

/**
 * Public mirror route for YouTube (Piped / Invidious instances).
 *
 * When the direct connection to YouTube is cut by the network (filtering),
 * a public mirror instance outside the filtered network can serve the video
 * info and a proxied stream, so the download works without a system VPN —
 * as long as the mirror's own domain is reachable. Instances are community
 * servers: they can be slow, overloaded, down, or filtered later, and they
 * see the requested video link and the user's IP. Nothing here bypasses
 * sign-in, private content, real age gates or DRM; mirrors only serve
 * public videos, exactly like their own frontends do.
 */

enum class MirrorKind(val id: String, val label: String) {
    PIPED("piped", "Piped"),
    INVIDIOUS("invidious", "Invidious")
}

data class MirrorInstance(
    val kind: MirrorKind,
    val baseUrl: String,
    val name: String
) {
    val host: String get() = baseUrl.removePrefix("https://").removePrefix("http://").trimEnd('/')
    val displayName: String get() = "$name (${kind.label})"
}

/**
 * Built-in public instances, ordered by how they actually answered when
 * probed from the build environment on 2026-12-28 (official lists:
 * TeamPiped/documentation public-instances and iv-org/documentation
 * instances / api.invidious.io). Only instances that returned a real video
 * API response then are first; the rest are official-list instances that
 * were down or bot-blocked at probe time but may recover, so they stay as
 * later fallbacks. The app tries them in order with short timeouts.
 */
val BUILTIN_MIRRORS: List<MirrorInstance> = listOf(
    // Answered with a full video API + proxied stream when probed.
    MirrorInstance(MirrorKind.INVIDIOUS, "https://yt.chocolatemoo53.com", "yt.chocolatemoo53.com"),
    MirrorInstance(MirrorKind.PIPED, "https://api.piped.private.coffee", "private.coffee"),
    MirrorInstance(MirrorKind.PIPED, "https://pipedapi.ducks.party", "ducks.party"),
    // Official-list instances that were down / bot-blocked at probe time.
    MirrorInstance(MirrorKind.PIPED, "https://pipedapi.leptons.xyz", "leptons.xyz"),
    MirrorInstance(MirrorKind.PIPED, "https://pipedapi.kavin.rocks", "kavin.rocks"),
    MirrorInstance(MirrorKind.PIPED, "https://pipedapi.nosebs.ru", "nosebs.ru"),
    MirrorInstance(MirrorKind.PIPED, "https://piped-api.privacy.com.de", "privacy.com.de"),
    MirrorInstance(MirrorKind.PIPED, "https://pipedapi.adminforge.de", "adminforge.de"),
    MirrorInstance(MirrorKind.PIPED, "https://api.piped.yt", "piped.yt"),
    MirrorInstance(MirrorKind.PIPED, "https://pipedapi.drgns.space", "drgns.space"),
    MirrorInstance(MirrorKind.PIPED, "https://pipedapi.owo.si", "owo.si"),
    MirrorInstance(MirrorKind.PIPED, "https://pipedapi.darkness.services", "darkness.services"),
    MirrorInstance(MirrorKind.PIPED, "https://pipedapi.orangenet.cc", "orangenet.cc"),
    MirrorInstance(MirrorKind.INVIDIOUS, "https://invidious.nerdvpn.de", "invidious.nerdvpn.de"),
    MirrorInstance(MirrorKind.INVIDIOUS, "https://inv.nadeko.net", "inv.nadeko.net"),
    MirrorInstance(MirrorKind.INVIDIOUS, "https://invidious.tiekoetter.com", "invidious.tiekoetter.com")
)

/** How YouTube downloads are routed. Default AUTO: direct, mirror on block. */
enum class YoutubeRoute(val id: String) {
    AUTO("auto"),
    DIRECT("direct"),
    MIRROR("mirror");

    fun label(lang: AppLanguage): String {
        val t = stringsOf(lang)
        return when (this) {
            AUTO -> t.routeAuto
            DIRECT -> t.routeDirect
            MIRROR -> t.routeMirror
        }
    }

    companion object {
        fun fromId(id: String?): YoutubeRoute = entries.firstOrNull { it.id == id } ?: AUTO
    }
}

private val mirrorUrlRegex = Regex(
    """(?i)^(https?)://([A-Za-z0-9.\-]+)(?::(\d{1,5}))?(/[^\s]*)?$"""
)

/**
 * Parses a user-supplied custom mirror instance. Accepts an optional
 * "piped:" / "invidious:" prefix; without it both APIs are tried.
 * Returns null for blank/invalid input.
 */
fun parseCustomMirror(raw: String?): MirrorInstance? {
    var text = raw?.trim().orEmpty()
    if (text.isEmpty()) return null
    var kind: MirrorKind? = null
    for (k in MirrorKind.entries) {
        val prefix = k.id + ":"
        if (text.lowercase().startsWith(prefix)) {
            kind = k
            text = text.substring(prefix.length).trim()
            break
        }
    }
    if (!text.contains("://")) text = "https://$text"
    val match = mirrorUrlRegex.matchEntire(text) ?: return null
    val (scheme, host, port, path) = match.destructured
    val cleanHost = host.lowercase()
    if (!cleanHost.contains('.') || cleanHost.startsWith(".") || cleanHost.endsWith(".")) return null
    val portNumber = port.takeIf { it.isNotBlank() }?.toIntOrNull()
    if (port.isNotBlank() && (portNumber == null || portNumber !in 1..65535)) return null
    val base = buildString {
        append(scheme.lowercase()).append("://").append(cleanHost)
        if (portNumber != null) append(':').append(portNumber)
        append(path.trimEnd('/'))
    }
    // kind == null is encoded as PIPED here; MirrorClient tries both APIs
    // for a custom instance whose kind was not pinned. See customKindPinned.
    return MirrorInstance(kind ?: MirrorKind.PIPED, base, cleanHost)
}

fun customKindPinned(raw: String?): Boolean {
    val text = raw?.trim()?.lowercase().orEmpty()
    return MirrorKind.entries.any { text.startsWith(it.id + ":") }
}

/** True when the custom-mirror field holds blank or a usable instance URL. */
fun isValidCustomMirrorInput(raw: String): Boolean =
    raw.isBlank() || parseCustomMirror(raw) != null

/** Instances to try, in order: user's custom instance first, then built-ins. */
fun mirrorInstances(settings: AppSettings): List<MirrorInstance> {
    val custom = parseCustomMirror(settings.customMirror)
    val all = if (custom != null) listOf(custom) + BUILTIN_MIRRORS else BUILTIN_MIRRORS
    return all.distinctBy { it.kind to it.baseUrl }
}

// ------------------------------------------------------------------ streams

data class MirrorStream(
    val url: String,
    val height: Int,
    val fps: Int,
    val ext: String,
    val audioOnly: Boolean,
    val videoOnly: Boolean,
    val bitrate: Long,
    val sizeBytes: Long,
    val codec: String = ""
)

data class MirrorVideo(
    val videoId: String,
    val title: String,
    val uploader: String,
    val durationSec: Int,
    val thumbnailUrl: String,
    val views: Long,
    val likes: Long,
    val streams: List<MirrorStream>,
    val instance: MirrorInstance
)

class MirrorException(message: String) : Exception(message)

/** Every mirror failed (or the file could not be fetched through any). */
class MirrorAllFailedException : Exception("mirror-all-failed")

private val jsonMapper = ObjectMapper()

private fun JsonNode.textOrEmpty(field: String): String =
    get(field)?.takeIf { !it.isNull }?.asText()?.trim().orEmpty()

private fun JsonNode.longOrZero(field: String): Long =
    get(field)?.takeIf { !it.isNull }?.let {
        if (it.isNumber) it.asLong() else it.asText().toLongOrNull() ?: 0L
    } ?: 0L

private fun heightOfQuality(quality: String): Int =
    Regex("""(\d{3,4})p""").find(quality)?.groupValues?.get(1)?.toIntOrNull() ?: 0

/** Parses a Piped /streams/{id} response. Pure; unit-tested with fixtures. */
fun parsePipedVideo(json: String, videoId: String, instance: MirrorInstance): MirrorVideo {
    val root = runCatching { jsonMapper.readTree(json) }.getOrNull()
        ?: throw MirrorException("piped: bad json")
    root.get("error")?.takeIf { !it.isNull }?.asText()?.takeIf { it.isNotBlank() }
        ?.let { throw MirrorException("piped: $it") }
    val title = root.textOrEmpty("title")
    if (title.isBlank()) throw MirrorException("piped: no title")
    val streams = mutableListOf<MirrorStream>()
    root.get("videoStreams")?.forEach { s ->
        val url = s.textOrEmpty("url")
        val format = s.textOrEmpty("format").uppercase()
        if (url.isBlank() || format == "HLS") return@forEach
        val quality = s.textOrEmpty("quality")
        streams += MirrorStream(
            url = url,
            height = heightOfQuality(quality),
            fps = s.longOrZero("fps").toInt(),
            ext = when (format) {
                "MPEG_4", "MP4" -> "mp4"
                "WEBM" -> "webm"
                else -> format.lowercase().ifBlank { "mp4" }
            },
            audioOnly = false,
            videoOnly = s.get("videoOnly")?.asBoolean() == true,
            bitrate = s.longOrZero("bitrate"),
            sizeBytes = s.longOrZero("contentLength"),
            codec = s.textOrEmpty("codec")
        )
    }
    root.get("audioStreams")?.forEach { s ->
        val url = s.textOrEmpty("url")
        if (url.isBlank()) return@forEach
        val format = s.textOrEmpty("format").uppercase()
        streams += MirrorStream(
            url = url, height = 0, fps = 0,
            ext = when {
                format.contains("M4A") || format.contains("MP4") -> "m4a"
                format.contains("WEBM") || format.contains("OPUS") -> "opus"
                else -> "m4a"
            },
            audioOnly = true, videoOnly = false,
            bitrate = s.longOrZero("bitrate"),
            sizeBytes = s.longOrZero("contentLength"),
            codec = s.textOrEmpty("codec")
        )
    }
    if (streams.isEmpty()) throw MirrorException("piped: no streams")
    return MirrorVideo(
        videoId = videoId,
        title = title,
        uploader = root.textOrEmpty("uploader"),
        durationSec = root.longOrZero("duration").toInt(),
        thumbnailUrl = root.textOrEmpty("thumbnailUrl"),
        views = root.longOrZero("views"),
        likes = root.longOrZero("likes"),
        streams = streams,
        instance = instance
    )
}

/** Parses an Invidious /api/v1/videos/{id}?local=true response. Pure. */
fun parseInvidiousVideo(json: String, videoId: String, instance: MirrorInstance): MirrorVideo {
    val root = runCatching { jsonMapper.readTree(json) }.getOrNull()
        ?: throw MirrorException("invidious: bad json")
    root.get("error")?.takeIf { !it.isNull }?.asText()?.takeIf { it.isNotBlank() }
        ?.let { throw MirrorException("invidious: $it") }
    val title = root.textOrEmpty("title")
    if (title.isBlank()) throw MirrorException("invidious: no title")
    val streams = mutableListOf<MirrorStream>()
    fun addFormat(f: JsonNode, adaptive: Boolean) {
        val url = f.textOrEmpty("url")
        if (url.isBlank()) return
        val type = f.textOrEmpty("type").lowercase()
        val isAudio = type.startsWith("audio/")
        val isVideo = type.startsWith("video/")
        if (!isAudio && !isVideo) return
        val container = f.textOrEmpty("container").lowercase()
        val encoding = f.textOrEmpty("encoding").lowercase()
        streams += MirrorStream(
            url = url,
            height = f.longOrZero("height").toInt()
                .takeIf { it > 0 } ?: heightOfQuality(f.textOrEmpty("qualityLabel")),
            fps = f.longOrZero("fps").toInt(),
            ext = when {
                isAudio && (container == "m4a" || encoding.contains("mp4a")) -> "m4a"
                isAudio -> "opus"
                container == "webm" -> "webm"
                else -> "mp4"
            },
            audioOnly = isAudio,
            // formatStreams are muxed; adaptiveFormats are single-track.
            videoOnly = adaptive && isVideo,
            bitrate = f.longOrZero("bitrate"),
            sizeBytes = f.longOrZero("clen"),
            codec = encoding
        )
    }
    root.get("adaptiveFormats")?.forEach { addFormat(it, adaptive = true) }
    root.get("formatStreams")?.forEach { addFormat(it, adaptive = false) }
    if (streams.isEmpty()) throw MirrorException("invidious: no streams")
    val thumb = root.get("videoThumbnails")?.firstOrNull { it.textOrEmpty("quality") == "maxres" }
        ?: root.get("videoThumbnails")?.firstOrNull()
    return MirrorVideo(
        videoId = videoId,
        title = title,
        uploader = root.textOrEmpty("author"),
        durationSec = root.longOrZero("lengthSeconds").toInt(),
        thumbnailUrl = thumb?.textOrEmpty("url").orEmpty(),
        views = root.longOrZero("viewCount"),
        likes = root.longOrZero("likeCount"),
        streams = streams,
        instance = instance
    )
}

/**
 * Quality choices from mirror streams, mirroring the direct ladder.
 * Selector encoding: "mirror:v:<height>" / "mirror:vbest" / "mirror:audio";
 * the actual stream URLs are re-fetched at download time (they expire and
 * the serving instance may differ), trying instances in order again.
 */
fun mirrorQualityOptions(video: MirrorVideo, lang: AppLanguage): List<QualityOption> {
    val t = stringsOf(lang)
    val videos = video.streams.filter { !it.audioOnly && it.height > 0 }
    val bestAudio = video.streams.filter { it.audioOnly }.maxByOrNull { it.bitrate }
    val heights = videos.groupBy { it.height }.entries.sortedByDescending { it.key }
    fun sizeFor(height: Int): Long {
        val group = videos.filter { it.height == height }
        val muxed = group.filter { !it.videoOnly }.maxOfOrNull { it.sizeBytes } ?: 0
        val videoOnly = group.filter { it.videoOnly }.maxOfOrNull { it.sizeBytes } ?: 0
        return maxOf(muxed, videoOnly + (bestAudio?.sizeBytes ?: 0))
    }
    val options = mutableListOf<QualityOption>()
    val maxHeight = heights.firstOrNull()?.key ?: 0
    options += QualityOption(
        id = "vbest", label = t.bestQuality,
        detail = t.bestQualityDetailYoutube + " • " + video.instance.displayName,
        selector = "mirror:vbest", audioOnly = false,
        estimatedBytes = if (maxHeight > 0) sizeFor(maxHeight) else 0,
        recommended = true
    )
    options += heights
        .filter { it.key >= 240 }
        .ifEmpty { heights }
        .take(7)
        .map { (height, group) ->
            val fps = group.maxOfOrNull { it.fps }?.takeIf { it > 30 }?.let { " • ${it}fps" } ?: ""
            val tag = when {
                height >= 2160 -> "4K"; height >= 1440 -> "2K"; height >= 720 -> "HD"; else -> ""
            }
            QualityOption(
                id = "v$height",
                label = "${height}p${if (tag.isNotEmpty()) "  $tag" else ""}",
                detail = t.videoPlusAudio + fps,
                selector = "mirror:v:$height", audioOnly = false,
                estimatedBytes = sizeFor(height)
            )
        }
    if (bestAudio != null) {
        options += QualityOption(
            id = "audio", label = t.audioOnlyLabel,
            detail = t.fmt(t.audioOnlyDetail, bestAudio.ext.uppercase()),
            selector = "mirror:audio", audioOnly = true,
            estimatedBytes = bestAudio.sizeBytes
        )
    }
    return options
}

/** Target height encoded in a mirror selector / option id; 0 = best/audio. */
fun mirrorTargetHeight(selector: String, optionId: String): Int = when {
    selector.startsWith("mirror:v:") ->
        selector.removePrefix("mirror:v:").toIntOrNull() ?: 0
    optionId.startsWith("v") && optionId != "vbest" ->
        optionId.removePrefix("v").toIntOrNull() ?: 0
    else -> 0
}

fun isMirrorSelector(selector: String): Boolean = selector.startsWith("mirror:")

// ------------------------------------------------------------------ client

object MirrorClient {
    private const val UA = "TriVid/1.5 (Android)"
    private val cancelled = ConcurrentHashMap.newKeySet<String>()
    private val activeConnections = ConcurrentHashMap<String, HttpURLConnection>()

    /** Last instance that served info/download, for the settings display. */
    @Volatile var lastUsedInstance: String? = null
        private set

    fun cancel(processId: String) {
        cancelled += processId
        runCatching { activeConnections[processId]?.disconnect() }
    }

    private fun checkCancelled(processId: String?) {
        if (processId != null && processId in cancelled) {
            throw MirrorException("cancelled")
        }
    }

    private fun httpGet(url: String, timeoutMs: Int, processId: String? = null): String {
        checkCancelled(processId)
        val conn = (URL(url).openConnection() as HttpURLConnection).apply {
            connectTimeout = timeoutMs
            readTimeout = timeoutMs
            instanceFollowRedirects = true
            setRequestProperty("User-Agent", UA)
            setRequestProperty("Accept", "application/json")
        }
        if (processId != null) activeConnections[processId] = conn
        try {
            val code = conn.responseCode
            val stream = if (code in 200..299) conn.inputStream else conn.errorStream
            val body = stream?.bufferedReader()?.use { it.readText() }.orEmpty()
            if (code !in 200..299) throw MirrorException("http $code")
            return body
        } finally {
            if (processId != null) activeConnections.remove(processId)
            conn.disconnect()
        }
    }

    private fun fetchFrom(instance: MirrorInstance, videoId: String, timeoutMs: Int): MirrorVideo =
        when (instance.kind) {
            MirrorKind.PIPED -> parsePipedVideo(
                httpGet("${instance.baseUrl}/streams/$videoId", timeoutMs), videoId, instance
            )
            // local=true makes stream URLs go through the instance itself,
            // which is the whole point when googlevideo.com is blocked.
            MirrorKind.INVIDIOUS -> parseInvidiousVideo(
                httpGet("${instance.baseUrl}/api/v1/videos/$videoId?local=true", timeoutMs),
                videoId, instance
            )
        }

    /**
     * Tries instances in order (short timeout each) until one serves the
     * video. A custom instance without a pinned kind is tried as both APIs.
     */
    fun fetchVideo(
        videoId: String, settings: AppSettings, perInstanceTimeoutMs: Int = 9000
    ): MirrorVideo {
        val customPinned = customKindPinned(settings.customMirror)
        var lastError: Throwable? = null
        for (instance in mirrorInstances(settings)) {
            val kinds = if (!customPinned && parseCustomMirror(settings.customMirror)?.baseUrl == instance.baseUrl) {
                listOf(MirrorKind.PIPED, MirrorKind.INVIDIOUS)
            } else listOf(instance.kind)
            for (kind in kinds) {
                try {
                    val video = fetchFrom(instance.copy(kind = kind), videoId, perInstanceTimeoutMs)
                    lastUsedInstance = video.instance.displayName
                    return video
                } catch (e: Throwable) {
                    lastError = e
                }
            }
        }
        throw MirrorAllFailedException().apply { initCause(lastError) }
    }

    data class InstanceHealth(
        val instance: MirrorInstance,
        val ok: Boolean,
        val latencyMs: Long,
        val detail: String
    )

    /** Probes every instance with a known public video; used by settings. */
    fun testInstances(settings: AppSettings): List<InstanceHealth> =
        mirrorInstances(settings).map { instance ->
            val start = System.currentTimeMillis()
            try {
                fetchFrom(instance, "aqz-KE-bpKQ", 8000)
                InstanceHealth(instance, true, System.currentTimeMillis() - start, "")
            } catch (e: Throwable) {
                InstanceHealth(
                    instance, false, System.currentTimeMillis() - start,
                    (e.message ?: e.javaClass.simpleName).take(80)
                )
            }
        }

    private fun downloadToFile(
        url: String, dest: File, processId: String,
        expectedBytes: Long, onBytes: (Long, Long) -> Unit
    ) {
        checkCancelled(processId)
        val conn = (URL(url).openConnection() as HttpURLConnection).apply {
            connectTimeout = 15000
            readTimeout = 30000
            instanceFollowRedirects = true
            setRequestProperty("User-Agent", UA)
        }
        activeConnections[processId] = conn
        try {
            val code = conn.responseCode
            if (code !in 200..299) throw MirrorException("http $code")
            val total = conn.contentLengthLong.takeIf { it > 0 } ?: expectedBytes
            var done = 0L
            conn.inputStream.use { input ->
                dest.outputStream().use { out ->
                    val buffer = ByteArray(128 * 1024)
                    while (true) {
                        checkCancelled(processId)
                        val read = input.read(buffer)
                        if (read < 0) break
                        out.write(buffer, 0, read)
                        done += read
                        onBytes(done, total)
                    }
                }
            }
            if (done <= 0) throw MirrorException("empty download")
        } finally {
            activeConnections.remove(processId)
            conn.disconnect()
        }
    }

    /**
     * Downloads through mirrors, trying instances in order until the file
     * itself (not just the info) comes through. Video-only + audio streams
     * are muxed into one MP4 with Android's MediaMuxer; a muxed stream is
     * used directly when the instance offers one at the target height.
     * Returns the finished file inside [dir].
     */
    fun download(
        videoId: String, title: String?, targetHeight: Int, audioOnly: Boolean,
        settings: AppSettings, dir: File, processId: String,
        onProgress: (Float, Long) -> Unit
    ): File {
        cancelled.remove(processId)
        fun safe(raw: String): String = raw.replace(Regex("""[\\/:*?"<>|]"""), " ")
            .replace(Regex("""\s+"""), " ").trim().take(80).ifBlank { "video" }
        var lastError: Throwable? = null
        for (instance in mirrorInstances(settings)) {
            try {
                checkCancelled(processId)
                val video = fetchFrom(instance, videoId, 12000)
                val file = downloadFromVideo(
                    video, safe(title ?: video.title), targetHeight, audioOnly, dir, processId, onProgress
                )
                lastUsedInstance = instance.displayName
                return file
            } catch (e: Throwable) {
                if (processId in cancelled) throw e
                lastError = e
                dir.listFiles()?.forEach { runCatching { it.delete() } }
            }
        }
        throw MirrorAllFailedException().apply { initCause(lastError) }
    }

    private fun downloadFromVideo(
        video: MirrorVideo, safeTitle: String, targetHeight: Int, audioOnly: Boolean,
        dir: File, processId: String, onProgress: (Float, Long) -> Unit
    ): File {
        val bestAudio = video.streams.filter { it.audioOnly }
            .maxWithOrNull(compareBy<MirrorStream> { it.ext == "m4a" }.thenBy { it.bitrate })
        if (audioOnly) {
            val audio = bestAudio ?: throw MirrorException("no audio stream")
            val dest = File(dir, "$safeTitle [${video.videoId}].${audio.ext}")
            downloadToFile(audio.url, dest, processId, audio.sizeBytes) { done, total ->
                onProgress(percentOf(done, total), etaOf(done, total))
            }
            return dest
        }
        val videos = video.streams.filter { !it.audioOnly && it.height > 0 }
        if (videos.isEmpty()) throw MirrorException("no video stream")
        val wanted = if (targetHeight > 0) targetHeight else videos.maxOf { it.height }
        // Closest height at or below the target, else the smallest above it.
        val height = videos.map { it.height }.distinct()
            .filter { it <= wanted }.maxOrNull()
            ?: videos.minOf { it.height }
        val atHeight = videos.filter { it.height == height }
        val muxed = atHeight.filter { !it.videoOnly }
            .maxWithOrNull(compareBy<MirrorStream> { it.ext == "mp4" }.thenBy { it.bitrate })
        val videoOnly = atHeight.filter { it.videoOnly }
            .maxWithOrNull(
                compareBy<MirrorStream> { it.ext == "mp4" }
                    .thenBy { it.codec.contains("avc") }
                    .thenBy { it.bitrate }
            )
        // Prefer a real muxed file; otherwise merge video+audio. A lone
        // 360p muxed stream must not beat a 1080p video+audio pair.
        if (muxed != null && (videoOnly == null || height <= 480)) {
            val dest = File(dir, "$safeTitle [${video.videoId}].${muxed.ext}")
            downloadToFile(muxed.url, dest, processId, muxed.sizeBytes) { done, total ->
                onProgress(percentOf(done, total), etaOf(done, total))
            }
            return dest
        }
        val videoStream = videoOnly ?: muxed ?: throw MirrorException("no usable stream")
        val audioStream = bestAudio
        if (audioStream == null) {
            val dest = File(dir, "$safeTitle [${video.videoId}].${videoStream.ext}")
            downloadToFile(videoStream.url, dest, processId, videoStream.sizeBytes) { done, total ->
                onProgress(percentOf(done, total), etaOf(done, total))
            }
            return dest
        }
        val videoFile = File(dir, "part-video.${videoStream.ext}")
        val audioFile = File(dir, "part-audio.${audioStream.ext}")
        val totalBytes = videoStream.sizeBytes + audioStream.sizeBytes
        var videoDone = 0L
        downloadToFile(videoStream.url, videoFile, processId, videoStream.sizeBytes) { done, _ ->
            videoDone = done
            onProgress(percentOf(done, totalBytes) * 0.92f, etaOf(done, totalBytes))
        }
        downloadToFile(audioStream.url, audioFile, processId, audioStream.sizeBytes) { done, _ ->
            onProgress(percentOf(videoDone + done, totalBytes) * 0.92f, etaOf(videoDone + done, totalBytes))
        }
        checkCancelled(processId)
        val dest = File(dir, "$safeTitle [${video.videoId}].mp4")
        muxMp4(videoFile, audioFile, dest)
        videoFile.delete(); audioFile.delete()
        onProgress(100f, 0)
        return dest
    }

    private fun percentOf(done: Long, total: Long): Float =
        if (total > 0) (done * 100f / total).coerceIn(0f, 100f) else 0f

    private fun etaOf(done: Long, total: Long): Long = -1

    /** Muxes an MP4 video track + M4A/MP4 audio track into one MP4. */
    private fun muxMp4(videoFile: File, audioFile: File, dest: File) {
        val videoExtractor = MediaExtractor()
        val audioExtractor = MediaExtractor()
        var muxer: MediaMuxer? = null
        try {
            videoExtractor.setDataSource(videoFile.absolutePath)
            audioExtractor.setDataSource(audioFile.absolutePath)
            val videoTrack = (0 until videoExtractor.trackCount).firstOrNull {
                videoExtractor.getTrackFormat(it).getString(MediaFormat.KEY_MIME)
                    ?.startsWith("video/") == true
            } ?: throw MirrorException("mux: no video track")
            val audioTrack = (0 until audioExtractor.trackCount).firstOrNull {
                audioExtractor.getTrackFormat(it).getString(MediaFormat.KEY_MIME)
                    ?.startsWith("audio/") == true
            } ?: throw MirrorException("mux: no audio track")
            muxer = MediaMuxer(dest.absolutePath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
            val outVideo = muxer.addTrack(videoExtractor.getTrackFormat(videoTrack))
            val outAudio = muxer.addTrack(audioExtractor.getTrackFormat(audioTrack))
            muxer.start()
            copyTrack(videoExtractor, videoTrack, muxer, outVideo)
            copyTrack(audioExtractor, audioTrack, muxer, outAudio)
            muxer.stop()
        } finally {
            runCatching { muxer?.release() }
            videoExtractor.release()
            audioExtractor.release()
        }
        if (!dest.exists() || dest.length() <= 0) throw MirrorException("mux: empty output")
    }

    private fun copyTrack(
        extractor: MediaExtractor, track: Int, muxer: MediaMuxer, outTrack: Int
    ) {
        extractor.selectTrack(track)
        val buffer = ByteBuffer.allocate(1024 * 1024)
        val info = MediaCodec.BufferInfo()
        while (true) {
            val size = extractor.readSampleData(buffer, 0)
            if (size < 0) break
            info.offset = 0
            info.size = size
            info.presentationTimeUs = extractor.sampleTime
            info.flags = extractor.sampleFlags
            muxer.writeSampleData(outTrack, buffer, info)
            extractor.advance()
        }
        extractor.unselectTrack(track)
    }

    /** Persists the last working mirror for the settings display. */
    fun rememberLastUsed(context: Context) {
        val name = lastUsedInstance ?: return
        context.getSharedPreferences("settings", Context.MODE_PRIVATE)
            .edit().putString("lastMirror", name).apply()
    }

    fun lastUsed(context: Context): String? =
        lastUsedInstance ?: context.getSharedPreferences("settings", Context.MODE_PRIVATE)
            .getString("lastMirror", null)
}
