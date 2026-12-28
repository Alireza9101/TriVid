package com.alireza.ytdownloader

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LinksTest {

    // ---- YouTube ----
    @Test fun youtubeWatchLink() {
        val url = "https://www.youtube.com/watch?v=dQw4w9WgXcQ&t=42s"
        assertEquals(PlatformLink(Platform.YOUTUBE, url), Links.extract(url))
        assertEquals("dQw4w9WgXcQ", Links.videoId(url))
    }

    @Test fun youtubeShortAndShareLinks() {
        assertEquals("abc123", Links.videoId("https://youtu.be/abc123?si=xyz"))
        assertEquals("xyz789", Links.videoId("https://www.youtube.com/shorts/xyz789"))
        assertTrue(Links.isSupported("https://music.youtube.com/watch?v=abc123", Platform.YOUTUBE))
        assertTrue(Links.isSupported("https://m.youtube.com/watch?v=abc123", Platform.YOUTUBE))
        assertTrue(Links.isSupported("https://www.youtube.com/live/abc123", Platform.YOUTUBE))
    }

    // ---- Instagram ----
    @Test fun instagramReelAndPostLinks() {
        val reel = "https://www.instagram.com/reel/CxYzAbC1234/?igsh=abc"
        assertEquals(PlatformLink(Platform.INSTAGRAM, reel), Links.extract(reel))
        assertEquals("CxYzAbC1234", Links.videoId(reel))
        assertTrue(Links.isSupported("https://www.instagram.com/p/CxYzAbC1234/", Platform.INSTAGRAM))
        assertTrue(Links.isSupported("https://instagram.com/reels/CxYzAbC1234/", Platform.INSTAGRAM))
        assertTrue(Links.isSupported("https://www.instagram.com/tv/CxYzAbC1234/", Platform.INSTAGRAM))
        assertTrue(Links.isSupported("https://www.instagram.com/some.user/reel/CxYzAbC1234/", Platform.INSTAGRAM))
        assertTrue(Links.isSupported("https://m.instagram.com/p/CxYzAbC1234/", Platform.INSTAGRAM))
    }

    @Test fun instagramProfileIsNotMedia() {
        assertNull(Links.extract("https://www.instagram.com/some.user/"))
        assertNull(Links.extract("https://www.instagram.com/"))
        assertNull(Links.extract("https://www.instagram.com/explore/"))
    }

    // ---- TikTok ----
    @Test fun tiktokVideoAndShortLinks() {
        val video = "https://www.tiktok.com/@some.user/video/7291234567890123456"
        assertEquals(PlatformLink(Platform.TIKTOK, video), Links.extract(video))
        assertEquals("7291234567890123456", Links.videoId(video))
        assertTrue(Links.isSupported("https://vm.tiktok.com/ZMabc1234/", Platform.TIKTOK))
        assertTrue(Links.isSupported("https://vt.tiktok.com/ZSabc1234/", Platform.TIKTOK))
        assertTrue(Links.isSupported("https://www.tiktok.com/t/ZTabc1234/", Platform.TIKTOK))
        assertTrue(Links.isSupported("https://m.tiktok.com/v/7291234567890123456.html", Platform.TIKTOK))
    }

    @Test fun tiktokProfileIsNotMedia() {
        assertNull(Links.extract("https://www.tiktok.com/@some.user"))
        assertNull(Links.extract("https://www.tiktok.com/"))
    }

    // ---- Routing / extraction from free text ----
    @Test fun extractsFromSharedText() {
        val shared = "اینو ببین: https://youtu.be/abc123?si=share خیلی خوبه"
        assertEquals(
            PlatformLink(Platform.YOUTUBE, "https://youtu.be/abc123?si=share"),
            Links.extract(shared)
        )
    }

    @Test fun routesEachPlatformFromShareText() {
        assertEquals(
            Platform.INSTAGRAM,
            Links.extract("Check out this reel https://www.instagram.com/reel/ABC123/ via app")?.platform
        )
        assertEquals(
            Platform.TIKTOK,
            Links.extract("https://vm.tiktok.com/ZMxyz789/")?.platform
        )
        assertEquals(
            Platform.YOUTUBE,
            Links.extract("https://www.youtube.com/shorts/xyz789")?.platform
        )
    }

    @Test fun bareDomainsWithoutScheme() {
        assertEquals(Platform.YOUTUBE, Links.extract("youtu.be/abc123")?.platform)
        assertEquals(Platform.INSTAGRAM, Links.extract("instagram.com/reel/ABC123")?.platform)
        assertEquals(Platform.TIKTOK, Links.extract("vm.tiktok.com/ZMabc123")?.platform)
    }

    @Test fun rejectsOtherSitesAndJunk() {
        assertNull(Links.extract("https://example.com/watch?v=abc"))
        assertNull(Links.extract("https://www.facebook.com/watch/?v=123"))
        assertNull(Links.extract("سلام دنیا"))
        assertNull(Links.extract(""))
        assertNull(Links.extract(null))
        assertNull(Links.extract("https://www.youtube.com/"))
    }
}
