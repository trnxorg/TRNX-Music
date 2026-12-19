package io.github.audiz.search

import io.github.audiz.soundcloud.CloudMix
import io.github.audiz.soundcloud.CloudMixKind
import io.github.audiz.soundcloud.SoundCloud
import io.github.audiz.soundcloud.SoundCloudClient
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.yield
import java.lang.reflect.Proxy
import kotlin.test.*

class CloudMixPickerTest {
    @Test
    fun rejectedAccountKeepsTheMenuOpenAndDismissCancelsTheNextLoad() = runBlocking {
        var active = true
        val original = SoundCloud.client
        val type = SoundCloudClient::class.java
        try {
            SoundCloud.client = Proxy.newProxyInstance(type.classLoader, arrayOf(type)) { _, method, _ ->
                when (method.name) {
                    "hasSession" -> active
                    "mixes" -> {
                        active = false
                        error("expired")
                    }
                    else -> error(method.name)
                }
            } as SoundCloudClient
            val rec = HomeRecommendations(this, { error("YouTube") }, { error("Deezer") },
                { fail(it) }, { _, _, _ -> fail("Unexpected playback") })
            rec.load(HomeMix.CLOUD, preview = false, choose = true)
            assertNotNull(rec.picker)
            assertEquals(HomeMix.CLOUD, rec.loading)
            yield()
            assertNull(rec.loading)
            assertTrue(rec.picker?.error?.contains("вход") == true)
            active = true
            rec.load(HomeMix.CLOUD, preview = false, choose = true)
            rec.cancel()
            yield()
            assertNull(rec.picker)
            assertTrue(active)
        } finally {
            SoundCloud.client = original
        }
    }

    @Test
    fun anEmptyDiscoverHasAnExplanationAndNoBrokenPlayButton() {
        val menu = cloudMixPicker(emptyList(), preview = false, selected = null)
        assertNotNull(menu.error)
        assertFalse(menu.showDefault)
    }

    @Test
    fun anAccountWithoutRelatedTracksCanStillPickItsMixes() {
        val weekly = CloudMix("weekly", "Weekly Wave", CloudMixKind.PERSONAL)
        val menu = cloudMixPicker(listOf(weekly), preview = true, selected = weekly.urn)
        assertFalse(menu.showDefault)
        assertNull(menu.error)
        assertEquals(menu.selected, menu.items.single().id)
        assertTrue(menu.preview)
        val seed = CloudMix("seed", "In the End", CloudMixKind.RELATED)
        assertTrue(cloudMixPicker(listOf(seed, weekly), false, null).showDefault)
    }
}
