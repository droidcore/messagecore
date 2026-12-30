package com.droidcore.messagecore

import android.app.PendingIntent
import android.content.ContentProvider
import android.content.ContentValues
import android.content.Context
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Binder
import android.os.Bundle
import org.json.JSONObject
import java.io.IOException

/**
 * DroidCore Video has no account of its own. It finds people and sets up calls through this app's
 * encrypted chat. Pictures and sound never pass through here.
 */
object VideoApp {
    const val NAME = "com.droidcore.corevid"
    private val uri = Uri.parse("content://com.droidcore.corevid.calls")

    /** Installed and signed by DroidCore. */
    fun ready(c: Context) = c.packageManager.checkSignatures(c.packageName, NAME) == PackageManager.SIGNATURE_MATCH

    /** False when there is no video app to take it. */
    fun deliver(c: Context, person: Person, event: JSONObject, age: Long): Boolean = ready(c) && try {
        c.contentResolver.call(uri, "event", null, Bundle().apply {
            putString("user", person.user); putString("username", person.username); putString("name", person.name)
            putString("event", event.toString()); putLong("age", age)
        })?.getBoolean("ok") == true
    } catch (_: SecurityException) { false } catch (_: IllegalArgumentException) { false }

    /** Opens the call screen for one person. The video app hands out this intent only to Messages. */
    @Suppress("DEPRECATION")
    fun dial(c: Context, person: Person): PendingIntent? = if (!ready(c)) null else try {
        c.contentResolver.call(uri, "dial", null, Bundle().apply { putString("user", person.user); putString("username", person.username); putString("name", person.name) })?.getParcelable("intent")
    } catch (_: SecurityException) { null } catch (_: IllegalArgumentException) { null }
}

/** What DroidCore Video may ask for. Every request checks that the caller has DroidCore's signature. */
class CallProvider : ContentProvider() {
    override fun onCreate() = true
    override fun call(method: String, arg: String?, extras: Bundle?): Bundle {
        val c = context!!
        if (c.packageManager.checkSignatures(Binder.getCallingUid(), android.os.Process.myUid()) != PackageManager.SIGNATURE_MATCH) throw SecurityException("Only for DroidCore apps")
        val caller = Binder.clearCallingIdentity()
        try { return Bundle().apply { answer(c, method, extras ?: Bundle()) } } finally { Binder.restoreCallingIdentity(caller) }
    }
    private fun Bundle.answer(c: Context, method: String, ask: Bundle) {
        val chat = Chat.of(c)
        try {
            when (method) {
                "status" -> { putString("username", chat.signIn.value?.username); putBoolean("instant", chat.vault.instant) }
                "people" -> chat.store.people().filter { it.standing == Standing.ACCEPTED }.sortedBy { it.name.lowercase() }.let { all ->
                    putStringArray("user", all.map { it.user }.toTypedArray()); putStringArray("username", all.map { it.username }.toTypedArray()); putStringArray("name", all.map { it.name }.toTypedArray())
                }
                "find" -> chat.find(ask.getString("username").orEmpty()).let { putString("user", it.user); putString("username", it.username); putString("name", it.name) }
                "send" -> chat.sendCall(ask.getString("user").orEmpty(), JSONObject(ask.getString("event").orEmpty()), ask.getInt("ttl", 60).coerceIn(5, 86400))
                "hurry" -> chat.hurry(ask.getInt("seconds").coerceIn(0, 120))
                "relay" -> putString("relay", chat.relay().toString())
                "instant" -> { chat.vault.instant = ask.getBoolean("on"); Delivery.schedule(c) }
                else -> throw IllegalArgumentException("Unknown request")
            }
            putBoolean("ok", true)
        } catch (e: ApiException) { putInt("status", e.status); putString("error", e.message) } catch (e: IOException) { putInt("status", 0); putString("error", c.getString(R.string.offline)) }
    }
    override fun query(uri: Uri, p: Array<out String>?, s: String?, a: Array<out String>?, o: String?) = null
    override fun getType(uri: Uri): String? = null
    override fun insert(uri: Uri, v: ContentValues?): Uri? = null
    override fun delete(uri: Uri, s: String?, a: Array<out String>?) = 0
    override fun update(uri: Uri, v: ContentValues?, s: String?, a: Array<out String>?) = 0
}
