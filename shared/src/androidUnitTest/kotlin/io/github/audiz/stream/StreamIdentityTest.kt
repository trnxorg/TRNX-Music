package io.github.audiz.stream

import io.github.audiz.fckcensor.YtmFallback
import io.github.audiz.models.TrackStreamMeta
import io.github.audiz.player.streamLabel
import io.github.audiz.api.MediaRangeException
import kotlinx.coroutines.runBlocking
import kotlin.test.assertFailsWith
import kotlin.test.Test
import java.io.IOException
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class StreamIdentityTest {
    private val meta = TrackStreamMeta("https://example.invalid", byteArrayOf(1), "flac", 850, 4096)

    @Test fun expiredUrlContinuesFromSameOffsetOnlyForSameLayout() = runBlocking {
        val fresh = meta.copy(directUrl = "new")
        val session = StreamRenewal()
        val events = mutableListOf<String>()
        val result = session.read(meta, youtube = true,
            fetch = {
                events.add(it.directUrl)
                if (it == meta) throw MediaRangeException(403, 2000, 2001)
                byteArrayOf(1, 2)
            },
            renew = { fresh }, onRenewed = { events.add("changed") })
        assertEquals(listOf(meta.directUrl, "new", "changed"), events)
        assertEquals(2, result.size)
    }

    @Test fun anotherRefusalDiscardsTheFreshUrlAndStopsReopening() = runBlocking {
        val session = StreamRenewal()
        val rejected = mutableListOf<String>()
        val fresh = meta.copy(directUrl = "fresh")
        var requests = 0
        repeat(3) {
            assertFailsWith<Exception> {
                session.read(meta, youtube = true,
                    fetch = { requests++; throw MediaRangeException(403, 0, 1) },
                    renew = { fresh }, onRenewed = { error("must verify first") },
                    onRejectedRenewal = { rejected.add(it.directUrl) })
            }
        }
        assertEquals(2, requests)
        assertEquals(listOf("fresh"), rejected)
    }

    @Test fun changedLayoutStopsMedia3ReopensFromRefreshingForever() = runBlocking {
        for (invalid in listOf(meta, meta.copy(codec = "m4a", directUrl = "new"))) {
            var requests = 0
            val session = StreamRenewal()
            repeat(3) {
                assertFailsWith<IOException> {
                    session.read(meta, true, { throw MediaRangeException(403, 0, 1) },
                        { requests++; invalid }, { error("wrong audio") })
                }
            }
            assertEquals(1, requests)
        }
    }

    @Test fun renewedLinkCannotSpliceAnotherRecordingIntoTheStream() {
        val fresh = meta.copy(directUrl = "https://example.invalid/new", aesKey = byteArrayOf(1))
        assertTrue(meta.sameAudioLayout(fresh))
        assertFalse(meta.sameAudioLayout(fresh.copy(totalSizeBytes = 8192)))
        assertFalse(meta.sameAudioLayout(fresh.copy(aesKey = byteArrayOf(2))))
        assertFalse(meta.sameAudioLayout(fresh.copy(sourceId = "video")))
        assertFalse(meta.sameAudioLayout(fresh.copy(codec = "opus")))
        assertFalse(meta.sameAudioLayout(fresh.copy(encrypted = false)))
    }

    @Test fun labelFollowsTheActualStreamAfterManualSelection() {
        assertEquals("Яндекс", streamLabel(meta))
        assertEquals("Deezer", streamLabel(meta.copy(sourceId = YtmFallback.DZ_FULL_SOURCE_ID)))
        assertEquals("YouTube Music", streamLabel(meta.copy(sourceId = YtmFallback.YTM_DIRECT_SOURCE_ID)))
        assertEquals("YouTube", streamLabel(meta.copy(sourceId = "video")))
        assertEquals("YM Liberty", streamLabel(meta.copy(sourceId = "ym-liberty:123")))
        assertEquals("FckCensor", streamLabel(meta.copy(sourceId = "fck:123")))
    }
}
