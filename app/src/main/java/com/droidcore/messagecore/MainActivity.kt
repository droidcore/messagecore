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
import androidx.lifecycle.compose.LifecycleStartEffect
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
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
        val chat = remember { Chat.of(applicationContext) }
        var chatOnly by remember { mutableStateOf(chat.vault.chatOnly) }
        // "" is the inbox. Others are new, account, sms:THREAD and chat:USER.
        var page by rememberSaveable { mutableStateOf("") }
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
        LifecycleStartEffect(Unit) {
            // While the app is open, chat checks every few seconds.
            val job = lifecycleScope.launch(Dispatchers.IO) { while (true) { chat.tryCheck(); delay(2500) } }
            Delivery.schedule(applicationContext)
            onStopOrDispose { job.cancel() }
        }
        LaunchedEffect(allowed || chatOnly) {
            if ((allowed || chatOnly) && Build.VERSION.SDK_INT >= 33 && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) notifications.launch(Manifest.permission.POST_NOTIFICATIONS)
        }
        LaunchedEffect(request, allowed, chatOnly) {
            val intent = request ?: return@LaunchedEffect
            if (!allowed && !chatOnly) return@LaunchedEffect
            val thread = intent.getLongExtra(THREAD, 0)
            val user = intent.getStringExtra(CHAT)
            if (user != null) page = "chat:$user"
            else if (!allowed) Unit
            else if (thread > 0) page = "sms:$thread"
            else intent.data?.takeIf { it.scheme in SCHEMES }?.let { uri ->
                val parts = uri.schemeSpecificPart.split('?', limit = 2)
                val people = parts[0].split(',', ';').mapNotNull { Store.number(applicationContext, it) }
                // Only fills the box. Sending always takes a tap.
                draft = intent.getStringExtra("sms_body") ?: intent.getStringExtra(Intent.EXTRA_TEXT) ?: parts.getOrNull(1)?.split('&')?.firstOrNull { it.startsWith("body=") }?.drop(5) ?: ""
                page = if (people.isEmpty()) "new" else "sms:" + withContext(Dispatchers.IO) { store.threadFor(people) }
            }
            // Clearing this restarts the effect, so it has to come last.
            request = null
        }
        if (!allowed && !chatOnly) {
            val roles = getSystemService(RoleManager::class.java)
            SetupScreen(roles.isRoleAvailable(RoleManager.ROLE_SMS), { chat.vault.chatOnly = true; chatOnly = true; if (chat.signIn.value == null) page = "account" }) { ask.launch(roles.createRequestRoleIntent(RoleManager.ROLE_SMS)) }
            return
        }
        BackHandler(page != "") { page = ""; draft = "" }
        AnimatedContent(page, label = "page") { shown ->
            val home = { page = ""; draft = "" }
            when {
                shown == "" -> InboxScreen(store, resumed) { page = it }
                shown == "new" -> NewScreen(store, allowed, home) { page = it }
                shown == "account" -> AccountScreen(chat, home)
                shown.startsWith("chat:") -> DroidChatScreen(chat, shown.drop(5), home)
                else -> ChatScreen(store, shown.drop(4).toLong(), draft, { draft = "" }, home)
            }
        }
    }

    companion object {
        const val THREAD = "thread"
        const val CHAT = "chat"
        private val SCHEMES = setOf("sms", "smsto", "mms", "mmsto")
    }
}
