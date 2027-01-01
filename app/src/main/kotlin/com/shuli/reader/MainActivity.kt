package com.shuli.reader

import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.view.KeyEvent
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.mutableStateOf
import androidx.fragment.app.FragmentActivity
import com.shuli.reader.ui.ShuLiReaderApp

class MainActivity : FragmentActivity() {
    private val incomingUrisState = mutableStateOf<List<Uri>>(emptyList())
    private val backgroundTimestampMs = mutableStateOf(0L)
    var volumeKeyInterceptor: ((Int) -> Boolean)? = null

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        val code = event.keyCode
        if (code == KeyEvent.KEYCODE_VOLUME_UP || code == KeyEvent.KEYCODE_VOLUME_DOWN) {
            val interceptor = volumeKeyInterceptor
            if (interceptor != null) {
                if (event.action == KeyEvent.ACTION_DOWN) {
                    if (interceptor(code)) return true
                } else if (event.action == KeyEvent.ACTION_UP) {
                    return true
                }
            }
        }
        return super.dispatchKeyEvent(event)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        if (savedInstanceState == null) {
            extractIncomingTextUris(intent).takeIf { it.isNotEmpty() }?.let {
                incomingUrisState.value = it
            }
        }
        setContent {
            ShuLiReaderApp(
                incomingUris = incomingUrisState.value,
                onConsumeIncomingUris = { incomingUrisState.value = emptyList() },
                backgroundTimestampMs = backgroundTimestampMs.value,
                onClearBackgroundTimestamp = { backgroundTimestampMs.value = 0L },
            )
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        extractIncomingTextUris(intent).takeIf { it.isNotEmpty() }?.let {
            incomingUrisState.value = it
        }
    }

    override fun onStop() {
        super.onStop()
        backgroundTimestampMs.value = System.currentTimeMillis()
    }

    companion object {
        internal fun extractIncomingTextUris(intent: Intent?): List<Uri> {
            if (intent == null) return emptyList()
            return when (intent.action) {
                Intent.ACTION_VIEW -> listOfNotNull(intent.data)
                Intent.ACTION_SEND -> {
                    val stream = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                        intent.getParcelableExtra(Intent.EXTRA_STREAM, Uri::class.java)
                    } else {
                        @Suppress("DEPRECATION")
                        intent.getParcelableExtra(Intent.EXTRA_STREAM)
                    }
                    listOfNotNull(stream)
                }
                Intent.ACTION_SEND_MULTIPLE -> {
                    val streams = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                        intent.getParcelableArrayListExtra(Intent.EXTRA_STREAM, Uri::class.java)
                    } else {
                        @Suppress("DEPRECATION")
                        intent.getParcelableArrayListExtra(Intent.EXTRA_STREAM)
                    }
                    streams.orEmpty()
                }
                else -> emptyList()
            }
        }
    }
}
