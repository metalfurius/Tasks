package es.codeoverdose.taskify.emulator

import es.codeoverdose.taskify.client.*

import org.junit.Assert.*
import org.junit.Test

class SessionGateTest {
    @Test fun oldAccountAndOldLoginCannotPublishIntoNewSession() {
        val gate = SessionGate()
        val first = checkNotNull(gate.change("owner-a"))
        assertTrue(gate.accepts(first, "owner-a"))
        val second = checkNotNull(gate.change("owner-b"))
        assertFalse(gate.accepts(first, "owner-a"))
        assertFalse(gate.accepts(first, "owner-b"))
        assertTrue(gate.accepts(second, "owner-b"))
        val third = checkNotNull(gate.change("owner-a"))
        assertFalse(gate.accepts(first, "owner-a"))
        assertTrue(gate.accepts(third, "owner-a"))
        gate.change(null)
        assertNull(gate.current())
        assertFalse(gate.accepts(third, "owner-a"))
    }
    @Test fun authMustStillMatchEvenIfCallbackHasNotArrived() {
        val gate = SessionGate()
        val ticket = checkNotNull(gate.change("owner-a"))
        assertFalse(gate.accepts(ticket, null))
        assertFalse(gate.accepts(ticket, "owner-b"))
    }
}
