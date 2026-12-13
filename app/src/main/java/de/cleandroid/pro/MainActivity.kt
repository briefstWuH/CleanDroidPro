package de.cleandroid.pro

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.lifecycle.viewmodel.compose.viewModel
import de.cleandroid.pro.ui.CleanDroidAppRoot
import de.cleandroid.pro.ui.theme.CleanDroidTheme
import de.cleandroid.pro.ui.viewmodel.CleanDroidViewModel
import de.cleandroid.pro.ui.viewmodel.CleanDroidViewModelFactory

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        val app = application as CleanDroidApplication
        setContent {
            CleanDroidTheme {
                val vm: CleanDroidViewModel = viewModel(
                    factory = CleanDroidViewModelFactory(app)
                )
                CleanDroidAppRoot(viewModel = vm)
            }
        }
    }
}
