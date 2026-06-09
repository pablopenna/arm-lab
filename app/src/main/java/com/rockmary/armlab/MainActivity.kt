package com.rockmary.armlab

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import com.rockmary.armlab.ui.EditorScreen
import com.rockmary.armlab.ui.theme.ARMLabTheme

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent {
            ARMLabTheme {
                EditorScreen()
            }
        }
    }
}
