package dev.yogamonitor

import android.content.ActivityNotFoundException
import android.os.Bundle
import android.security.KeyChain
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.core.content.ContextCompat
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import dev.yogamonitor.ui.MonitorScreen
import dev.yogamonitor.ui.MonitorViewModel

class MainActivity : ComponentActivity() {
    private val monitor: MonitorViewModel by viewModels {
        viewModelFactory { initializer { MonitorViewModel(application) } }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent { MonitorScreen(monitor, ::selectClientCertificate) }
    }

    private fun selectClientCertificate() {
        val model = monitor
        val selection = model.beginCertificateSelection() ?: return
        val callbackExecutor = ContextCompat.getMainExecutor(applicationContext)
        try {
            KeyChain.choosePrivateKeyAlias(
                this,
                { alias -> callbackExecutor.execute { model.finishCertificateSelection(selection, alias) } },
                null,
                null,
                selection.url.host,
                selection.url.port,
                selection.currentAlias,
            )
        } catch (_: ActivityNotFoundException) {
            model.finishCertificateSelection(selection, null, pickerFailed = true)
        } catch (_: SecurityException) {
            model.finishCertificateSelection(selection, null, pickerFailed = true)
        }
    }
}
