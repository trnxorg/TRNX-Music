package io.github.audiz.wave.ai

import io.github.audiz.likes.LikedTrackEntry
import io.github.audiz.models.FullArtistInfo
import io.github.audiz.models.FullTrackInfo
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

    @Test
    fun batchSanitizerPromptSplitsTrashFilterAndTargetVibeModes() {
        val timeline = listOf(
            AiTimelineEntry("yt:1", "Nightwish", "Nemo", AiTimelineVerdict.SKIP),
        )
        val candidates = listOf(
            FullTrackInfo(id = "yt:a", title = "The Look", artists = listOf(FullArtistInfo(0L, "Roxette"))),
            FullTrackInfo(id = "yt:b", title = "Naruto Rap (Slowed + Reverb)", artists = listOf(FullArtistInfo(0L, "AnimeTrap"))),
        )

        val (exploreSys, exploreUsr) = AiWavePromptBuilder.buildBatchSanitizerPrompts(
            timeline = timeline,
            candidates = candidates,
            vibeNote = null,
            userPrompt = null,
        )
        assertTrue(exploreSys.contains("NEVER drop real studio songs"))
        assertTrue(exploreSys.contains("\"pick\":[]"))
        assertFalse(exploreUsr.contains("CURRENT SESSION CONTEXT"))

        val (aiSys, aiUsr) = AiWavePromptBuilder.buildBatchSanitizerPrompts(
            timeline = timeline,
            candidates = candidates,
            vibeNote = "nostalgic 90s pop rock",
            userPrompt = "Поп-рок 90-х для дороги",
        )
        assertTrue(aiSys.contains("NEVER pick more than 2 tracks by the same artist"))
        assertTrue(aiUsr.contains("TARGET USER PROMPT: Поп-рок 90-х для дороги"))
        assertTrue(aiUsr.contains("CURRENT SESSION CONTEXT"))
    }

    @Test
    fun skipRecoveryForTargetedPromptOmitsTasteDigestAndForbidsClusterSwitch() {
        val digest = "USER TASTE DIGEST (100 likes): Top artists: Timecop1983(20), Dynatron(15)"
        val timeline = listOf(
            AiTimelineEntry("yt:1", "Gregorian", "One of Us", AiTimelineVerdict.DONE),
            AiTimelineEntry("yt:2", "Stratovarius", "Forever", AiTimelineVerdict.SKIP),
        )

        val (sysPrompt, usrPrompt) = AiWavePromptBuilder.buildSkipRecoveryPrompts(
            tasteDigest = digest,
            timeline = timeline,
            activePrompt = "Григориан",
            avoidArtists = setOf("stratovarius"),
        )
        assertTrue(sysPrompt.contains("CLEAN_CURRENT_CLUSTER"))
        assertFalse(sysPrompt.contains("SWITCH_CLUSTER"))
        assertTrue(usrPrompt.contains("ACTIVE WAVE REQUEST: Григориан"))
        assertFalse(usrPrompt.contains("Timecop1983"))
        assertFalse(usrPrompt.contains("USER TASTE DIGEST"))
    }
}
