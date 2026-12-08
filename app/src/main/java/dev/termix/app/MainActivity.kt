package dev.termix.app

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import dev.termix.app.engine.CommandAlertNotifier
import dev.termix.app.ui.TermixApp
import dev.termix.app.ui.TermixViewModel

class MainActivity : ComponentActivity() {

    private val viewModel: TermixViewModel by viewModels()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        CommandAlertNotifier.ensureChannel(this)
        enableEdgeToEdge()

        lifecycle.addObserver(
            LifecycleEventObserver { _, event ->
                when (event) {
                    Lifecycle.Event.ON_START -> viewModel.setAppInBackground(false)
                    Lifecycle.Event.ON_STOP -> viewModel.setAppInBackground(true)
                    else -> Unit
                }
            }
        )

        if (savedInstanceState == null) {
            viewModel.handleIncomingIntent(intent)
        }

        addOnNewIntentListener { newIntent ->
            setIntent(newIntent)
            viewModel.handleIncomingIntent(newIntent)
        }

        setContent {
            TermixApp(viewModel = viewModel)
        }
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        viewModel.onAppWindowFocusChanged(hasFocus)
    }
}
