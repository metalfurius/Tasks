package es.codeoverdose.taskify.demo

import java.io.IOException
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import org.junit.Assert.*
import org.junit.Test

class DemoRepositoryTest {
    private class MemoryStore : TaskStore {
        var content: String? = null
        var fail = false
        override fun read() = content
        override fun write(content: String) {
            if (fail) throw IOException("Synthetic write failure")
            this.content = content
        }
    }
    @Test fun createCompleteReopenAndColdRepositoryRead() {
        val store = MemoryStore()
        val repository = DemoRepository(store, newId = { "local-1" }, now = { TaskInstant(1798196400, 0) })
        assertTrue(repository.list().isEmpty())
        assertEquals("Tarea local", repository.create("  Tarea local  ").single().text)
        assertTrue(repository.setCompleted("local-1", true).single().completed)
        assertTrue(DemoRepository(store).list().single().completed)
        assertFalse(DemoRepository(store).setCompleted("local-1", false).single().completed)
        assertEquals("local-1", DemoRepository(store).list().single().id)
    }
    @Test fun failedSaveRetainsExactPersistedPreviousVersion() {
        val store = MemoryStore()
        val repository = DemoRepository(store, newId = { "local-1" })
        repository.create("Tarea válida")
        val before = store.content
        store.fail = true
        assertThrows(IOException::class.java) { repository.setCompleted("local-1", true) }
        assertEquals(before, store.content)
        assertFalse(repository.list().single().completed)
    }
    @Test fun corruptOrForeignStoreIsNotSilentlyOverwritten() {
        val store = MemoryStore().apply { content = "{invalid" }
        val before = store.content
        assertThrows(Exception::class.java) { DemoRepository(store).create("Tarea válida") }
        assertEquals(before, store.content)
        val foreign = TaskRecord("foreign", "Otra cuenta", false, "synthetic-user-b", 0.0, TaskInstant(10, 0), null)
        store.content = TaskCodec.encode(listOf(foreign))
        assertThrows(IllegalArgumentException::class.java) { DemoRepository(store).list() }
        assertEquals(TaskCodec.encode(listOf(foreign)), store.content)
    }
    @Test fun demoCapacityIsBounded() {
        val store = MemoryStore()
        var sequence = 0
        val repository = DemoRepository(store, newId = { "local-" + sequence++ })
        repeat(MAX_DEMO_TASKS) { repository.create("Tarea número " + it) }
        assertThrows(DemoLimitException::class.java) { repository.create("Una tarea más") }
        assertEquals(MAX_DEMO_TASKS, repository.list().size)
    }
    @Test fun concurrentRepositoryInstancesCannotOverwriteEachOther() {
        val store = MemoryStore()
        val executor = Executors.newFixedThreadPool(4)
        try {
            val futures = (1..40).map { index ->
                executor.submit {
                    DemoRepository(store, newId = { "concurrent-" + index }).create("Tarea concurrente " + index)
                }
            }
            futures.forEach { it.get(15, TimeUnit.SECONDS) }
            val tasks = DemoRepository(store).list()
            assertEquals(40, tasks.size)
            assertEquals(40, tasks.map { it.id }.distinct().size)
        } finally {
            executor.shutdownNow()
        }
    }
}
