package es.codeoverdose.taskify.demo

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

data class DemoUiState(
    val tasks: List<TaskRecord> = emptyList(),
    val loaded: Boolean = false,
    val busy: Boolean = true,
    val error: Int? = null,
    val saved: Boolean = false,
)

class DemoViewModel(application: Application) : AndroidViewModel(application) {
    private val repository = DemoRepository(AtomicTaskStore(application.filesDir))
    private val mutableState = MutableStateFlow(DemoUiState())
    val state = mutableState.asStateFlow()

    init { reload() }

    fun reload() {
        mutableState.value = mutableState.value.copy(busy = true, error = null, saved = false)
        viewModelScope.launch {
            try {
                val tasks = withContext(Dispatchers.IO) { repository.list() }
                mutableState.value = DemoUiState(tasks = tasks, loaded = true, busy = false)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                mutableState.value = mutableState.value.copy(loaded = false, busy = false, error = R.string.load_error)
            }
        }
    }

    fun create(text: String, onSaved: () -> Unit) {
        if (text.trim().length !in 3..500) {
            mutableState.value = mutableState.value.copy(error = R.string.invalid_error, saved = false)
            return
        }
        mutate({ repository.create(text) }, onSaved)
    }

    fun setCompleted(id: String, completed: Boolean) = mutate({ repository.setCompleted(id, completed) })

    private fun mutate(operation: () -> List<TaskRecord>, onSaved: () -> Unit = {}) {
        val before = mutableState.value
        if (!before.loaded || before.busy) return
        mutableState.value = before.copy(busy = true, error = null, saved = false)
        viewModelScope.launch {
            try {
                val updated = withContext(Dispatchers.IO) { operation() }
                mutableState.value = DemoUiState(updated, loaded = true, busy = false, saved = true)
                onSaved()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: DemoLimitException) {
                mutableState.value = before.copy(busy = false, error = R.string.limit_error, saved = false)
            } catch (_: Exception) {
                mutableState.value = before.copy(loaded = false, busy = false, error = R.string.save_error, saved = false)
            }
        }
    }
}
