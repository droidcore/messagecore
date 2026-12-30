package com.droidcore.messagecore

import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.provider.MediaStore
import android.telephony.SmsMessage
import android.text.format.DateUtils
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.lifecycle.compose.LifecycleResumeEffect
import java.io.IOException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.merge
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Lets the video app open its call screen from ours. Android 14 and newer want that said. */
private fun startAllowed() = if (android.os.Build.VERSION.SDK_INT >= 34) android.app.ActivityOptions.makeBasic().setPendingIntentBackgroundActivityStartMode(android.app.ActivityOptions.MODE_BACKGROUND_ACTIVITY_START_ALLOWED).toBundle() else null

/** An encrypted conversation with one DroidCore user. */
@Composable
fun DroidChatScreen(chat: Chat, user: String, back: () -> Unit) {
    val c = LocalContext.current
    val scope = rememberCoroutineScope()
    val version by ChatStore.version.collectAsState()
    val person by produceState<Person?>(null, version) { value = withContext(Dispatchers.IO) { chat.store.person(user) } }
    val messages by produceState<List<ChatMessage>?>(null, version) { value = withContext(Dispatchers.IO) { chat.store.messages(user) } }
    val typing by chat.typing.collectAsState()
    val signedIn by chat.signIn.collectAsState()
    var text by rememberSaveable { mutableStateOf("") }
    var picture by rememberSaveable { mutableStateOf<Uri?>(null) }
    var selected by remember { mutableStateOf<ChatMessage?>(null) }
    var delete by remember { mutableStateOf<ChatMessage?>(null) }
    var photo by remember { mutableStateOf<ChatMessage?>(null) }
    var code by rememberSaveable { mutableStateOf(false) }
    var menu by remember { mutableStateOf(false) }
    var lastTyping by remember { mutableLongStateOf(0L) }
    val problems = remember { SnackbarHostState() }
    val pick = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { it?.let { uri -> picture = uri } }
    var video by remember { mutableStateOf(false) }
    val offline = stringResource(R.string.offline); val failed = stringResource(R.string.error_send)
    val list = rememberLazyListState()
    LifecycleResumeEffect(user) {
        Notifier.visibleChat = user
        video = VideoApp.ready(c)
        Notifier(c).cancelChat(user)
        scope.launch(Dispatchers.IO) { chat.read(user) }
        onPauseOrDispose { Notifier.visibleChat = null }
    }
    LaunchedEffect(messages?.firstOrNull()?.id) { if (list.firstVisibleItemIndex <= 2 || messages?.firstOrNull()?.mine == true) list.animateScrollToItem(0) }
    fun attempt(work: () -> Unit) = scope.launch { try { withContext(Dispatchers.IO) { work() } } catch (e: IOException) { problems.showSnackbar(if (e is ApiException) e.message!! else offline) } }
    val who = person
    Scaffold(snackbarHost = { SnackbarHost(problems) }, topBar = {
        TopAppBar({
            if (who != null) Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Avatar(listOf(Contact(user, who.name, null)), 40.dp)
                Column {
                    Text(who.name, style = MaterialTheme.typography.titleLargeEmphasized, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text(if (user in typing) stringResource(R.string.chat_typing) else "@" + who.username, style = MaterialTheme.typography.bodySmall, color = if (user in typing) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
        }, navigationIcon = { BackButton(back) }, actions = {
            if (video && who?.standing == Standing.ACCEPTED && signedIn != null) IconButton({ scope.launch {
                val open = withContext(Dispatchers.IO) { VideoApp.dial(c, who) }
                try { open?.send(c, 0, null, null, null, null, startAllowed()) } catch (_: android.app.PendingIntent.CanceledException) {}
            } }, shapes = IconButtonDefaults.shapes()) { Icon(painterResource(R.drawable.ic_video), stringResource(R.string.call_video)) }
            IconButton({ menu = true }, shapes = IconButtonDefaults.shapes()) { Icon(painterResource(R.drawable.ic_more), stringResource(R.string.chat_menu)) }
            DropdownMenu(menu, { menu = false }) {
                DropdownMenuItem({ Text(stringResource(R.string.chat_security)) }, { menu = false; code = true })
                DropdownMenuItem({ Text(stringResource(if (who?.standing == Standing.BLOCKED) R.string.chat_unblock else R.string.chat_block)) }, { menu = false; attempt { chat.block(user, who?.standing != Standing.BLOCKED) } })
            }
        })
    }) { space ->
        Column(Modifier.padding(space).consumeWindowInsets(space).imePadding().fillMaxSize(), horizontalAlignment = Alignment.CenterHorizontally) {
            LazyColumn(Modifier.weight(1f).widthIn(max = WIDTH).fillMaxWidth(), list, PaddingValues(16.dp, 8.dp), reverseLayout = true) {
                val all = messages ?: emptyList()
                val lastMine = all.indexOfFirst { it.mine }
                itemsIndexed(all, { _, m -> m.id }) { n, m ->
                    val newer = all.getOrNull(n - 1); val older = all.getOrNull(n + 1)
                    fun joins(a: ChatMessage?, b: ChatMessage?) = a != null && b != null && a.state != ChatState.NOTICE && b.state != ChatState.NOTICE && a.mine == b.mine && sameDay(a.date, b.date) && b.date - a.date < 5 * 60000
                    Column(Modifier.fillMaxWidth().animateItem()) {
                        if (older == null || !sameDay(older.date, m.date)) Text(DateUtils.formatDateTime(c, m.date, DateUtils.FORMAT_SHOW_WEEKDAY or DateUtils.FORMAT_SHOW_DATE), Modifier.fillMaxWidth().padding(top = 20.dp, bottom = 12.dp), textAlign = TextAlign.Center, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        if (m.state == ChatState.NOTICE) Note(m.text)
                        else {
                            val time = DateUtils.formatDateTime(c, m.date, DateUtils.FORMAT_SHOW_TIME)
                            val state = when (m.state) { ChatState.SENDING -> R.string.sending; ChatState.FAILED -> R.string.not_sent; ChatState.SENT -> R.string.chat_sent; ChatState.DELIVERED -> R.string.chat_delivered; ChatState.READ -> R.string.chat_read; else -> null }?.let { stringResource(it) }
                            val below = when { m.state == ChatState.FAILED || m.state == ChatState.SENDING -> state; n == lastMine -> "$time · $state"; joins(m, newer) -> null; else -> time }
                            val body = when (m.photo) { null, Chat.LOCAL -> m.text; Chat.GONE -> listOf(stringResource(R.string.chat_photo_gone), m.text).filter { it.isNotEmpty() }.joinToString("\n"); else -> listOf(stringResource(R.string.chat_photo_wait), m.text).filter { it.isNotEmpty() }.joinToString("\n") }
                            BubbleShape(m.mine, m.state == ChatState.FAILED, body, if (m.photo == Chat.LOCAL) listOf(Uri.fromFile(chat.store.photo(m.id))) else emptyList(), below, joins(older, m), joins(m, newer), null, { photo = m }, { if (m.state == ChatState.FAILED) chat.retry(m) }) { selected = m }
                        }
                    }
                }
                item { Row(Modifier.fillMaxWidth().padding(24.dp, 32.dp, 24.dp, 0.dp), Arrangement.spacedBy(6.dp, Alignment.CenterHorizontally), Alignment.CenterVertically) {
                    Icon(painterResource(R.drawable.ic_lock), null, Modifier.size(14.dp), MaterialTheme.colorScheme.onSurfaceVariant)
                    Text(stringResource(R.string.chat_label, who?.name ?: ""), textAlign = TextAlign.Center, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                } }
            }
            when {
                who == null -> Unit
                signedIn == null -> Note(stringResource(R.string.chat_sign_in_first))
                who.standing == Standing.BLOCKED -> Choice(stringResource(R.string.chat_blocked, who.name), R.string.chat_unblock, null, { attempt { chat.block(user, false) } }) {}
                who.standing == Standing.REQUEST -> Choice(stringResource(R.string.chat_request, who.name, who.username), R.string.chat_accept, R.string.chat_block, { chat.accept(user) }) { attempt { chat.block(user, true) } }
                else -> Composer(text, { new ->
                    if (new.length > text.length && System.currentTimeMillis() - lastTyping > 6000) { lastTyping = System.currentTimeMillis(); scope.launch(Dispatchers.IO) { chat.typing(user) } }
                    text = new.take(8000)
                }, picture, { picture = null }, stringResource(R.string.chat_hint), false, true, { pick.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)) }) {
                    val body = text.trim(); val image = picture
                    text = ""; picture = null
                    scope.launch { try { withContext(Dispatchers.IO) { chat.send(user, body, image) } } catch (_: Exception) { if (text.isEmpty()) text = body; picture = image; problems.showSnackbar(failed) } }
                }
            }
        }
    }
    selected?.let { m ->
        Sheet({ selected = null }) {
            Column(Modifier.padding(16.dp, 0.dp, 16.dp, 24.dp), Arrangement.spacedBy(8.dp)) {
                if (m.text.isNotEmpty()) FilledTonalButton({ c.getSystemService(android.content.ClipboardManager::class.java).setPrimaryClip(android.content.ClipData.newPlainText("", m.text)); selected = null }, shapes = ButtonDefaults.shapes(), modifier = Modifier.fillMaxWidth().heightIn(min = 56.dp)) { Text(stringResource(R.string.copy)) }
                FilledTonalButton({ delete = m; selected = null }, shapes = ButtonDefaults.shapes(), modifier = Modifier.fillMaxWidth().heightIn(min = 56.dp)) { Text(stringResource(R.string.delete)) }
            }
        }
    }
    delete?.let { m -> Confirm(R.string.delete_message, { delete = null }) { scope.launch(Dispatchers.IO) { chat.store.delete(m.id) } } }
    photo?.let { m -> PhotoViewer(chat, m) { photo = null } }
    if (code && who != null) SecuritySheet(chat, who) { code = false }
}

@Composable
private fun Note(text: String) = Text(text, Modifier.widthIn(max = WIDTH).fillMaxWidth().padding(vertical = 12.dp).clip(MaterialTheme.shapes.large).background(MaterialTheme.colorScheme.tertiaryContainer).padding(16.dp, 12.dp), color = MaterialTheme.colorScheme.onTertiaryContainer, style = MaterialTheme.typography.bodyMedium)

@Composable
private fun Choice(text: String, yes: Int, no: Int?, accept: () -> Unit, refuse: () -> Unit) = Column(Modifier.widthIn(max = WIDTH).fillMaxWidth().padding(12.dp).clip(MaterialTheme.shapes.extraLarge).background(MaterialTheme.colorScheme.surfaceContainerHigh).padding(20.dp), Arrangement.spacedBy(16.dp)) {
    Text(text, style = MaterialTheme.typography.bodyLarge)
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Button(accept, shapes = ButtonDefaults.shapes(), modifier = Modifier.heightIn(min = 48.dp)) { Text(stringResource(yes)) }
        if (no != null) FilledTonalButton(refuse, shapes = ButtonDefaults.shapes(), modifier = Modifier.heightIn(min = 48.dp)) { Text(stringResource(no)) }
    }
}

@Composable
private fun SecuritySheet(chat: Chat, person: Person, close: () -> Unit) {
    val offline = stringResource(R.string.offline)
    var problem by remember { mutableStateOf<String?>(null) }
    val code by produceState<String?>(null) { try { value = withContext(Dispatchers.IO) { chat.securityCode(person.user) } } catch (e: IOException) { problem = if (e is ApiException || e.message == null || e.cause == null && e !is java.net.SocketException && e !is java.net.SocketTimeoutException && e !is java.net.UnknownHostException) e.message ?: offline else offline } }
    Sheet(close) {
        Column(Modifier.verticalScroll(rememberScrollState()).padding(24.dp, 0.dp, 24.dp, 32.dp), Arrangement.spacedBy(16.dp)) {
            Text(stringResource(R.string.chat_security), Modifier.semantics { heading() }, style = MaterialTheme.typography.headlineSmallEmphasized)
            Text(stringResource(R.string.chat_security_text, person.name), style = MaterialTheme.typography.bodyMedium)
            val now = code
            if (problem != null) Text(problem!!, color = MaterialTheme.colorScheme.error)
            else if (now == null) LoadingIndicator()
            else {
                Text(now, Modifier.fillMaxWidth().clip(MaterialTheme.shapes.extraLarge).background(MaterialTheme.colorScheme.primaryContainer).padding(20.dp), color = MaterialTheme.colorScheme.onPrimaryContainer, textAlign = TextAlign.Center, style = MaterialTheme.typography.headlineSmall, fontFamily = androidx.compose.ui.text.font.FontFamily.Monospace)
                if (person.verified != null && person.verified != now) Text(stringResource(R.string.chat_changed), color = MaterialTheme.colorScheme.error)
                if (person.verified == now) Text(stringResource(R.string.chat_verified), style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
                Button({ chat.setVerified(person.user, if (person.verified == now) null else now); close() }, shapes = ButtonDefaults.shapes(), modifier = Modifier.fillMaxWidth().heightIn(min = 56.dp)) { Text(stringResource(if (person.verified == now) R.string.chat_unmark else R.string.chat_mark)) }
            }
        }
    }
}

@Composable
private fun PhotoViewer(chat: Chat, m: ChatMessage, close: () -> Unit) = Dialog(close, DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false)) {
    val c = LocalContext.current
    val scope = rememberCoroutineScope()
    var zoom by remember { mutableFloatStateOf(1f) }
    var x by remember { mutableFloatStateOf(0f) }
    var y by remember { mutableFloatStateOf(0f) }
    var saved by remember { mutableStateOf(false) }
    Box(Modifier.fillMaxSize().background(Color.Black).pointerInput(Unit) { detectTransformGestures { _, pan, by, _ -> zoom = (zoom * by).coerceIn(1f, 6f); if (zoom == 1f) { x = 0f; y = 0f } else { x += pan.x; y += pan.y } } }) {
        Photo(Uri.fromFile(chat.store.photo(m.id)), 3000, Modifier.fillMaxSize().graphicsLayer(scaleX = zoom, scaleY = zoom, translationX = x, translationY = y), stringResource(R.string.picture), ContentScale.Fit)
        Row(Modifier.safeDrawingPadding().fillMaxWidth().padding(8.dp), Arrangement.SpaceBetween) {
            FilledTonalIconButton(close, shapes = IconButtonDefaults.shapes()) { Icon(painterResource(R.drawable.ic_close), stringResource(R.string.back)) }
            FilledTonalButton({ scope.launch { saved = withContext(Dispatchers.IO) { save(c, chat, m) } } }, enabled = !saved, colors = ButtonDefaults.filledTonalButtonColors(disabledContainerColor = MaterialTheme.colorScheme.surfaceContainerHigh, disabledContentColor = MaterialTheme.colorScheme.onSurface), shapes = ButtonDefaults.shapes()) { Text(stringResource(if (saved) R.string.saved else R.string.save)) }
        }
    }
}
private fun save(c: Context, chat: Chat, m: ChatMessage): Boolean {
    val file = chat.store.photo(m.id)
    val type = android.graphics.BitmapFactory.Options().apply { inJustDecodeBounds = true }.also { android.graphics.BitmapFactory.decodeFile(file.path, it) }.outMimeType ?: return false
    val uri = c.contentResolver.insert(MediaStore.Images.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY), ContentValues().apply { put(MediaStore.MediaColumns.DISPLAY_NAME, "DroidCore ${m.id.take(8)}"); put(MediaStore.MediaColumns.MIME_TYPE, type) }) ?: return false
    return try { c.contentResolver.openOutputStream(uri)!!.use { out -> file.inputStream().use { it.copyTo(out) } }; true } catch (_: IOException) { c.contentResolver.delete(uri, null, null); false }
}

/** Sign in, or see what is signed in. */
@Composable
fun AccountScreen(chat: Chat, back: () -> Unit) {
    val signedIn by chat.signIn.collectAsState()
    val bar = TopAppBarDefaults.exitUntilCollapsedScrollBehavior()
    Scaffold(Modifier.nestedScroll(bar.nestedScrollConnection), topBar = { LargeFlexibleTopAppBar({ Text(stringResource(R.string.account)) }, navigationIcon = { BackButton(back) }, scrollBehavior = bar) }) { space ->
        Box(Modifier.padding(space).consumeWindowInsets(space).imePadding().fillMaxSize(), Alignment.TopCenter) {
            Column(Modifier.widthIn(max = WIDTH).verticalScroll(rememberScrollState()).padding(16.dp, 8.dp, 16.dp, 32.dp), Arrangement.spacedBy(16.dp)) { signedIn?.let { SignedIn(chat, it) } ?: SignInForm(chat) }
        }
    }
}

@Composable
private fun SignInForm(chat: Chat) {
    val scope = rememberCoroutineScope()
    var username by rememberSaveable { mutableStateOf("") }
    // Not saved anywhere, so it is typed again after the screen is recreated.
    var password by remember { mutableStateOf("") }
    var create by rememberSaveable { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    var problem by remember { mutableStateOf<String?>(null) }
    val offline = stringResource(R.string.offline)
    fun go() { if (busy) return; busy = true; problem = null; scope.launch {
        try { withContext(Dispatchers.IO) { chat.signIn(username.trim(), password, create) } } catch (e: IOException) { problem = if (e is ApiException) e.message else offline } finally { busy = false }
    } }
    val c = LocalContext.current
    var phone by remember { mutableStateOf<String?>(null) }
    // Checked again on return, because the person may have just signed in there.
    LifecycleResumeEffect(Unit) {
        val look = scope.launch { phone = withContext(Dispatchers.IO) { PhoneAccount.name(c) } }
        onPauseOrDispose { look.cancel() }
    }
    fun usePhone() { if (busy) return; busy = true; problem = null; scope.launch {
        try { withContext(Dispatchers.IO) { chat.signInWithPhone() } } catch (e: IOException) { problem = if (e is ApiException) e.message else offline } finally { busy = false }
    } }
    Text(stringResource(R.string.account_intro), style = MaterialTheme.typography.bodyLarge)
    phone?.let { name ->
        Button(::usePhone, shapes = ButtonDefaults.shapes(), enabled = !busy, modifier = Modifier.fillMaxWidth().heightIn(min = 64.dp)) { Text(stringResource(if (busy) R.string.working else R.string.continue_as, name)) }
        Text(stringResource(R.string.other_account), style = MaterialTheme.typography.titleSmallEmphasized, color = MaterialTheme.colorScheme.primary)
    }
    OutlinedTextField(username, { username = it }, Modifier.fillMaxWidth(), label = { Text(stringResource(R.string.username)) }, singleLine = true, shape = MaterialTheme.shapes.large, keyboardOptions = KeyboardOptions(KeyboardCapitalization.None, false, KeyboardType.Ascii, ImeAction.Next))
    OutlinedTextField(password, { password = it }, Modifier.fillMaxWidth(), label = { Text(stringResource(R.string.password)) }, singleLine = true, shape = MaterialTheme.shapes.large, visualTransformation = PasswordVisualTransformation(), keyboardOptions = KeyboardOptions(KeyboardCapitalization.None, false, KeyboardType.Password, ImeAction.Done), keyboardActions = KeyboardActions { go() },
        supportingText = if (create) ({ Text(stringResource(R.string.account_rules)) }) else null)
    problem?.let { Text(it, color = MaterialTheme.colorScheme.error) }
    Button(::go, shapes = ButtonDefaults.shapes(), enabled = !busy && username.isNotBlank() && password.length >= 12, modifier = Modifier.fillMaxWidth().heightIn(min = 64.dp)) { Text(stringResource(if (busy) R.string.working else if (create) R.string.create else R.string.sign_in), style = MaterialTheme.typography.titleMediumEmphasized) }
    TextButton({ create = !create; problem = null }, shapes = ButtonDefaults.shapes(), modifier = Modifier.fillMaxWidth()) { Text(stringResource(if (create) R.string.to_sign_in else R.string.to_create)) }
}

private data class PhoneRow(val device: String, val label: String, val seen: Long, val current: Boolean)

@Composable
private fun SignedIn(chat: Chat, s: Vault.SignIn) {
    val c = LocalContext.current
    val scope = rememberCoroutineScope()
    var receipts by remember { mutableStateOf(chat.vault.receipts) }
    var instant by remember { mutableStateOf(chat.vault.instant) }
    var leaving by remember { mutableStateOf(false) }
    var round by remember { mutableIntStateOf(0) }
    var problem by remember { mutableStateOf<String?>(null) }
    val offline = stringResource(R.string.offline)
    val phones by produceState<List<PhoneRow>?>(null, round) {
        try { value = withContext(Dispatchers.IO) { chat.phones().let { a -> List(a.length()) { i -> a.getJSONObject(i).let { PhoneRow(it.getString("device"), it.getString("label"), it.getLong("last_seen") * 1000, it.getBoolean("current")) } } } } } catch (_: IOException) { problem = offline }
    }
    fun attempt(work: () -> Unit) = scope.launch { problem = null; try { withContext(Dispatchers.IO) { work() }; round++ } catch (e: IOException) { problem = if (e is ApiException) e.message else offline } }
    Text(stringResource(R.string.signed_in_as, s.username), style = MaterialTheme.typography.titleLargeEmphasized)
    problem?.let { Text(it, color = MaterialTheme.colorScheme.error) }
    Group {
        Toggle(R.string.receipts, R.string.receipts_text, receipts) { receipts = it; chat.vault.receipts = it }
        Toggle(R.string.instant, R.string.instant_text, instant) { instant = it; chat.vault.instant = it; Delivery.schedule(c) }
    }
    Text(stringResource(R.string.phones), Modifier.padding(start = 8.dp).semantics { heading() }, style = MaterialTheme.typography.titleSmallEmphasized, color = MaterialTheme.colorScheme.primary)
    Group {
        if (phones == null && problem == null) LoadingIndicator(Modifier.padding(16.dp))
        for (p in phones.orEmpty()) Row(Modifier.fillMaxWidth().clip(MaterialTheme.shapes.extraSmall).background(MaterialTheme.colorScheme.surfaceContainerHigh).padding(20.dp, 14.dp), Arrangement.spacedBy(12.dp), Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(p.label.ifEmpty { p.device }, style = MaterialTheme.typography.titleMedium)
                Text(if (p.current) stringResource(R.string.this_phone) else DateUtils.getRelativeTimeSpanString(p.seen).toString(), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            if (!p.current) TextButton({ attempt { chat.removePhone(p.device) } }, shapes = ButtonDefaults.shapes()) { Text(stringResource(R.string.remove_phone)) }
        }
    }
    Text(stringResource(R.string.privacy), Modifier.padding(start = 8.dp).semantics { heading() }, style = MaterialTheme.typography.titleSmallEmphasized, color = MaterialTheme.colorScheme.primary)
    Text(stringResource(R.string.privacy_text), Modifier.padding(horizontal = 8.dp), style = MaterialTheme.typography.bodyMedium)
    FilledTonalButton({ leaving = true }, shapes = ButtonDefaults.shapes(), modifier = Modifier.fillMaxWidth().heightIn(min = 56.dp)) { Text(stringResource(R.string.sign_out)) }
    if (leaving) AlertDialog({ leaving = false }, { TextButton({ leaving = false; attempt { chat.signOut(false) } }, shapes = ButtonDefaults.shapes()) { Text(stringResource(R.string.keep_chats)) } },
        dismissButton = { TextButton({ leaving = false; attempt { chat.signOut(true) } }, shapes = ButtonDefaults.shapes()) { Text(stringResource(R.string.delete_chats), color = MaterialTheme.colorScheme.error) } },
        title = { Text(stringResource(R.string.sign_out)) }, text = { Text(stringResource(R.string.sign_out_text)) })
}
@Composable
private fun Group(content: @Composable () -> Unit) = Column(Modifier.fillMaxWidth().clip(MaterialTheme.shapes.extraLarge), Arrangement.spacedBy(2.dp)) { content() }
@Composable
private fun Toggle(title: Int, text: Int, on: Boolean, change: (Boolean) -> Unit) = Row(Modifier.fillMaxWidth().clip(MaterialTheme.shapes.extraSmall).background(MaterialTheme.colorScheme.surfaceContainerHigh).toggleable(on, role = Role.Switch, onValueChange = change).padding(20.dp, 16.dp), Arrangement.spacedBy(16.dp), Alignment.CenterVertically) {
    Column(Modifier.weight(1f)) {
        Text(stringResource(title), style = MaterialTheme.typography.titleMedium)
        Text(stringResource(text), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
    Switch(on, null)
}
