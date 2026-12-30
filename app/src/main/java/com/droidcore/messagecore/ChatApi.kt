package com.droidcore.messagecore

import android.content.Context
import android.os.Build
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL
import java.security.KeyStore
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/** The server refused. [message] is written for people. */
class ApiException(val status: Int, message: String) : IOException(message)

/** Requests to the DroidCore account server. Nothing here is logged. */
object ChatApi {
    const val MAX_FILE = 12 * 1024 * 1024

    fun post(path: String, token: String?, body: JSONObject): JSONObject = json(path, token, "application/json", body.toString().toByteArray())
    fun get(path: String, token: String): JSONObject = json(path, token, null, null)
    fun upload(token: String, data: ByteArray): String = json("chat/files", token, "application/octet-stream", data).getString("file")
    fun download(token: String, file: String): ByteArray = request("chat/files/$file", token, null, null, MAX_FILE)

    private fun json(path: String, token: String?, type: String?, body: ByteArray?): JSONObject =
        try { JSONObject(String(request(path, token, type, body, 128 * 1024))) } catch (e: org.json.JSONException) { throw IOException("Unexpected reply") }

    private fun request(path: String, token: String?, type: String?, body: ByteArray?, limit: Int): ByteArray {
        val c = URL(BuildConfig.API + "/v1/" + path).openConnection() as HttpURLConnection
        try {
            c.connectTimeout = 15000; c.readTimeout = 30000
            // A redirect could carry the credential somewhere else.
            c.instanceFollowRedirects = false
            token?.let { c.setRequestProperty("Authorization", "Bearer $it") }
            if (body != null) {
                c.requestMethod = "POST"; c.doOutput = true
                c.setRequestProperty("Content-Type", type)
                c.setFixedLengthStreamingMode(body.size)
                c.outputStream.use { it.write(body) }
            }
            val status = c.responseCode
            if (status == 200) return c.inputStream.use { it.atMost(limit) }
            val text = c.errorStream?.use { it.atMost(4096) }?.let(::String).orEmpty()
            throw ApiException(status, try { JSONObject(text).getString("error") } catch (_: org.json.JSONException) { "The server is unavailable ($status)." })
        } finally { c.disconnect() }
    }
}

internal fun InputStream.atMost(limit: Int): ByteArray {
    val out = ByteArrayOutputStream(); val buffer = ByteArray(65536)
    while (true) {
        val n = read(buffer)
        if (n < 0) return out.toByteArray()
        if (out.size() + n > limit) throw IOException("Too large")
        out.write(buffer, 0, n)
    }
}

/** AES-256-GCM with the nonce in front. */
object Box {
    fun key() = ByteArray(32).also { SecureRandom().nextBytes(it) }
    fun seal(key: SecretKey, data: ByteArray): ByteArray = Cipher.getInstance("AES/GCM/NoPadding").run { init(Cipher.ENCRYPT_MODE, key); iv + doFinal(data) }
    fun open(key: SecretKey, data: ByteArray): ByteArray = Cipher.getInstance("AES/GCM/NoPadding").run { init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(128, data, 0, 12)); doFinal(data, 12, data.size - 12) }
}

/** The chat sign-in, encrypted with a key that can't leave this phone's Keystore. */
class Vault(c: Context) {
    private val prefs = c.getSharedPreferences("chat", Context.MODE_PRIVATE)
    data class SignIn(val token: String, val user: String, val device: String, val username: String, val passphrase: String)

    fun save(s: SignIn) {
        val text = JSONObject().put("token", s.token).put("user", s.user).put("device", s.device).put("username", s.username).put("passphrase", s.passphrase).toString()
        prefs.edit().putString("signin", Base64.encodeToString(Box.seal(key(), text.toByteArray()), Base64.NO_WRAP)).commit()
    }
    fun load(): SignIn? = try {
        prefs.getString("signin", null)?.let { JSONObject(String(Box.open(key(), Base64.decode(it, 0)))) }?.let { SignIn(it.getString("token"), it.getString("user"), it.getString("device"), it.getString("username"), it.getString("passphrase")) }
    } catch (_: java.security.GeneralSecurityException) { null }
    fun clear() { prefs.edit().remove("signin").commit() }
    var chatOnly get() = prefs.getBoolean("chat_only", false); set(v) = prefs.edit().putBoolean("chat_only", v).apply()
    var receipts get() = prefs.getBoolean("receipts", true); set(v) = prefs.edit().putBoolean("receipts", v).apply()
    var instant get() = prefs.getBoolean("instant", false); set(v) = prefs.edit().putBoolean("instant", v).apply()

    private fun key(): SecretKey {
        val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (store.getKey(ALIAS, null) as? SecretKey)?.let { return it }
        return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore").run {
            init(KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT).setKeySize(256).setBlockModes(KeyProperties.BLOCK_MODE_GCM).setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE).build())
            generateKey()
        }
    }
    private companion object { const val ALIAS = "messages_chat" }
}

fun deviceLabel(): String = Build.MODEL.take(64)
