package io.github.unlastingr.yanledger

import android.content.Intent
import android.graphics.Color
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import kotlinx.coroutines.flow.MutableStateFlow

class MainActivity : ComponentActivity() {
    private val sharedText = MutableStateFlow<SharedText?>(null)
    private val access = MutableStateFlow(Access(false, false))

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge(statusBarStyle = SystemBarStyle.light(Color.TRANSPARENT, Color.BLACK))
        receive(intent)
        setContent { LedgerApp(inkApplication, sharedText, access) }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        receive(intent)
    }

    override fun onResume() {
        super.onResume()
        access.value = Access(inkApplication.pageAccessGranted(), inkApplication.notificationAccessGranted())
    }

    private fun receive(intent: Intent) {
        if (intent.action != Intent.ACTION_SEND || intent.type != "text/plain") return
        val text = runCatching { intent.getCharSequenceExtra(Intent.EXTRA_TEXT) }.getOrNull()
        sharedText.value = SharedText(text?.takeIf { it.length <= MAX_TEXT_CHARS }?.toString().orEmpty())
        setIntent(Intent(this, MainActivity::class.java))
    }
}

internal class SharedText(val text: String)
internal data class Access(val page: Boolean, val notification: Boolean)
