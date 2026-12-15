package org.trnx.music.handheld

import kotlin.test.*

class GamepadTest {
    private val xbox = Controls.decode(null)
    private val hammer = xbox.preset(nintendo = true)
    private val track = TrackPosition("song", 50_000, 240_000)

    @Test
    fun xboxIsDefaultAndHammerMatchesRecordedAndroidCodes() {
        for ((config, codes) in listOf(xbox to listOf(96, 97, 99, 100), hammer to listOf(97, 96, 100, 99))) {
            val buttons = codes.map { assertNotNull(PadKey.fromCode(it)) }
            assertEquals(listOf("A", "B", "X", "Y"), buttons.map(config::label))
            assertEquals(listOf(Command.Play, Command.Like, Command.Library, Command.Versions),
                buttons.map { config.action(it, false) })
            assertEquals(listOf(Command.Accept, Command.Back, Command.PanelPlay, Command.Collapse),
                buttons.map { config.action(it, true) })
        }
        assertEquals(xbox, hammer.preset(false))
        assertNull(PadKey.fromCode(24)) // physical volume
        assertNull(PadKey.fromCode(4))  // Android Back
    }

    @Test
    fun swappingLabelsNeverChangesActionsAndIndividualBindingsAreIndependent() {
        val swapped = xbox.copy(swapAB = true, swapXY = true)
        Command.entries.forEach { assertEquals(xbox.key(it), swapped.key(it)) }
        val confirm = swapped.bind(Command.Accept, PadKey.East)
        assertEquals("A", confirm.label(Command.Accept))
        assertEquals("B", confirm.label(Command.Back))
        assertEquals("B", confirm.label(Command.Play))
        assertEquals("X", confirm.label(Command.Versions))
        assertEquals("Y", confirm.label(Command.Library))
    }

    @Test
    fun swapChangesOnlyTheTwoPairsAndSurvivesRestart() {
        for (start in listOf(xbox, hammer, hammer.bind(Command.Like, PadKey.L3))) {
            val swapped = Controls.decode(start.swapConfirmAndBack().encode())
            for (cmd in Command.entries) {
                val expected = when (cmd) {
                    Command.Accept -> Command.Back
                    Command.Back -> Command.Accept
                    Command.Play -> Command.Like
                    Command.Like -> Command.Play
                    else -> cmd
                }
                assertEquals(start.key(expected), swapped.key(cmd))
                assertEquals(start.label(expected), swapped.label(cmd))
            }
            assertEquals(start, swapped.swapConfirmAndBack())
        }
    }

    @Test
    fun menuArrowsAreReservedAndEveryReassignmentIsReversible() {
        for (command in Command.entries) for (key in PadKey.entries) {
            val updated = hammer.bind(command, key)
            if (key.arrow && command.browser) assertEquals(hammer, updated)
            else assertEquals(key, updated.key(command))
            assertEquals(updated, Controls.decode(updated.encode()))
            val context = Command.entries.filter { it.browser == command.browser }
            assertEquals(context.size, context.map(updated::key).distinct().size)
            assertEquals(hammer, updated.bind(command, hammer.key(command)))
        }
    }

    @Test
    fun restoreSwitchesAndFreeBindingsWithoutAcceptingBrokenKeys() {
        val customized = hammer.bind(Command.Like, PadKey.L3).bind(Command.PanelSettings, PadKey.R3)
            .copy(lockedVolume = true, hints = false, holdSeek = false, speed = 2)
        assertEquals(customized, Controls.decode(customized.encode()))
        assertEquals(xbox, Controls.decode("Back=96,Play=200,Unknown=20"))
        assertEquals(xbox, Controls.decode("Accept=19,Library=96"))
        assertFalse(xbox.lockedVolume)
        assertTrue(xbox.hints)
        assertTrue(xbox.holdSeek)
    }

    @Test
    fun holdingConfirmOpensTheTrackOnceWithoutPlayingIt() {
        var menus = 0
        val row: () -> Unit = { menus++ }
        val press = TrackConfirm { row }
        assertTrue(press.begin())
        press.hold()
        press.hold()
        assertFalse(press.release())
        assertFalse(press.pending)
        assertEquals(1, menus)
        assertTrue(press.begin())
        assertTrue(press.release())
        press.hold()
        assertFalse(press.release())
        assertEquals(1, menus)
    }

    @Test
    fun changedFocusAndCancelledPressCannotActivateAnyTrack() {
        var focused: (() -> Unit)? = null
        val press = TrackConfirm { focused }
        assertFalse(press.begin())
        focused = { fail("old row") }
        assertTrue(press.begin())
        focused = { fail("new row") }
        press.hold()
        assertFalse(press.release())
        assertTrue(press.begin())
        press.cancel()
        press.hold()
        assertFalse(press.release())
        assertTrue(press.begin())
        focused = null
        press.hold()
        assertFalse(press.release())
    }

    @Test
    fun tapSkipsEvenWellIntoSongButHoldingCommitsOnePreview() {
        val press = SkipPress(track, -1, xbox)
        assertNull(press.preview(349))
        assertEquals(SkipResult.Jump(-1), press.release(349, track.id))
        assertEquals(50_000L, press.preview(350))
        assertEquals(SkipResult.Seek(45_000), press.release(850, track.id))
        assertEquals(SkipResult.Seek(0), press.release(7000, track.id))
    }

    @Test
    fun seekAcceleratesWithoutJumpsAndClampsAtTrackEnd() {
        val press = SkipPress(track, 1, hammer)
        assertEquals(70_000L, press.preview(2350))
        assertEquals(70_030L, press.preview(2351))
        assertEquals(160_000L, press.preview(5350))
        assertEquals(160_090L, press.preview(5351))
        assertEquals(240_000L, press.preview(9000))
        assertEquals(90_000L, SkipPress(track, 1, xbox.copy(speed = 2)).preview(2350))
    }

    @Test
    fun noSkipOnLongPressOfLiveStreamOrAfterTrackChanges() {
        val press = SkipPress(track.copy(duration = 0), 1, hammer)
        assertNull(press.preview(900))
        assertNull(press.release(900, track.id))
        assertEquals(SkipResult.Jump(1), press.release(200, track.id))
        assertNull(SkipPress(track, 1, hammer).release(500, "different"))
        assertNull(SkipPress(track, 1, hammer).release(125, "different"))
        assertEquals(SkipResult.Jump(1), SkipPress(track, 1, hammer.copy(holdSeek = false)).release(900, track.id))
    }

    @Test
    fun secondaryControlsUseSameTransportAndChangeContext() {
        assertEquals(-1, xbox.action(PadKey.L1, false)?.skipDirection)
        assertEquals(1, xbox.action(PadKey.R1, true)?.skipDirection)
        assertEquals(Command.Rewind, xbox.action(PadKey.L2, false))
        assertEquals(Command.Forward, xbox.action(PadKey.R2, false))
        assertEquals(Command.PageUp, xbox.action(PadKey.L2, true))
        assertEquals(Command.PageDown, xbox.action(PadKey.R2, true))
        assertEquals(Command.Louder, xbox.action(PadKey.Up, false))
        assertEquals(Command.Quieter, xbox.action(PadKey.Down, false))
        assertEquals(Command.Settings, xbox.action(PadKey.Start, false))
        assertEquals(Command.Queue, xbox.action(PadKey.Select, false))
    }
}
