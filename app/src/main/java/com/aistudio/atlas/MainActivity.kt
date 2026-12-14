package com.aistudio.atlas

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.enableEdgeToEdge
import androidx.activity.compose.setContent
import androidx.compose.runtime.remember
import androidx.lifecycle.viewmodel.compose.viewModel
import com.aistudio.atlas.di.AppContainer
import com.aistudio.atlas.presentation.AtlasApp
import com.aistudio.atlas.presentation.AtlasViewModel

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent {
            val container = remember { AppContainer(applicationContext) }
            val viewModel: AtlasViewModel = viewModel(factory = AtlasViewModel.Factory(container))
            AtlasApp(viewModel)
        }
    }
}