package com.alireza.ytdownloader

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class MirrorTest {

    private val piped = MirrorInstance(MirrorKind.PIPED, "https://api.piped.example", "example")
    private val invidious = MirrorInstance(
        MirrorKind.INVIDIOUS, "https://inv.example", "inv.example"
    )

    @Test fun parsesPipedVideo() {
        val json = """
            {"title":"Terraria Gameplay","uploader":"Chan","duration":600,
             "views":12345,"likes":678,"thumbnailUrl":"https://img.example/t.jpg",
             "videoStreams":[
               {"url":"https://proxy.example/v360","quality":"360p","format":"MPEG_4",
                "videoOnly":false,"codec":"avc1","bitrate":800000,"contentLength":1000},
               {"url":"https://proxy.example/v1080","quality":"1080p","format":"MPEG_4",
                "videoOnly":true,"codec":"avc1","bitrate":4000000,"contentLength":5000},
               {"url":"https://proxy.example/hls","quality":"HLS","format":"HLS","videoOnly":false}
             ],
             "audioStreams":[
               {"url":"https://proxy.example/a","format":"M4A","codec":"mp4a",
                "bitrate":128000,"contentLength":900}
             ]}
        """.trimIndent()
        val video = parsePipedVideo(json, "abc123", piped)
        assertEquals("Terraria Gameplay", video.title)
        assertEquals("Chan", video.uploader)
        assertEquals(600, video.durationSec)
        assertEquals(3, video.streams.size) // HLS dropped
        val options = mirrorQualityOptions(video, AppLanguage.EN)
        assertEquals("mirror:vbest", options.first().selector)
        assertTrue(options.any { it.selector == "mirror:v:1080" })
        assertTrue(options.any { it.selector == "mirror:audio" && it.audioOnly })
    }

    @Test fun parsesInvidiousVideo() {
        val json = """
            {"title":"Big Buck Bunny","author":"Blender","lengthSeconds":635,
             "viewCount":1000,"likeCount":50,
             "videoThumbnails":[{"quality":"maxres","url":"https://inv.example/vi/x/maxres.jpg"}],
             "adaptiveFormats":[
               {"url":"https://inv.example/videoplayback?v=1","type":"video/mp4; codecs=\"avc1\"",
                "container":"mp4","encoding":"avc1","qualityLabel":"720p","height":720,
                "fps":30,"bitrate":2000000,"clen":"3000"},
               {"url":"https://inv.example/videoplayback?a=1","type":"audio/mp4; codecs=\"mp4a\"",
                "container":"m4a","encoding":"mp4a","bitrate":130000,"clen":"900"}
             ],
             "formatStreams":[
               {"url":"https://inv.example/videoplayback?m=1","type":"video/mp4",
                "container":"mp4","qualityLabel":"360p","height":360,"clen":"1500"}
             ]}
        """.trimIndent()
        val video = parseInvidiousVideo(json, "aqz-KE-bpKQ", invidious)
        assertEquals("Big Buck Bunny", video.title)
        assertEquals(635, video.durationSec)
        assertEquals(3, video.streams.size)
        assertTrue(video.streams.first { it.height == 720 }.videoOnly)
        assertFalse(video.streams.first { it.height == 360 }.videoOnly)
        assertTrue(video.streams.any { it.audioOnly && it.ext == "m4a" })
    }

    @Test fun mirrorErrorsThrow() {
        try {
            parsePipedVideo("""{"error":"Sign in to confirm"}""", "x", piped)
            fail("expected MirrorException")
        } catch (e: MirrorException) {
            assertTrue(e.message!!.contains("Sign in"))
        }
        try {
            parseInvidiousVideo("""{"error":"credentials_required"}""", "x", invidious)
            fail("expected MirrorException")
        } catch (e: MirrorException) {
            assertTrue(e.message!!.contains("credentials"))
        }
    }

    @Test fun customMirrorParsing() {
        assertNull(parseCustomMirror(""))
        assertNull(parseCustomMirror("not a url"))
        assertNull(parseCustomMirror("https://localhost"))
        val bare = parseCustomMirror("pipedapi.example.com")!!
        assertEquals("https://pipedapi.example.com", bare.baseUrl)
        assertFalse(customKindPinned("pipedapi.example.com"))
        val pinned = parseCustomMirror("invidious:https://inv.example.com/")!!
        assertEquals(MirrorKind.INVIDIOUS, pinned.kind)
        assertEquals("https://inv.example.com", pinned.baseUrl)
        assertTrue(customKindPinned("invidious:https://inv.example.com"))
        assertTrue(isValidCustomMirrorInput(""))
        assertFalse(isValidCustomMirrorInput("ht!tp://bad host"))
    }

    @Test fun customInstanceComesFirst() {
        val settings = AppSettings(customMirror = "piped:https://mine.example.com")
        val instances = mirrorInstances(settings)
        assertEquals("https://mine.example.com", instances.first().baseUrl)
        assertTrue(instances.size > BUILTIN_MIRRORS.size)
        assertEquals(BUILTIN_MIRRORS, mirrorInstances(AppSettings()))
    }

    @Test fun routeAndSelectorLogic() {
        assertEquals(YoutubeRoute.AUTO, AppSettings().youtubeRoute)
        assertEquals(
            YoutubeRoute.MIRROR,
            AppSettings.fromMap(mapOf("youtubeRoute" to "mirror")).youtubeRoute
        )
        assertEquals(720, mirrorTargetHeight("mirror:v:720", "v720"))
        assertEquals(720, mirrorTargetHeight("bv*[height<=720]+ba/b", "v720"))
        assertEquals(0, mirrorTargetHeight("mirror:vbest", "vbest"))
        assertTrue(isMirrorSelector("mirror:audio"))
        assertFalse(isMirrorSelector("bv*+ba/b"))
    }

    @Test fun allMirrorsFailedClassifies() {
        assertEquals(
            Engine.ErrorKind.MIRROR_ALL_FAILED,
            Engine.classifyError(MirrorAllFailedException())
        )
        val fa = Engine.friendlyError(
            MirrorAllFailedException(), Platform.YOUTUBE, AppLanguage.FA
        )
        assertTrue(fa.contains("فیلترشکن"))
        val en = Engine.friendlyError(
            MirrorAllFailedException(), Platform.YOUTUBE, AppLanguage.EN
        )
        assertTrue(en.contains("VPN"))
    }

    @Test fun settingsRoundTripKeepsMirrorFields() {
        val settings = AppSettings(
            youtubeRoute = YoutubeRoute.MIRROR,
            customMirror = "https://mine.example.com"
        )
        val restored = AppSettings.fromMap(settings.toMap())
        assertEquals(YoutubeRoute.MIRROR, restored.youtubeRoute)
        assertEquals("https://mine.example.com", restored.customMirror)
        // Invalid stored custom mirror is dropped, not crashed on.
        assertEquals(
            "",
            AppSettings.fromMap(mapOf("customMirror" to "bad host!")).customMirror
        )
    }
}
