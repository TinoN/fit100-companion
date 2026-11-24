package app.fit100companion

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import app.fit100companion.ui.CompanionApp
import app.fit100companion.ui.theme.Fit100CompanionTheme

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        val container = (application as Fit100App).container
        setContent {
            Fit100CompanionTheme {
                CompanionApp(container)
            }
        }
    }
}
