package io.github.audiz.fckcensor

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class YoutubeLoudnessTest {
    private fun config(value: String) =
        Json.parseToJsonElement("""{"playerConfig":{"audioConfig":$value}}""").jsonObject

    @Test
    fun readsRelativeLevelAndActualFormatFirst() {
        val response = config("""{"loudnessDb":4.5,"trackAbsoluteLoudnessLkfs":-20}""")
        assertEquals(4.5, youtubeLoudnessDb(response))
        assertEquals(-2.0, youtubeLoudnessDb(response, Json.parseToJsonElement("""{"loudnessDb":-2}""").jsonObject))
    }

    @Test
    fun convertsAbsoluteLkfsToRelativeDecibels() {
        assertEquals(6.0, youtubeLoudnessDb(config("""{"trackAbsoluteLoudnessLkfs":-8}""")))
        assertEquals(-3.0, youtubeLoudnessDb(config("""{"perceptualLoudnessDb":-19,"loudnessTargetLkfs":-16}""")))
    }

    @Test
    fun invalidOrMissingMetadataDoesNotChangeTheSignal() {
        for (raw in listOf("null", "[]", "{}", """{"loudnessDb":"NaN"}""", """{"loudnessDb":{}}""")) {
            assertNull(youtubeLoudnessDb(config(raw)))
        }
    }
}
