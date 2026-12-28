package com.alireza.ytdownloader

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CoreTest {

    private fun item(id: String, url: String = "https://youtu.be/$id") = QueueItem(
        id = id, url = url, title = "t$id", platform = Platform.YOUTUBE,
        optionId = "vbest", optionLabel = "بهترین", selector = "bv*+ba/b",
        audioOnly = false
    )

    // ---- queue ----
    @Test fun enqueueAndOrder() {
        var q = emptyList<QueueItem>()
        q = QueueLogic.enqueue(q, item("1"))
        q = QueueLogic.enqueue(q, item("2"))
        q = QueueLogic.enqueue(q, item("3"))
        assertEquals(3, QueueLogic.activeCount(q))
        assertEquals("1", QueueLogic.nextWaiting(q)?.id)
        assertEquals(2, QueueLogic.positionOf(q, "2"))
    }

    @Test fun enqueueRejectsActiveDuplicate() {
        var q = QueueLogic.enqueue(emptyList(), item("1"))
        q = QueueLogic.enqueue(q, item("2", url = "https://youtu.be/1"))
        assertEquals(1, q.size)
        // Same URL again after finishing is allowed.
        q = QueueLogic.update(q, "1") { it.copy(status = QueueStatus.DONE) }
        q = QueueLogic.enqueue(q, item("3", url = "https://youtu.be/1"))
        assertEquals(2, q.size)
    }

    @Test fun removeOnlyWaitingAndRetryFailed() {
        var q = listOf(item("1"), item("2"), item("3"))
        q = QueueLogic.update(q, "1") { it.copy(status = QueueStatus.RUNNING) }
        q = QueueLogic.remove(q, "1") // running: kept
        assertEquals(3, q.size)
        q = QueueLogic.remove(q, "2") // waiting: removed
        assertEquals(listOf("1", "3"), q.map { it.id })
        q = QueueLogic.update(q, "3") {
            it.copy(status = QueueStatus.FAILED, error = "x", percent = 40f)
        }
        q = QueueLogic.retry(q, "3")
        val retried = q.last()
        assertEquals(QueueStatus.WAITING, retried.status)
        assertEquals(0f, retried.percent)
        assertNull(retried.error)
        q = QueueLogic.clearFinished(
            QueueLogic.update(q, "1") { it.copy(status = QueueStatus.DONE) }
        )
        assertEquals(listOf("3"), q.map { it.id })
    }

    // ---- settings / default quality ----
    @Test fun settingsRoundTrip() {
        val settings = AppSettings(
            language = AppLanguage.EN,
            defaultQuality = DefaultQuality.HD720, wifiOnly = true,
            audioFormat = AudioFormat.OPUS, subtitles = true, thumbnail = true,
            proxy = "socks5://127.0.0.1:1080"
        )
        assertEquals(settings, AppSettings.fromMap(settings.toMap()))
        assertEquals(AppSettings(), AppSettings.fromMap(emptyMap()))
        assertEquals(AppSettings(), AppSettings.fromMap(mapOf("audioFormat" to "junk")))
    }

    @Test fun pickDefaultOption() {
        val options = listOf(
            QualityOption("vbest", "بهترین کیفیت", "", "bv*+ba/b", false, recommended = true),
            QualityOption("v720", "720p  HD", "", "x", false),
            QualityOption("audio", "فقط صدا", "", "ba/b", true)
        )
        assertEquals("vbest", pickDefaultOption(options, DefaultQuality.BEST)?.id)
        assertEquals("v720", pickDefaultOption(options, DefaultQuality.HD720)?.id)
        assertEquals("audio", pickDefaultOption(options, DefaultQuality.AUDIO)?.id)
        assertNull(pickDefaultOption(emptyList(), DefaultQuality.BEST))
        // No 720 available -> falls back to recommended.
        assertEquals(
            "vbest",
            pickDefaultOption(options.filter { it.id != "v720" }, DefaultQuality.HD720)?.id
        )
    }

    // ---- formatting ----
    @Test fun speedAndEtaFormatting() {
        assertEquals("", formatSpeed(0))
        assertTrue(formatSpeed(512 * 1024).contains("KB/s"))
        assertTrue(formatSpeed(3 * 1024 * 1024).contains("MB/s"))
        assertEquals("", formatEta(-1))
        assertEquals("کمتر از یک دقیقه", formatEta(20))
        assertTrue(formatEta(180).contains("دقیقه"))
        assertTrue(formatEta(3900).contains("ساعت"))
        // English formatting uses plain digits and English units.
        assertEquals("less than a minute", formatEta(20, AppLanguage.EN))
        assertTrue(formatEta(180, AppLanguage.EN).contains("min"))
        assertTrue(formatSpeed(3 * 1024 * 1024, AppLanguage.EN).contains("3.0 MB/s"))
        assertEquals("50%", percentText(50, AppLanguage.EN))
        assertEquals("TriVid", stringsOf(AppLanguage.EN).appName)
        assertEquals("تری‌وید", stringsOf(AppLanguage.FA).appName)
        assertEquals(AppLanguage.FA, AppLanguage.fromId("junk"))
        assertEquals("YouTube", Platform.YOUTUBE.label(AppLanguage.EN))
    }

    @Test fun speedMeterEstimates() {
        val meter = SpeedMeter(totalBytes = 100_000_000)
        assertEquals(0, meter.sample(0f, 1_000))
        val speed = meter.sample(10f, 2_000) // 10MB in 1s
        assertTrue(speed in 8_000_000..12_000_000)
        assertEquals(25_000_000, meter.downloadedBytes(25f))
        assertEquals(0, SpeedMeter(0).sample(50f, 1_000))
    }

    // ---- clipboard / storage ----
    @Test fun clipboardSuggestionRules() {
        val link = "https://www.instagram.com/reel/ABC123/"
        assertEquals(
            Platform.INSTAGRAM,
            clipboardSuggestion("ببین $link", "", null)?.platform
        )
        assertNull(clipboardSuggestion(link, link, null)) // already in field
        assertNull(clipboardSuggestion(link, "", link)) // dismissed
        assertNull(clipboardSuggestion("متن ساده", "", null))
        assertNull(clipboardSuggestion(null, "", null))
    }

    @Test fun storageCheck() {
        assertTrue(hasEnoughSpace(10_000_000, 500_000_000))
        assertFalse(hasEnoughSpace(500_000_000, 100_000_000))
        assertTrue(hasEnoughSpace(0, 500_000_000))
        assertFalse(hasEnoughSpace(0, 10_000_000))
    }

    // ---- proxy (v1.4) ----
    @Test fun proxyValidation() {
        assertEquals("", normalizeProxy(""))
        assertEquals("", normalizeProxy("   "))
        assertEquals("", normalizeProxy(null))
        assertEquals("socks5://127.0.0.1:1080", normalizeProxy("socks5://127.0.0.1:1080"))
        assertEquals("socks5h://localhost:9050", normalizeProxy("SOCKS5H://LocalHost:9050/"))
        assertEquals(
            "http://user:pass@proxy.example.com:8080",
            normalizeProxy("http://user:pass@Proxy.Example.com:8080")
        )
        assertEquals("https://proxy.example.com", normalizeProxy("https://proxy.example.com"))
        assertNull(normalizeProxy("127.0.0.1:1080"))
        assertNull(normalizeProxy("ftp://proxy.example.com:21"))
        assertNull(normalizeProxy("socks5://127.0.0.1:99999"))
        assertNull(normalizeProxy("socks5://127.0.0.1:0"))
        assertNull(normalizeProxy("socks5://nodot:1080"))
        assertNull(normalizeProxy("http://exa mple.com:8080"))
        assertTrue(isValidProxyInput(""))
        assertFalse(isValidProxyInput("hello"))
        // Invalid stored proxy is dropped, never passed to yt-dlp.
        assertEquals("", AppSettings.fromMap(mapOf("proxy" to "junk")).proxy)
    }

    // ---- library (v1.4) ----
    private fun historyItem(
        at: Long, file: String, uri: String = "",
        platform: Platform = Platform.YOUTUBE
    ) = HistoryItem(
        title = "Title $at", fileName = file, at = at, sizeBytes = 100,
        audioOnly = false, platform = platform,
        url = "https://youtu.be/x$at", uri = uri, selector = "bv*+ba/b",
        durationSec = 65
    )

    @Test fun libraryMergeMatchesAndMissing() {
        val history = listOf(
            historyItem(2, "b.mp4", uri = "content://media/2"),
            historyItem(1, "a.mp4"),
            historyItem(3, "gone.mp4")
        )
        val scanned = listOf(
            ScannedFile("content://media/2", "b.mp4", Platform.YOUTUBE, false, 500, 90_000, 2000),
            ScannedFile("content://media/9", "a.mp4", Platform.YOUTUBE, false, 300, 0, 1000),
            ScannedFile(
                "content://media/7", "Reel [abc].mp4", Platform.INSTAGRAM,
                false, 700, 15_000, 3000
            )
        )
        val library = mergeLibrary(history, scanned)
        assertEquals(4, library.size)
        val b = library.first { it.fileName == "b.mp4" }
        assertFalse(b.missing); assertTrue(b.inHistory)
        assertEquals(500L, b.sizeBytes); assertEquals(90_000L, b.durationMs)
        val a = library.first { it.fileName == "a.mp4" }
        assertFalse(a.missing)
        assertEquals("content://media/9", a.uri)
        // Duration falls back to the history record when MediaStore has none.
        assertEquals(65_000L, a.durationMs)
        val gone = library.first { it.fileName == "gone.mp4" }
        assertTrue(gone.missing); assertTrue(gone.inHistory)
        assertEquals("https://youtu.be/x3", gone.url)
        val reel = library.first { it.platform == Platform.INSTAGRAM }
        assertFalse(reel.inHistory); assertFalse(reel.missing)
        assertEquals("Reel", reel.title)
    }

    @Test fun librarySearchAndSort() {
        val items = mergeLibrary(
            listOf(historyItem(1, "terraria.mp4"), historyItem(2, "minecraft.mp4")),
            listOf(
                ScannedFile("content://1", "terraria.mp4", Platform.YOUTUBE, false, 900, 0, 1000),
                ScannedFile("content://2", "minecraft.mp4", Platform.YOUTUBE, false, 100, 0, 2000)
            )
        )
        assertEquals(
            listOf("minecraft.mp4", "terraria.mp4"),
            filterLibrary(items, "", LibrarySort.NEWEST).map { it.fileName }
        )
        assertEquals(
            listOf("terraria.mp4", "minecraft.mp4"),
            filterLibrary(items, "", LibrarySort.LARGEST).map { it.fileName }
        )
        assertEquals(
            listOf("terraria.mp4"),
            filterLibrary(items, "TERRARIA", LibrarySort.NEWEST).map { it.fileName }
        )
        assertEquals(2, filterLibrary(items, "youtube", LibrarySort.TITLE).size)
        assertTrue(filterLibrary(items, "zzz", LibrarySort.NEWEST).isEmpty())
    }

    @Test fun clockFormatting() {
        assertEquals("0:00", formatClock(0, AppLanguage.EN))
        assertEquals("3:25", formatClock(205_000, AppLanguage.EN))
        assertEquals("1:02:03", formatClock(3_723_000, AppLanguage.EN))
        assertEquals("۳:۲۵", formatClock(205_000, AppLanguage.FA))
    }
}
