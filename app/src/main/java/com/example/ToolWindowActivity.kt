package com.example

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import com.example.ui.theme.ArdroidTheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Density
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.material3.*
import androidx.compose.ui.Modifier
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.ViewModelStoreOwner
import com.example.ardroid.ui.ArdroidViewModel
import com.example.ardroid.ui.screens.Ch32vToolsScreen
import com.example.ardroid.ui.screens.Stm8ToolsScreen

/** One ViewModel for every window, so they share the USB connection and last build. */
object SharedStore : ViewModelStoreOwner {
    override val viewModelStore = ViewModelStore()
}

fun ComponentActivity.sharedViewModel(): ArdroidViewModel = ViewModelProvider(
    SharedStore, ViewModelProvider.AndroidViewModelFactory.getInstance(application),
)[ArdroidViewModel::class.java]

fun openToolWindow(context: Context, tool: String) {
    context.startActivity(
        Intent(context, ToolWindowActivity::class.java)
            .setData(Uri.parse("ardroid://tool/$tool"))
            .addFlags(Intent.FLAG_ACTIVITY_NEW_DOCUMENT or Intent.FLAG_ACTIVITY_LAUNCH_ADJACENT),
    )
}

class ToolWindowActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val vm = sharedViewModel()
        val stm8 = intent.data?.lastPathSegment == "stm8"
        title = if (stm8) "ST-Link tools" else "CH32V tools"
        setContent {
            val settings by vm.settings.collectAsState()
            val base = LocalDensity.current
            val zoomed = Density(base.density * settings.uiScalePercent / 100f, base.fontScale)
            CompositionLocalProvider(LocalDensity provides zoomed) { ArdroidTheme(darkTheme = settings.darkTheme) {
                Surface(Modifier.safeDrawingPadding()) {
                    if (stm8) Stm8ToolsScreen(controller = vm.stm8Tools) else Ch32vToolsScreen(controller = vm.ch32vTools)
                }
            } }
        }
    }
}
