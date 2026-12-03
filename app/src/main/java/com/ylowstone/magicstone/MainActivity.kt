package com.ylowstone.magicstone

import android.Manifest
import android.graphics.Color
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.ylowstone.magicstone.core.crypto.TokenVault
import com.ylowstone.magicstone.core.storage.StoragePermissionHelper
import com.ylowstone.magicstone.core.ui.MagicstoneTheme

class MainActivity : ComponentActivity() {

    private lateinit var tokenVault: TokenVault
    private var hasStoragePermission by mutableStateOf(false)

    private val legacyStorageLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) {
        hasStoragePermission = StoragePermissionHelper.hasStorageAccess(this)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(Color.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.dark(Color.TRANSPARENT)
        )
        tokenVault = TokenVault(applicationContext)
        hasStoragePermission = StoragePermissionHelper.hasStorageAccess(this)

        setContent {
            MagicstoneTheme {
                MagicstoneApp(
                    vault = tokenVault,
                    hasStoragePermission = hasStoragePermission,
                    onRequestStoragePermission = ::requestStorageAccess
                )
            }
        }
    }

    override fun onResume() {
        super.onResume()
        hasStoragePermission = StoragePermissionHelper.hasStorageAccess(this)
    }

    private fun requestStorageAccess() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            StoragePermissionHelper.openAllFilesAccessSettings(this)
        } else {
            legacyStorageLauncher.launch(
                arrayOf(
                    Manifest.permission.READ_EXTERNAL_STORAGE,
                    Manifest.permission.WRITE_EXTERNAL_STORAGE
                )
            )
        }
    }
}
