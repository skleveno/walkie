package com.scott.walkie

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Snackbar
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp

class MainActivity : ComponentActivity() {
    private val vm: AppViewModel by viewModels()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT),
        )
        setContent {
            WalkieTheme {
                val state by vm.state.collectAsState()
                val snackbar = remember { SnackbarHostState() }
                LaunchedEffect(Unit) {
                    vm.events.collect { message -> if (message != null) snackbar.showSnackbar(message) }
                }
                Box(
                    Modifier
                        .fillMaxSize()
                        .background(WalkieBg)
                        .windowInsetsPadding(WindowInsets.safeDrawing),
                ) {
                    WalkieRoot(state, vm)
                    SnackbarHost(
                        hostState = snackbar,
                        modifier = Modifier
                            .align(Alignment.BottomCenter)
                            .padding(12.dp),
                    ) { data ->
                        Snackbar(
                            snackbarData = data,
                            containerColor = WalkieSurfaceHigh,
                            contentColor = WalkieText,
                            shape = RoundedCornerShape(10.dp),
                        )
                    }
                }
            }
        }
    }

    override fun onStart() {
        super.onStart()
        vm.onForeground(true)
    }

    override fun onStop() {
        vm.onForeground(false)
        super.onStop()
    }
}

@Composable
private fun WalkieRoot(state: UiState, vm: AppViewModel) {
    when (state.stage) {
        Stage.BOOTING -> BootScreen()
        Stage.AUTH -> AuthScreen(state, vm)
        Stage.VERIFY -> VerifyScreen(state, vm)
        Stage.MAIN -> if (state.user != null) MainShell(state, vm) else BootScreen()
    }
}
