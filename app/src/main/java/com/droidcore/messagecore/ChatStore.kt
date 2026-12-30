package com.droidcore.messagecore

import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import kotlinx.coroutines.flow.MutableStateFlow
import java.io.File

/** ACCEPTED people can see receipts. REQUEST is somebody new who wrote first. */
enum class Standing { ACCEPTED, REQUEST, BLOCKED }
data class Person(val user: String, val username: String, val name: String, val standing: Standing, val verified: String?)
enum class ChatState { SENDING, SENT, DELIVERED, READ, FAILED, RECEIVED, NOTICE }
data class ChatMessage(val id: String, val user: String, val state: ChatState, val text: String, val date: Long, val photo: String?, val read: Boolean) {
    val mine get() = state != ChatState.RECEIVED && state != ChatState.NOTICE
}

/** Decrypted chat history. It stays in the app's private storage and is left out of backups. */
class ChatStore internal constructor(private val c: Context) : SQLiteOpenHelper(c, "chat.db", null, 1) {
    override fun onConfigure(db: SQLiteDatabase) { db.enableWriteAheadLogging() }
    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL("CREATE TABLE people(user TEXT PRIMARY KEY, username TEXT NOT NULL, name TEXT NOT NULL, standing TEXT NOT NULL, verified TEXT, devices TEXT)")
        db.execSQL("CREATE TABLE messages(id TEXT PRIMARY KEY, user TEXT NOT NULL, state TEXT NOT NULL, text TEXT NOT NULL, date INTEGER NOT NULL, photo TEXT, read INTEGER NOT NULL)")
        db.execSQL("CREATE INDEX messages_user ON messages(user, date)")
        // Events still to be encrypted and sent, and received ones whose key hasn't arrived.
        db.execSQL("CREATE TABLE outbox(n INTEGER PRIMARY KEY AUTOINCREMENT, id TEXT NOT NULL, user TEXT NOT NULL, content TEXT NOT NULL, ttl INTEGER NOT NULL, created INTEGER NOT NULL)")
        db.execSQL("CREATE TABLE waiting(id TEXT PRIMARY KEY, event TEXT NOT NULL, created INTEGER NOT NULL)")
        db.execSQL("CREATE TABLE state(name TEXT PRIMARY KEY, value TEXT NOT NULL)")
    }
    override fun onUpgrade(db: SQLiteDatabase, from: Int, to: Int) = Unit

    private fun <T> rows(sql: String, vararg args: Any, row: Cursor.() -> T): List<T> =
        readableDatabase.rawQuery(sql, args.map { it.toString() }.toTypedArray()).use { q -> buildList { while (q.moveToNext()) add(q.row()) } }
    fun changed() { version.value++ }
    fun <T> transaction(work: () -> T): T { val db = writableDatabase; db.beginTransaction(); try { return work().also { db.setTransactionSuccessful() } } finally { db.endTransaction() } }

    // People
    private val person: Cursor.() -> Person = { Person(getString(0), getString(1), getString(2), Standing.valueOf(getString(3)), getString(4)) }
    fun people() = rows("SELECT user,username,name,standing,verified FROM people", row = person)
    fun person(user: String) = rows("SELECT user,username,name,standing,verified FROM people WHERE user=?", user, row = person).firstOrNull()
    fun savePerson(p: Person) {
        val v = ContentValues().apply { put("username", p.username); put("name", p.name); put("standing", p.standing.name); put("verified", p.verified) }
        if (writableDatabase.update("people", v, "user=?", arrayOf(p.user)) == 0) writableDatabase.insertOrThrow("people", null, v.apply { put("user", p.user) })
        changed()
    }
    fun devices(user: String): Set<String>? = rows("SELECT devices FROM people WHERE user=?", user) { getString(0) }.firstOrNull()?.split(' ')?.filter { it.isNotEmpty() }?.toSet()
    fun setDevices(user: String, keys: Set<String>) { writableDatabase.update("people", ContentValues().apply { put("devices", keys.sorted().joinToString(" ")) }, "user=?", arrayOf(user)) }

    // Messages
    private val message: Cursor.() -> ChatMessage = { ChatMessage(getString(0), getString(1), ChatState.valueOf(getString(2)), getString(3), getLong(4), getString(5), getInt(6) != 0) }
    private val columns = "id,user,state,text,date,photo,read"
    fun messages(user: String, limit: Int = 500) = rows("SELECT $columns FROM messages WHERE user=? ORDER BY date DESC, rowid DESC LIMIT $limit", user, row = message)
    fun latest() = rows("SELECT $columns, MAX(date) FROM messages GROUP BY user", row = message)
    fun message(id: String) = rows("SELECT $columns FROM messages WHERE id=?", id, row = message).firstOrNull()
    /** Messages stay in the order they arrived, whatever the clocks say. */
    fun lastDate(user: String) = rows("SELECT COALESCE(MAX(date),0) FROM messages WHERE user=?", user) { getLong(0) }.first()
    fun unread() = rows("SELECT DISTINCT user FROM messages WHERE read=0") { getString(0) }.toSet()
    /** False when this message was already here. */
    fun add(m: ChatMessage): Boolean = (writableDatabase.insertWithOnConflict("messages", null, ContentValues().apply {
        put("id", m.id); put("user", m.user); put("state", m.state.name); put("text", m.text); put("date", m.date); put("photo", m.photo); put("read", m.read)
    }, SQLiteDatabase.CONFLICT_IGNORE) >= 0).also { changed() }
    fun setState(id: String, user: String, state: ChatState, from: List<ChatState>) {
        writableDatabase.execSQL("UPDATE messages SET state=? WHERE id=? AND user=? AND state IN (${from.joinToString { "'${it.name}'" }})", arrayOf(state.name, id, user)); changed()
    }
    fun setPhoto(id: String, photo: String) { writableDatabase.execSQL("UPDATE messages SET photo=? WHERE id=?", arrayOf(photo, id)); changed() }
    /** Returns the messages that were unread. */
    fun markRead(user: String): List<String> {
        val ids = rows("SELECT id FROM messages WHERE user=? AND read=0", user) { getString(0) }
        if (ids.isNotEmpty()) { writableDatabase.execSQL("UPDATE messages SET read=1 WHERE user=?", arrayOf(user)); changed() }
        return ids
    }
    fun delete(id: String) { photo(id).delete(); writableDatabase.delete("outbox", "id=?", arrayOf(id)); writableDatabase.delete("messages", "id=?", arrayOf(id)); changed() }
    fun deleteChat(user: String) { messages(user, Int.MAX_VALUE).forEach { photo(it.id).delete() }; for (t in listOf("messages", "outbox")) writableDatabase.delete(t, "user=?", arrayOf(user)); changed() }

    // Outbox
    data class Out(val n: Long, val id: String, val user: String, val content: String, val ttl: Int, val created: Long)
    fun queue(id: String, user: String, content: String, ttl: Int) { writableDatabase.insertOrThrow("outbox", null, ContentValues().apply { put("id", id); put("user", user); put("content", content); put("ttl", ttl); put("created", System.currentTimeMillis()) }) }
    fun outbox() = rows("SELECT n,id,user,content,ttl,created FROM outbox ORDER BY n LIMIT 50") { Out(getLong(0), getString(1), getString(2), getString(3), getInt(4), getLong(5)) }
    fun unqueue(id: String) { writableDatabase.delete("outbox", "id=?", arrayOf(id)) }
    fun sent(n: Long) { writableDatabase.delete("outbox", "n=?", arrayOf("$n")) }

    // Received, but not readable yet
    fun wait(id: String, event: String) { writableDatabase.insertWithOnConflict("waiting", null, ContentValues().apply { put("id", id); put("event", event); put("created", System.currentTimeMillis()) }, SQLiteDatabase.CONFLICT_IGNORE) }
    fun waiting() = rows("SELECT id,event,created FROM waiting LIMIT 200") { Triple(getString(0), getString(1), getLong(2)) }
    fun stopWaiting(id: String) { writableDatabase.delete("waiting", "id=?", arrayOf(id)) }

    fun get(name: String) = rows("SELECT value FROM state WHERE name=?", name) { getString(0) }.firstOrNull()
    fun set(name: String, value: String) { writableDatabase.execSQL("INSERT OR REPLACE INTO state VALUES(?,?)", arrayOf(name, value)) }

    fun photo(id: String): File = File(File(c.filesDir, "photos").apply { mkdirs() }, id.filter { it.isLetterOrDigit() || it == '-' })
    fun wipe() {
        for (t in listOf("people", "messages", "outbox", "waiting", "state")) writableDatabase.delete(t, null, null)
        File(c.filesDir, "photos").deleteRecursively(); changed()
    }

    companion object {
        /** Goes up after every change, so screens know when to read again. */
        val version = MutableStateFlow(0)
        @Volatile private var one: ChatStore? = null
        fun of(c: Context): ChatStore = one ?: synchronized(this) { one ?: ChatStore(c.applicationContext).also { one = it } }
    }
}
