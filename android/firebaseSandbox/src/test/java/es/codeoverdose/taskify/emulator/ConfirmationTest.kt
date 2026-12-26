package es.codeoverdose.taskify.emulator

import es.codeoverdose.taskify.client.*
import es.codeoverdose.taskify.firebase.*

import com.google.android.gms.tasks.TaskCompletionSource
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.yield
import org.junit.Assert.*
import org.junit.Test

class ConfirmationTest {
    @Test fun retainedSuccessWithoutSessionIntentDoesNotClaimCurrentOrderConfirmation() {
        assertEquals(RecoveryPresentation.NONE, RecoveryPresentation.choose(false, true, true))
        assertEquals(RecoveryPresentation.UNKNOWN_INTENT, RecoveryPresentation.choose(true, false, null))
        assertEquals(RecoveryPresentation.UNKNOWN_INTENT, RecoveryPresentation.choose(true, false, true))
        assertEquals(RecoveryPresentation.SUPERSEDED, RecoveryPresentation.choose(true, true, false))
        assertEquals(RecoveryPresentation.CONFIRMED, RecoveryPresentation.choose(true, true, true))
        assertEquals(RecoveryPresentation.CONFIRMED, RecoveryPresentation.choose(true, true, null))
    }
    @Test fun deadlineIsAnExpectedFailureAndLateCompletionDoesNotReplay() = runBlocking {
        val source = TaskCompletionSource<String>()
        val writes = WriteFence()
        var starts = 0
        val task = writes.start("owner-a") { starts += 1; source.task }
        try {
            task.confirmed(5)
            fail("Expected confirmation deadline")
        } catch (_: ConfirmationDeadlineException) { /* ordinary error path, not lifecycle cancellation */ }
        assertFalse(task.isComplete)
        assertThrows(WriteStillPendingException::class.java) { writes.ensureSettled("owner-a") }
        assertThrows(WriteStillPendingException::class.java) {
            writes.start("owner-a") { starts += 1; TaskCompletionSource<String>().task }
        }
        assertEquals(1, starts)
        source.setResult("late original commit")
        writes.ensureSettled("owner-a")
        assertTrue(writes.recover(writes.beginRead("owner-a")))
        assertFalse(writes.hasRecovery("owner-a"))
        assertEquals(1, starts)
    }
    @Test fun lifecycleCancellationStillCancelsAndSuccessfulNullIsNotATimeout() = runBlocking {
        val pending = TaskCompletionSource<String>()
        val waiter = async { pending.task.confirmed(5000) }
        yield()
        waiter.cancel()
        try { waiter.await(); fail("Lifecycle cancellation swallowed") } catch (_: CancellationException) { }
        pending.setResult("late")
        val nullable = TaskCompletionSource<String?>()
        nullable.setResult(null)
        assertNull(nullable.task.confirmed(1000))
    }
    @Test fun acknowledgedWriteIsRetainedUntilServerReadRecovery() {
        val writes = WriteFence()
        val source = TaskCompletionSource<String>()
        writes.start("owner-a") { source.task }
        source.setResult("committed")
        // A following server read may fail: do not consume this known success in the commit callback.
        writes.ensureSettled("owner-a")
        assertTrue(writes.hasRecovery("owner-a"))
        assertTrue(writes.recover(writes.beginRead("owner-a")))
        assertFalse(writes.hasRecovery("owner-a"))
    }
    @Test fun completedWriteCannotBeReplacedAndStaleReceiptCannotConsumeAnother() {
        val writes = WriteFence()
        val first = TaskCompletionSource<String>()
        val second = TaskCompletionSource<String>()
        val before = writes.beginRead("owner-a")
        writes.start("owner-a") { first.task }
        first.setResult("first write")
        assertThrows(WriteStillPendingException::class.java) { writes.verifyRead(before) }
        val receipt = writes.beginRead("owner-a")
        val stale = writes.beginRead("owner-a")
        assertThrows(WriteStillPendingException::class.java) { writes.start("owner-a") { second.task } }
        assertTrue(writes.recover(receipt))
        writes.start("owner-a") { second.task }
        second.setResult("second write")
        assertThrows(WriteStillPendingException::class.java) { writes.recover(stale) }
        assertTrue(writes.hasRecovery("owner-a"))
        assertTrue(writes.recover(writes.beginRead("owner-a")))
        assertThrows(WriteStillPendingException::class.java) { writes.recover(before) }
        assertFalse(writes.hasRecovery("owner-a"))
    }

    @Test fun failedWriteAndOtherOwnerDoNotBecomeSuccessfulRecovery() {
        val writes = WriteFence()
        val a = TaskCompletionSource<String>()
        val b = TaskCompletionSource<String>()
        writes.start("owner-a") { a.task }
        writes.start("owner-b") { b.task }
        a.setException(IllegalStateException("synthetic rejection"))
        assertFalse(writes.recover(writes.beginRead("owner-a")))
        assertThrows(WriteStillPendingException::class.java) { writes.ensureSettled("owner-b") }
        b.setResult("ok")
        assertTrue(writes.recover(writes.beginRead("owner-b")))
        assertFalse(writes.hasRecovery("owner-b"))
    }
}
