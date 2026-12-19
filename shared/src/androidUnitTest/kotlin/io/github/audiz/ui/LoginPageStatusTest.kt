package io.github.audiz.ui

import android.webkit.WebViewClient
import kotlin.test.*

class LoginPageStatusTest {
    private val page = LoginPageStatus(WebLoginTarget.DEEZER).apply { started() }

    @Test fun finishCannotTurnFailedNavigationIntoSuccess() {
        page.failed("HTTP 403", keepPage = true)
        assertFalse(page.unavailable)
        page.finished()
        page.checked(page.document, true, true, true)
        assertEquals("HTTP 403", page.warning)
        assertFalse(page.loading)
        page.started()
        assertTrue(page.loading)
        assertNull(page.warning)
    }

    @Test fun disconnectedBrowserCannotCoverTheRetryActionOrComeBackFromALateCallback() {
        page.failed("Нет сети")
        page.finished()
        page.started()
        assertTrue(page.unavailable)
        assertEquals("Нет сети", page.warning)
    }

    @Test fun ignoredAssetsAndRedirectsNeverOverwriteTheNextLoginPage() {
        page.assetFailed("statistics.example.com", "/visitor.js", "HTTP 403")
        page.assetFailed("cdn-assets.dzcdn.net", "/cover.png", "HTTP 404")
        page.scriptError("notdzcdn.net")
        page.finished()
        page.checked(page.document, true, false, true)
        assertNull(page.warning)
        val old = page.document
        page.started()
        page.checked(old, false, false, true)
        assertNull(page.warning)
    }

    @Test fun scriptParsingFailureWithVisibleSpinnerIsNotMistakenForSuccess() {
        page.scriptError("cdn-assets.dzcdn.net")
        page.finished()
        page.checked(page.document, true, false, false)
        assertContains(page.warning.orEmpty(), "WebView")
        page.checked(page.document, true, true, true)
        assertNull(page.warning)
    }

    @Test fun brokenMobileCdnShowsOnlyKnownDomainWhenTheFormIsMissing() {
        val sound = LoginPageStatus(WebLoginTarget.SOUNDCLOUD).apply { started() }
        sound.assetFailed("m.sndcdn.com", "/private/abc.js", "HTTP 503")
        sound.checked(sound.document, true, true, false)
        assertNull(sound.warning)
        sound.checked(sound.document, false, false, true)
        assertContains(sound.warning.orEmpty(), "sndcdn.com")
        assertFalse(sound.warning.orEmpty().contains("private"))
        sound.started()
        sound.finished()
        sound.checked(sound.document, true, false, true)
        assertNull(sound.warning)
    }

    @Test fun emptyPageGetsTimeToRenderAndCanRecover() {
        page.finished()
        page.checked(page.document, false, false, false)
        assertNull(page.warning)
        page.checked(page.document, false, false, true)
        assertContains(page.warning.orEmpty(), "пустая")
        page.checked(page.document, true, true, true)
        assertNull(page.warning)
    }

    @Test fun rendererDeathIsNotADnsFailureOrAnEmptyDocument() {
        assertContains(loginNetworkError(WebViewClient.ERROR_HOST_LOOKUP), "DNS")
        assertContains(loginNetworkError(WebViewClient.ERROR_FAILED_SSL_HANDSHAKE), "защищённого")
        page.rendererExited()
        page.checked(page.document, false, false, true)
        assertTrue(page.unavailable)
        assertContains(page.warning.orEmpty(), "браузер")
    }
}
