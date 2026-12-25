package es.codeoverdose.taskify.demo

import android.util.AtomicFile
import java.io.File
import java.io.FileNotFoundException
import java.io.ByteArrayOutputStream

class AtomicTaskStore(directory: File) : TaskStore {
    private val file = AtomicFile(File(directory, "taskify-demo-v1.json"))
    override fun read(): String? {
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
            output.toByteArray().toString(Charsets.UTF_8)
        }
    }
    override fun write(content: String) {
        val bytes = content.toByteArray(Charsets.UTF_8)
        require(bytes.size <= 1024 * 1024)
        val stream = file.startWrite()
        try {
            stream.write(bytes)
            stream.fd.sync()
            file.finishWrite(stream)
        } catch (error: Exception) {
            file.failWrite(stream)
            throw error
        }
    }
}
