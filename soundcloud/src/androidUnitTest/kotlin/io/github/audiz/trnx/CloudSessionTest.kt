package io.github.audiz.trnx

import kotlin.test.*

class CloudSessionTest {
    @Test fun rejectedSessionDoesNotBlockAnotherLogin() {
        var current: String? = "old"
        val session = CloudSession { current }
        session.rejected("old")
        assertNull(session.active())
        current = "new"
        assertEquals("new", session.active())
        session.rejected("old")
        assertEquals("new", session.active())
        assertFailsWith<IllegalStateException> { session.verified("old") }
        current = null
        assertNull(session.active())
    }

    @Test fun explicitAccountCheckCanConfirmTheSameBrowserAgain() {
        val session = CloudSession { "current" }
        session.rejected("current")
        assertNull(session.active())
        session.verified("current")
        assertEquals("current", session.active())
    }
}
