package com.droidcore.messagecore

import android.content.Context
import android.net.Uri
import android.os.Bundle
import java.io.IOException

/**
 * The account signed in to DroidCore Services on this phone.
 * Android only lets apps with DroidCore's signature ask, and the account session stays in that app.
 */
object PhoneAccount {
    private val core = Uri.parse("content://online.bindb.droidcore.dcs.core")
    class Reply(val token: String, val user: String, val username: String)

    /** The name to show, or null when DroidCore Services isn't there or nobody is signed in. */
    fun name(c: Context): String? = try {
        val signedIn = c.contentResolver.query(Uri.withAppendedPath(core, "status"), null, null, null, null)?.use { it.moveToFirst() && it.getInt(it.getColumnIndexOrThrow("cloud_enabled")) == 1 } == true
        if (!signedIn) null else c.contentResolver.query(Uri.withAppendedPath(core, "profile"), null, null, null, null)?.use { if (it.moveToFirst()) it.getString(it.getColumnIndexOrThrow("display_name")) else null }
    } catch (_: SecurityException) { null } catch (_: IllegalArgumentException) { null }

    fun enroll(c: Context, device: String): Reply {
        val reply = try {
            c.contentResolver.call(core, "chat_enroll", null, Bundle().apply { putString("device", device); putString("label", deviceLabel()) })
        } catch (_: SecurityException) { null } catch (_: IllegalArgumentException) { null }
        // Versions before 0.3.0 don't know this request.
        val token = reply?.getString("token"); val user = reply?.getString("user"); val username = reply?.getString("username")
        if (token != null && user != null && username != null) return Reply(token, user, username)
        val status = reply?.getInt("status") ?: throw ApiException(0, c.getString(R.string.services_update))
        if (status == 0) throw IOException("DroidCore Services couldn't reach the server")
        throw ApiException(status, reply.getString("error") ?: c.getString(R.string.services_update))
    }
}
