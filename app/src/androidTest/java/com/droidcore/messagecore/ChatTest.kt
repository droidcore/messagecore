package com.droidcore.messagecore

import android.content.Context
import android.content.ContextWrapper
import android.graphics.Bitmap
import android.net.Uri
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.UUID

/** Complete chat clients against a local test server. Skipped in builds that use the real one. */
@RunWith(AndroidJUnit4::class)
class ChatTest {
    private val base = InstrumentationRegistry.getInstrumentation().targetContext
    private val clients = mutableListOf<Phone>()
    private val run = UUID.randomUUID().toString().take(8)

    /** Its own files, settings and database, like a separate phone. */
    private inner class Phone(val name: String, create: Boolean = true) : ContextWrapper(base) {
        private val id = UUID.randomUUID().toString().take(8)
        private val root = File(base.cacheDir, "phone-$id").apply { mkdirs() }
        override fun getApplicationContext(): Context = this
        override fun getFilesDir() = root
        override fun getSharedPreferences(n: String, mode: Int) = base.getSharedPreferences("$n-$id", mode)
        override fun getDatabasePath(n: String) = File(root, n)
        val chat = Chat(this, ChatStore(this))
        val user get() = chat.signIn.value!!.user
        init { clients += this; chat.signIn("$name-$run", PASSWORD, create) }
        fun find(p: Phone) = chat.find("${p.name}-$run").user
        fun say(p: Phone, text: String, photo: Uri? = null) { chat.send(find(p), text, photo); settle() }
        fun settle() { chat.run {}.get() }
        fun texts(p: Phone) = chat.store.messages(p.user).filter { it.state != ChatState.NOTICE }.map { it.text }.reversed()
        fun state(p: Phone) = chat.store.messages(p.user).first { it.mine }.state
        fun close() { Delivery.stop(base); chat.store.close(); root.deleteRecursively(); base.deleteSharedPreferences("chat-$id") }
    }

    @Before fun local() = assumeTrue(BuildConfig.API.startsWith("http://10.0.2.2"))
    @After fun clean() = clients.forEach { it.close() }

    private fun friends(): Pair<Phone, Phone> {
        val a = Phone("ann"); val b = Phone("bob")
        a.say(b, "hi"); b.chat.check(); b.chat.accept(a.user); b.settle(); a.chat.check()
        return a to b
    }

    @Test fun requestThenReceipts() {
        val a = Phone("ann"); val b = Phone("bob")
        a.say(b, "Olá 👋"); assertEquals(ChatState.SENT, a.state(b))
        b.chat.check()
        assertEquals(listOf("Olá 👋"), b.texts(a))
        assertEquals(Standing.REQUEST, b.chat.store.person(a.user)!!.standing)
        b.chat.read(a.user); b.settle(); a.chat.check()
        assertEquals("A stranger learns nothing", ChatState.SENT, a.state(b))
        b.chat.accept(a.user); b.settle(); a.chat.check()
        assertEquals("Accepting tells them", ChatState.READ, a.state(b))
        a.say(b, "two"); b.chat.check(); a.chat.check()
        assertEquals(ChatState.DELIVERED, a.state(b))
        b.chat.read(a.user); b.settle(); a.chat.check()
        assertEquals(ChatState.READ, a.state(b))
        b.say(a, "back"); a.chat.check()
        assertEquals(listOf("Olá 👋", "two", "back"), a.texts(b))
        assertEquals(a.texts(b), b.texts(a))
    }
    @Test fun receiptsCanBeOff() {
        val (a, b) = friends()
        b.chat.vault.receipts = false
        a.say(b, "x"); b.chat.check(); b.chat.read(a.user); b.settle(); a.chat.check()
        assertEquals(ChatState.DELIVERED, a.state(b))
    }
    @Test fun photoArrivesUnchanged() {
        val (a, b) = friends()
        val file = File(a.filesDir, "source.jpg")
        file.outputStream().use { Bitmap.createBitmap(2400, 1800, Bitmap.Config.ARGB_8888).apply { for (x in 0 until 2400 step 7) for (y in 0 until 1800 step 5) setPixel(x, y, x * y) }.compress(Bitmap.CompressFormat.JPEG, 97, it) }
        a.say(b, "look", Uri.fromFile(file)); b.chat.check()
        val m = b.chat.store.messages(a.user).first()
        assertEquals(Chat.LOCAL, m.photo); assertEquals("look", m.text)
        assertArrayEquals(file.readBytes(), b.chat.store.photo(m.id).readBytes())
    }
    @Test fun strangersPhotoWaits() {
        val a = Phone("ann"); val b = Phone("bob")
        val file = File(a.filesDir, "source.jpg").apply { writeBytes(ByteArray(5000) { it.toByte() }) }
        a.say(b, "", Uri.fromFile(file)); b.chat.check()
        val m = b.chat.store.messages(a.user).first()
        assertFalse(b.chat.store.photo(m.id).exists())
        b.chat.accept(a.user); b.settle()
        assertTrue(b.chat.store.photo(m.id).exists())
    }
    @Test fun blockedPeopleStayOut() {
        val (a, b) = friends()
        b.chat.block(a.user, true)
        a.say(b, "blocked"); b.chat.check(); a.chat.check()
        assertEquals(listOf("hi"), b.texts(a))
        assertEquals("The sender isn't told", ChatState.SENT, a.state(b))
        b.chat.block(a.user, false); a.say(b, "again"); b.chat.check()
        assertEquals(listOf("hi", "again"), b.texts(a))
    }
    @Test fun secondPhoneGetsCopiesAndIsAnnounced() {
        val (a, b) = friends()
        val a2 = Phone("ann", create = false)
        b.chat.check()
        b.say(a, "to both"); a.chat.check(); a2.chat.check()
        assertTrue(a.texts(b).contains("to both"))
        assertEquals("Older messages stay on the first phone", listOf("to both"), a2.texts(b))
        assertTrue(b.chat.store.messages(a.user).any { it.state == ChatState.NOTICE })
        a.chat.check(); a.say(b, "from one"); a2.chat.check(); b.chat.check()
        val copy = a2.chat.store.messages(b.user).first()
        assertEquals("from one", copy.text); assertTrue(copy.mine)
        a.chat.removePhone(a2.chat.signIn.value!!.device); a2.chat.check()
        assertNull("A removed phone signs itself out", a2.chat.signIn.value)
        assertEquals("but keeps its history", 2, a2.chat.store.messages(b.user()).size)
    }
    private fun Phone.user() = user
    @Test fun securityCodesMatchAndChange() {
        val (a, b) = friends()
        val code = a.chat.securityCode(b.user)
        assertTrue(Regex("(\\d{5} ){7}\\d{5}").matches(code))
        assertEquals(code, b.chat.securityCode(a.user))
        Phone("bob", create = false); a.chat.check()
        val now = a.chat.securityCode(b.user)
        assertNotEquals(code, now)
        b.chat.check(); assertEquals(now, b.chat.securityCode(a.user))
    }
    @Test fun manyMessagesInOrderAfterRestart() {
        val (a, b) = friends()
        val all = (1..120).map { "message $it" }
        all.forEach { a.chat.send(b.user, it, null) }; a.settle(); repeat(3) { a.chat.check() }
        // A new object on the same files is what a restarted app looks like.
        val again = Chat(b, ChatStore(b)); again.check()
        assertEquals(listOf("hi") + all, again.store.messages(a.user).map { it.text }.reversed())
        assertEquals(0, again.waiting())
        again.store.close()
    }
    @Test fun theServerCannotMoveAMessage() {
        val (a, b) = friends(); val c = Phone("cat")
        // Cat tries to pass off her sealed message as Ann's by using Ann's conversation.
        c.say(b, "from cat"); b.chat.check()
        assertEquals(listOf("hi"), b.texts(a))
        assertEquals(listOf("from cat"), b.texts(c))
    }
    @Test fun offlineMessagesWait() {
        val (a, b) = friends()
        val id = "offline-" + UUID.randomUUID()
        a.chat.store.add(ChatMessage(id, b.user, ChatState.SENDING, "later", System.currentTimeMillis(), null, true))
        a.chat.store.queue(id, b.user, JSONObject().put("kind", "message").put("id", id).put("text", "later").toString(), 86400)
        a.chat.check(); b.chat.check()
        assertEquals("later", b.texts(a).last()); assertTrue(a.chat.store.outbox().isEmpty())
    }
    @Test fun wrongPasswordExplains() {
        val a = Phone("ann"); val name = a.name
        val e = assertThrows(ApiException::class.java) { Chat(a, a.chat.store).signIn("$name-$run", "wrong password 1", false) }
        assertEquals(401, e.status); assertEquals("Invalid username or password.", e.message)
    }
    @Test fun signInIsStoredEncrypted() {
        val a = Phone("ann"); val s = a.chat.signIn.value!!
        val raw = a.getSharedPreferences("chat", 0).all.toString()
        assertFalse(raw.contains(s.token) || raw.contains(s.passphrase) || raw.contains(PASSWORD))
        assertEquals(s, Vault(a).load())
        a.chat.signOut(true); assertNull(Vault(a).load()); assertFalse(File(a.filesDir, "crypto").exists())
    }
    private companion object { const val PASSWORD = "invented-pass-123" }
}
