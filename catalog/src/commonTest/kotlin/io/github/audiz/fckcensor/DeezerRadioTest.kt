package io.github.audiz.fckcensor

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlin.test.Test
import kotlin.test.assertEquals

class DeezerRadioTest {
    @Test
    fun radioFiltersUnavailableDuplicatesAndMalformedRows() {
        val root = Json.parseToJsonElement("""{"data":[
            {"id":1,"title":"Mix","artist":{"name":"Band"},"readable":false},
            {"id":2,"title":"Radio","artist":{"name":"Band"},"duration":260,"readable":true},
            {"id":2,"title":"Again","artist":{"name":"Band"}},
            {"id":3,"title":"Broken","artist":[]},null,{"id":4}
        ]}""").jsonObject
        val song = DeezerClient.parseRadio(root).single()
        assertEquals(2L, song.id)
        assertEquals("Radio", song.title)
        assertEquals(260L, song.durationSec)
    }
}
