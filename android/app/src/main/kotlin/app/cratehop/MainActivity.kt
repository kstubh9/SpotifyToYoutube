package app.cratehop

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.runtime.LaunchedEffect
import app.cratehop.engine.RealCratehop
import app.cratehop.ui.CratehopApp
import app.cratehop.ui.HasCratehop

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge(); super.onCreate(savedInstanceState); val crate = (application as HasCratehop).cratehop
        // The activity is not rebuilt when it turns or changes to dark (see the manifest), so half-typed sign-ins survive. Bar icons follow by hand.
        setContent { val dark = isSystemInDarkTheme(); LaunchedEffect(dark) { enableEdgeToEdge() }; CratehopApp(crate) }
    }
    override fun onStart() { super.onStart(); ((application as HasCratehop).cratehop as? RealCratehop)?.appOpened() }
}
