package io.github.audiz.player

import java.io.File
import kotlin.io.path.createTempDirectory
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull

class LocalTrackResolverTest {
    @Test
    fun soundCloudPreservesTrackIdentityAcrossReread() {
        val key = downloadKey("sc:3210000002", null)
        assertEquals("sc_3210000002", key)
        val index = DownloadedIndex()
        val path = "Music/SoundCloud/Artist/Artist — Test [sc_3210000002].wav"
        index.add(path)
        index.add("Music/Artist/Artist — Test.mp3")
        assertEquals(path, index.lookup(key, "Artist", "Test", "1"))
        assertNull(index.lookup("sc_3210000003", "Artist", "Test", "1"))
        assertNull(index.lookup(downloadKey("sc:3210000002", "dz:42"), "Artist", "Test", "1"))
    }

    @Test
    fun doesNotUseAnotherArtistsDownloadWithTheSameTitle() {
        val directory = createTempDirectory().toFile()
        try {
            val file = directory.resolve("LQ/Roger Sanchez/Roger Sanchez — Lost.m4a")
            file.parentFile.mkdirs()
            file.createNewFile()
            val resolver = LocalTrackResolver { directory.absolutePath }

            assertNull(resolver.findLocalTrackFile("52334482", "The Cranberries", "Lost"))
            assertFalse(resolver.isTrackDownloaded("The Cranberries", "Lost"))
            assertNull(resolver.getDownloadedTrackPath("", "Lost"))
            assertEquals(file, resolver.getDownloadedTrackPath("Roger Sanchez", "Lost")?.let { File(it) })
            assertEquals(file, resolver.findLocalTrackFile("local:${file.absolutePath}", "", "")?.let { File(it) })
        } finally {
            directory.deleteRecursively()
        }
    }

    @Test
    fun matchesNamesAsWrittenByTheDownloader() {
        val directory = createTempDirectory().toFile()
        try {
            val file = directory.resolve("HQ/Artist _ Band, Guest/Artist _ Band, Guest — Why_.flac")
            file.parentFile.mkdirs()
            file.createNewFile()
            val resolver = LocalTrackResolver { directory.absolutePath }

            assertEquals(file, resolver.getDownloadedTrackPath("Artist / Band, Guest", "Why?")?.let { File(it) })
        } finally {
            directory.deleteRecursively()
        }
    }

    @Test
    fun formatTrackTitleAndTrackIdSuffixResolution() {
        assertEquals("Just Be (Radio Edit)", LocalTrackResolver.formatTrackTitle("Just Be", "Radio Edit"))
        assertEquals("Just Be (Radio Edit)", LocalTrackResolver.formatTrackTitle("Just Be (Radio Edit)", "Radio Edit"))
        assertEquals("Just Be", LocalTrackResolver.formatTrackTitle("Just Be", null))
        assertEquals("55555", LocalTrackResolver.extractTrackIdSuffix("Rammstein — Ohne Dich [55555]"))
        assertNull(LocalTrackResolver.extractTrackIdSuffix("Rammstein — Ohne Dich"))

        val directory = createTempDirectory().toFile()
        try {
            val baseFile = directory.resolve("LQ/Rammstein/Rammstein — Ohne Dich.m4a").apply {
                parentFile.mkdirs()
                createNewFile()
            }
            val suffixedFile = directory.resolve("LQ/Rammstein/Rammstein — Ohne Dich [55555].m4a").apply {
                createNewFile()
            }
            val versionedFile = directory.resolve("LQ/Tiësto/Tiësto — Just Be (Radio Edit).m4a").apply {
                parentFile.mkdirs()
                createNewFile()
            }
            val resolver = LocalTrackResolver { directory.absolutePath }

            assertEquals(suffixedFile.absolutePath, resolver.getDownloadedTrackPathById("55555"))
            assertEquals(suffixedFile.absolutePath, resolver.findLocalTrackFile("55555", "Rammstein", "Ohne Dich"))
            assertEquals(baseFile.absolutePath, resolver.findLocalTrackFile("51400683", "Rammstein", "Ohne Dich"))
            assertEquals(
                versionedFile.absolutePath,
                resolver.getDownloadedTrackPath("Tiësto", "Just Be", version = "Radio Edit")
            )
            assertNull(resolver.getDownloadedTrackPath("Tiësto", "Just Be", version = "Antillas Club Mix"))
        } finally {
            directory.deleteRecursively()
        }
    }
}
