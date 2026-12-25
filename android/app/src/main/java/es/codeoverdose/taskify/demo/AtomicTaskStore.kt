package es.codeoverdose.taskify.demo

import android.util.AtomicFile
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileNotFoundException
import java.io.IOException

class AtomicTaskStore(directory: File) : TaskStore {
    private val file = AtomicFile(File(directory, "taskify-demo-v1.json"))
    private fun readBytes(): ByteArray? {
        val input = try { file.openRead() } catch (error: FileNotFoundException) {
            if (!file.baseFile.exists() && !File(file.baseFile.path + ".bak").exists()) return null
            throw error
        }
        return input.use {
            val output = ByteArrayOutputStream()
            val buffer = ByteArray(4096)
            while (true) {
                val count = it.read(buffer)
                if (count < 0) break
                require(output.size() + count <= 1024 * 1024) { "Local file too large" }
                output.write(buffer, 0, count)
            }
            output.toByteArray()
        }
    }
    override fun read(): String? = readBytes()?.toString(Charsets.UTF_8)

    override fun write(content: String) {
        val bytes = content.toByteArray(Charsets.UTF_8)
        require(bytes.size <= 1024 * 1024)
        val stream = file.startWrite()
        try {
            stream.write(bytes)
            stream.fd.sync()
        } catch (error: Exception) {
            file.failWrite(stream)
            throw error
        }
        // finishWrite is void and may log filesystem/rename errors instead of throwing.
        // Never call failWrite after finalization: the new file may already be committed.
        file.finishWrite(stream)
        if (readBytes()?.contentEquals(bytes) != true) throw IOException("Local save could not be confirmed")
    }
}
