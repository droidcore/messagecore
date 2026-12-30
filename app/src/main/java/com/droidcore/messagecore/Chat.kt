package com.droidcore.messagecore

import android.content.Context
import android.net.Uri
import android.util.Base64
import kotlinx.coroutines.flow.MutableStateFlow
import org.json.JSONArray
import org.json.JSONObject
import org.matrix.rustcomponents.sdk.crypto.DeviceLists
import org.matrix.rustcomponents.sdk.crypto.EncryptionSettings
import org.matrix.rustcomponents.sdk.crypto.EventEncryptionAlgorithm
import org.matrix.rustcomponents.sdk.crypto.HistoryVisibility
import org.matrix.rustcomponents.sdk.crypto.OlmMachine
import org.matrix.rustcomponents.sdk.crypto.Request
import org.matrix.rustcomponents.sdk.crypto.RequestType
import uniffi.matrix_sdk_crypto.DecryptionSettings
import uniffi.matrix_sdk_crypto.TrustRequirement
import java.io.File
import java.io.IOException
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.UUID
import java.util.concurrent.Executors
import java.util.concurrent.Future
import javax.crypto.spec.SecretKeySpec

/**
 * Encrypted chat between DroidCore accounts.
 *
 * Encryption is the Matrix project's Olm and Megolm, through its own library. The server only
 * passes sealed events along. All work runs on one thread, because the order of events matters.
 */
class Chat internal constructor(private val c: Context, val store: ChatStore) {
    val vault = Vault(c)
    val signIn = MutableStateFlow(vault.load())
    /** People who are typing now, with the time when that ends. */
    val typing = MutableStateFlow(emptyMap<String, Long>())
    private val thread = Executors.newSingleThreadExecutor { Thread(it, "chat") }
    private var machine: OlmMachine? = null
    private var serverTime = 0L

    fun <T> run(work: () -> T): Future<T> = thread.submit(work)

    // --- Account. These wait for the network, so never call them on the main thread.

    fun signIn(username: String, password: String, create: Boolean) = await {
        val session = ChatApi.post(if (create) "register" else "login", null, JSONObject().put("username", username).put("password", password).put("device_label", deviceLabel()))
        val token = session.getString("token"); val device = newDevice()
        try {
            val reply = ChatApi.post("chat/enroll", token, JSONObject().put("device", device).put("label", deviceLabel()))
            start(reply.getString("token"), reply.getString("user"), device, session.getJSONObject("account").getString("username"))
        } finally {
            // The account session isn't needed any more.
            try { ChatApi.post("logout", token, JSONObject()) } catch (_: IOException) {}
        }
        publish()
    }
    /** Uses the account that DroidCore Services already has on this phone. No password is needed. */
    fun signInWithPhone() = await {
        val device = newDevice()
        val reply = PhoneAccount.enroll(c, device)
        start(reply.token, reply.user, device, reply.username)
        publish()
    }
    private fun newDevice(): String {
        val alphabet = ('A'..'Z') + ('0'..'9'); val random = SecureRandom()
        return String(CharArray(10) { alphabet[random.nextInt(alphabet.size)] })
    }
    private fun start(token: String, user: String, device: String, username: String) {
        // Another account's history doesn't belong here.
        if (store.get("user") != user) store.wipe()
        store.set("user", user); store.set("ack", "0")
        close(); File(c.filesDir, "crypto").deleteRecursively()
        val s = Vault.SignIn(token, user, device, username, Base64.encodeToString(Box.key(), Base64.NO_WRAP))
        vault.save(s); signIn.value = s
    }
    private fun publish() {
        try { pump() } catch (_: IOException) { /* The next check publishes the keys. */ }
        Delivery.schedule(c)
    }
    fun signOut(erase: Boolean) = await {
        val s = signIn.value
        if (s != null) try { ChatApi.post("chat/remove", s.token, JSONObject().put("device", s.device)) } catch (e: ApiException) { if (e.status != 401 && e.status != 404) throw e }
        forget()
        if (erase) store.wipe()
    }
    private fun forget() {
        close(); File(c.filesDir, "crypto").deleteRecursively()
        vault.clear(); signIn.value = null; typing.value = emptyMap()
        Delivery.stop(c); store.changed()
    }
    fun phones(): JSONArray = await { ChatApi.get("chat/devices", need().token).getJSONArray("devices") }
    fun removePhone(device: String) = await { ChatApi.post("chat/remove", need().token, JSONObject().put("device", device)); Unit }

    private fun <T> await(work: () -> T): T = try { run(work).get() } catch (e: java.util.concurrent.ExecutionException) { throw e.cause ?: e }
    private fun need() = signIn.value ?: throw IOException("Sign in first")
    private fun close() { machine?.destroy(); machine = null }
    private fun machine(s: Vault.SignIn) = machine ?: OlmMachine(s.user, s.device, File(c.filesDir, "crypto").apply { mkdirs() }.path, s.passphrase).also { machine = it }

    // --- People.

    fun find(username: String): Person = await {
        val r = ChatApi.post("chat/find", need().token, JSONObject().put("username", username.trim().removePrefix("@")))
        val user = r.getString("user")
        if (user == need().user) throw IOException(c.getString(R.string.chat_yourself))
        val old = store.person(user)
        Person(user, r.getString("username"), r.getString("display_name"), if (old?.standing == Standing.BLOCKED) Standing.BLOCKED else Standing.ACCEPTED, old?.verified).also(store::savePerson)
    }
    fun accept(user: String) { run { store.person(user)?.let { store.savePerson(it.copy(standing = Standing.ACCEPTED)) }
        // Now they may know what already arrived.
        val (read, unread) = store.messages(user, 100).filter { it.state == ChatState.RECEIVED }.partition { it.read && vault.receipts }
        if (read.isNotEmpty()) signal(user, "read", read.map { it.id }, KEEP)
        if (unread.isNotEmpty()) signal(user, "delivered", unread.map { it.id }, KEEP)
        quietly { photos(); pump() }
    } }
    fun block(user: String, blocked: Boolean) = await {
        ChatApi.post("chat/block", need().token, JSONObject().put("user", user).put("blocked", blocked))
        store.person(user)?.let { store.savePerson(it.copy(standing = if (blocked) Standing.BLOCKED else Standing.ACCEPTED)) }
        Unit
    }
    /** Both people see the same digits when nobody sits in between. They change with every new phone. */
    fun securityCode(user: String): String = await {
        val s = need()
        track(user); flush()
        val lines = listOf(s.user, user).flatMap { u -> keys(u).map { "$u $it" } }.sorted()
        if (lines.none { it.startsWith(user) }) throw IOException(c.getString(R.string.chat_no_keys))
        val hash = MessageDigest.getInstance("SHA-256").digest(("DroidCore chat 1\n" + lines.joinToString("\n")).toByteArray())
        (0 until 8).joinToString(" ") { i -> "%05d".format((((hash[i * 3].toInt() and 255) shl 16) or ((hash[i * 3 + 1].toInt() and 255) shl 8) or (hash[i * 3 + 2].toInt() and 255)) % 100000) }
    }
    /** For tests: how many events still wait for a key. */
    internal fun waiting() = store.waiting().size
    fun setVerified(user: String, code: String?) { store.person(user)?.let { store.savePerson(it.copy(verified = code)) } }
    private fun keys(user: String): Set<String> {
        val s = need()
        val own = if (user == s.user) setOf(s.device + ":" + machine(s).identityKeys()["ed25519"]) else emptySet()
        return own + machine(s).getUserDevices(user, 0u).filter { it.deviceId != s.device || user != s.user }.map { it.deviceId + ":" + it.keys["ed25519:" + it.deviceId] }
    }

    // --- Sending.

    fun send(user: String, text: String, photo: Uri?) {
        val id = UUID.randomUUID().toString()
        val bytes = photo?.let { c.contentResolver.openInputStream(it)?.use { s -> s.atMost(ChatApi.MAX_FILE - 64) } ?: throw IOException() }
        if (bytes != null) store.photo(id).writeBytes(bytes)
        run {
            store.transaction {
                store.add(ChatMessage(id, user, ChatState.SENDING, text, System.currentTimeMillis(), if (bytes != null) LOCAL else null, true))
                store.queue(id, user, JSONObject().put("kind", "message").put("id", id).put("text", text).put("date", System.currentTimeMillis()).toString(), KEEP)
            }
            quietly { pump() }
        }
    }
    fun retry(m: ChatMessage) { run {
        store.setState(m.id, m.user, ChatState.SENDING, listOf(ChatState.FAILED))
        store.queue(m.id, m.user, JSONObject().put("kind", "message").put("id", m.id).put("text", m.text).put("date", m.date).toString(), KEEP)
        quietly { pump() }
    } }
    fun typing(user: String) { if (store.person(user)?.standing == Standing.ACCEPTED && signIn.value != null) run { signal(user, "typing", emptyList(), 10); quietly { pump() } } }
    fun read(user: String) {
        val ids = store.markRead(user)
        if (ids.isNotEmpty() && vault.receipts && signIn.value != null && store.person(user)?.standing == Standing.ACCEPTED) run { signal(user, "read", ids, KEEP); quietly { pump() } }
    }
    /** One step of setting up a video call. It is only useful now, so it isn't kept for later. */
    fun sendCall(user: String, event: JSONObject, ttl: Int) = await {
        need(); val id = UUID.randomUUID().toString()
        if (store.person(user)?.standing != Standing.ACCEPTED) throw ApiException(404, c.getString(R.string.chat_unknown))
        store.queue(id, user, event.put("kind", "call").toString(), ttl)
        try { pump() } catch (e: IOException) { store.unqueue(id); throw e }
    }
    /** Checks every second while a call is being set up. */
    fun hurry(seconds: Int) {
        val end = System.currentTimeMillis() + seconds * 1000L
        val running = hurryUntil > System.currentTimeMillis()
        hurryUntil = end
        if (!running && seconds > 0) kotlin.concurrent.thread(name = "hurry") { while (System.currentTimeMillis() < hurryUntil) { tryCheck(); Thread.sleep(1000) } }
    }
    @Volatile private var hurryUntil = 0L
    /** A relay for calls that can't connect directly. Empty when the server has none. */
    fun relay(): JSONObject = await { try { ChatApi.post("chat/relay", need().token, JSONObject()) } catch (e: ApiException) { if (e.status == 404) JSONObject() else throw e } }

    private fun signal(user: String, kind: String, ids: List<String>, ttl: Int) = (if (ids.isEmpty()) listOf(ids) else ids.chunked(100)).forEach {
        store.queue(UUID.randomUUID().toString(), user, JSONObject().put("kind", kind).put("ids", JSONArray(it)).toString(), ttl)
    }

    private fun quietly(work: () -> Unit) = try { work() } catch (_: IOException) { /* Offline. Everything stays queued. */ }

    /** One round: publish keys, receive, then send what is waiting. */
    fun check() = await { if (signIn.value != null) pump() }
    /** For checks that repeat. An unexpected error must not take normal texts down with it. */
    fun tryCheck(): Boolean = try { check(); true } catch (_: IOException) { false } catch (e: Exception) { android.util.Log.w("Chat", "Check failed: " + e.javaClass.name); false }
    private fun pump() {
        val s = signIn.value ?: return
        try {
            flush(); receive(s); flush(); deliver(s)
            // Answers to what just arrived, such as "delivered".
            if (store.outbox().isNotEmpty()) deliver(s)
            photos()
        } catch (e: ApiException) {
            if (e.status == 401) forget() else throw e
        }
    }

    /** Requests the encryption library wants answered. */
    private fun flush() { val m = machine(need()); repeat(5) { val all = m.outgoingRequests(); if (all.isEmpty()) return; all.forEach(::answer) } }
    private fun answer(r: Request) {
        val s = need(); val m = machine(s)
        when (r) {
            is Request.KeysUpload -> {
                val body = JSONObject(r.body)
                fun part(name: String) = body.optJSONObject(name)
                // Requests hold 16 KiB, so one-time keys go up in groups.
                val groups = part("one_time_keys")?.let { k -> k.keys().asSequence().toList().chunked(25).map { g -> JSONObject().apply { g.forEach { put(it, k.get(it)) } } } }.orEmpty()
                val first = JSONObject().apply { part("device_keys")?.let { put("device_keys", it) }; part("fallback_keys")?.let { put("fallback_keys", it) }; groups.firstOrNull()?.let { put("one_time_keys", it) } }
                var reply = ChatApi.post("chat/keys", s.token, first)
                for (g in groups.drop(1)) reply = ChatApi.post("chat/keys", s.token, JSONObject().put("one_time_keys", g))
                m.markRequestAsSent(r.requestId, RequestType.KEYS_UPLOAD, JSONObject().put("one_time_key_counts", JSONObject().put(CURVE, reply.getInt("one_time_keys"))).toString())
            }
            is Request.KeysQuery -> {
                val devices = JSONObject()
                for (group in r.users.chunked(5)) ChatApi.post("chat/query", s.token, JSONObject().put("users", JSONArray(group))).getJSONObject("device_keys").let { d -> d.keys().forEach { devices.put(it, d.get(it)) } }
                m.markRequestAsSent(r.requestId, RequestType.KEYS_QUERY, JSONObject().put("device_keys", devices).put("failures", JSONObject()).toString())
                r.users.forEach(::noticeNewPhones)
            }
            is Request.KeysClaim -> m.markRequestAsSent(r.requestId, RequestType.KEYS_CLAIM, ChatApi.post("chat/claim", s.token, JSONObject().put("one_time_keys", JSONObject(r.oneTimeKeys as Map<*, *>))).toString())
            is Request.ToDevice -> {
                val body = JSONObject(r.body)
                var n = 0
                for (user in body.keys()) for (device in body.getJSONObject(user).keys())
                    ChatApi.post("chat/send", s.token, JSONObject().put("id", r.requestId.take(40) + "-" + n++).put("type", r.eventType).put("messages", JSONObject().put(user, JSONObject().put(device, body.getJSONObject(user).get(device)))))
                m.markRequestAsSent(r.requestId, RequestType.TO_DEVICE, "{}")
            }
            // Only used by features this app doesn't have.
            else -> Unit
        }
    }
    private fun track(user: String) = machine(need()).updateTrackedUsers(listOf(need().user, user))

    /** A new phone can be a new purchase or somebody listening in, so say it in the conversation. */
    private fun noticeNewPhones(user: String) {
        if (user == need().user || store.person(user) == null) return
        val now = keys(user); val before = store.devices(user)
        if (now == before || now.isEmpty()) return
        store.setDevices(user, now)
        if (before != null && (now - before).isNotEmpty())
            store.add(ChatMessage(UUID.randomUUID().toString(), user, ChatState.NOTICE, c.getString(R.string.chat_new_phone, store.person(user)!!.name), System.currentTimeMillis(), null, true))
    }

    private fun room(a: String, b: String) = "!" + MessageDigest.getInstance("SHA-256").digest(listOf(a, b).sorted().joinToString("|").toByteArray()).joinToString("") { "%02x".format(it) } + ":droidcore"

    private fun deliver(s: Vault.SignIn) {
        val m = machine(s)
        for (out in store.outbox()) {
            if (System.currentTimeMillis() - out.created > (if (out.ttl == KEEP) 86400_000L else out.ttl * 1000L)) { give(out); continue }
            val event = JSONObject(out.content)
            try {
                val message = store.message(out.id)
                if (event.getString("kind") == "message" && message?.photo != null && !event.has("photo")) {
                    val key = Box.key()
                    val file = ChatApi.upload(s.token, Box.seal(SecretKeySpec(key, "AES"), store.photo(out.id).readBytes()))
                    event.put("photo", JSONObject().put("file", file).put("key", Base64.encodeToString(key, Base64.NO_WRAP)))
                }
                val room = room(s.user, out.user); val people = listOf(s.user, out.user)
                track(out.user); flush()
                m.getMissingSessions(people)?.let(::answer)
                m.shareRoomKey(room, people, EncryptionSettings(EventEncryptionAlgorithm.MEGOLM_V1_AES_SHA2, 604800UL, 100UL, HistoryVisibility.JOINED, false, false)).forEach(::answer)
                val sealed = JSONObject(m.encrypt(room, "droidcore.event", event.toString()))
                val messages = JSONObject().put(out.user, JSONObject().put("*", JSONObject().put("id", out.id).put("sealed", sealed)))
                // Other phones of this account get a copy of messages, not of receipts.
                if (event.getString("kind") == "message") messages.put(s.user, JSONObject().put("*", JSONObject().put("id", out.id).put("peer", out.user).put("sealed", sealed)))
                val reply = ChatApi.post("chat/send", s.token, JSONObject().put("id", out.id).put("type", EVENT).put("ttl", out.ttl).put("messages", messages))
                if (reply.getJSONArray("full").length() > 0) give(out) else { store.sent(out.n); store.setState(out.id, out.user, ChatState.SENT, listOf(ChatState.SENDING)) }
            } catch (e: ApiException) {
                // Trying again can't fix a refused message, but it can fix a busy server.
                if (e.status == 401 || e.status == 429 || e.status >= 500) throw e
                give(out)
            }
        }
    }
    private fun give(out: ChatStore.Out) { store.sent(out.n); store.setState(out.id, out.user, ChatState.FAILED, listOf(ChatState.SENDING)) }

    // --- Receiving.

    private fun receive(s: Vault.SignIn) {
        val m = machine(s)
        while (true) {
            val reply = ChatApi.post("chat/sync", s.token, JSONObject().put("ack", store.get("ack")?.toLong() ?: 0))
            val events = reply.getJSONArray("events").let { a -> List(a.length()) { a.getJSONObject(it) } }
            serverTime = reply.getLong("now") * 1000
            val keys = JSONArray(); val changed = mutableSetOf<String>()
            for (e in events) when (e.getString("type")) {
                "dc.devices" -> changed += e.getString("sender")
                EVENT -> Unit
                else -> keys.put(JSONObject().put("type", e.getString("type")).put("sender", e.getString("sender")).put("content", e.getJSONObject("content")))
            }
            m.receiveSyncChanges(JSONObject().put("events", keys).toString(), DeviceLists(changed.toList(), emptyList()), mapOf(CURVE to reply.getInt("one_time_keys")), if (reply.getBoolean("unused_fallback")) listOf(CURVE) else emptyList(), "0", TRUST)
            if (keys.length() > 0) for ((id, event, since) in store.waiting()) {
                if (open(s, JSONObject(event), false) || System.currentTimeMillis() - since > KEEP * 1000L) store.stopWaiting(id)
            }
            for (e in events) if (e.getString("type") == EVENT) open(s, e, true)
            // Confirmed only after everything is stored, so a crash can't lose a message.
            if (events.isNotEmpty()) store.set("ack", events.last().getLong("id").toString())
            typing.value = typing.value.filterValues { it > System.currentTimeMillis() }
            if (!reply.getBoolean("more")) { if (events.isNotEmpty()) ChatApi.post("chat/sync", s.token, JSONObject().put("ack", store.get("ack")!!.toLong())).also { if (it.getJSONArray("events").length() > 0) return receive(s) }; return }
        }
    }

    /** Decrypts and stores one event. False when its key is missing. */
    private fun open(s: Vault.SignIn, e: JSONObject, first: Boolean): Boolean {
        val sender = e.getString("sender"); val outer = e.getJSONObject("content")
        val peer = if (sender == s.user) outer.optString("peer") else sender
        if (peer.isEmpty() || peer == s.user) return true
        val id = outer.optString("id")
        if (id.length !in 8..64 || store.person(peer)?.standing == Standing.BLOCKED) return true
        val room = room(s.user, peer)
        val clear = try {
            val event = JSONObject().put("type", "m.room.encrypted").put("event_id", "$$id").put("sender", sender).put("origin_server_ts", e.getLong("time") * 1000).put("room_id", room).put("content", outer.optJSONObject("sealed") ?: return true)
            JSONObject(machine(s).decryptRoomEvent(event.toString(), room, false, false, TRUST).clearEvent).getJSONObject("content")
        } catch (_: org.matrix.rustcomponents.sdk.crypto.DecryptionException) {
            if (first) store.wait(id, e.toString())
            return false
        }
        try { handle(s, sender, peer, id, clear, e.getLong("time") * 1000) } catch (_: org.json.JSONException) { /* Another version's event. */ }
        return true
    }
    private fun handle(s: Vault.SignIn, sender: String, peer: String, id: String, event: JSONObject, time: Long) {
        val mine = sender == s.user
        when (event.getString("kind")) {
            "message" -> {
                if (event.getString("id") != id) return
                val person = store.person(peer) ?: meet(s, peer, if (mine) Standing.ACCEPTED else Standing.REQUEST)
                val photo = event.optJSONObject("photo")?.let { JSONObject().put("file", it.getString("file")).put("key", it.getString("key")).toString() }
                val open = Notifier.visibleChat == peer
                val new = store.add(ChatMessage(id, peer, if (mine) ChatState.SENT else ChatState.RECEIVED, event.optString("text").take(8000), maxOf(if (mine) event.optLong("date", time) else time, store.lastDate(peer) + 1), photo, mine))
                typing.value -= peer
                if (mine || !new) return
                if (person.standing == Standing.ACCEPTED) signal(peer, "delivered", listOf(id), KEEP)
                if (open) read(peer) else Notifier(c).showChat(peer)
            }
            "call" -> if (!mine) store.person(peer)?.takeIf { it.standing == Standing.ACCEPTED }?.let { person ->
                val taken = VideoApp.deliver(c, person, event, maxOf(0, serverTime - time))
                if (!taken && event.optString("step") == "offer" && !VideoApp.ready(c))
                    store.add(ChatMessage(id, peer, ChatState.NOTICE, c.getString(R.string.call_needs_app, person.name), maxOf(time, store.lastDate(peer) + 1), null, true))
            }
            "typing" -> if (!mine && store.person(peer)?.standing == Standing.ACCEPTED) typing.value += peer to System.currentTimeMillis() + 8000
            "delivered", "read" -> if (!mine) event.getJSONArray("ids").let { a -> for (i in 0 until minOf(a.length(), 100)) {
                if (event.getString("kind") == "read") store.setState(a.getString(i), peer, ChatState.READ, listOf(ChatState.SENDING, ChatState.SENT, ChatState.DELIVERED))
                else store.setState(a.getString(i), peer, ChatState.DELIVERED, listOf(ChatState.SENDING, ChatState.SENT))
            } }
        }
    }
    private fun meet(s: Vault.SignIn, user: String, standing: Standing): Person {
        val found = try { ChatApi.post("chat/find", s.token, JSONObject().put("user", user)) } catch (e: ApiException) { if (e.status == 404) null else throw e }
        return Person(user, found?.getString("username") ?: "?", found?.getString("display_name") ?: c.getString(R.string.chat_unknown), standing, null).also {
            store.savePerson(it)
            // Remember the phones this person has now, so a later one stands out.
            track(user); flush(); noticeNewPhones(user)
        }
    }

    /** Fetches photos from accepted people. A stranger's photo waits until the request is accepted. */
    private fun photos() {
        val s = signIn.value ?: return
        for (p in store.people()) if (p.standing == Standing.ACCEPTED) for (m in store.messages(p.user, 50)) {
            if (m.photo == null || m.photo == LOCAL || m.photo == GONE) continue
            try {
                val info = JSONObject(m.photo)
                val clear = Box.open(SecretKeySpec(Base64.decode(info.getString("key"), 0), "AES"), ChatApi.download(s.token, info.getString("file")))
                store.photo(m.id).writeBytes(clear)
                store.setPhoto(m.id, LOCAL)
            } catch (e: ApiException) { if (e.status == 404) store.setPhoto(m.id, GONE) else throw e }
            catch (_: java.security.GeneralSecurityException) { store.setPhoto(m.id, GONE) }
            catch (_: IllegalArgumentException) { store.setPhoto(m.id, GONE) }
        }
    }

    companion object {
        const val LOCAL = "local"; const val GONE = "gone"
        private const val KEEP = 30 * 86400
        private const val EVENT = "droidcore.sealed"
        private const val CURVE = "signed_curve25519"
        // Every phone of a person can write. New phones are announced and the security code covers them all.
        private val TRUST = DecryptionSettings(TrustRequirement.UNTRUSTED)
        @Volatile private var one: Chat? = null
        fun of(c: Context): Chat = one ?: synchronized(this) { one ?: Chat(c.applicationContext, ChatStore.of(c)).also { one = it } }
    }
}
