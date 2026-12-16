package com.halidelab.app

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Snackbar
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.lifecycle.viewmodel.compose.viewModel
import com.halidelab.app.ui.HalideRoute
import com.halidelab.app.ui.HalideViewModel
import com.halidelab.app.ui.screens.CameraScreen
import com.halidelab.app.ui.screens.FrameDetailScreen
import com.halidelab.app.ui.screens.GrainMicroscopeScreen
import com.halidelab.app.ui.screens.LightTableScreen
import com.halidelab.app.ui.theme.DarkroomElevated
import com.halidelab.app.ui.theme.HalideLabTheme
import com.halidelab.app.ui.theme.ObsidianBg
import com.halidelab.app.ui.theme.SafelightAmber
import com.halidelab.app.ui.theme.SilverCream

class MainActivity : ComponentActivity() {
  override fun onCreate(savedInstanceState: Bundle?) {
    super.onCreate(savedInstanceState)

    enableEdgeToEdge(
      statusBarStyle = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT),
      navigationBarStyle = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT),
    )

    setContent {
      HalideLabTheme {
        val viewModel: HalideViewModel = viewModel()
        val backStack by viewModel.backStack.collectAsState()
        val snackbarHostState = remember { SnackbarHostState() }

        LaunchedEffect(Unit) {
          viewModel.toastEvents.collect { message ->
            snackbarHostState.currentSnackbarData?.dismiss()
            snackbarHostState.showSnackbar(message)
          }
        }

        BackHandler(enabled = backStack.size > 1) {
          viewModel.popBack()
        }

        Surface(
          modifier = Modifier.fillMaxSize(),
          color = ObsidianBg,
        ) {
          Box(modifier = Modifier.fillMaxSize()) {
            when (val current = backStack.last()) {
              HalideRoute.Camera -> CameraScreen(viewModel)
              HalideRoute.LightTable -> LightTableScreen(viewModel)
              is HalideRoute.FrameDetail -> FrameDetailScreen(current.frameId, viewModel)
              is HalideRoute.GrainMicroscope -> GrainMicroscopeScreen(current.frameId, viewModel)
            }

            SnackbarHost(
              hostState = snackbarHostState,
              modifier = Modifier
                .align(Alignment.BottomCenter)
                .navigationBarsPadding()
                .padding(bottom = 86.dp, start = 16.dp, end = 16.dp),
            ) { data ->
              Snackbar(
                snackbarData = data,
                containerColor = DarkroomElevated,
                contentColor = SilverCream,
                actionColor = SafelightAmber,
              )
            }
          }
        }
      }
    }
  }
}
