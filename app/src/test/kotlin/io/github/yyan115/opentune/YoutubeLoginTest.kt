package io.github.yyan115.opentune

import io.github.yyan115.opentune.ui.trustedYoutubeLoginUrl
import io.github.yyan115.opentune.ui.youtubeSession
import org.junit.Assert.*
import org.junit.Test

class YoutubeLoginTest {
    @Test fun loginNavigationStaysOnAllowedHttpsHosts() {
        assertTrue(trustedYoutubeLoginUrl("https://accounts.google.com/ServiceLogin"))
        assertTrue(trustedYoutubeLoginUrl("https://music.youtube.com/"))
        assertTrue(trustedYoutubeLoginUrl("https://accounts.youtube.com/"))
        assertTrue(trustedYoutubeLoginUrl("https://consent.youtube.com/"))
        assertFalse(trustedYoutubeLoginUrl("https://music.youtube.com.example.org/"))
        assertFalse(trustedYoutubeLoginUrl("https://example.org@accounts.google.com/"))
        assertFalse(trustedYoutubeLoginUrl("http://accounts.google.com/"))
        assertFalse(trustedYoutubeLoginUrl("https://accounts.google.com:444/"))
    }

    @Test fun onlyYoutubeSessionCookiesAreSerialized() {
        assertNull(youtubeSession("VISITOR_INFO1_LIVE=visitor; LOGIN_INFO=login"))
        val cookies = requireNotNull(youtubeSession("LOGIN_INFO=login; __Secure-3PAPISID=account; VISITOR_INFO1_LIVE=visitor"))
        assertTrue(cookies.contains(".youtube.com\tTRUE\t/\tTRUE\t0\tLOGIN_INFO\tlogin"))
        assertTrue(cookies.contains("__Secure-3PAPISID\taccount"))
        assertFalse(cookies.contains("VISITOR_INFO1_LIVE"))
    }
}
