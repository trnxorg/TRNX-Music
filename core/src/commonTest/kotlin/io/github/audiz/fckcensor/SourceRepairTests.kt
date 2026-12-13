package io.github.audiz.fckcensor

import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import io.github.audiz.api.ApiSessionContext
import io.github.audiz.api.MediaStreamClient
import io.github.audiz.api.validateMediaRangeResponse
import io.github.audiz.api.readRangeFromFullBody
import io.github.audiz.api.isCdnHttp403
import io.github.audiz.api.retryWithFreshExternalUrlOn403
import io.github.audiz.models.TrackStreamMeta
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import io.ktor.utils.io.ByteReadChannel
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class SourceRepairTests {
    private val json = Json { ignoreUnknownKeys = true }

    @Test
    fun playerDropsKnown403AndroidVrAndIncludesDirectAacClient() {
        val clients = YtmCatalog.playerClientNames
        assertFalse("ANDROID_VR" in clients)
        assertTrue("VISIONOS" in clients)
        assertTrue("IOS_PRODUCER" in clients)
        assertTrue("TV_SAMSUNG" in clients)
        assertTrue("WEB_EMBEDDED" in clients)
        assertTrue(clients.indexOf("IOS_PRODUCER") < clients.indexOf("WEB_REMIX"))
    }

    @Test
    fun sabrOnlyResponseIsNotReportedAsGenericOkStatus() {
        assertEquals(
            "есть только SABR без прямых CDN URL",
            YtmCatalog.playerNoStreamsReason(status = "OK", reason = null, sabrOnly = true),
        )
        assertEquals(
            "Выполните вход",
            YtmCatalog.playerNoStreamsReason(status = "LOGIN_REQUIRED", reason = "Выполните вход", sabrOnly = false),
        )
    }

    @Test
    fun playerProbeRejectsTinyOrNonAudioResponseBeforeMediaPlayer() {
        val html = "<html><body>Sign in to confirm</body></html>".encodeToByteArray()
        assertTrue(audioProbeError(html, html.size, 11_354L).orEmpty().contains("не аудио"))

        val webm = byteArrayOf(0x1A, 0x45, 0xDF.toByte(), 0xA3.toByte()) + ByteArray(60)
        assertTrue(audioProbeError(webm, webm.size, 11_354L).orEmpty().contains("11354"))
        assertNull(audioProbeError(webm, webm.size, 3_500_000L))

        val mp4 = ByteArray(64)
        "ftyp".encodeToByteArray().copyInto(mp4, destinationOffset = 4)
        assertNull(audioProbeError(mp4, mp4.size, 3_500_000L))
    }

    @Test
    fun playerReadsBothProgressiveAndAdaptiveFormats() {
        val root = json.parseToJsonElement(
            """{"streamingData":{"formats":[{"itag":18}],"adaptiveFormats":[{"itag":140}]}}""",
        ).jsonObject
        val formats = YtmCatalog.playerFormats(root)
        assertEquals(2, formats.size)
        assertEquals(18, formats[0].jsonObject["itag"]?.jsonPrimitive?.content?.toInt())
        assertEquals(140, formats[1].jsonObject["itag"]?.jsonPrimitive?.content?.toInt())
        assertTrue(YtmCatalog.formatHasAudio("video/mp4; codecs=\"avc1.42001E, mp4a.40.2\""))
        assertFalse(YtmCatalog.formatHasAudio("video/mp4; codecs=\"avc1.4d401f\""))
        assertTrue(YtmCatalog.formatHasAudio("audio/mp4; codecs=\"mp4a.40.2\""))
    }

    @Test
    fun invidiousRefreshReadsPairShapeAndKeepsOnlyAvailableApiInstances() {
        val body = """
            [
              ["api.example",{"type":"https","uri":"https://api.example","api":true,"monitor":{"down":false}}],
              ["disabled.example",{"type":"https","uri":"https://disabled.example","api":false,"monitor":{"down":false}}],
              ["down.example",{"type":"https","uri":"https://down.example","api":true,"monitor":{"down":true}}],
              ["api.example",{"type":"https","uri":"https://api.example","api":true,"monitor":{"down":false}}]
            ]
        """.trimIndent()
        assertEquals(listOf("https://api.example"), UncensorSources.invidiousApiHosts(body))
    }

    @Test
    fun instancePoolRotatesInsteadOfRepeatingTheSameFirstThreeHosts() {
        val hosts = (1..7).map { "https://host$it.example" }
        val pool = UncensorSources.InstancePool(hosts)

        assertEquals(hosts.take(3), pool.nextHosts(3))
        assertEquals(hosts.drop(3).take(3), pool.nextHosts(3))
        assertEquals(listOf(hosts[6], hosts[0], hosts[1]), pool.nextHosts(3))
    }

    @Test
    fun ytmFindsFullSongsPlaylistInCarouselWatchEndpoint() {
        val root = json.parseToJsonElement(
            """
            {"musicCarouselShelfRenderer":{
              "title":{"simpleText":"Songs"},
              "moreContentButton":{"buttonRenderer":{"navigationEndpoint":{
                "watchEndpoint":{"playlistId":"VLPL-full-songs"}
              }}}
            }}
            """.trimIndent(),
        )
        assertEquals("VLPL-full-songs", YtmCatalog.findSongsShelfBrowseId(root))
    }

    @Test
    fun ytmFindsContinuationAndParsesDuration() {
        val root = json.parseToJsonElement(
            """{"continuations":[{"nextContinuationData":{"continuation":"next-page-token"}}]}""",
        )
        assertEquals("next-page-token", YtmCatalog.findContinuationToken(root))
        assertEquals(3723L, YtmCatalog.parseDuration("1:02:03"))
    }

    @Test
    fun deezerErrorsAcceptArraysObjectsAndEmptyErrors() {
        val empty = json.parseToJsonElement("""{"error":[]}""").jsonObject
        val objectError = json.parseToJsonElement(
            """{"error":{"GATEWAY_ERROR":"bad token"}}""",
        ).jsonObject
        assertNull(DeezerGateway.gatewayError(empty))
        assertTrue(DeezerGateway.gatewayError(objectError)?.contains("bad token") == true)
    }

    @Test
    fun torrent1337ParserSupportsMultilineHtmlAndActualMirror() {
        val html = """
            <td class="coll-1 name">
              <a href="/sub/20/"><span>MP3</span></a>
              <a href="/torrent/123/Album/">Artist — Album [FLAC]</a>
              <td class="coll-2 seeds">42</td>
              <td class="coll-3 size">700.0 MB</td>
            </td>
        """.trimIndent()
        val rows = TorrentSearch.parse1337xList(html, "https://x1337x.ws/")
        assertEquals(1, rows.size)
        assertEquals("https://x1337x.ws/torrent/123/Album/", rows.single().second)
        assertEquals(42, rows.single().first.seeds)
        assertEquals(700L * 1024L * 1024L, rows.single().first.sizeBytes)
    }

    @Test
    fun torrentMagnetContainsTrackersButKeepsCustomOnes() {
        val magnet = TorrentRegistry.magnetOf("0123456789abcdef0123456789abcdef01234567", "Track")
        assertTrue("tr=udp%3A%2F%2Ftracker.opentrackr.org" in magnet)
        val custom = "magnet:?xt=urn:btih:0123456789abcdef0123456789abcdef01234567&tr=udp%3A%2F%2Fcustom"
        val merged = TorrentRegistry.withTrackers(custom)
        assertTrue(merged.startsWith(custom))
        assertTrue("tr=udp%3A%2F%2Ftracker.opentrackr.org" in merged)
        assertEquals(merged, TorrentRegistry.withTrackers(merged))
        assertEquals(1, Regex("tr=udp%3A%2F%2Fcustom(?:&|$)").findAll(merged).count())
    }

    @Test
    fun censorAudioPrefersJsDelivrBeforeRawGithub() {
        val raw = "https://raw.githubusercontent.com/Hazzz895/FckCensorData/refs/heads/main/tracks/123.mp3"
        val candidates = FckCensorSpoofer.mirrorCandidates(raw)
        assertEquals("https://cdn.jsdelivr.net/gh/Hazzz895/FckCensorData@main/tracks/123.mp3", candidates.first())
        assertEquals(raw, candidates.last())
    }

    @Test
    fun unCensoredTracksHasVerifiedCommitFallbackBeforeRawGithub() {
        val raw = "https://raw.githubusercontent.com/Mag1c3R/Yandex-Music-UnCensored-Tracks/refs/heads/main/tracks/56920151.mp3"
        val candidates = FckCensorSpoofer.mirrorCandidates(raw)
        assertEquals(
            "https://cdn.jsdelivr.net/gh/Mag1c3R/Yandex-Music-UnCensored-Tracks@main/tracks/56920151.mp3",
            candidates[0],
        )
        assertEquals(
            "https://cdn.jsdelivr.net/gh/Mag1c3R/Yandex-Music-UnCensored-Tracks@360827961c521cb45792cbbfc04553eb062483cd/tracks/56920151.mp3",
            candidates[1],
        )
        assertEquals(raw, candidates.last())
    }

    @Test
    fun allConfirmedAudioCatalogsLoadIndependentlyAndCurrentFcensorWins() = runBlocking {
        fun catalog(url: String, vararg ids: Long): ByteArray {
            val idsJson = ids.joinToString(",")
            return """{"sources":[{"tracksStorages":[{"urlTemplate":"$url","trackIds":[$idsJson]}]}]}"""
                .encodeToByteArray()
        }
        FckCensorStore.init(
            getBytes = { url ->
                when {
                    "Hazzz895/FckCensorData" in url -> catalog(
                        "https://raw.githubusercontent.com/Hazzz895/FckCensorData/refs/heads/main/tracks/%%",
                        107845496, 900000000000001,
                    )
                    "S4YN3X/FkCensorData" in url -> catalog(
                        "https://raw.githubusercontent.com/S4YN3X/FkCensorData/refs/heads/main/tracks/%%",
                        900000000000002,
                    )
                    "Mag1c3R/Yandex-Music-UnCensored-Data" in url -> catalog(
                        "https://raw.githubusercontent.com/Mag1c3R/Yandex-Music-UnCensored-Tracks/refs/heads/main/tracks/%%.mp3",
                        900000000000003,
                    )
                    "seuyh/FckCensorDataAdditional" in url -> catalog(
                        "https://raw.githubusercontent.com/seuyh/FckCensorDataAdditional/refs/heads/main/tracks/%%",
                        900000000000004,
                    )
                    "fcensor-data/FkCensorData" in url -> catalog(
                        "https://raw.githubusercontent.com/fcensor-data/FkCensorData_19/refs/heads/main/tracks/%%",
                        107845496,
                    )
                    else -> error("Unexpected test URL: $url")
                }
            },
            cache = null,
        )

        assertTrue(FckCensorStore.refreshNow())
        val replacements = FckCensorStore.snapshot.audioReplacements
        assertEquals(5, replacements.size)
        assertEquals(
            "https://raw.githubusercontent.com/fcensor-data/FkCensorData_19/refs/heads/main/tracks/107845496",
            replacements[107845496]?.url,
        )
        assertTrue(replacements.keys.containsAll(setOf(900000000000001, 900000000000002, 900000000000003, 900000000000004)))
    }

    @Test
    fun partialCatalogFailureKeepsLastGoodGroupsAndPriorityAfterRestart() = runBlocking {
        var persisted: ByteArray? = null
        var unavailableRepos = emptySet<String>()
        val idsByRepo = mapOf(
            "Hazzz895/FckCensorData" to 910000000000001L,
            "S4YN3X/FkCensorData" to 910000000000002L,
            "Mag1c3R/Yandex-Music-UnCensored-Data" to 910000000000003L,
            "seuyh/FckCensorDataAdditional" to 910000000000004L,
            "fcensor-data/FkCensorData" to 107845496L,
        )
        fun catalog(repo: String): ByteArray {
            val id = idsByRepo.getValue(repo)
            return """{"sources":[{"tracksStorages":[{"urlTemplate":"https://$repo.test/%%","trackIds":[$id]}]}]}"""
                .encodeToByteArray()
        }
        val fetch: suspend (String) -> ByteArray = { url ->
            val repo = idsByRepo.keys.firstOrNull { it in url } ?: error("Unexpected test URL: $url")
            if (repo in unavailableRepos) error("temporary network failure")
            catalog(repo)
        }
        val cache = object : FckCensorStore.FckCensorCache {
            override suspend fun read(): ByteArray? = persisted
            override suspend fun write(bytes: ByteArray) { persisted = bytes }
        }

        FckCensorStore.resetForTests()
        FckCensorStore.init(fetch, cache)
        assertTrue(FckCensorStore.refreshNow())
        assertEquals(5, FckCensorStore.snapshot.audioReplacements.size)
        assertTrue("fcensor-data/FkCensorData: 1 ист., 1 аудио-ID" in FckCensorStore.lastCatalogReport)

        unavailableRepos = setOf("fcensor-data/FkCensorData", "seuyh/FckCensorDataAdditional")
        assertTrue(FckCensorStore.refreshNow())
        assertEquals(idsByRepo.values.toSet(), FckCensorStore.snapshot.audioReplacements.keys)
        assertEquals(
            "https://fcensor-data/FkCensorData.test/107845496",
            FckCensorStore.snapshot.audioReplacements[107845496L]?.url,
        )

        // Имитация перезапуска: сеть части репозиториев всё ещё недоступна,
        // но полный последний удачный набор восстанавливается из кэша.
        FckCensorStore.resetForTests()
        FckCensorStore.init(fetch, cache)
        assertTrue(FckCensorStore.refreshNow())
        assertEquals(idsByRepo.values.toSet(), FckCensorStore.snapshot.audioReplacements.keys)
        assertTrue(persisted!!.decodeToString().contains("groups"))
    }

    @Test
    fun legacyMergedCacheIsNotShrunkDuringSplitCacheMigration() = runBlocking {
        val legacy = FckCensorRemoteList(
            sources = listOf(
                FckCensorSource(
                    tracksStorages = listOf(
                        FckCensorTracksStorage(
                            urlTemplate = "https://legacy.test/%%",
                            trackIds = listOf(FckStorageTrack(920000000000001L)),
                        ),
                    ),
                ),
            ),
        )
        var persisted = Json.encodeToString(FckCensorRemoteList.serializer(), legacy).encodeToByteArray()
        val cache = object : FckCensorStore.FckCensorCache {
            override suspend fun read(): ByteArray? = persisted
            override suspend fun write(bytes: ByteArray) { persisted = bytes }
        }
        FckCensorStore.resetForTests()
        FckCensorStore.init(
            getBytes = { url ->
                if ("fcensor-data/FkCensorData" in url) error("temporary failure")
                val id = 920000000001000L + url.hashCode().toLong().let { if (it < 0) -it else it } % 1000
                """{"sources":[{"tracksStorages":[{"urlTemplate":"https://fresh.test/%%","trackIds":[$id]}]}]}"""
                    .encodeToByteArray()
            },
            cache = cache,
        )
        assertTrue(FckCensorStore.refreshNow())
        assertTrue(920000000000001L in FckCensorStore.snapshot.audioReplacements)
        assertTrue(persisted.decodeToString().contains("legacy"))
    }

    @Test
    fun storageEntriesCanBeSerializedForMergedCatalogCache() {
        val original = FckCensorRemoteList(
            sources = listOf(
                FckCensorSource(
                    tracksStorages = listOf(
                        FckCensorTracksStorage(
                            urlTemplate = "https://example.test/tracks/%%",
                            trackIds = listOf(FckStorageTrack(107845496, 257437)),
                            tracks = mapOf("42" to FckStorageReplacement("43", 123456)),
                        ),
                    ),
                ),
            ),
        )
        val encoded = Json.encodeToString(FckCensorRemoteList.serializer(), original)
        val decoded = Json.decodeFromString(FckCensorRemoteList.serializer(), encoded)
        val storage = decoded.sources.single().tracksStorages.single()
        assertEquals(FckStorageTrack(107845496, 257437), storage.trackIds.single())
        assertEquals(FckStorageReplacement("43", 123456), storage.tracks["42"])
    }

    @Test
    fun torrentFallbackQueryRemovesNoise() {
        assertEquals("Artist Title", TorrentSearch.simplifyQuery("Artist — Title (feat. Guest) [2024]"))
    }

    @Test
    fun knabenUsesCurrentSnakeCaseAudioSchema() {
        val body = json.parseToJsonElement(TorrentSearch.knabenRequestBody("Metox \"Биография\"")).jsonObject
        assertEquals("Metox \"Биография\"", body["query"]?.jsonPrimitive?.content)
        assertEquals("100%", body["search_type"]?.jsonPrimitive?.content)
        assertEquals("title", body["search_field"]?.jsonPrimitive?.content)
        assertEquals("1000000", body["categories"]?.toString()?.trim('[', ']'))
        assertEquals("0", body["from"]?.jsonPrimitive?.content)
        assertEquals("50", body["size"]?.jsonPrimitive?.content)
        assertEquals("seeders", body["order_by"]?.jsonPrimitive?.content)
        assertEquals("desc", body["order_direction"]?.jsonPrimitive?.content)
        assertNull(body["searchType"])
        assertNull(body["to"])
    }

    @Test
    fun knabenParsesActualHitsShape() {
        val results = TorrentSearch.parseKnabenJson(
            """{"hits":[{"title":"Metox — Биография [FLAC]","hash":"0123456789ABCDEF0123456789ABCDEF01234567","seeders":17,"bytes":123456789,"categoryId":[1000000,1002000]}]}""",
        )
        assertEquals(1, results.size)
        assertEquals("0123456789abcdef0123456789abcdef01234567", results.single().infoHash)
        assertEquals(17, results.single().seeds)
        assertEquals(123456789L, results.single().sizeBytes)
    }

    @Test
    fun torrentHttpErrorKeepsShortServerReason() {
        val status = TorrentSearch.httpErrorSummary(
            422,
            "  {\"error\":{\"categories\":[\"Invalid category\"]}}  ",
        )
        assertTrue(status.startsWith("HTTP 422"))
        assertTrue("Invalid category" in status)
    }

    @Test
    fun ruTrackerUsesPostBodyWithWindows1251Query() {
        assertEquals("nm=%CA%F0%EE%E2%EE%F1%F2%EE%EA", TorrentSearch.ruTrackerSearchBody("Кровосток"))
        assertEquals("nm=Metox+%C1%E8%EE%E3%F0%E0%F4%E8%FF", TorrentSearch.ruTrackerSearchBody("Metox Биография"))
    }

    @Test
    fun torrentHttpErrorDoesNotExposeCloudflareCssOrPaidGatewayBody() {
        val cloudflare = TorrentSearch.httpErrorSummary(
            403,
            "<html><style>*{box-sizing:border-box;line-height:1.5}</style><title>Just a moment...</title>Cloudflare</html>",
        )
        assertEquals("HTTP 403 (Cloudflare)", cloudflare)
        assertFalse("box-sizing" in cloudflare)
        assertEquals("HTTP 402: шлюз требует оплату", TorrentSearch.httpErrorSummary(402, "{\"error\":\"Payment required\"}"))
    }

    @Test
    fun torrent1337ParserHandlesCellsEntitiesAndNestedTitleMarkup() {
        val html = """
            <table><tr>
              <td data-kind="audio" class="name coll-1">
                <a class="icon" href="/sub/20/"><i>MP3</i></a>
                <a title='Album' href='/torrent/987/Artist-Album/'><span>Artist &amp; &#x41;lbum</span> [FLAC]</a>
              </td>
              <td class="seeds coll-2"><span>1,024</span></td>
              <td class="coll-3 size">1.5 GiB<span>uploaded</span></td>
            </tr></table>
        """.trimIndent()
        val row = TorrentSearch.parse1337xList(html, "https://x1337x.eu").single()
        assertEquals("Artist & Album [FLAC]", row.first.title)
        assertEquals(1024, row.first.seeds)
        assertEquals(1536L * 1024L * 1024L, row.first.sizeBytes)
        assertEquals("https://x1337x.eu/torrent/987/Artist-Album/", row.second)
    }

    @Test
    fun torrent1337DistinguishesEmptyCatalogFromUnknownPage() {
        assertTrue(TorrentSearch.isEmpty1337xPage("<table class='table-list'></table>"))
        assertFalse(TorrentSearch.isEmpty1337xPage("<html><body>Unexpected challenge</body></html>"))
        assertFalse(TorrentSearch.isEmpty1337xPage("<table class='table-list'><a href='/torrent/1/x/'>X</a></table>"))
    }

    @Test
    fun deezerGatewayCookieCarriesArlAndSessionId() {
        assertEquals("arl=arl-value; sid=session-value", DeezerGateway.gatewayCookie("arl-value", " session-value "))
        assertEquals("arl=arl-value", DeezerGateway.gatewayCookie("arl-value", " "))
        assertEquals(
            "sid-value",
            DeezerGateway.sidFromSetCookie("arl=arl-value; Path=/, sid=sid-value; Path=/; HttpOnly"),
        )
    }

    @Test
    fun ytmCatalogTracksBecomeManualAlternatives() {
        val tracks = listOf(
            YtmCatalog.YtmTrack("video-1", "Биография", "Metox", null, 183L, null, null),
            YtmCatalog.YtmTrack("", "invalid", "Metox", null, 0L, null, null),
            YtmCatalog.YtmTrack("video-2", "", "Metox", null, 0L, null, null),
        )
        val candidates = UncensorSources.catalogCandidates(tracks)
        assertEquals(1, candidates.size)
        assertEquals("video-1", candidates.single().videoId)
        assertEquals("Metox", candidates.single().uploader)
        assertEquals(183L, candidates.single().durationSec)
    }

    @Test
    fun manualOverrideAliasesAreCanonicalAndServiceIdsStayIndependent() {
        val id = "991000000001"
        try {
            YtmFallback.setOverride("local:$id:777", "video-alias")
            assertEquals("video-alias", YtmFallback.getOverride(id))
            assertEquals("video-alias", YtmFallback.getOverride("local:$id"))
            assertEquals("video-alias", YtmFallback.getOverride("$id:999"))
            assertEquals(mapOf(id to "video-alias"), YtmFallback.overrideSnapshot().filterKeys { it == id })
            assertTrue(YtmFallback.scopeAffects(id, "local:$id:999"))

            YtmFallback.setOverride("dz:shared-test", "dz-video")
            assertNull(YtmFallback.getOverride("ytm:shared-test"))
            YtmFallback.setOverride("ytm:shared-test", "ytm-video")
            assertEquals("dz-video", YtmFallback.getOverride("dz:shared-test"))
            assertEquals("ytm-video", YtmFallback.getOverride("ytm:shared-test"))
        } finally {
            YtmFallback.setOverride(id, null)
            YtmFallback.setOverride("dz:shared-test", null)
            YtmFallback.setOverride("ytm:shared-test", null)
        }
    }

    @Test
    fun manualUncensorOverrideForbidsOriginalBypass() {
        val id = "991000000002"
        try {
            YtmFallback.setOverride(id, "video-pinned")
            YtmFallback.bypassOnce("local:$id:123")
            assertFalse(YtmFallback.hasPendingBypass(id))
        } finally {
            YtmFallback.setOverride(id, null)
        }
    }

    @Test
    fun overrideSnapshotRestoresSelectionAcrossAliases() {
        val id = "991000000003"
        try {
            YtmFallback.setOverride("local:$id:321", "video-persisted")
            val saved = YtmFallback.overrideSnapshot()
            YtmFallback.setOverride(id, null)
            assertNull(YtmFallback.getOverride(id))
            YtmFallback.loadOverrides(saved)
            assertEquals("video-persisted", YtmFallback.getOverride(id))
            assertEquals("video-persisted", YtmFallback.getOverride("local:$id:999"))
        } finally {
            YtmFallback.setOverride(id, null)
        }
    }

    @Test
    fun rollbackDropsOnlyCancelledExactSourceAndKeepsRegularOverrides() {
        val removedId = "991000000005"
        val preservedId = "991000000006"
        try {
            YtmFallback.loadOverrides(mapOf(
                removedId to "fckcensor-exact",
                preservedId to "regular-video",
            ))
            assertNull(YtmFallback.getOverride(removedId))
            assertEquals("regular-video", YtmFallback.getOverride(preservedId))
        } finally {
            YtmFallback.setOverride(removedId, null)
            YtmFallback.setOverride(preservedId, null)
        }
    }

    @Test
    fun failedForcedResolveKeepsManualOverride() = runBlocking {
        val id = "991000000004"
        try {
            YtmFallback.setOverride(id, "video-unavailable")
            val result = YtmFallback.resolveForcedSelection(
                trackId = id,
                videoId = "video-unavailable",
                fetchSize = { null },
                streamResolve = { null },
            )
            assertNull(result)
            assertEquals("video-unavailable", YtmFallback.getOverride("local:$id:888"))
        } finally {
            YtmFallback.setOverride(id, null)
        }
    }

    @Test
    fun ruTorParserReadsActualRowsEntitiesSizeAndSeeds() {
        val hash = "0123456789ABCDEF0123456789ABCDEF01234567"
        val html = """
            <table><tr class="gai"><td>1</td><td>
              <a href="magnet:?xt=urn:btih:$hash&amp;tr=udp%3A%2F%2Ftracker">magnet</a>
              <a href="/torrent/12345/metox-biografija"><b>Metox</b> — Биография [FLAC]</a>
              </td><td>700&nbsp;MB</td>
              <td><span class="green"><img src="up.png"> 1,024</span></td>
            </tr></table>
        """.trimIndent()
        val result = TorrentSearch.parseRuTorList(html).single()
        assertEquals("Metox — Биография [FLAC]", result.title)
        assertEquals(hash.lowercase(), result.infoHash)
        assertEquals(700L * 1024L * 1024L, result.sizeBytes)
        assertEquals(1024, result.seeds)
        assertEquals("RuTor", result.source)
    }

    @Test
    fun nnmClubParserReadsGuestRowsAndExactByteSize() {
        val html = """
            <table><tr class="prow1">
              <td>1</td><td><a class="gen" href="tracker.php?f=1357">Русский Рок</a></td>
              <td class="genmed"><a class="genmed topictitle" href="viewtopic.php?t=1859637"><b>ДДТ — Бокс №2</b> [FLAC]</a></td>
              <td><a class="genmed" href="download.php?id=1410533">[ <b>DL</b> ]</a></td>
              <td class="gensmall"><u>4358504334</u> 4.06 GB</td>
              <td align="center" class="seedmed"><b>9</b></td>
            </tr></table>
        """.trimIndent()
        val row = TorrentSearch.parseNnmClubList(html).single()
        assertEquals("ДДТ — Бокс №2 [FLAC]", row.draft.title)
        assertEquals("https://nnmclub.to/forum/download.php?id=1410533", row.downloadUrl)
        assertEquals(4_358_504_334L, row.draft.sizeBytes)
        assertEquals(9, row.draft.seeds)
        assertEquals("NNM-Club", row.draft.source)
    }

    @Test
    fun deezerDownloadNeverFallsBackToAnonymousPreview() = runBlocking {
        DeezerGateway.logout()
        var networkRequested = false
        val result = YtmFallback.resolveDzOriginal(
            trackId = "dz:123456",
            fetchSize = { networkRequested = true; null },
            allowPreview = false,
        )
        assertNull(result)
        assertFalse(networkRequested, "Скачивание не должно даже запрашивать 30-секундное preview")
    }

    @Test
    fun ruTrackerUsesOrgFirstAndKeepsLoginAndSearchOnTheSameDomain() {
        assertEquals("https://rutracker.org", TorrentSearch.RUTRACKER_MIRRORS.first())
        assertEquals("https://rutracker.org/forum/login.php", TorrentSearch.RUTRACKER_LOGIN_URL)
        assertTrue(TorrentSearch.RUTRACKER_LOGIN_URL.startsWith(TorrentSearch.RUTRACKER_MIRRORS.first()))
        assertEquals("nm=%CA%F0%EE%E2%EE%F1%F2%EE%EA", TorrentSearch.ruTrackerSearchBody("Кровосток"))
    }

    @Test
    fun ruTrackerCloudflareCookieRequiresMatchingExplicitUserAgent() {
        val browserUa = "Mozilla/5.0 (X11; Linux x86_64) AppleWebKit/537.36 Chrome/131.0.0.0 Safari/537.36"
        try {
            TorrentSearch.configureRuTrackerSession { "bb_session=abc; cf_clearance=token" }
            TorrentSearch.configureRuTrackerUserAgent { "" }
            assertTrue(TorrentSearch.ruTrackerSessionProblem().orEmpty().contains("User-Agent"))

            TorrentSearch.configureRuTrackerUserAgent { browserUa }
            assertNull(TorrentSearch.ruTrackerSessionProblem())
            assertEquals(browserUa, TorrentSearch.ruTrackerRequestUserAgent())
            assertNull(TorrentSearch.normalizeRuTrackerUserAgent("bad\r\nInjected: value"))
            assertNull(TorrentSearch.normalizeRuTrackerUserAgent("Mozilla/5.0 (русский)"))

            TorrentSearch.configureRuTrackerSession { "bb_session=abc" }
            TorrentSearch.configureRuTrackerUserAgent { "" }
            assertNull(TorrentSearch.ruTrackerSessionProblem())
        } finally {
            TorrentSearch.configureRuTrackerSession { "" }
            TorrentSearch.configureRuTrackerUserAgent { "" }
        }
    }

    @Test
    fun ruTrackerParserBuildsDownloadLinkOnlyFromPublicTopic() {
        val html = """
            <tr><td class="t-title"><a class="t-title" href="viewtopic.php?t=12345">Артист — Альбом [MP3]</a></td>
            <td class="tor-size"><u>123456789</u></td><td class="seedmed"><b>17</b></td></tr>
        """.trimIndent()
        val row = TorrentSearch.parseRuTrackerList(html).single()
        assertEquals("https://rutracker.org/forum/dl.php?t=12345", row.downloadUrl)
        assertEquals(123_456_789L, row.draft.sizeBytes)
        assertEquals(17, row.draft.seeds)
    }

    @Test
    fun torrentInfoHashUsesOriginalInfoDictionaryBytes() {
        val bytes = "d8:announce14:http://tracker4:infod6:lengthi123e4:name8:test.mp3ee".encodeToByteArray()
        assertEquals("fe3fe3bf78ad3a12d085898557c83fd0f87d8a30", torrentInfoHash(bytes))
        assertEquals(null, torrentInfoHash("<html>login required</html>".encodeToByteArray()))
    }

    @Test
    fun selectedTorrentFileProgressCountsOnlySelectedBytesAndBoundaryPieces() {
        // Файл занимает байты 300..1099 при кусках по 512: три куска,
        // в первом и последнем учитываются только 212 и 76 выбранных байтов.
        val ready = mutableSetOf<Int>()
        fun progress() = TorrentPieceMath.calculate(800L, 300L, 512) { it in ready }
        assertEquals(0, progress().percent)
        ready += 0
        assertEquals(212L, progress().downloadedBytes)
        ready += 1
        assertEquals(724L, progress().downloadedBytes)
        assertFalse(progress().complete)
        ready += 2
        assertEquals(800L, progress().downloadedBytes)
        assertEquals(100, progress().percent)
        assertTrue(progress().complete)
    }

    @Test
    fun selectedTorrentFileCanBeCompleteWhileWholeTorrentIsNot() {
        val value = TorrentPieceMath.calculate(512L, 0L, 512) { it == 0 }
        assertTrue(value.complete)
        assertEquals(100, value.percent)
    }

    @Test
    fun torrentSearchAlwaysAddsSimplifiedQueryWithoutDuplicates() {
        assertEquals(
            listOf("Metox — Биография (feat. Guest) [2024]", "Metox Биография"),
            TorrentSearch.queryVariants("Metox — Биография (feat. Guest) [2024]"),
        )
        assertEquals(
            listOf("Metox — Биография", "Metox Биография"),
            TorrentSearch.queryVariants("Metox — Биография"),
        )
        assertEquals(listOf("Metox"), TorrentSearch.queryVariants("Metox"))
        assertTrue(TorrentSearch.queryVariants("  ").isEmpty())
    }

    @Test
    fun ytmDirectMetadataNormalizesCodecBitrateAndUserAgent() {
        val stream = YtmMatcher.AudioStream(
            url = "https://audio.example/stream",
            mimeType = "audio/webm; codecs=opus",
            bitrate = 129_600,
            contentLength = 4_321L,
            userAgent = "test-agent",
        )
        val meta = YtmFallback.directStreamMeta(stream, 4_321L)
        assertEquals("webm", meta.codec)
        assertEquals(129, meta.bitrate)
        assertEquals(4_321L, meta.totalSizeBytes)
        assertEquals(YtmFallback.YTM_DIRECT_SOURCE_ID, meta.sourceId)
        assertEquals("test-agent", meta.userAgent)
        assertFalse(meta.encrypted)
    }

    @Test
    fun ytmMimeTypesKeepTheirActualAudioContainers() {
        assertEquals("m4a", YtmFallback.audioContainerExtension("audio/mp4; codecs=mp4a.40.2"))
        assertEquals("webm", YtmFallback.audioContainerExtension("audio/webm; codecs=opus"))
        assertEquals("opus", YtmFallback.audioContainerExtension("audio/ogg; codecs=opus"))
        assertEquals("ogg", YtmFallback.audioContainerExtension("audio/ogg; codecs=vorbis"))
        assertEquals("mp3", YtmFallback.audioContainerExtension("audio/mpeg"))
    }

    @Test
    fun youtubeThrottlingParameterReplacementChangesOnlyNValue() {
        val original = "https://rr.googlevideo.com/videoplayback?expire=123&n=obfuscated&itag=140&sig=keep%2Bthis#fragment"
        val updated = YtmCatalog.replaceQueryParameter(original, "n", "decoded-n")
        assertEquals(
            "https://rr.googlevideo.com/videoplayback?expire=123&n=decoded-n&itag=140&sig=keep%2Bthis#fragment",
            updated,
        )
        assertEquals("123", YtmCatalog.queryParameter(updated, "expire"))
        assertEquals("140", YtmCatalog.queryParameter(updated, "itag"))
        assertEquals("keep+this", YtmCatalog.queryParameter(updated, "sig"))
        assertEquals(original, YtmCatalog.replaceQueryParameter(original, "missing", "value"))
    }

    @Test
    fun youtubeSignatureCipherUsesDecodedSignatureUrlAndSpParameter() {
        val cipher = "url=https%3A%2F%2Frr.googlevideo.com%2Fvideoplayback%3Fexpire%3D123%26n%3Dobfuscated%26itag%3D140" +
            "&sig=encrypted%2Bsignature&sp=sig"
        val decoded = YtmCatalog.signatureCipherUrl(cipher, "decoded signature+/")
            ?: throw AssertionError("signatureCipher должен дать URL")
        assertEquals("123", YtmCatalog.queryParameter(decoded, "expire"))
        assertEquals("obfuscated", YtmCatalog.queryParameter(decoded, "n"))
        assertEquals("decoded signature+/", YtmCatalog.queryParameter(decoded, "sig"))
        assertNull(YtmCatalog.signatureCipherUrl("url=https%3A%2F%2Fexample.com%2Fa&sp=sig", "missing-sig"))
    }

    @Test
    fun antiBotNegativeCacheIsUsedOnlyForUniformAuthFailures() {
        assertTrue(YtmCatalog.isAntiBotFailure(listOf(
            "ANDROID: LOGIN_REQUIRED: Войдите в аккаунт, чтобы подтвердить, что вы не бот",
            "WEB: Sign in to confirm you’re not a bot",
        )))
        assertFalse(YtmCatalog.isAntiBotFailure(listOf("ANDROID: LOGIN_REQUIRED", "WEB: HTTP 503")))
        assertFalse(YtmCatalog.isAntiBotFailure(emptyList()))
    }

    @Test
    fun youtubeDirectAndReserveRaceDoesNotWaitForSlowDirectOrAcceptNull() = runBlocking {
        val fastestVerified = UncensorSources.raceFirst(1_000, listOf(
            {
                delay(150)
                "direct"
            },
            {
                delay(10)
                "verified-reserve"
            },
        ))
        assertEquals("verified-reserve", fastestVerified)

        val directAfterEmptyReserve = UncensorSources.raceFirst(1_000, listOf(
            {
                delay(40)
                "direct"
            },
            {
                delay(5)
                null
            },
        ))
        assertEquals("direct", directAfterEmptyReserve)
    }

    @Test
    fun deezerRangeValidationRejectsShiftedIgnoredAndShortChunks() {
        validateMediaRangeResponse(206, "bytes 1024-2047/9000", 1024, 2047, 1024)
        assertFailsWith<Exception> {
            validateMediaRangeResponse(206, "bytes 0-1023/9000", 1024, 2047, 1024)
        }
        assertFailsWith<Exception> {
            validateMediaRangeResponse(200, null, 1024, 2047, 1024)
        }
        assertFailsWith<Exception> {
            validateMediaRangeResponse(206, "bytes 1024-1535/9000", 1024, 2047, 512)
        }
        assertFailsWith<Exception> {
            validateMediaRangeResponse(206, null, 1024, 2047, 1024)
        }
    }

    @Test
    fun russianTorApiRowsResolveHashesAndKeepTrackerNames() {
        val rows = TorrentSearch.parseTorApiTitleResults(
            """
            [
              {"Name":"Metox — Биография FLAC","Id":"6489937","Size":"700 MB","Seeds":"12"},
              {"Name":"УННВ — 028","Id":"20001","Hash":"0123456789abcdef0123456789abcdef01234567","Size":"73400320","Seeds":"4"}
            ]
            """.trimIndent(),
            "RuTracker API",
        )
        assertEquals(2, rows.size)
        assertEquals("RuTracker", rows[0].draft.source)
        assertEquals("6489937", rows[0].id)
        assertEquals(700L * 1024 * 1024, rows[0].draft.sizeBytes)
        assertEquals(12, rows[0].draft.seeds)
        assertEquals("0123456789abcdef0123456789abcdef01234567", rows[1].hash)

        val detail = """[{"Hash":"","Magnet":"magnet:?xt=urn:btih:ABCDEF0123456789ABCDEF0123456789ABCDEF01&dn=test"}]"""
        assertEquals("abcdef0123456789abcdef0123456789abcdef01", TorrentSearch.parseTorApiInfoHash(detail))
    }

    @Test
    fun ruTrackerPublicApiUsesSeparateCatalogAndResolvesOnlyMissingHashes() = runBlocking {
        assertEquals(
            "https://torapi.vercel.app/api/search/title/rutracker?query=Metox%20Biografia&page=0",
            TorrentSearch.torApiTitleUrl("https://torapi.vercel.app/", " Metox Biografia "),
        )
        assertEquals(
            "https://toruapi.vercel.app/api/search/id/rutracker?query=6489937",
            TorrentSearch.torApiIdUrl("https://toruapi.vercel.app", "6489937"),
        )
        val rows = TorrentSearch.parseTorApiTitleResults(
            """
            [
              {"Name":"Embedded hash","Id":"1","Hash":"0123456789abcdef0123456789abcdef01234567","Seeds":"2"},
              {"Name":"Needs detail","Id":"2","Hash":"","Seeds":"9"},
              {"Name":"Broken detail","Id":"3","Hash":"","Seeds":"1"}
            ]
            """.trimIndent(),
            "RuTracker API",
        )
        val requested = mutableListOf<String>()
        val resolved = TorrentSearch.resolveTorApiRows(rows) { id ->
            requested += id
            when (id) {
                "2" -> "abcdefabcdefabcdefabcdefabcdefabcdefabcd"
                else -> null
            }
        }
        assertEquals(listOf("2", "3"), requested)
        assertEquals(listOf("Needs detail", "Embedded hash"), resolved.map { it.title })
        assertEquals(listOf("RuTracker", "RuTracker"), resolved.map { it.source })
        assertTrue(resolved.all { it.infoHash.length == 40 })
    }

    @Test
    fun youtubeIgnoredRangeHttp200IsSlicedWithoutShiftingAudio() = runBlocking {
        val fullBody = ByteArray(9_000) { (it % 251).toByte() }
        val middle = readRangeFromFullBody(ByteReadChannel(fullBody), 1_024L, 2_047L)
        assertEquals(1_024, middle.size)
        assertTrue(middle.contentEquals(fullBody.copyOfRange(1_024, 2_048)))

        val beginning = readRangeFromFullBody(ByteReadChannel(fullBody), 0L, 255L)
        assertTrue(beginning.contentEquals(fullBody.copyOfRange(0, 256)))
        assertFailsWith<Exception> {
            readRangeFromFullBody(ByteReadChannel(fullBody.copyOf(2_000)), 1_024L, 2_047L)
        }
        Unit
    }

    @Test
    fun deezerAlbumTrackPagesPreserveContinuationAndMetadataFallbacks() {
        val first = json.parseToJsonElement(
            """
            {"data":[{"id":101,"title":"First","duration":201,"explicit_lyrics":true}],
             "next":"https://api.deezer.com/album/55/tracks?index=25"}
            """.trimIndent(),
        ).jsonObject
        val (firstTracks, next) = DeezerClient.parseAlbumTrackPage(
            first,
            fallbackArtist = "Artist",
            fallbackCover = "https://img.example/cover.jpg",
            fallbackAlbumTitle = "Album",
        )
        assertEquals(listOf(101L), firstTracks.map { it.id })
        assertEquals("Artist", firstTracks.single().artistName)
        assertEquals("Album", firstTracks.single().albumTitle)
        assertEquals("https://img.example/cover.jpg", firstTracks.single().coverUrl)
        assertTrue(firstTracks.single().explicitLyrics)
        assertEquals("https://api.deezer.com/album/55/tracks?index=25", next)

        val last = json.parseToJsonElement(
            """{"data":[{"id":102,"title":"Second","artist":{"name":"Other"},
               "album":{"title":"Other album","cover_medium":"https://img.example/other.jpg"}}]}""",
        ).jsonObject
        val (lastTracks, lastNext) = DeezerClient.parseAlbumTrackPage(last, "Artist", null, "Album")
        assertEquals(listOf(102L), lastTracks.map { it.id })
        assertEquals("Other", lastTracks.single().artistName)
        assertEquals("Other album", lastTracks.single().albumTitle)
        assertEquals("https://img.example/other.jpg", lastTracks.single().coverUrl)
        assertNull(lastNext)

        val unsafe = json.parseToJsonElement(
            """{"data":[],"next":"https://example.com/not-deezer"}""",
        ).jsonObject
        assertNull(DeezerClient.parseAlbumTrackPage(unsafe, null, null, null).second)
    }

    @Test
    fun deezerLicenseRequestContainsExactlyOneFullQualityFormat() {
        val root = json.parseToJsonElement(
            DeezerGateway.licenseRequestBody("license", "track-token", "FLAC"),
        ).jsonObject
        assertEquals("license", root["license_token"]?.jsonPrimitive?.content)
        val media = (root["media"] as? kotlinx.serialization.json.JsonArray)?.single()?.jsonObject
        val formats = media?.get("formats") as? kotlinx.serialization.json.JsonArray
        assertEquals(1, formats?.size)
        assertEquals("FLAC", formats?.single()?.jsonObject?.get("format")?.jsonPrimitive?.content)
        assertEquals("BF_CBC_STRIPE", formats?.single()?.jsonObject?.get("cipher")?.jsonPrimitive?.content)
        assertEquals("track-token", root["track_tokens"]?.toString()?.let { json.parseToJsonElement(it) }
            ?.let { it as? kotlinx.serialization.json.JsonArray }?.single()?.jsonPrimitive?.content)
    }

    @Test
    fun deezerLicenseResponseSeparatesTokenCdnRightsAndHttpFailures() {
        val expired = DeezerGateway.parseLicenseUrlResponse(
            """{"data":[{"errors":[{"code":2001,"message":"Invalid track token"}],"media":[]}]}""",
        )
        assertTrue(expired.retryTrackToken)
        assertFalse(expired.tryLowerQuality)
        assertTrue(expired.error.orEmpty().contains("2001"))

        val noHost = DeezerGateway.parseLicenseUrlResponse(
            """{"data":[{"media":[{"format":"FLAC","sources":[{"url":"http://%5bNo%20Host%5d/media/1"}]}]}]}""",
        )
        assertTrue(noHost.retrySession)
        assertFalse(noHost.tryLowerQuality)
        assertTrue(noHost.error.orEmpty().contains("[No Host]"))

        val rights = DeezerGateway.parseLicenseUrlResponse(
            """{"data":[{"errors":[{"code":2002,"message":"License token has no sufficient rights"}],"media":[]}]}""",
        )
        assertNull(rights.stream)
        assertTrue(rights.error.orEmpty().contains("License token has no sufficient rights"))
        assertFalse(rights.retryTrackToken)
        assertFalse(rights.retrySession)

        val forbidden = DeezerGateway.licenseHttpError(403, "Forbidden", "FLAC")
        assertFalse(forbidden.tryLowerQuality)
        assertTrue(forbidden.error.orEmpty().contains("HTTP 403"))
    }

    @Test
    fun deezerTopLevelHttpRightsErrorFallsBackFromFlacToAllowedQuality() {
        val body = """{"errors":[{"code":1002,"message":"License token has no sufficient rights on requested media."}]}"""
        val flac = DeezerGateway.licenseHttpError(403, body, "FLAC")
        assertTrue(flac.tryLowerQuality)
        assertFalse(flac.retryTrackToken)
        assertFalse(flac.retrySession)
        assertTrue(flac.error.orEmpty().contains("HTTP 403"))
        assertTrue(flac.error.orEmpty().contains("1002"))

        val mp320 = DeezerGateway.licenseHttpError(403, body, "MP3_320")
        assertTrue(mp320.tryLowerQuality)

        val invalidToken = DeezerGateway.licenseHttpError(
            403,
            """{"errors":[{"code":2001,"message":"Invalid track token"}]}""",
            "FLAC",
        )
        assertTrue(invalidToken.retryTrackToken)
        assertFalse(invalidToken.tryLowerQuality)

        val cloudflare = DeezerGateway.licenseHttpError(
            403,
            "<html><title>Just a moment...</title>Cloudflare</html>",
            "FLAC",
        )
        assertFalse(cloudflare.tryLowerQuality)
        assertFalse(cloudflare.retryTrackToken)
    }

    @Test
    fun deezerUnavailableHigherQualityCanResolveToValidMp3128() {
        val unavailable = DeezerGateway.parseLicenseUrlResponse("""{"data":[{"media":[]}]}""")
        assertTrue(unavailable.tryLowerQuality)
        val fallback = DeezerGateway.parseLicenseUrlResponse(
            """{"data":[{"media":[{"format":"MP3_128","sources":[{"url":"https://e-cdns-proxy-0.dzcdn.net/mobile/1/audio"}]}]}]}""",
        )
        assertEquals("MP3_128", fallback.stream?.second)
        assertEquals("https://e-cdns-proxy-0.dzcdn.net/mobile/1/audio", fallback.stream?.first)
        assertFalse(fallback.tryLowerQuality)
    }

    @Test
    fun deezerRejectsNoHostAndOtherInvalidMediaUrls() {
        listOf(
            "http://[No Host]/media/1",
            "http://%5bNo%20Host%5d/media/1",
            "HTTPS://%5BNO%20HOST%5D/media/1",
            "https:///media/1",
            "ftp://cdn.example/audio.mp3",
            " https://cdn.example/audio.mp3",
        ).forEach { assertFalse(DeezerGateway.isValidDeezerMediaUrl(it), it) }
        assertTrue(DeezerGateway.isValidDeezerMediaUrl("https://e-cdns-proxy-0.dzcdn.net/mobile/1/audio"))
    }

    @Test
    fun persistentCacheCannotRestoreDeezerOrEncryptedAudioAsPlainBytes() {
        val plain = TrackStreamMeta(
            directUrl = "https://audio.example/track.mp3",
            aesKey = ByteArray(0),
            codec = "mp3",
            bitrate = 128,
            totalSizeBytes = 123_456L,
            encrypted = false,
        )
        assertTrue(YtmFallback.isPersistentCacheKeyEligible("ytm:video#ytm"))
        assertTrue(YtmFallback.isPersistentCacheMetaEligible("ytm:video#ytm", plain))

        assertFalse(YtmFallback.isPersistentCacheKeyEligible("dz:123#dz:full"))
        assertFalse(YtmFallback.isPersistentCacheMetaEligible("dz:123#dz:full", plain))
        assertFalse(YtmFallback.isPersistentCacheMetaEligible(
            "dz:123#dz:full",
            plain.copy(
                aesKey = byteArrayOf(1, 2, 3),
                sourceId = YtmFallback.DZ_FULL_SOURCE_ID,
                dzBlowfish = true,
            ),
        ))
        assertFalse(YtmFallback.isPersistentCacheMetaEligible("track", plain.copy(encrypted = true)))
        assertFalse(YtmFallback.isPersistentCacheMetaEligible(
            "track",
            plain.copy(sourceId = YtmFallback.DZ_FULL_SOURCE_ID),
        ))
    }

    @Test
    fun cdn403RefreshesExternalUrlExactlyOnce() = runBlocking {
        var fetches = 0
        var invalidations = 0
        var freshResolves = 0
        val result = retryWithFreshExternalUrlOn403(
            eligible = true,
            fetch = {
                fetches++
                if (fetches == 1) throw Exception("CDN вернул HTTP 403: expired")
                "fresh-audio"
            },
            invalidate = { invalidations++ },
            fresh = {
                freshResolves++
                retryWithFreshExternalUrlOn403(
                    eligible = false,
                    fetch = {
                        fetches++
                        "fresh-audio"
                    },
                    invalidate = { invalidations++ },
                    fresh = { null },
                )
            },
        )
        assertEquals("fresh-audio", result)
        assertEquals(2, fetches)
        assertEquals(1, invalidations)
        assertEquals(1, freshResolves)
    }

    @Test
    fun cdn403DoesNotRefreshIneligibleSourceAndOtherErrorsKeepOriginalFailure() = runBlocking {
        var invalidations = 0
        assertFailsWith<Exception> {
            retryWithFreshExternalUrlOn403<String>(
                eligible = false,
                fetch = { throw Exception("CDN вернул HTTP 403") },
                invalidate = { invalidations++ },
                fresh = { "must-not-run" },
            )
        }
        assertEquals(0, invalidations)
        assertTrue(isCdnHttp403(Exception("outer", Exception("CDN вернул HTTP 403: expired"))))
        assertFailsWith<Exception> {
            retryWithFreshExternalUrlOn403<String>(
                eligible = true,
                fetch = { throw Exception("CDN вернул HTTP 404") },
                invalidate = { invalidations++ },
                fresh = { "must-not-run" },
            )
        }
        assertEquals(0, invalidations)
    }

    @Test
    fun completeExternalDownloadFollowsRedirectAndKeepsUserAgentWithoutYandexAuth() = runBlocking {
        val payload = byteArrayOf(1, 2, 3, 4, 5)
        val engine = MockEngine { request ->
            when (request.url.toString()) {
                "https://source.example/audio" -> respond(
                    content = "",
                    status = HttpStatusCode.Found,
                    headers = headersOf("Location", "/cdn/final.mp3"),
                )
                "https://source.example/cdn/final.mp3" -> respond(
                    content = payload,
                    status = HttpStatusCode.OK,
                    headers = headersOf("Content-Length", payload.size.toString()),
                )
                else -> respond(content = "not found", status = HttpStatusCode.NotFound)
            }
        }
        val client = HttpClient(engine) {
            followRedirects = false
            expectSuccess = false
        }
        try {
            val context = ApiSessionContext(client).apply { updateAccessToken("private-token") }
            val bytes = MediaStreamClient(context).fetchBytes(
                "https://source.example/audio",
                userAgent = "source-agent",
            )
            assertTrue(bytes.contentEquals(payload))
            assertEquals(2, engine.requestHistory.size)
            engine.requestHistory.forEach { request ->
                assertEquals("source-agent", request.headers["User-Agent"])
                assertNull(request.headers["Authorization"])
                assertNull(request.headers["Range"])
            }
            assertEquals("/cdn/final.mp3", engine.requestHistory[1].url.encodedPath)
        } finally {
            client.close()
        }
    }

    @Test
    fun externalDownloadRetriesTransientFailureButNeverRetriesHttp403() = runBlocking {
        val payload = byteArrayOf(5, 4, 3, 2, 1)
        var transientAttempts = 0
        val transientEngine = MockEngine {
            transientAttempts++
            if (transientAttempts == 1) throw Exception("SSL EOF")
            respond(
                content = payload,
                status = HttpStatusCode.OK,
                headers = headersOf("Content-Length", payload.size.toString()),
            )
        }
        val transientClient = HttpClient(transientEngine) {
            followRedirects = false
            expectSuccess = false
        }
        try {
            val bytes = MediaStreamClient(ApiSessionContext(transientClient))
                .fetchBytes("https://source.example/transient.mp3")
            assertTrue(bytes.contentEquals(payload))
            assertEquals(2, transientAttempts)
        } finally {
            transientClient.close()
        }

        var forbiddenAttempts = 0
        val forbiddenEngine = MockEngine {
            forbiddenAttempts++
            respond(content = "expired", status = HttpStatusCode.Forbidden)
        }
        val forbiddenClient = HttpClient(forbiddenEngine) {
            followRedirects = false
            expectSuccess = false
        }
        try {
            val error = assertFailsWith<Exception> {
                MediaStreamClient(ApiSessionContext(forbiddenClient))
                    .fetchBytes("https://source.example/expired.mp3")
            }
            assertTrue(error.message.orEmpty().contains("HTTP 403"))
            assertEquals(1, forbiddenAttempts)
        } finally {
            forbiddenClient.close()
        }
    }

    @Test
    fun generalYouTubeParserFindsMetoxUncensoredUploadAndMatcherAcceptsIt() {
        val root = json.parseToJsonElement(
            """
            {"contents":[{"videoRenderer":{
              "videoId":"shyKc4_b4pw",
              "title":{"runs":[{"text":"Metox - Биография (ОРИГИНАЛ БЕЗ ЦЕНЗУРЫ)"}]},
              "ownerText":{"runs":[{"text":"Yahont Project"}]},
              "lengthText":{"simpleText":"4:07"}
            }}]}
            """.trimIndent(),
        ).jsonObject
        val candidate = UncensorSources.collectGeneralYouTubeCandidates(root).single()
        assertEquals("shyKc4_b4pw", candidate.videoId)
        assertEquals(247L, candidate.durationSec)
        val ranked = YtmMatcher.pickRanked(
            title = "Биография",
            artists = listOf("Metox"),
            durationMs = 233_000L,
            candidates = listOf(candidate),
        )
        assertEquals(candidate, ranked.single())
    }

    @Test
    fun generalYouTubeParserSupportsLockupViewModelWithoutDroppingLegacyRenderers() {
        val root = json.parseToJsonElement(
            """
            {"contents":[
              {"lockupViewModel":{
                "contentId":"shyKc4_b4pw",
                "contentType":"LOCKUP_CONTENT_TYPE_VIDEO",
                "metadata":{"lockupMetadataViewModel":{
                  "title":{"content":"Metox — Биография (ОРИГИНАЛ БЕЗ ЦЕНЗУРЫ)"},
                  "metadata":{"contentMetadataViewModel":{"metadataRows":[
                    {"metadataParts":[{"text":{"content":"Yahont Project"}}]},
                    {"metadataParts":[{"text":{"content":"12 тысяч просмотров"}}]}
                  ]}}
                }},
                "contentImage":{"thumbnailViewModel":{"overlays":[
                  {"thumbnailBottomOverlayViewModel":{"badges":[
                    {"thumbnailBadgeViewModel":{"text":"4:07"}}
                  ]}}
                ]}}
              }},
              {"videoRenderer":{
                "videoId":"legacy-video",
                "title":{"simpleText":"Legacy result"},
                "ownerText":{"simpleText":"Legacy channel"},
                "lengthText":{"simpleText":"3:00"}
              }}
            ]}
            """.trimIndent(),
        ).jsonObject
        val candidates = UncensorSources.collectGeneralYouTubeCandidates(root)
        assertEquals(listOf("shyKc4_b4pw", "legacy-video"), candidates.map { it.videoId })
        assertEquals("Yahont Project", candidates.first().uploader)
        assertEquals(247L, candidates.first().durationSec)
        assertEquals("Legacy channel", candidates.last().uploader)
        assertEquals(180L, candidates.last().durationSec)
    }

    @Test
    fun videoBitrateDoesNotBeatTheBestActualAudioStream() {
        fun stream(mime: String, rate: Int) = YtmCatalog.YtmStream("https://example.invalid", mime, rate, 1000)
        val mixed = stream("video/mp4", 1_000_000)
        val webm = stream("audio/webm", 160_000)
        val aac = stream("audio/mp4", 128_000)
        val low = stream("audio/mp4", 48_000)
        val offered = listOf(mixed, low, webm, aac)
        assertEquals(listOf(webm, aac, low), YtmCatalog.preferredAudio(offered, mp4Only = false))
        assertEquals(listOf(aac, low), YtmCatalog.preferredAudio(offered, mp4Only = true))
    }

    @Test
    fun matcherRemovesSeveralArtistsFromCollaborationTitle() {
        val candidate = YtmMatcher.Candidate(
            videoId = "po-domam",
            title = "MACAN, Элджей — По домам",
            uploader = "Salatzvuk",
            durationSec = 180L,
        )
        val ranked = YtmMatcher.pickRanked(
            title = "По домам",
            artists = listOf("Элджей", "MACAN"),
            durationMs = 0L,
            candidates = listOf(candidate),
        )
        assertEquals(candidate, ranked.single())
    }

    @Test
    fun torApiNoMatchesIsValidEmptyAndOrgRemainsPreferred() {
        assertTrue(
            TorrentSearch.parseTorApiTitleResults(
                """{"Result":"No matches were found for your title"}""",
                "RuTracker API",
            ).isEmpty(),
        )
        assertEquals("https://rutracker.org", TorrentSearch.RUTRACKER_MIRRORS.first())
    }

    @Test
    fun instancePoolDoesNotBenchAnythingBeforeFirstProvenSuccess() {
        val pool = UncensorSources.InstancePool(
            listOf("https://one.example", "https://two.example", "https://three.example"),
        )
        repeat(3) { pool.reportFailure("https://one.example") }
        assertTrue("https://one.example" in pool.hosts())

        pool.reportSuccess("https://two.example")
        repeat(3) { pool.reportFailure("https://one.example") }
        assertFalse("https://one.example" in pool.hosts())
        assertTrue("https://two.example" in pool.hosts())
    }

    @Test
    fun internetArchiveParsesStandardResponseDocsShape() {
        val root = json.parseToJsonElement(
            """
            {"response":{"numFound":1,"start":0,"docs":[{
              "identifier":"metox-biography",
              "title":"Metox — Биография",
              "creator":["Metox","Yahont Project"]
            }]}}
            """.trimIndent(),
        ).jsonObject
        val candidate = UncensorSources.archiveCandidates(root).single()
        assertEquals("ia:metox-biography", candidate.videoId)
        assertEquals("Metox — Биография", candidate.title)
        assertEquals("Metox Yahont Project", candidate.uploader)
    }

    @Test
    fun unregisteringMagnetRemovesAllTrackAliasesForThatTorrentOnly() {
        val hash = "abcdefabcdefabcdefabcdefabcdefabcdefabcd"
        val other = "0123456789abcdef0123456789abcdef01234567"
        val magnet = TorrentRegistry.magnetOf(hash, "Album")
        try {
            TorrentRegistry.register("dz:one", TorrentRegistry.Entry(magnet, fileIndex = 1))
            TorrentRegistry.register("ytm:two", TorrentRegistry.Entry(hash, fileIndex = 2))
            TorrentRegistry.register("dz:other", TorrentRegistry.Entry(other))
            TorrentRegistry.unregisterMagnet(magnet)
            assertFalse(TorrentRegistry.has("dz:one"))
            assertFalse(TorrentRegistry.has("ytm:two"))
            assertTrue(TorrentRegistry.has("dz:other"))
        } finally {
            TorrentRegistry.clear()
        }
    }
}
