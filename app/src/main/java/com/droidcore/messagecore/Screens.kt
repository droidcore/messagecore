package com.droidcore.messagecore

import android.net.Uri
import android.telephony.SmsMessage
import android.text.format.DateUtils
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.clickable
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
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.merge
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

internal val WIDTH = 720.dp

@Composable
fun SetupScreen(possible: Boolean, chatOnly: () -> Unit, ask: () -> Unit) = Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.primaryContainer) {
    Column(Modifier.safeDrawingPadding().verticalScroll(rememberScrollState()).padding(24.dp), Arrangement.Center, Alignment.CenterHorizontally) {
        Box(Modifier.size(152.dp).clip(MaterialShapes.Cookie9Sided.toShape()).background(MaterialTheme.colorScheme.primary), Alignment.Center) {
            Icon(painterResource(R.drawable.ic_chat), null, Modifier.size(64.dp), MaterialTheme.colorScheme.onPrimary)
        }
        Spacer(Modifier.height(32.dp))
        Text(stringResource(R.string.setup_title), Modifier.semantics { heading() }, style = MaterialTheme.typography.displaySmallEmphasized, textAlign = TextAlign.Center)
        Spacer(Modifier.height(12.dp))
        Text(stringResource(if (possible) R.string.setup_text else R.string.setup_no_sms), Modifier.widthIn(max = 480.dp), style = MaterialTheme.typography.bodyLarge, textAlign = TextAlign.Center)
        Spacer(Modifier.height(32.dp))
        if (possible) Button(ask, shapes = ButtonDefaults.shapes(), modifier = Modifier.heightIn(min = 64.dp), contentPadding = PaddingValues(horizontal = 32.dp)) { Text(stringResource(R.string.setup_button), style = MaterialTheme.typography.titleMediumEmphasized) }
        Spacer(Modifier.height(12.dp))
        TextButton(chatOnly, shapes = ButtonDefaults.shapes(), modifier = Modifier.heightIn(min = 48.dp)) { Text(stringResource(R.string.setup_chat_only)) }
    }
}

@Composable
internal fun BackButton(back: () -> Unit) = IconButton(back, shapes = IconButtonDefaults.shapes()) { Icon(painterResource(R.drawable.ic_back), stringResource(R.string.back)) }

@Composable
fun InboxScreen(store: Store, resumed: Int, open: (String) -> Unit) {
    val c = LocalContext.current
    val all by produceState<List<Conversation>?>(null, resumed) { merge(store.changes(), ChatStore.version.map {}).conflate().collect { value = withContext(Dispatchers.IO) { inbox(c, store) } } }
    var search by rememberSaveable { mutableStateOf("") }
    var delete by remember { mutableStateOf<Conversation?>(null) }
    val scope = rememberCoroutineScope()
    val list = rememberLazyListState()
    val bar = TopAppBarDefaults.exitUntilCollapsedScrollBehavior()
    Scaffold(Modifier.nestedScroll(bar.nestedScrollConnection), containerColor = MaterialTheme.colorScheme.surfaceContainer,
        topBar = { LargeFlexibleTopAppBar({ Text(stringResource(R.string.app_name)) }, actions = { IconButton({ open("account") }, shapes = IconButtonDefaults.shapes()) { Icon(painterResource(R.drawable.ic_person), stringResource(R.string.account)) } }, scrollBehavior = bar, colors = TopAppBarDefaults.topAppBarColors(containerColor = MaterialTheme.colorScheme.surfaceContainer, scrolledContainerColor = MaterialTheme.colorScheme.surfaceContainer)) },
        floatingActionButton = {
            MediumExtendedFloatingActionButton({ Text(stringResource(R.string.start_chat)) }, { Icon(painterResource(R.drawable.ic_chat), stringResource(R.string.start_chat)) }, { open("new") }, expanded = remember { derivedStateOf { list.firstVisibleItemIndex == 0 } }.value)
        }) { space ->
        val shown = all?.filter { search.isBlank() || it.title.contains(search.trim(), true) || it.snippet.contains(search.trim(), true) || it.people.any { p -> p.address.contains(search.trim()) } }
        LazyColumn(Modifier.fillMaxSize(), list, PaddingValues(16.dp, space.calculateTopPadding(), 16.dp, space.calculateBottomPadding() + 112.dp), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(2.dp)) {
            if (!all.isNullOrEmpty()) item("search") {
                TextField(search, { search = it }, Modifier.widthIn(max = WIDTH).fillMaxWidth().padding(bottom = 14.dp), placeholder = { Text(stringResource(R.string.search)) }, leadingIcon = { Icon(painterResource(R.drawable.ic_search), null) },
                    singleLine = true, shape = RoundedCornerShape(28.dp), colors = plain(MaterialTheme.colorScheme.surfaceBright))
            }
            when {
                shown == null -> item { LoadingIndicator(Modifier.padding(top = 96.dp).size(64.dp)) }
                shown.isEmpty() -> item {
                    Column(Modifier.padding(top = 72.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                        Text(stringResource(if (all!!.isEmpty()) R.string.inbox_empty else R.string.no_results), style = MaterialTheme.typography.headlineSmallEmphasized)
                        if (all!!.isEmpty()) Text(stringResource(R.string.inbox_empty_text), Modifier.padding(top = 8.dp), color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
                else -> itemsIndexed(shown, { _, it -> it.page }) { n, it ->
                    ConversationRow(it, segment(n, shown.size), Modifier.animateItem(), { open(it.page) }) { delete = it }
                }
            }
        }
    }
    delete?.let { gone -> Confirm(R.string.delete_conversation, { delete = null }) { scope.launch(Dispatchers.IO) { if (gone.user != null) ChatStore.of(c).deleteChat(gone.user) else store.deleteConversation(gone.thread) } } }
}
private fun segment(n: Int, size: Int): RoundedCornerShape {
    val top = if (n == 0) 24.dp else 4.dp
    val bottom = if (n == size - 1) 24.dp else 4.dp
    return RoundedCornerShape(top, top, bottom, bottom)
}
@Composable
internal fun plain(fill: androidx.compose.ui.graphics.Color) = TextFieldDefaults.colors(focusedContainerColor = fill, unfocusedContainerColor = fill, focusedIndicatorColor = androidx.compose.ui.graphics.Color.Transparent, unfocusedIndicatorColor = androidx.compose.ui.graphics.Color.Transparent)

@Composable
private fun ConversationRow(it: Conversation, shape: RoundedCornerShape, modifier: Modifier, open: () -> Unit, hold: () -> Unit) {
    val c = LocalContext.current
    val weight = if (it.unread) FontWeight.Bold else FontWeight.Normal
    val unread = stringResource(R.string.unread)
    // With large text the time goes under the message, so names keep their room.
    val large = LocalDensity.current.fontScale > 1.3f
    val time = @Composable { Text(shortDate(c, it.date), style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant) }
    Row(modifier.widthIn(max = WIDTH).fillMaxWidth().clip(shape).background(MaterialTheme.colorScheme.surfaceBright).combinedClickable(onLongClickLabel = stringResource(R.string.delete), onLongClick = hold, onClick = open)
        .padding(16.dp, 14.dp), Arrangement.spacedBy(16.dp), Alignment.CenterVertically) {
        Avatar(it.people)
        Column(Modifier.weight(1f)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(it.title, Modifier.weight(1f, false), style = MaterialTheme.typography.titleMedium, fontWeight = if (it.unread) FontWeight.Bold else FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                if (it.user != null) Icon(painterResource(R.drawable.ic_lock), stringResource(R.string.encrypted), Modifier.size(14.dp), MaterialTheme.colorScheme.primary)
            }
            Text(it.snippet.ifEmpty { stringResource(R.string.picture) }, style = MaterialTheme.typography.bodyMedium, fontWeight = weight, color = if (it.unread) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 2, overflow = TextOverflow.Ellipsis)
            if (large) time()
        }
        Column(horizontalAlignment = Alignment.End, verticalArrangement = Arrangement.spacedBy(8.dp)) {
            if (!large) time()
            if (it.unread) Box(Modifier.size(12.dp).clip(MaterialTheme.shapes.extraLarge).background(MaterialTheme.colorScheme.primary).semantics { contentDescription = unread })
        }
    }
}
private fun shortDate(c: android.content.Context, date: Long): String = when {
    DateUtils.isToday(date) -> DateUtils.formatDateTime(c, date, DateUtils.FORMAT_SHOW_TIME)
    System.currentTimeMillis() - date < 6 * DateUtils.DAY_IN_MILLIS -> DateUtils.formatDateTime(c, date, DateUtils.FORMAT_SHOW_WEEKDAY or DateUtils.FORMAT_ABBREV_WEEKDAY)
    else -> DateUtils.formatDateTime(c, date, DateUtils.FORMAT_SHOW_DATE or DateUtils.FORMAT_ABBREV_MONTH)
}

@Composable
internal fun Confirm(title: Int, close: () -> Unit, yes: () -> Unit) = AlertDialog(close, { TextButton({ close(); yes() }, shapes = ButtonDefaults.shapes()) { Text(stringResource(R.string.delete), color = MaterialTheme.colorScheme.error) } },
    dismissButton = { TextButton(close, shapes = ButtonDefaults.shapes()) { Text(stringResource(R.string.cancel)) } }, title = { Text(stringResource(title)) }, text = { Text(stringResource(R.string.delete_text)) })

@Composable
fun NewScreen(store: Store, sms: Boolean, back: () -> Unit, open: (String) -> Unit) {
    val chat = Chat.of(LocalContext.current)
    val signedIn by chat.signIn.collectAsState()
    var problem by remember { mutableStateOf<String?>(null) }
    val offline = stringResource(R.string.offline)
    val c = LocalContext.current
    val scope = rememberCoroutineScope()
    var typed by rememberSaveable { mutableStateOf("") }
    var chosen by rememberSaveable { mutableStateOf(listOf<String>()) }
    val found by produceState(emptyList<Contact>(), typed) { value = withContext(Dispatchers.IO) { store.searchContacts(typed.trim()) } }
    val number = if (sms) Store.number(c, typed) else null
    val focus = remember { FocusRequester() }
    LaunchedEffect(Unit) { focus.requestFocus() }
    fun add(address: String) { val n = Store.number(c, address) ?: return; if (n !in chosen) chosen = chosen + n; typed = "" }
    fun next() { val all = if (number != null && number !in chosen) chosen + number else chosen; if (all.isNotEmpty()) scope.launch { open("sms:" + withContext(Dispatchers.IO) { store.threadFor(all) }) } }
    Scaffold(topBar = { TopAppBar({ Text(stringResource(R.string.new_title)) }, navigationIcon = { BackButton(back) }, actions = {
        Button(::next, shapes = ButtonDefaults.shapes(), enabled = chosen.isNotEmpty() || number != null, modifier = Modifier.padding(end = 12.dp)) { Text(stringResource(R.string.new_next)) }
    }) }) { space ->
        Column(Modifier.padding(space).consumeWindowInsets(space).imePadding().fillMaxSize(), horizontalAlignment = Alignment.CenterHorizontally) {
            Column(Modifier.widthIn(max = WIDTH).padding(horizontal = 16.dp)) {
                TextField(typed, { typed = it; problem = null }, Modifier.fillMaxWidth().focusRequester(focus), placeholder = { Text(stringResource(R.string.new_to)) }, singleLine = true, shape = RoundedCornerShape(28.dp), colors = plain(MaterialTheme.colorScheme.surfaceContainerHigh),
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Next), keyboardActions = KeyboardActions { next() })
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    for (address in chosen) {
                        val name = remember(address) { store.contact(address).title }
                        InputChip(true, { chosen = chosen - address }, { Text(name) }, trailingIcon = { Icon(painterResource(R.drawable.ic_close), stringResource(R.string.remove, name), Modifier.size(18.dp)) })
                    }
                }
                LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(top = 12.dp, bottom = 24.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    val rows = (if (number != null && found.none { Store.number(c, it.address) == number }) listOf(Contact(number, null, null)) else emptyList()) + if (sms) found else emptyList()
                    val name = typed.trim().removePrefix("@")
                    if (chosen.isEmpty() && (signedIn == null || USERNAME.matches(name))) item("droidcore") {
                        ListRow(if (signedIn == null) stringResource(R.string.chat_sign_in_first) else stringResource(R.string.chat_find, name), problem ?: stringResource(if (signedIn == null) R.string.chat_sign_in_text else R.string.chat_find_text), problem != null) {
                            if (signedIn == null) open("account") else scope.launch {
                                try { open("chat:" + withContext(Dispatchers.IO) { chat.find(name) }.user) } catch (e: java.io.IOException) { problem = if (e is ApiException) e.message else offline }
                            }
                        }
                    }
                    if (sms && typed.isBlank() && rows.isEmpty() && chosen.isEmpty()) item { Text(stringResource(R.string.new_no_contacts), Modifier.padding(8.dp, 24.dp), color = MaterialTheme.colorScheme.onSurfaceVariant) }
                    itemsIndexed(rows) { n, it ->
                        Row(Modifier.fillMaxWidth().clip(segment(n, rows.size)).background(MaterialTheme.colorScheme.surfaceContainer).clickable { add(it.address) }.padding(16.dp, 12.dp), Arrangement.spacedBy(16.dp), Alignment.CenterVertically) {
                            Avatar(listOf(it), 44.dp)
                            Column {
                                Text(if (it.name == null) stringResource(R.string.new_number, it.title) else it.name, style = MaterialTheme.typography.titleMedium)
                                if (it.name != null) Text(it.address, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
fun ChatScreen(store: Store, thread: Long, draft: String, draftUsed: () -> Unit, back: () -> Unit) {
    val c = LocalContext.current
    val scope = rememberCoroutineScope()
    val people by produceState(emptyList<Contact>(), thread) { value = withContext(Dispatchers.IO) { store.addresses(thread).map(store::contact) } }
    val messages by produceState<List<Message>?>(null, thread) { store.changes().collect { value = withContext(Dispatchers.IO) { store.messages(thread) } } }
    var text by rememberSaveable { mutableStateOf("") }
    // A link can also arrive while its conversation is already open.
    LaunchedEffect(draft) { if (draft.isNotEmpty()) { text = draft; draftUsed() } }
    var picture by rememberSaveable { mutableStateOf<Uri?>(null) }
    var selected by remember { mutableStateOf<Message?>(null) }
    var delete by remember { mutableStateOf<Message?>(null) }
    val problems = remember { SnackbarHostState() }
    val pick = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { it?.let { uri -> picture = uri } }
    val failed = stringResource(R.string.error_send)
    val copied = stringResource(R.string.copy)
    val list = rememberLazyListState()
    androidx.lifecycle.compose.LifecycleResumeEffect(thread) {
        Notifier.visible = thread
        Notifier(c).cancel(thread)
        onPauseOrDispose { Notifier.visible = null }
    }
    LaunchedEffect(messages?.firstOrNull()?.key) {
        if (Notifier.visible == thread) withContext(Dispatchers.IO) { store.markRead(thread) }
        if (list.firstVisibleItemIndex <= 2 || messages?.firstOrNull()?.mine == true) list.animateScrollToItem(0)
    }
    fun send(body: String, image: Uri?) = scope.launch {
        try { withContext(Dispatchers.IO) { Sender(c.applicationContext).send(people.map { it.address }, body, image) } }
        catch (_: Exception) { if (text.isEmpty()) text = body; picture = image; problems.showSnackbar(failed) }
    }
    Scaffold(snackbarHost = { SnackbarHost(problems) }, topBar = {
        TopAppBar({
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                if (people.isNotEmpty()) Avatar(people, 40.dp)
                Text(people.joinToString { it.title }, style = MaterialTheme.typography.titleLargeEmphasized, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }, navigationIcon = { BackButton(back) })
    }) { space ->
        Column(Modifier.padding(space).consumeWindowInsets(space).imePadding().fillMaxSize(), horizontalAlignment = Alignment.CenterHorizontally) {
            LazyColumn(Modifier.weight(1f).widthIn(max = WIDTH).fillMaxWidth(), list, PaddingValues(16.dp, 8.dp), reverseLayout = true) {
                val all = messages ?: emptyList()
                itemsIndexed(all, { _, m -> m.key }) { n, m ->
                    // The list is newest first.
                    val newer = all.getOrNull(n - 1); val older = all.getOrNull(n + 1)
                    val day = older == null || !sameDay(older.date, m.date)
                    Column(Modifier.fillMaxWidth().animateItem()) {
                        if (day) Text(DateUtils.formatDateTime(c, m.date, DateUtils.FORMAT_SHOW_WEEKDAY or DateUtils.FORMAT_SHOW_DATE), Modifier.fillMaxWidth().padding(top = 20.dp, bottom = 12.dp), textAlign = TextAlign.Center, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        Bubble(m, !day && together(older!!, m), newer != null && sameDay(newer.date, m.date) && together(m, newer), if (people.size > 1 && !m.mine) m.sender?.let { store.contact(it).title } else null,
                            { if (m.state == State.FAILED || m.state == State.TO_DOWNLOAD) scope.launch(Dispatchers.IO) { try { Sender(c.applicationContext).retry(m, people.map { it.address }) } catch (_: Exception) { problems.showSnackbar(failed) } } }) { selected = m }
                    }
                }
                item { Text(stringResource(R.string.sms_label), Modifier.fillMaxWidth().padding(24.dp, 32.dp, 24.dp, 0.dp), textAlign = TextAlign.Center, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
            }
            Composer(text, { text = it }, picture, { picture = null }, stringResource(if (people.size > 1) R.string.message_hint_group else R.string.message_hint), people.size == 1, people.isNotEmpty(), { pick.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)) }) {
                val body = text.trim(); val image = picture
                text = ""; picture = null
                send(body, image)
            }
        }
    }
    selected?.let { m ->
        Sheet({ selected = null }) {
            Column(Modifier.padding(16.dp, 0.dp, 16.dp, 24.dp), Arrangement.spacedBy(8.dp)) {
                if (m.text.isNotEmpty()) FilledTonalButton({
                    c.getSystemService(android.content.ClipboardManager::class.java).setPrimaryClip(android.content.ClipData.newPlainText(copied, m.text)); selected = null
                }, shapes = ButtonDefaults.shapes(), modifier = Modifier.fillMaxWidth().heightIn(min = 56.dp)) { Text(stringResource(R.string.copy)) }
                FilledTonalButton({ delete = m; selected = null }, shapes = ButtonDefaults.shapes(), modifier = Modifier.fillMaxWidth().heightIn(min = 56.dp)) { Text(stringResource(R.string.delete)) }
            }
        }
    }
    delete?.let { m -> Confirm(R.string.delete_message, { delete = null }) { scope.launch(Dispatchers.IO) { store.delete(m) } } }
}
private fun together(a: Message, b: Message) = a.mine == b.mine && a.sender == b.sender && b.date - a.date < 5 * 60000
internal fun sameDay(a: Long, b: Long): Boolean {
    val zone = java.time.ZoneId.systemDefault()
    return java.time.Instant.ofEpochMilli(a).atZone(zone).toLocalDate() == java.time.Instant.ofEpochMilli(b).atZone(zone).toLocalDate()
}

/** Bubbles from the same person join up, with small corners between them. */
@Composable
private fun Bubble(m: Message, joinsOlder: Boolean, joinsNewer: Boolean, name: String?, tap: () -> Unit, hold: () -> Unit) {
    val c = LocalContext.current
    val below = when (m.state) {
        State.SENDING -> stringResource(R.string.sending)
        State.FAILED -> stringResource(R.string.not_sent)
        else -> if (joinsNewer) null else DateUtils.formatDateTime(c, m.date, DateUtils.FORMAT_SHOW_TIME)
    }
    BubbleShape(m.mine, m.state == State.FAILED, if (m.state == State.TO_DOWNLOAD) stringResource(R.string.tap_download) else m.text, m.images, below, joinsOlder, joinsNewer, name, null, tap, hold)
}

@Composable
internal fun BubbleShape(mine: Boolean, failed: Boolean, body: String, images: List<Uri>, below: String?, joinsOlder: Boolean, joinsNewer: Boolean, name: String?, openPhoto: ((Uri) -> Unit)?, tap: () -> Unit, hold: () -> Unit) {
    val big = 22.dp; val small = 6.dp
    val top = if (joinsOlder) small else big; val bottom = if (joinsNewer) small else big
    val shape = if (mine) RoundedCornerShape(big, top, bottom, big) else RoundedCornerShape(top, big, big, bottom)
    val scheme = MaterialTheme.colorScheme
    val fill = when { failed -> scheme.errorContainer; mine -> scheme.primary; else -> scheme.surfaceContainerHigh }
    val ink = when { failed -> scheme.onErrorContainer; mine -> scheme.onPrimary; else -> scheme.onSurface }
    Column(Modifier.fillMaxWidth().padding(top = if (joinsOlder) 2.dp else 10.dp), horizontalAlignment = if (mine) Alignment.End else Alignment.Start) {
        if (name != null && !joinsOlder) Text(name, Modifier.padding(start = 12.dp, bottom = 4.dp), style = MaterialTheme.typography.labelMedium, color = scheme.onSurfaceVariant)
        Column(Modifier.widthIn(max = 320.dp).clip(shape).background(fill).combinedClickable(onLongClick = hold, onClick = tap)) {
            for (image in images) Photo(image, 960, (if (openPhoto != null) Modifier.combinedClickable(onLongClick = hold) { openPhoto(image) } else Modifier).fillMaxWidth().heightIn(min = 120.dp, max = 360.dp), stringResource(R.string.picture))
            if (body.isNotEmpty()) Text(body, Modifier.padding(16.dp, 10.dp), color = ink, style = MaterialTheme.typography.bodyLarge)
        }
        if (below != null) Text(below, Modifier.padding(12.dp, 4.dp), style = MaterialTheme.typography.labelSmall, color = if (failed) scheme.error else scheme.onSurfaceVariant)
    }
}

@Composable
internal fun Composer(text: String, change: (String) -> Unit, picture: Uri?, removePicture: () -> Unit, hint: String, count: Boolean, ready: Boolean, pick: () -> Unit, send: () -> Unit) {
    Column(Modifier.widthIn(max = WIDTH).padding(12.dp, 8.dp)) {
        if (picture != null) Box(Modifier.padding(bottom = 8.dp)) {
            Photo(picture, 480, Modifier.size(120.dp).clip(MaterialTheme.shapes.extraLarge), stringResource(R.string.picture))
            FilledTonalIconButton(removePicture, shapes = IconButtonDefaults.shapes(), modifier = Modifier.align(Alignment.TopEnd)) { Icon(painterResource(R.drawable.ic_close), stringResource(R.string.remove_picture)) }
        }
        Row(verticalAlignment = Alignment.Bottom, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            FilledTonalIconButton(pick, shapes = IconButtonDefaults.shapes(), modifier = Modifier.size(56.dp)) { Icon(painterResource(R.drawable.ic_image), stringResource(R.string.add_picture)) }
            val parts = remember(text) { if (text.length < 100) null else SmsMessage.calculateLength(text, false) }
            TextField(text, change, Modifier.weight(1f), placeholder = { Text(hint) }, maxLines = 6, shape = RoundedCornerShape(28.dp), colors = plain(MaterialTheme.colorScheme.surfaceContainerHigh),
                supportingText = if (parts != null && count && picture == null && (parts[0] > 1 || parts[2] < 20)) ({ Text(stringResource(R.string.characters, parts[2], parts[0])) }) else null,
                keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences))
            FilledIconButton(send, shapes = IconButtonDefaults.shapes(), enabled = ready && (text.isNotBlank() || picture != null), modifier = Modifier.size(56.dp)) { Icon(painterResource(R.drawable.ic_send), stringResource(R.string.send)) }
        }
    }
}

private val USERNAME = Regex("[A-Za-z0-9_][A-Za-z0-9_.-]{2,31}")

@Composable
private fun ListRow(title: String, text: String, error: Boolean, tap: () -> Unit) {
    val ink = if (error) MaterialTheme.colorScheme.onErrorContainer else MaterialTheme.colorScheme.onPrimaryContainer
    Row(Modifier.padding(bottom = 10.dp).fillMaxWidth().clip(RoundedCornerShape(24.dp)).background(if (error) MaterialTheme.colorScheme.errorContainer else MaterialTheme.colorScheme.primaryContainer).clickable(onClick = tap).padding(16.dp, 14.dp), Arrangement.spacedBy(16.dp), Alignment.CenterVertically) {
        Icon(painterResource(R.drawable.ic_lock), null, tint = ink)
        Column {
            Text(title, style = MaterialTheme.typography.titleMedium, color = ink)
            Text(text, style = MaterialTheme.typography.bodyMedium, color = ink)
        }
    }
}

/** Opens at full height, so its last button is never behind the navigation bar. */
@Composable
internal fun Sheet(close: () -> Unit, content: @Composable () -> Unit) = ModalBottomSheet(close, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) { Box(Modifier.navigationBarsPadding()) { content() } }
