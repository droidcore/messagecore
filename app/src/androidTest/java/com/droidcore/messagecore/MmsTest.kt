package com.droidcore.messagecore

import android.content.ContentUris
import android.content.ContentValues
import android.graphics.Bitmap
import android.provider.Telephony.Mms
import android.provider.Telephony.Sms
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.google.android.mms.pdu_alt.EncodedStringValue
import com.google.android.mms.pdu_alt.PduComposer
import com.google.android.mms.pdu_alt.PduHeaders
import com.google.android.mms.pdu_alt.PduParser
import com.google.android.mms.pdu_alt.RetrieveConf
import com.google.android.mms.pdu_alt.SendReq
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.ByteArrayOutputStream

/** Runs on an emulator where this app is the SMS app. Uses invented numbers and removes what it adds. */
@RunWith(AndroidJUnit4::class)
class MmsTest {
    private val c = InstrumentationRegistry.getInstrumentation().targetContext
    private val store = Store(c)
    private val threads = mutableListOf<Long>()
    private val sender = "+15550007001"

    @Before fun role() = assertTrue("Make this app the SMS app first", store.allowed())
    @After fun clean() { threads.forEach { store.deleteConversation(it); Notifier(c).cancel(it) } }

    private fun jpeg() = ByteArrayOutputStream().also { Bitmap.createBitmap(64, 48, Bitmap.Config.ARGB_8888).compress(Bitmap.CompressFormat.JPEG, 80, it) }.toByteArray()

    /** What a carrier would deliver: the same format with another message type and a real sender. */
    private fun incoming(text: String, picture: ByteArray?): ByteArray {
        val bytes = PduComposer(c, Sender.compose(listOf("+15550007002"), text, picture).apply { from = EncodedStringValue(sender) }).make()
        assertEquals(PduHeaders.MESSAGE_TYPE, bytes[0].toInt() and 0xff)
        bytes[1] = PduHeaders.MESSAGE_TYPE_RETRIEVE_CONF.toByte()
        return bytes
    }
    private fun notice(thread: Long) = c.contentResolver.insert(Mms.Inbox.CONTENT_URI, ContentValues().apply {
        put("thread_id", thread); put("m_type", PduHeaders.MESSAGE_TYPE_NOTIFICATION_IND); put("ct_l", "http://mms.invalid/1"); put("date", System.currentTimeMillis() / 1000); put("read", 0)
    })!!

    @Test fun composedMessageSurvivesTheWireFormat() {
        val picture = jpeg()
        val back = PduParser(PduComposer(c, Sender.compose(listOf("+15550007001", "+15550007002"), "Olá 👋", picture)).make()).parse() as SendReq
        assertEquals(listOf("+15550007001", "+15550007002"), back.to.map { it.string })
        val parts = (0 until back.body.partsNum).map { back.body.getPart(it) }
        assertEquals(listOf("application/smil", "image/jpeg", "text/plain"), parts.map { String(it.contentType) })
        assertArrayEquals(picture, parts[1].data)
        assertEquals("Olá 👋", String(parts[2].data))
    }
    @Test fun noticeIsReplacedByThePicture() {
        val thread = store.threadFor(listOf(sender)).also { threads += it }
        val row = notice(thread)
        assertEquals(State.TO_DOWNLOAD, store.messages(thread).single().state)
        ResultReceiver.received(c, row, incoming("Look at this", jpeg()))
        val m = store.messages(thread).single()
        assertEquals(State.RECEIVED, m.state)
        assertEquals("Look at this", m.text)
        assertEquals(sender, m.sender)
        assertTrue(c.contentResolver.openInputStream(m.images.single())!!.use { it.readBytes() }.isNotEmpty())
        assertTrue(System.currentTimeMillis() - m.date < 60000)
    }
    @Test fun brokenDownloadKeepsTheNotice() {
        val thread = store.threadFor(listOf(sender)).also { threads += it }
        val row = notice(thread)
        try { ResultReceiver.received(c, row, byteArrayOf(1, 2, 3)) } catch (_: RuntimeException) {}
        assertEquals(State.TO_DOWNLOAD, store.messages(thread).single().state)
    }
    @Test fun groupKeepsEveryPerson() {
        val thread = store.threadFor(listOf("+15550007001", "+15550007002", "+15550007003")).also { threads += it }
        assertEquals(3, store.addresses(thread).size)
        assertEquals(thread, store.threadFor(listOf("+15550007003", "+15550007001", "+15550007002")))
    }
    @Test fun readingAndDeleting() {
        val thread = store.threadFor(listOf(sender)).also { threads += it }
        c.contentResolver.insert(Sms.Inbox.CONTENT_URI, ContentValues().apply { put("address", sender); put("body", "one"); put("thread_id", thread); put("read", 0); put("date", System.currentTimeMillis()) })
        assertTrue(store.conversations().first { it.thread == thread }.unread)
        store.markRead(thread)
        assertFalse(store.conversations().first { it.thread == thread }.unread)
        store.delete(store.messages(thread).single())
        assertTrue(store.messages(thread).isEmpty())
    }
    @Test fun privateFilesCannotBeNamedFromOutside() {
        val uri = PduProvider.create(c)
        assertTrue(PduProvider.file(c, uri).delete())
        assertThrows(IllegalArgumentException::class.java) { PduProvider.file(c, ContentUris.withAppendedId(uri, 1).buildUpon().path("..%2F..%2Fsecret").build()) }
    }
    @Test fun numbers() {
        assertEquals("+15552001234", Store.number(c, "+1 (555) 200-1234"))
        for (bad in listOf("", "Anna", "12+34", "1", "*#06#", "+")) assertNull(bad, Store.number(c, bad))
    }
}
