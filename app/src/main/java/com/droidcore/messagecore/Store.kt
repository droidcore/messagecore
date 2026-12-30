package com.droidcore.messagecore

import android.Manifest
import android.content.ContentResolver
import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.content.pm.PackageManager
import android.database.ContentObserver
import android.database.Cursor
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.provider.ContactsContract
import android.provider.Telephony
import android.provider.Telephony.Mms
import android.provider.Telephony.Sms
import android.telephony.PhoneNumberUtils
import android.telephony.TelephonyManager
import com.google.android.mms.pdu_alt.PduHeaders
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.conflate
import java.util.concurrent.ConcurrentHashMap

data class Contact(val address: String, val name: String?, val photo: Uri?) {
    val title get() = name ?: PhoneNumberUtils.formatNumber(address, java.util.Locale.getDefault().country) ?: address
}
data class Conversation(val thread: Long, val people: List<Contact>, val snippet: String, val date: Long, val unread: Boolean, val user: String? = null) {
    val page get() = if (user != null) "chat:$user" else "sms:$thread"
    val title get() = people.joinToString { it.title }
}
/** SMS threads and encrypted chats in one list. */
fun inbox(c: Context, store: Store): List<Conversation> {
    val chat = ChatStore.of(c)
    val people = chat.people().associateBy { it.user }; val unread = chat.unread()
    val chats = chat.latest().mapNotNull { m -> people[m.user]?.takeIf { it.standing != Standing.BLOCKED }?.let { p ->
        Conversation(0, listOf(Contact(p.user, p.name, null)), if (p.standing == Standing.REQUEST) c.getString(R.string.request_note) else m.text, m.date, p.user in unread, p.user)
    } }
    return (store.conversations() + chats).sortedByDescending { it.date }
}
enum class State { SENDING, SENT, FAILED, RECEIVED, TO_DOWNLOAD }
data class Message(val id: Long, val mms: Boolean, val state: State, val text: String, val date: Long, val images: List<Uri> = emptyList(), val sender: String? = null) {
    val mine get() = state == State.SENDING || state == State.SENT || state == State.FAILED
    val key get() = (if (mms) "m" else "s") + id
}

/** Android's own message store. Nothing is copied, so another SMS app sees the same messages. */
class Store(private val c: Context) {
    private val resolver: ContentResolver = c.contentResolver

    fun allowed() = c.getSystemService(android.app.role.RoleManager::class.java).isRoleHeld(android.app.role.RoleManager.ROLE_SMS)

    /** Emits once at the start and again after each change. */
    fun changes(): Flow<Unit> = callbackFlow {
        val observer = object : ContentObserver(Handler(Looper.getMainLooper())) {
            override fun onChange(self: Boolean) { trySend(Unit) }
        }
        for (uri in listOf(Telephony.MmsSms.CONTENT_URI, Sms.CONTENT_URI, Mms.CONTENT_URI)) resolver.registerContentObserver(uri, true, observer)
        trySend(Unit)
        awaitClose { resolver.unregisterContentObserver(observer) }
    }.conflate()

    fun conversations(): List<Conversation> {
        val uri = Telephony.Threads.CONTENT_URI.buildUpon().appendQueryParameter("simple", "true").build()
        return resolver.read(uri, arrayOf("_id", "recipient_ids", "snippet", "snippet_cs", "date", "read"), "message_count>0", null, "date DESC") {
            val people = (getString(1) ?: "").split(' ').filter { it.isNotEmpty() }.mapNotNull { address(it.toLong()) }.map { contact(it) }
            Conversation(getLong(0), people, decode(getString(2), getInt(3)), getLong(4), getInt(5) == 0)
        }.filter { it.people.isNotEmpty() }
    }
    fun messages(thread: Long, limit: Int = 500): List<Message> {
        val args = arrayOf(thread.toString())
        val sms = resolver.read(Sms.CONTENT_URI, arrayOf("_id", "type", "body", "date"), "thread_id=? AND type!=" + Sms.MESSAGE_TYPE_DRAFT, args, "date DESC LIMIT $limit") {
            val state = when (getInt(1)) {
                Sms.MESSAGE_TYPE_INBOX -> State.RECEIVED
                Sms.MESSAGE_TYPE_SENT -> State.SENT
                Sms.MESSAGE_TYPE_FAILED -> State.FAILED
                else -> State.SENDING
            }
            Message(getLong(0), false, state, getString(2) ?: "", getLong(3))
        }
        val types = "${PduHeaders.MESSAGE_TYPE_SEND_REQ},${PduHeaders.MESSAGE_TYPE_NOTIFICATION_IND},${PduHeaders.MESSAGE_TYPE_RETRIEVE_CONF}"
        val mms = resolver.read(Mms.CONTENT_URI, arrayOf("_id", "msg_box", "m_type", "date"), "thread_id=? AND msg_box!=${Mms.MESSAGE_BOX_DRAFTS} AND m_type IN ($types)", args, "date DESC LIMIT $limit") {
            val id = getLong(0)
            val state = when {
                getInt(2) == PduHeaders.MESSAGE_TYPE_NOTIFICATION_IND -> State.TO_DOWNLOAD
                getInt(1) == Mms.MESSAGE_BOX_INBOX -> State.RECEIVED
                getInt(1) == Mms.MESSAGE_BOX_SENT -> State.SENT
                getInt(1) == Mms.MESSAGE_BOX_FAILED -> State.FAILED
                else -> State.SENDING
            }
            Message(id, true, state, "", getLong(3) * 1000)
        }.map(::withParts)
        return (sms + mms).sortedByDescending { it.date }.take(limit)
    }
    private fun withParts(m: Message): Message {
        val text = StringBuilder()
        val images = mutableListOf<Uri>()
        resolver.read(Uri.parse("content://mms/part"), arrayOf("_id", "ct", "text"), "mid=?", arrayOf(m.id.toString()), "seq") {
            val type = getString(1) ?: ""
            if (type == "text/plain") text.append(if (text.isEmpty()) "" else "\n").append(getString(2) ?: "")
            else if (type.startsWith("image/")) images += Uri.parse("content://mms/part/" + getLong(0))
        }
        return m.copy(text = text.toString(), images = images, sender = if (m.mine) null else mmsSender(m.id))
    }
    fun mmsSender(id: Long): String? = resolver.read(Uri.parse("content://mms/$id/addr"), arrayOf("address"), "type=" + PduHeaders.FROM, null, null) { getString(0) }.firstOrNull()
        ?.takeIf { it != PduHeaders.FROM_INSERT_ADDRESS_TOKEN_STR }

    fun threadFor(addresses: Collection<String>): Long = Telephony.Threads.getOrCreateThreadId(c, addresses.toSet())
    fun addresses(thread: Long): List<String> = resolver.read(Telephony.Threads.CONTENT_URI.buildUpon().appendQueryParameter("simple", "true").build(), arrayOf("recipient_ids"), "_id=?", arrayOf("$thread"), null) { getString(0) ?: "" }
        .firstOrNull().orEmpty().split(' ').filter { it.isNotEmpty() }.mapNotNull { address(it.toLong()) }
    private fun address(id: Long) = known.getOrPut(id) {
        resolver.read(Uri.parse("content://mms-sms/canonical-address/$id"), null, null, null, null) { getString(0) ?: "" }.firstOrNull() ?: ""
    }.takeIf { it.isNotEmpty() }

    fun markRead(thread: Long) {
        val read = ContentValues().apply { put("read", 1); put("seen", 1) }
        for (uri in listOf(Sms.CONTENT_URI, Mms.CONTENT_URI)) resolver.update(uri, read, "thread_id=? AND read=0", arrayOf("$thread"))
    }
    fun delete(m: Message) { resolver.delete(ContentUris.withAppendedId(if (m.mms) Mms.CONTENT_URI else Sms.CONTENT_URI, m.id), null, null) }
    fun deleteConversation(thread: Long) { resolver.delete(ContentUris.withAppendedId(Telephony.Threads.CONTENT_URI, thread), null, null) }

    fun contact(address: String): Contact {
        if (c.checkSelfPermission(Manifest.permission.READ_CONTACTS) != PackageManager.PERMISSION_GRANTED) return Contact(address, null, null)
        return names.getOrPut(address) {
            resolver.read(Uri.withAppendedPath(ContactsContract.PhoneLookup.CONTENT_FILTER_URI, Uri.encode(address)), arrayOf("display_name", "photo_thumb_uri"), null, null, null) {
                Contact(address, getString(0), getString(1)?.let(Uri::parse))
            }.firstOrNull() ?: Contact(address, null, null)
        }
    }
    fun forgetContacts() = names.clear()
    fun searchContacts(text: String): List<Contact> {
        if (c.checkSelfPermission(Manifest.permission.READ_CONTACTS) != PackageManager.PERMISSION_GRANTED) return emptyList()
        val phone = ContactsContract.CommonDataKinds.Phone.CONTENT_URI
        val uri = if (text.isBlank()) phone else Uri.withAppendedPath(ContactsContract.CommonDataKinds.Phone.CONTENT_FILTER_URI, Uri.encode(text))
        return resolver.read(uri, arrayOf("data1", "display_name", "photo_thumb_uri"), null, null, "sort_key") { Contact(getString(0) ?: "", getString(1), getString(2)?.let(Uri::parse)) }
            .filter { it.address.isNotEmpty() }.distinctBy { it.name to PhoneNumberUtils.normalizeNumber(it.address) }.take(200)
    }

    companion object {
        private val known = ConcurrentHashMap<Long, String>()
        private val names = ConcurrentHashMap<String, Contact>()

        /** The number to send to, or null when it can't receive a text. */
        fun number(c: Context, typed: String): String? {
            val clean = PhoneNumberUtils.stripSeparators(typed.trim())
            if (clean.isEmpty() || !clean.all { it.isDigit() || it == '+' } || clean.count(Char::isDigit) !in 2..15 || clean.lastIndexOf('+') > 0) return null
            val country = c.getSystemService(TelephonyManager::class.java).networkCountryIso.uppercase().ifEmpty { java.util.Locale.getDefault().country }
            return PhoneNumberUtils.formatNumberToE164(clean, country) ?: clean
        }
        /** MMS subjects arrive as Latin-1 text that holds another encoding's bytes. */
        internal fun decode(text: String?, charset: Int): String =
            if (text.isNullOrEmpty() || charset != 106) text ?: "" else String(text.toByteArray(Charsets.ISO_8859_1), Charsets.UTF_8).let { if ('\uFFFD' in it) text else it }
    }
}

internal fun <T> ContentResolver.read(uri: Uri, columns: Array<String>?, where: String?, args: Array<String>?, order: String?, row: Cursor.() -> T): List<T> =
    try { query(uri, columns, where, args, order)?.use { q -> buildList { while (q.moveToNext()) add(q.row()) } } ?: emptyList() }
    catch (_: SecurityException) { emptyList() } // The person chose another SMS app or took a permission back.
