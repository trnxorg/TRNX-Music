package io.github.audiz.wave.ai

import io.github.audiz.player.PlaybackHistoryEntry
import kotlin.test.Test
import kotlin.test.assertEquals

class AiWaveHistoryResolverTest {

    @Test
    fun filtersByLocalDateHourAndMeaningfulListens() {
        // 2026-12-15 09:00 UTC == 2026-12-15 14:00 at UTC+5
        val dec15At14Local = 1_797_325_200_000L
        val utcPlus5 = 5 * 3_600_000L

        val entries = listOf(
            PlaybackHistoryEntry(
                key = "k1",
                trackId = "yt:1",
                artist = "Epica",
                title = "Storm the Sorrow",
                durationMs = 250_000L,
                listenedMs = 250_000L,
                completed = true,
                playedAt = dec15At14Local,
            ),
            PlaybackHistoryEntry(
                key = "k2",
                trackId = "yt:2",
                artist = "SkippedBand",
                title = "Early Skip",
                durationMs = 200_000L,
                listenedMs = 5_000L,
                completed = false,
                playedAt = dec15At14Local + 60_000L,
            ),
            PlaybackHistoryEntry(
                key = "k3",
                trackId = "yt:3",
                artist = "NightBand",
                title = "Late Night",
                durationMs = 200_000L,
                listenedMs = 200_000L,
                completed = true,
                playedAt = dec15At14Local + 9 * 3_600_000L, // 23:00 local -> outside 12..17
            ),
        )

        val resolved = AiWaveHistoryResolver.resolveWindow(
            entries = entries,
            window = AiHistoryWindow(startDate = "2026-12-15", endDate = "2026-12-15", hourStart = 12, hourEnd = 17),
            tzOffsetMs = utcPlus5,
            limit = 5,
        )
        assertEquals(1, resolved.size)
        assertEquals("yt:1", resolved.first().id)
        assertEquals("Epica", resolved.first().artists.first().name)
    }
}
