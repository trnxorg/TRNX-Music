package io.github.audiz.fckcensor

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlin.test.*

class PersonalMixTest {
    @Test fun supermixRequiresTheCorrectHeaderAndIgnoresUnrelatedRows() {
        fun song(id: String) = """{"musicResponsiveListItemRenderer":{"playlistItemData":{"videoId":"$id"},
            "flexColumns":[{"musicResponsiveListItemFlexColumnRenderer":{"text":{"simpleText":"Song"}}}]}}"""
        fun page(title: String) = Json.parseToJsonElement("""{
            "musicResponsiveHeaderRenderer":{"title":{"runs":[{"text":"$title"}]}},
            "musicPlaylistShelfRenderer":{"contents":[${song("AAAAAAAAAAA")},${song("AAAAAAAAAAA")},${song("bad")}]},
            "other":[${song("BBBBBBBBBBB")}]}""")
        for (title in listOf("Мой супермикс", "My Supermix")) {
            assertEquals("AAAAAAAAAAA", YtmDiscovery.parseSupermix(page(title)).single().videoId)
        }
        for (title in listOf("Рекомендации для вас", "Discover Mix", "Супермикс для сна")) {
            assertTrue(YtmDiscovery.parseSupermix(page(title)).isEmpty())
        }
    }

    @Test fun mixesAreNotRegularAlbumsAndUseServiceIds() {
        fun card(id: String, title: String) = """{"musicTwoRowItemRenderer":{"title":{"simpleText":"$title"},
            "navigationEndpoint":{"browseEndpoint":{"browseId":"$id"}}}}"""
        val root = Json.parseToJsonElement(listOf(card("VLRDfirst", "Микс 1"), card("VLPL123", "My Supermix"),
            card("VLRDsecond", "Мой супермикс"), card("VLRDfirst", "Другой текст"), card("MPRE123", "Album"))
            .joinToString(",", "[", "]"))
        val mixes = YtmDiscovery.mixes(root)
        assertEquals(listOf("RDfirst", "RDsecond"), mixes.map { it.id })
        assertEquals("RDsecond", mixes.single { it.supermix }.id)
        assertFalse(mixes.first().supermix)
    }

    @Test fun flowAcceptsEitherEnvelopeAndOnlyPlayableIds() {
        val row = """{"SNG_ID":"1234","SNG_TITLE":"Song","DURATION":"129","ART_NAME":"Artist","ALB_TITLE":"Record"}"""
        val data = """[$row,$row,null,{"SNG_ID":0,"SNG_TITLE":"Broken"},{"SNG_ID":12}]"""
        for (envelope in listOf(data, """{"data":$data,"count":5}""")) {
            val root = Json.parseToJsonElement("""{"results":$envelope}""").jsonObject
            val track = DeezerGateway.parseFlow(root).single()
            assertEquals(1234L, track.id)
            assertEquals("Artist", track.artistName)
            assertEquals(129L, track.durationSec)
        }
    }
}
