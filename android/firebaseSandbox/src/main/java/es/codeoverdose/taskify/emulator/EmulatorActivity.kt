package es.codeoverdose.taskify.emulator

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import es.codeoverdose.taskify.client.ClientProfile
import es.codeoverdose.taskify.client.TaskifyApp
import es.codeoverdose.taskify.client.TaskifyViewModel

class EmulatorActivity : ComponentActivity() {
    private val model: TaskifyViewModel by viewModels {
        val context = applicationContext
        viewModelFactory {
            initializer { TaskifyViewModel(ClientProfile.EMULATOR) { gate -> EmulatorBackend.get(context).client(gate) } }
        }
    }
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge(statusBarStyle = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT))
        setContent { TaskifyApp(model) }
    }
}
