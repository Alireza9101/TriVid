package com.alireza.ytdownloader

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ErrorTest {

    private fun kind(message: String) = Engine.classifyError(RuntimeException(message))

    @Test fun botCheckIsNotAgeGate() {
        assertEquals(
            Engine.ErrorKind.BOT_CHECK,
            kind("ERROR: [youtube] abc: Sign in to confirm you're not a bot. " +
                "This helps protect our community.")
        )
    }

    @Test fun ageGateClassifiedSeparately() {
        assertEquals(
            Engine.ErrorKind.AGE_GATE,
            kind("ERROR: [youtube] abc: Sign in to confirm your age. " +
                "This video may be inappropriate for some users.")
        )
        assertEquals(
            Engine.ErrorKind.AGE_GATE,
            kind("This video is age-restricted and only available on YouTube.")
        )
    }

    @Test fun privateLoginRegionRemovedMembers() {
        assertEquals(Engine.ErrorKind.PRIVATE, kind("Private video. Sign in if you've been granted access"))
        assertEquals(Engine.ErrorKind.LOGIN, kind("ERROR: [instagram] abc: Login required"))
        assertEquals(
            Engine.ErrorKind.REGION,
            kind("The uploader has not made this video available in your country")
        )
        assertEquals(Engine.ErrorKind.REMOVED, kind("ERROR: [youtube] abc: Video unavailable"))
        assertEquals(
            Engine.ErrorKind.MEMBERS_ONLY,
            kind("Join this channel to get access to members-only content")
        )
    }

    @Test fun internalMarkersAndNetwork() {
        assertEquals(Engine.ErrorKind.NO_SPACE, kind("no space left on device"))
        assertEquals(Engine.ErrorKind.WIFI_ONLY, kind("wifi-only: not on wifi"))
        assertEquals(Engine.ErrorKind.NO_CONNECTION, kind("network: no connection"))
        assertEquals(Engine.ErrorKind.RATE_LIMIT, kind("HTTP Error 429: Too Many Requests"))
        assertEquals(Engine.ErrorKind.FORMAT, kind("Requested format is not available"))
        // A timeout reaching the platform is the filtered-network signature.
        assertEquals(
            Engine.ErrorKind.BLOCKED_NETWORK,
            kind("Unable to download webpage: timed out")
        )
    }

    @Test fun retryableKindsTryNextClient() {
        // A public video answered with bot-check / age-gate / sign-in by one
        // client must be retried with the next client, not reported at once.
        assertTrue(Engine.ErrorKind.BOT_CHECK in Engine.RETRYABLE_WITH_NEXT_CLIENT)
        assertTrue(Engine.ErrorKind.AGE_GATE in Engine.RETRYABLE_WITH_NEXT_CLIENT)
        assertTrue(Engine.ErrorKind.LOGIN in Engine.RETRYABLE_WITH_NEXT_CLIENT)
        // Definitive states are not retried pointlessly.
        assertTrue(Engine.ErrorKind.PRIVATE !in Engine.RETRYABLE_WITH_NEXT_CLIENT)
        assertTrue(Engine.ErrorKind.REGION !in Engine.RETRYABLE_WITH_NEXT_CLIENT)
        assertTrue(Engine.youtubeClientChain.size >= 3)
        assertEquals(null, Engine.youtubeClientChain.first())
    }

    @Test fun friendlyErrorLocalised() {
        val bot = RuntimeException("Sign in to confirm you're not a bot")
        assertTrue(Engine.friendlyError(bot, Platform.YOUTUBE, AppLanguage.FA).contains("ربات"))
        assertTrue(Engine.friendlyError(bot, Platform.YOUTUBE, AppLanguage.EN).contains("bot check"))
        val age = RuntimeException("Sign in to confirm your age")
        // The app itself imposes no age restriction, in either language.
        assertTrue(Engine.friendlyError(age, Platform.YOUTUBE, AppLanguage.FA).contains("هیچ محدودیت سنی از طرف اپ"))
        assertTrue(Engine.friendlyError(age, Platform.YOUTUBE, AppLanguage.EN).contains("no age restriction"))
        val priv = RuntimeException("Private video")
        assertTrue(Engine.friendlyError(priv, Platform.INSTAGRAM, AppLanguage.EN).contains("Instagram"))
    }

    @Test fun blockedNetworkClassifiedSeparately() {
        // Filtered-network signatures: DNS failure, reset, TLS interception.
        assertEquals(
            Engine.ErrorKind.BLOCKED_NETWORK,
            kind("ERROR: Unable to download webpage: <urlopen error " +
                "[Errno -2] Name or service not known>")
        )
        assertEquals(
            Engine.ErrorKind.BLOCKED_NETWORK,
            kind("Connection reset by peer")
        )
        assertEquals(
            Engine.ErrorKind.BLOCKED_NETWORK,
            kind("HTTPSConnectionPool: Max retries exceeded (Caused by SSLError)")
        )
        assertEquals(
            Engine.ErrorKind.BLOCKED_NETWORK,
            kind("Failed to resolve 'www.youtube.com'")
        )
        // Message tells the user plainly: likely blocked, VPN or own proxy.
        val msg = RuntimeException("Connection reset by peer")
        assertTrue(
            Engine.friendlyError(msg, Platform.YOUTUBE, AppLanguage.FA)
                .contains("فیلترشکن")
        )
        assertTrue(
            Engine.friendlyError(msg, Platform.YOUTUBE, AppLanguage.EN)
                .contains("VPN")
        )
    }
}
