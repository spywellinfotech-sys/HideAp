package com.spywell.photohider

import android.os.Bundle
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // Hidden photos must not show in screenshots or the recent-apps preview.
        window.setFlags(WindowManager.LayoutParams.FLAG_SECURE, WindowManager.LayoutParams.FLAG_SECURE)
        Vault.clearPlay(this)
        setContent { PhotoHiderApp() }
    }

    override fun onStop() {
        super.onStop()
        // Lock whenever the app leaves the screen (except for the photo picker).
        if (!Vault.picking && !isChangingConfigurations) {
            Vault.unlocked = false
            Vault.clearPlay(this)
        }
    }
}
