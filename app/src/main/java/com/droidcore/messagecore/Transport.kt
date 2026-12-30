package com.droidcore.messagecore

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.ContentProvider
import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.app.Activity
import android.app.Service
import android.graphics.Bitmap
import android.graphics.ImageDecoder
import android.net.Uri
import android.os.IBinder
import android.os.ParcelFileDescriptor
import android.provider.BlockedNumberContract
import android.provider.Telephony
import android.provider.Telephony.Mms
import android.provider.Telephony.Sms
import android.telephony.SmsManager
import android.telephony.SubscriptionManager
import com.google.android.mms.ContentType
import com.google.android.mms.pdu_alt.EncodedStringValue
import com.google.android.mms.pdu_alt.NotificationInd
import com.google.android.mms.pdu_alt.NotifyRespInd
import com.google.android.mms.pdu_alt.PduBody
import com.google.android.mms.pdu_alt.PduComposer
import com.google.android.mms.pdu_alt.PduHeaders
import com.google.android.mms.pdu_alt.PduParser
import com.google.android.mms.pdu_alt.PduPart
import com.google.android.mms.pdu_alt.PduPersister
import com.google.android.mms.pdu_alt.RetrieveConf
import com.google.android.mms.pdu_alt.SendReq
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileNotFoundException
import java.io.IOException
import java.util.UUID
import java.util.concurrent.Executors

private val worker = Executors.newSingleThreadExecutor()

/** Work that outlives onReceive, with the ten seconds Android allows. */
private fun BroadcastReceiver.background(work: () -> Unit) {
    val pending = goAsync()
    worker.execute { try { work() } catch (_: Exception) { /* Never log message content. */ } finally { pending.finish() } }
}

/** Sends through the SIM card. The carrier's normal charges apply. */
class Sender(private val c: Context) {
    private val store = Store(c)
    private fun manager(sub: Int = SubscriptionManager.getDefaultSmsSubscriptionId()): SmsManager {
        @Suppress("DEPRECATION")
        val base = if (android.os.Build.VERSION.SDK_INT >= 31) c.getSystemService(SmsManager::class.java) else SmsManager.getDefault()
        @Suppress("DEPRECATION")
        return if (sub == SubscriptionManager.INVALID_SUBSCRIPTION_ID) base else if (android.os.Build.VERSION.SDK_INT >= 31) base.createForSubscriptionId(sub) else SmsManager.getSmsManagerForSubscriptionId(sub)
    }

    /** Groups and pictures need MMS. Everything else is a plain text message. */
    fun send(to: List<String>, text: String, image: Uri? = null) {
        if (to.size == 1 && image == null) sms(to[0], text) else mms(to, text, image)
    }
    private fun sms(to: String, text: String) {
        val row = c.contentResolver.insert(Sms.CONTENT_URI, ContentValues().apply {
            put("address", to); put("body", text); put("date", System.currentTimeMillis()); put("read", 1); put("seen", 1)
            put("type", Sms.MESSAGE_TYPE_OUTBOX); put("thread_id", store.threadFor(listOf(to)))
        }) ?: throw IOException("Could not save the message")
        try {
            val sms = manager()
            val parts = sms.divideMessage(text)
            val results = parts.indices.map { result(ResultReceiver.SMS_SENT, row, it, parts.size) }
            sms.sendMultipartTextMessage(to, null, parts, ArrayList(results), null)
        } catch (e: RuntimeException) { fail(row, Sms.MESSAGE_TYPE_FAILED, "type") }
    }
    fun mms(to: List<String>, text: String, image: Uri?) {
        val sms = manager()
        val limit = sms.carrierConfigValues.getInt(SmsManager.MMS_CONFIG_MAX_MESSAGE_SIZE, 300 * 1024)
        val picture = image?.let { shrink(it, limit - 8 * 1024 - text.toByteArray().size) }
        val request = compose(to, text, picture)
        val row = PduPersister.getPduPersister(c).persist(request, Mms.Outbox.CONTENT_URI, true, true, null, SubscriptionManager.getDefaultSmsSubscriptionId())
        try {
            val file = PduProvider.create(c)
            PduProvider.file(c, file).writeBytes(PduComposer(c, request).make() ?: throw IOException("Could not build the message"))
            sms.sendMultimediaMessage(c, file, null, null, result(ResultReceiver.MMS_SENT, row, 0, 1, file))
        } catch (e: Exception) { fail(row, Mms.MESSAGE_BOX_FAILED, "msg_box") }
    }
    fun retry(m: Message, to: List<String>) {
        if (m.state == State.TO_DOWNLOAD) { download(ContentUris.withAppendedId(Mms.CONTENT_URI, m.id)); return }
        send(to, m.text, m.images.firstOrNull())
        store.delete(m)
    }
    /** [row] is the notice that a picture message is waiting at the carrier. */
    fun download(row: Uri) {
        val location = c.contentResolver.read(row, arrayOf("ct_l", "tr_id"), null, null, null) { getString(0) }.firstOrNull() ?: return
        val file = PduProvider.create(c)
        manager().downloadMultimediaMessage(c, location, file, null, result(ResultReceiver.MMS_DOWNLOADED, row, 0, 1, file))
    }
    /** Tells the carrier that the message arrived, so it isn't announced again. */
    fun acknowledge(transaction: ByteArray) = try {
        val file = PduProvider.create(c)
        PduProvider.file(c, file).writeBytes(PduComposer(c, NotifyRespInd(PduHeaders.CURRENT_MMS_VERSION, transaction, PduHeaders.STATUS_RETRIEVED)).make())
        manager().sendMultimediaMessage(c, file, null, null, result(ResultReceiver.DONE, file, 0, 1, file))
    } catch (_: Exception) {}

    private fun fail(row: Uri, state: Int, column: String) { c.contentResolver.update(row, ContentValues().apply { put(column, state) }, null, null) }
    private fun result(action: String, row: Uri, part: Int, parts: Int, file: Uri? = null) = PendingIntent.getBroadcast(c, 0,
        Intent(action, Uri.withAppendedPath(row, "part/$part"), c, ResultReceiver::class.java).putExtra("row", row).putExtra("last", part == parts - 1).putExtra("file", file),
        // Android adds the result, so this has to be mutable. It is explicit and stays inside this app.
        (if (android.os.Build.VERSION.SDK_INT >= 31) PendingIntent.FLAG_MUTABLE else 0) or PendingIntent.FLAG_ONE_SHOT)

    /** Carriers accept a few hundred kilobytes, so photos are scaled down until they fit. Location data is dropped. */
    private fun shrink(image: Uri, limit: Int): ByteArray {
        var side = 1600
        while (side >= 320) {
            val bitmap = ImageDecoder.decodeBitmap(ImageDecoder.createSource(c.contentResolver, image)) { decoder, info, _ ->
                val scale = minOf(1f, side.toFloat() / maxOf(info.size.width, info.size.height))
                decoder.setTargetSize(maxOf(1, (info.size.width * scale).toInt()), maxOf(1, (info.size.height * scale).toInt()))
                decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
            }
            for (quality in intArrayOf(85, 70, 50)) {
                val out = ByteArrayOutputStream()
                bitmap.compress(Bitmap.CompressFormat.JPEG, quality, out)
                if (out.size() <= limit) return out.toByteArray()
            }
            side = side * 2 / 3
        }
        throw IOException("The picture is too large")
    }

    companion object {
        fun compose(to: List<String>, text: String, picture: ByteArray?): SendReq {
            val parts = buildList {
                if (picture != null) add(part("image/jpeg", "image.jpg", picture))
                if (text.isNotEmpty()) add(part("text/plain", "text.txt", text.toByteArray()).apply { charset = 106 })
            }
            val show = (if (picture != null) "<img src=\"image.jpg\" region=\"Image\"/>" else "") + (if (text.isNotEmpty()) "<text src=\"text.txt\" region=\"Text\"/>" else "")
            val layout = "<smil><head><layout><root-layout/><region id=\"Image\" height=\"80%\" width=\"100%\" fit=\"meet\"/><region id=\"Text\" top=\"80%\" height=\"20%\" width=\"100%\"/></layout></head><body><par dur=\"5000ms\">$show</par></body></smil>"
            return SendReq().apply {
                setTo(EncodedStringValue.encodeStrings(to.toTypedArray()))
                date = System.currentTimeMillis() / 1000
                body = PduBody().apply { addPart(part(ContentType.APP_SMIL, "smil.xml", layout.toByteArray())); parts.forEach { addPart(it) } }
                messageClass = PduHeaders.MESSAGE_CLASS_PERSONAL_STR.toByteArray()
                expiry = 7 * 86400L
                priority = PduHeaders.PRIORITY_NORMAL
                deliveryReport = PduHeaders.VALUE_NO
                readReport = PduHeaders.VALUE_NO
                messageSize = parts.sumOf { it.data.size }.toLong()
            }
        }
        private fun part(type: String, name: String, bytes: ByteArray) = PduPart().apply {
            contentType = type.toByteArray(); contentLocation = name.toByteArray(); contentId = name.substringBefore('.').toByteArray(); this.name = name.toByteArray(); data = bytes
        }
    }
}

class SmsReceiver : BroadcastReceiver() {
    override fun onReceive(c: Context, intent: Intent) {
        if (intent.action != Sms.Intents.SMS_DELIVER_ACTION) return
        val parts = Sms.Intents.getMessagesFromIntent(intent)?.filterNotNull().orEmpty()
        val from = parts.firstOrNull()?.displayOriginatingAddress ?: return
        val text = parts.joinToString("") { it.displayMessageBody ?: "" }
        val sent = parts[0].timestampMillis
        background {
            if (blocked(c, from)) return@background
            val thread = Store(c).threadFor(listOf(from))
            val open = Notifier.visible == thread
            c.contentResolver.insert(Sms.Inbox.CONTENT_URI, ContentValues().apply {
                put("address", from); put("body", text); put("date", System.currentTimeMillis()); put("date_sent", sent); put("thread_id", thread)
                put("read", if (open) 1 else 0); put("seen", if (open) 1 else 0)
            })
            Notifier(c).show(thread)
        }
    }
}
private fun blocked(c: Context, from: String) = try { BlockedNumberContract.isBlocked(c, from) } catch (_: RuntimeException) { false }

class MmsReceiver : BroadcastReceiver() {
    override fun onReceive(c: Context, intent: Intent) {
        val data = intent.getByteArrayExtra("data") ?: return
        background {
            val notice = PduParser(data).parse() as? NotificationInd ?: return@background
            if (notice.from?.string?.let { blocked(c, it) } == true) return@background
            // Carriers announce a message again until it is acknowledged.
            val again = c.contentResolver.read(Mms.CONTENT_URI, arrayOf("_id"), "ct_l=? AND m_type=130", arrayOf(String(notice.contentLocation)), null) { getLong(0) }.firstOrNull()
            val row = again?.let { ContentUris.withAppendedId(Mms.CONTENT_URI, it) }
                ?: PduPersister.getPduPersister(c).persist(notice, Mms.Inbox.CONTENT_URI, true, true, null, intent.getIntExtra(SubscriptionManager.EXTRA_SUBSCRIPTION_INDEX, SubscriptionManager.INVALID_SUBSCRIPTION_ID))
            Sender(c).download(row)
        }
    }
}

/** Results for messages this app sent or fetched. */
class ResultReceiver : BroadcastReceiver() {
    override fun onReceive(c: Context, intent: Intent) {
        @Suppress("DEPRECATION") val row = intent.getParcelableExtra<Uri>("row") ?: return
        @Suppress("DEPRECATION") val file = intent.getParcelableExtra<Uri>("file")
        val ok = resultCode == Activity.RESULT_OK
        val last = intent.getBooleanExtra("last", true)
        background {
            try {
                when (intent.action) {
                    // A long text goes out in parts. One failed part fails the message.
                    SMS_SENT -> if (!ok) set(c, row, "type", Sms.MESSAGE_TYPE_FAILED) else if (last) set(c, row, "type", Sms.MESSAGE_TYPE_SENT, "type!=" + Sms.MESSAGE_TYPE_FAILED)
                    MMS_SENT -> set(c, row, "msg_box", if (ok) Mms.MESSAGE_BOX_SENT else Mms.MESSAGE_BOX_FAILED)
                    MMS_DOWNLOADED -> if (ok && file != null) received(c, row, PduProvider.file(c, file).readBytes()) else thread(c, row)?.let { Notifier(c).show(it) }
                }
            } finally { file?.let { PduProvider.file(c, it).delete() } }
        }
    }
    private fun set(c: Context, row: Uri, column: String, value: Int, where: String? = null) { c.contentResolver.update(row, ContentValues().apply { put(column, value) }, where, null) }

    companion object {
        const val SMS_SENT = "sms_sent"; const val MMS_SENT = "mms_sent"; const val MMS_DOWNLOADED = "mms_downloaded"; const val DONE = "done"
        private fun thread(c: Context, row: Uri) = c.contentResolver.read(row, arrayOf("thread_id"), null, null, null) { getLong(0) }.firstOrNull()

        /** Replace the notice with the message itself. */
        internal fun received(c: Context, notice: Uri, bytes: ByteArray) {
            val message = PduParser(bytes).parse() as? RetrieveConf ?: return
            val row = PduPersister.getPduPersister(c).persist(message, Mms.Inbox.CONTENT_URI, true, true, null, SubscriptionManager.getDefaultSmsSubscriptionId())
            c.contentResolver.update(row, ContentValues().apply { put("date", System.currentTimeMillis() / 1000) }, null, null)
            val transaction = c.contentResolver.read(notice, arrayOf("tr_id"), null, null, null) { getString(0) }.firstOrNull()
            c.contentResolver.delete(notice, null, null)
            transaction?.let { Sender(c).acknowledge(it.toByteArray(Charsets.ISO_8859_1)) }
            thread(c, row)?.let { Notifier(c).show(it) }
        }
    }
}

/** "Can't talk now" replies from the Phone app. */
class QuickReplyService : Service() {
    override fun onBind(intent: Intent?): IBinder? = null
    override fun onStartCommand(intent: Intent?, flags: Int, id: Int): Int {
        val to = intent?.data?.schemeSpecificPart?.substringBefore('?')?.split(',', ';')?.mapNotNull { Store.number(this, it) }.orEmpty()
        val text = intent?.getStringExtra(Intent.EXTRA_TEXT)
        if (to.isNotEmpty() && !text.isNullOrEmpty()) worker.execute { try { Sender(applicationContext).send(to, text) } catch (_: Exception) {} finally { stopSelf(id) } }
        else stopSelf(id)
        return START_NOT_STICKY
    }
}

/** Hands one picture message at a time to Android's MMS service, in a random private file. */
class PduProvider : ContentProvider() {
    override fun onCreate() = true
    override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor {
        val file = file(context!!, uri)
        if (!file.exists()) throw FileNotFoundException()
        return ParcelFileDescriptor.open(file, ParcelFileDescriptor.parseMode(mode))
    }
    override fun getType(uri: Uri) = "application/vnd.wap.mms-message"
    override fun query(u: Uri, p: Array<String>?, s: String?, a: Array<String>?, o: String?) = null
    override fun insert(u: Uri, v: ContentValues?) = null
    override fun delete(u: Uri, s: String?, a: Array<String>?) = 0
    override fun update(u: Uri, v: ContentValues?, s: String?, a: Array<String>?) = 0
    companion object {
        fun create(c: Context): Uri = Uri.parse("content://com.droidcore.messagecore.pdu/" + UUID.randomUUID()).also { file(c, it).createNewFile() }
        fun file(c: Context, uri: Uri): File = File(File(c.cacheDir, "pdu").apply { mkdirs() }, UUID.fromString(uri.lastPathSegment).toString())
    }
}
