package de.cleandroid.pro

import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.viewmodel.compose.viewModel
import de.cleandroid.pro.ui.CleanDroidAppRoot
import de.cleandroid.pro.ui.theme.CleanDroidTheme
import de.cleandroid.pro.ui.viewmodel.CleanDroidViewModel
import de.cleandroid.pro.ui.viewmodel.CleanDroidViewModelFactory

class MainActivity : ComponentActivity() {

    private var autoScanPending by mutableStateOf(false)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT)
        )
        if (savedInstanceState == null && intent?.getBooleanExtra(EXTRA_AUTO_SCAN, false) == true) {
            autoScanPending = true
            intent?.removeExtra(EXTRA_AUTO_SCAN)
        }
        val app = application as CleanDroidApplication
        setContent {
            CleanDroidTheme {
                val vm: CleanDroidViewModel = viewModel(
                    factory = CleanDroidViewModelFactory(app)
                )
                LaunchedEffect(autoScanPending) {
                    if (autoScanPending) {
                        if (!vm.uiState.value.isScanning) {
                            vm.startFullScan()
                        }
                        autoScanPending = false
                    }
                }
                CleanDroidAppRoot(viewModel = vm)
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        if (intent.getBooleanExtra(EXTRA_AUTO_SCAN, false)) {
            autoScanPending = true
            intent.removeExtra(EXTRA_AUTO_SCAN)
        }
    }

    companion object {
        const val EXTRA_AUTO_SCAN = "de.cleandroid.pro.EXTRA_AUTO_SCAN"

        internal fun createAutoScanPendingIntent(context: Context, requestCode: Int): PendingIntent {
            val intent = Intent(context, MainActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
                putExtra(EXTRA_AUTO_SCAN, true)
            }
            return PendingIntent.getActivity(
                context,
                requestCode,
                intent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
        }
    }
}
