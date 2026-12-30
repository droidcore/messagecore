package com.droidcore.messagecore

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Person
import android.app.RemoteInput
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.ShortcutInfo
import android.content.pm.ShortcutManager
import android.graphics.drawable.Icon
import android.net.Uri
import android.os.Build
import kotlin.concurrent.thread

class Notifier(private val c: Context) {
    private val manager = c.getSystemService(NotificationManager::class.java)

    /** Conversation shortcuts. Before Android 11 the app has to make room for a new one itself. */
    private fun publish(shortcut: ShortcutInfo) {
        val manager = c.getSystemService(ShortcutManager::class.java)
        if (Build.VERSION.SDK_INT >= 30) { manager.pushDynamicShortcut(shortcut); return }
        val others = manager.dynamicShortcuts.filter { it.id != shortcut.id }.sortedByDescending { it.lastChangedTimestamp }
        manager.removeDynamicShortcuts(others.drop((manager.maxShortcutCountPerActivity - 1).coerceAtLeast(0)).map { it.id })
        manager.addDynamicShortcuts(listOf(shortcut))
    }
    fun show(thread: Long) {
        if (visible == thread) return
        val store = Store(c)
        val unread = store.messages(thread, 8).takeWhile { !it.mine }.reversed()
        if (unread.isEmpty()) return
        val people = store.addresses(thread).map(store::contact)
        val title = people.joinToString { it.title }
        manager.createNotificationChannel(NotificationChannel(CHANNEL, c.getString(R.string.channel_messages), NotificationManager.IMPORTANCE_HIGH))
        fun person(contact: Contact) = Person.Builder().setName(contact.title).setKey(contact.address).setIcon(face(contact)).build()
        val style = Notification.MessagingStyle(Person.Builder().setName(c.getString(R.string.you)).build()).setGroupConversation(people.size > 1)
        if (people.size > 1) style.conversationTitle = title
        for (m in unread) {
            val from = m.sender?.let(store::contact) ?: people.first()
            val text = m.text.ifEmpty { c.getString(if (m.state == State.TO_DOWNLOAD) R.string.picture_waiting else R.string.picture) }
            style.addMessage(text, m.date, person(from))
        }
        val open = Intent(c, MainActivity::class.java).setAction(Intent.ACTION_VIEW).putExtra(MainActivity.THREAD, thread).setData(Uri.parse("droidcore-thread:$thread")).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        val shortcut = "thread-$thread"
        publish(ShortcutInfo.Builder(c, shortcut).setShortLabel(title.take(40)).setLongLived(true).setIntent(open).setPerson(person(people.first()))
            .setIcon(face(people.first())).build())
        val input = RemoteInput.Builder(REPLY).setLabel(c.getString(R.string.reply)).build()
        val reply = Notification.Action.Builder(Icon.createWithResource(c, R.drawable.ic_send), c.getString(R.string.reply), broadcast(thread, REPLY, true)).addRemoteInput(input).setAllowGeneratedReplies(false)
            .setSemanticAction(Notification.Action.SEMANTIC_ACTION_REPLY).build()
        val read = Notification.Action.Builder(Icon.createWithResource(c, R.drawable.ic_check), c.getString(R.string.mark_read), broadcast(thread, READ, false)).setSemanticAction(Notification.Action.SEMANTIC_ACTION_MARK_AS_READ).build()
        manager.notify(id(thread), Notification.Builder(c, CHANNEL).setSmallIcon(R.drawable.ic_chat).setStyle(style).setShortcutId(shortcut).setCategory(Notification.CATEGORY_MESSAGE)
            .setVisibility(Notification.VISIBILITY_PRIVATE).setAutoCancel(true).setContentIntent(PendingIntent.getActivity(c, 0, open, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT))
            .addAction(reply).addAction(read).build())
    }
    fun showChat(user: String) {
        val store = ChatStore.of(c)
        val who = store.person(user) ?: return
        val open = Intent(c, MainActivity::class.java).setAction(Intent.ACTION_VIEW).putExtra(MainActivity.CHAT, user).setData(Uri.parse("droidcore-chat:$user")).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        manager.createNotificationChannel(NotificationChannel(CHANNEL, c.getString(R.string.channel_messages), NotificationManager.IMPORTANCE_HIGH))
        val note = Notification.Builder(c, CHANNEL).setSmallIcon(R.drawable.ic_chat).setCategory(Notification.CATEGORY_MESSAGE).setVisibility(Notification.VISIBILITY_PRIVATE).setAutoCancel(true)
            .setContentIntent(PendingIntent.getActivity(c, 0, open, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT))
        // A stranger's words don't belong on the lock screen or in a heads-up.
        if (who.standing != Standing.ACCEPTED) note.setContentTitle(c.getString(R.string.request_note)).setContentText("@" + who.username)
        else {
            val unread = store.messages(user, 8).takeWhile { it.state == ChatState.RECEIVED && !it.read }.reversed()
            if (unread.isEmpty()) return
            val person = Person.Builder().setName(who.name).setKey(user).setIcon(face(Contact(user, who.name, null))).build()
            val style = Notification.MessagingStyle(Person.Builder().setName(c.getString(R.string.you)).build())
            for (m in unread) style.addMessage(m.text.ifEmpty { c.getString(R.string.picture) }, m.date, person)
            val data = Uri.parse("droidcore-chat:$user")
            fun action(name: String, mutable: Boolean) = PendingIntent.getBroadcast(c, 0, Intent(name, data, c, NotificationReceiver::class.java).putExtra(MainActivity.CHAT, user),
                PendingIntent.FLAG_UPDATE_CURRENT or if (!mutable) PendingIntent.FLAG_IMMUTABLE else if (Build.VERSION.SDK_INT >= 31) PendingIntent.FLAG_MUTABLE else 0)
            note.setStyle(style)
                .addAction(Notification.Action.Builder(Icon.createWithResource(c, R.drawable.ic_send), c.getString(R.string.reply), action(REPLY, true)).addRemoteInput(RemoteInput.Builder(REPLY).setLabel(c.getString(R.string.reply)).build()).setAllowGeneratedReplies(false).build())
                .addAction(Notification.Action.Builder(Icon.createWithResource(c, R.drawable.ic_check), c.getString(R.string.mark_read), action(READ, false)).build())
        }
        manager.notify(user, 0, note.build())
    }
    fun cancelChat(user: String) = manager.cancel(user, 0)
    private fun face(contact: Contact): Icon = contact.photo?.let { Icon.createWithContentUri(it) } ?: Icon.createWithResource(c, R.mipmap.ic_person_face)
    fun cancel(thread: Long) = manager.cancel(id(thread))

    private fun broadcast(thread: Long, action: String, mutable: Boolean) = PendingIntent.getBroadcast(c, 0, Intent(action, Uri.parse("droidcore-thread:$thread"), c, NotificationReceiver::class.java).putExtra(MainActivity.THREAD, thread),
        PendingIntent.FLAG_UPDATE_CURRENT or if (!mutable) PendingIntent.FLAG_IMMUTABLE else if (Build.VERSION.SDK_INT >= 31) PendingIntent.FLAG_MUTABLE else 0)

    companion object {
        const val REPLY = "reply"; const val READ = "read"
        private const val CHANNEL = "messages"
        /** The conversation on screen doesn't need a notification. */
        @Volatile var visible: Long? = null
        @Volatile var visibleChat: String? = null
        private fun id(thread: Long) = thread.hashCode()
    }
}

class NotificationReceiver : BroadcastReceiver() {
    override fun onReceive(c: Context, intent: Intent) {
        val conversation = intent.getLongExtra(MainActivity.THREAD, -1)
        val text = RemoteInput.getResultsFromIntent(intent)?.getCharSequence(Notifier.REPLY)?.toString()?.trim()
        val pending = goAsync()
        thread {
            try {
                intent.getStringExtra(MainActivity.CHAT)?.let { user ->
                    val chat = Chat.of(c)
                    if (intent.action == Notifier.REPLY && !text.isNullOrEmpty()) chat.send(user, text, null)
                    chat.read(user)
                    Notifier(c).cancelChat(user)
                    // Wait for the queue, within the time Android gives.
                    chat.run {}.get(8, java.util.concurrent.TimeUnit.SECONDS)
                    return@thread
                }
                val store = Store(c)
                if (intent.action == Notifier.REPLY && !text.isNullOrEmpty()) Sender(c).send(store.addresses(conversation), text)
                store.markRead(conversation)
                Notifier(c).cancel(conversation)
            } catch (_: Exception) { /* A failed message stays in the conversation with a retry button. */ } finally { pending.finish() }
        }
    }
}
