package com.ylowstone.magicstone

import android.graphics.Color
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import com.ylowstone.magicstone.core.crypto.TokenVault
import com.ylowstone.magicstone.core.ui.MagicstoneTheme

class MainActivity : ComponentActivity() {

    private lateinit var tokenVault: TokenVault

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(Color.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.dark(Color.TRANSPARENT)
        )
        tokenVault = TokenVault(applicationContext)

        setContent {
            MagicstoneTheme {
                MagicstoneApp(vault = tokenVault)
            }
        }
    }
}
