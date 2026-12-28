package com.just4apps.tickets

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.just4apps.tickets.ui.AppUi
import com.just4apps.tickets.ui.AppViewModel
import kotlinx.coroutines.launch

class MainActivity : ComponentActivity() {
    private val model: AppViewModel by viewModels()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent { AppUi(model) }
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) { model.keepUpToDate() }
        }
    }

    override fun onStop() {
        super.onStop()
        model.storeDrafts()
    }
}
