package com.droidcore.messagecore

import android.Manifest
import android.app.role.RoleManager
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedContent
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.lifecycle.compose.LifecycleResumeEffect
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

class MainActivity : ComponentActivity() {
    /** A conversation or number another app asked for. */
    private var request by mutableStateOf<Intent?>(null)

    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        enableEdgeToEdge()
        if (state == null) request = intent
        setContent { MessagesTheme { App() } }
    }
    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        request = intent
    }

    @androidx.compose.runtime.Composable
    private fun App() {
        val store = remember { Store(applicationContext) }
        var allowed by remember { mutableStateOf(store.allowed()) }
        // 0 is the inbox, -1 a new message, anything else a conversation.
        var page by rememberSaveable { mutableStateOf(0L) }
        var draft by rememberSaveable { mutableStateOf("") }
        var resumed by remember { mutableIntStateOf(0) }
        val ask = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { allowed = store.allowed() }
        val notifications = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {}
        LifecycleResumeEffect(Unit) {
            allowed = store.allowed()
            store.forgetContacts()
            resumed++
            onPauseOrDispose {}
        }
        LaunchedEffect(allowed) {
            if (allowed && Build.VERSION.SDK_INT >= 33 && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) notifications.launch(Manifest.permission.POST_NOTIFICATIONS)
        }
        LaunchedEffect(request, allowed) {
            val intent = request ?: return@LaunchedEffect
            if (!allowed) return@LaunchedEffect
            val thread = intent.getLongExtra(THREAD, 0)
            if (thread > 0) page = thread
            else intent.data?.takeIf { it.scheme in SCHEMES }?.let { uri ->
                val parts = uri.schemeSpecificPart.split('?', limit = 2)
                val people = parts[0].split(',', ';').mapNotNull { Store.number(applicationContext, it) }
                // Only fills the box. Sending always takes a tap.
                draft = intent.getStringExtra("sms_body") ?: intent.getStringExtra(Intent.EXTRA_TEXT) ?: parts.getOrNull(1)?.split('&')?.firstOrNull { it.startsWith("body=") }?.drop(5) ?: ""
                page = if (people.isEmpty()) -1 else withContext(Dispatchers.IO) { store.threadFor(people) }
            }
            // Clearing this restarts the effect, so it has to come last.
            request = null
        }
        if (!allowed) {
            val roles = getSystemService(RoleManager::class.java)
            SetupScreen(roles.isRoleAvailable(RoleManager.ROLE_SMS)) { ask.launch(roles.createRequestRoleIntent(RoleManager.ROLE_SMS)) }
            return
        }
        BackHandler(page != 0L) { page = 0; draft = "" }
        AnimatedContent(page, label = "page") { shown ->
            when (shown) {
                0L -> InboxScreen(store, resumed, { page = it }, { page = -1 })
                -1L -> NewScreen(store, { page = 0 }) { page = it }
                else -> ChatScreen(store, shown, draft, { draft = "" }) { page = 0; draft = "" }
            }
        }
    }

    companion object {
        const val THREAD = "thread"
        private val SCHEMES = setOf("sms", "smsto", "mms", "mmsto")
    }
}
