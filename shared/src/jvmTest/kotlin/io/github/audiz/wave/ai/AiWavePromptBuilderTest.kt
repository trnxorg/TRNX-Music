package io.github.audiz.wave.ai

import io.github.audiz.likes.LikedTrackEntry
import io.github.audiz.player.TrackPlayStatEntry
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class AiWavePromptBuilderTest {

    @Test
    fun extractsJsonFromFencedAndNoisyResponses() {
        val raw = """
            DO NOT CALL ANY TOOLS.
            <think>choosing tracks</think>
            ```json
            {"title":"Ночной драйв","seedTracks":["Neon Nox — Into the Storm"]}
            ```
            Done!
        """.trimIndent()
        val extracted = AiWavePromptBuilder.extractJsonObject(raw)
        assertNotNull(extracted)
        assertEquals("""{"title":"Ночной драйв","seedTracks":["Neon Nox — Into the Storm"]}""", extracted)
    }

    @Test
    fun extractJsonHandlesNestedBracesAndReturnsNullOnGarbage() {
        val nested = """Prefix {"a":{"b":"val}ue"},"c":[1,2]} suffix"""
        assertEquals("""{"a":{"b":"val}ue"},"c":[1,2]}""", AiWavePromptBuilder.extractJsonObject(nested))
        assertNull(AiWavePromptBuilder.extractJsonObject("no braces here"))
    }

    @Test
    fun tasteDigestUsesAmpersandAndEmDashForCollaborations() {
        val likes = listOf(
            LikedTrackEntry(
                key = "k1",
                artist = "Neon Nox, Shades of Thunder",
                title = "Into the Storm",
                genre = "electronics",
                year = 2022,
                likedAt = 1000L,
            ),
        )
        val stats = listOf(
            TrackPlayStatEntry(
                key = "k2",
                trackId = "yt:abc",
                artist = "Roxette",
                title = "Listen To Your Heart",
                skipCount = 3,
                completedCount = 0,
            ),
        )
        val digest = AiWavePromptBuilder.buildTasteDigest(likes, stats)
        assertTrue(digest.contains("Neon Nox & Shades of Thunder — Into the Storm"))
        assertFalse(digest.contains("Neon Nox, Shades of Thunder - Into the Storm"))
        assertTrue(digest.contains("Often skipped: Roxette — Listen To Your Heart"))
    }
}
