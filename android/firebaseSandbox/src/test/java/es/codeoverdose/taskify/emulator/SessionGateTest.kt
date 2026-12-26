package es.codeoverdose.taskify.emulator

import es.codeoverdose.taskify.client.*
import org.junit.Assert.*
import org.junit.Test

class SessionGateTest {
    @Test fun oldAccountAndOldLoginCannotPublishIntoNewSession() {
        val gate = SessionGate()
        val a1 = ClientIdentity("owner-a", "A", 1)
        val b = ClientIdentity("owner-b", "B", 2)
        val a2 = ClientIdentity("owner-a", "A", 3)
        val first = checkNotNull(gate.change(a1))
        assertTrue(gate.accepts(first, a1))
        val second = checkNotNull(gate.change(b))
        assertFalse(gate.accepts(first, a1))
        assertFalse(gate.accepts(first, b))
        assertTrue(gate.accepts(second, b))
        val third = checkNotNull(gate.change(a2))
        assertFalse(gate.accepts(first, a2))
        assertTrue(gate.accepts(third, a2))
        gate.change(null)
        assertNull(gate.current())
        assertFalse(gate.accepts(third, a2))
    }
    @Test fun authAndLeaseMustStillMatchEvenIfCallbackHasNotArrived() {
        val gate = SessionGate()
        val first = ClientIdentity("owner-a", "A", 1)
        val ticket = checkNotNull(gate.change(first))
        assertFalse(gate.accepts(ticket, null))
        assertFalse(gate.accepts(ticket, ClientIdentity("owner-b", "B", 2)))
        assertFalse(gate.accepts(ticket, ClientIdentity("owner-a", "A", 3)))
        assertTrue(gate.accepts(ticket, first))
    }
}
