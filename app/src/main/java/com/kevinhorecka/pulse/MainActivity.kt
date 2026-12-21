package com.kevinhorecka.pulse

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import com.kevinhorecka.pulse.ui.PulseApp
import com.kevinhorecka.pulse.ui.PulseViewModel

class MainActivity : ComponentActivity() {
    private val vm: PulseViewModel by viewModels()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent { PulseApp(vm) }
    }

    override fun onStop() {
        super.onStop()
        // Never leave the torch burning in the background.
        if (!isChangingConfigurations) vm.cancel()
    }
}
