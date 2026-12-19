package io.github.audiz.wave.ai

import io.github.audiz.ai.*
import io.github.audiz.models.FullArtistInfo
import io.github.audiz.models.FullTrackInfo
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlin.test.*

class AiWaveCoordinatorTest {
    private val provider = AiProviderConfig.fromPreset("local", AiProviderPreset.GROQ, apiKey = "test")
    private var settings = AiWaveSettings(providers = listOf(provider))
    private var matches = true
    private var calls = 0
    private var tasteReads = 0
    private var searches = 0
    private var afterRequest: () -> Unit = {}
    private val track = FullTrackInfo(
        id = "ytm:0123456789a", title = "Get Lucky",
        artists = listOf(FullArtistInfo(id = 1L, name = "Daft Punk")), durationMs = 248000L,
    )
    private val client = object : LlmClient {
        override suspend fun complete(provider: AiProviderConfig, request: LlmCompletionRequest): LlmCallResult {
            calls++
            afterRequest()
            return LlmCallResult.Success(LlmCompletionResponse(
                content = """{"title":"Disco","seedTracks":["Daft Punk — Get Lucky"]}""",
                providerId = provider.id, providerLabel = provider.label, model = provider.model,
                promptTokens = 50, completionTokens = 20, latencyMs = 45,
            ))
        }

        override suspend fun testConnection(provider: AiProviderConfig): AiProviderTestResult = error("Unexpected test")
    }
    private val coordinator = AiWaveCoordinator(
        router = LlmFallbackRouter(client, getSettings = { settings }, nowMs = { 100000L }),
        getSettings = { settings },
        getLikes = { tasteReads++; emptyList() }, getHistory = { emptyList() }, getStats = { emptyList() },
        searchYoutube = { _, _ -> searches++; if (matches) listOf(track) else emptyList() }, searchYandex = { error("Disabled") },
        isYouTubeEnabled = { true }, hasYandexAccessToken = { false },
        getMusicStoragePath = { "" }, readTextFile = { null }, writeTextFileAtomic = { _, _ -> false },
        io = Dispatchers.Unconfined, nowMs = { 100000L }, tzOffsetMs = { 0L },
    )

    @Test
    fun savedProviderIsNotConsentToSendListeningHistory() = runBlocking {
        assertFalse(settings.enabled)
        assertFalse(settings.enableBatchSanitizer)
        assertFalse(settings.enableSkipRecovery)
        assertFalse(settings.enableDailyWaves)
        assertNull(coordinator.guidance(null, emptyList()))
        assertTrue(coordinator.planWaveFromPrompt("Disco").isFailure)
        coordinator.loadDailyWaves(forceRefresh = true)
        assertEquals(0, calls + searches + tasteReads)
    }

    @Test
    fun promptResolvesSeedsWithoutEnablingBackgroundFeatures() = runBlocking {
        settings = settings.copy(enabled = true)
        coordinator.loadDailyWaves()
        assertTrue(coordinator.buildDailyCardSession(AiDailyWaveCard()).isFailure)
        assertNull(coordinator.guidance(null, emptyList()))
        assertFalse(coordinator.isSkipRecoveryReady())
        val result = coordinator.planWaveFromPrompt("Disco").getOrThrow()
        assertEquals(listOf(track), assertNotNull(coordinator.guidance(result, emptyList())).resolvedSeeds)
        assertEquals(1, calls)
        assertEquals(1, searches)
        assertFalse(coordinator.isPlanningWave)
    }

    @Test
    fun planWithoutPlayableSeedsDoesNotStartUnrelatedRadio() = runBlocking {
        settings = settings.copy(enabled = true)
        matches = false
        assertTrue(coordinator.planWaveFromPrompt("Disco").isFailure)
        assertFalse(coordinator.isPlanningWave)
    }

    @Test
    fun switchingOffWhileWaitingDiscardsTheAnswerBeforeSearch() = runBlocking {
        settings = settings.copy(enabled = true)
        afterRequest = { settings = settings.copy(enabled = false) }
        assertTrue(coordinator.planWaveFromPrompt("Disco").isFailure)
        assertEquals(1, calls)
        assertEquals(0, searches)
        assertFalse(coordinator.isPlanningWave)
    }
}
