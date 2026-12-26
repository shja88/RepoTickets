package com.just4apps.tickets

import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.just4apps.tickets.notify.CheckWorker
import com.just4apps.tickets.ui.AppUi
import com.just4apps.tickets.ui.AppViewModel
import com.just4apps.tickets.ui.Screen
import kotlinx.coroutines.launch

class MainActivity : ComponentActivity() {
    private val model: AppViewModel by viewModels()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        if (savedInstanceState == null) openFrom(intent)
        setContent { AppUi(model) }
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) { model.keepUpToDate() }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        openFrom(intent)
    }

    private fun openFrom(intent: Intent) {
        intent.getStringExtra(CheckWorker.EXTRA_TICKET)?.let(model::openTicket)
        if (intent.getBooleanExtra(CheckWorker.EXTRA_SETTINGS, false)) model.open(Screen.Settings)
    }
}
