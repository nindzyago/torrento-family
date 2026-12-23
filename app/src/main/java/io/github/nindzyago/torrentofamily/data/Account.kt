package io.github.nindzyago.torrentofamily.data

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import org.json.JSONObject

/**
 * Where the archive lives. [kind] "smb": [host] is a name or an address, with ":port" when it is not 445.
 * [kind] "dir": [host] is the path of a local folder that poses as the NAS (demo and tests).
 */
data class Nas(
    val kind: String,
    val host: String,
    val share: String,
    val user: String,
    val password: String,
) {
    /** No password in logs and crash reports. */
    override fun toString() = "Nas($kind, $share)"

    /** The configuration of FamilyCore.open. */
    internal fun config(cacheDir: String, cacheMb: Int): String {
        val json = JSONObject().put("kind", kind).put("share", share.trim('/')).put("cache", cacheDir).put("cacheMb", cacheMb)
        if (kind == "dir") return json.put("dir", host).toString()
        val (name, port) = splitHost(host)
        return json.put("host", name).put("port", port).put("user", user).put("password", password).toString()
    }

    companion object {
        const val SMB_PORT = 445

        /** "nas.local:4450" -> name and port; also takes what people copy: "smb://nas.local/Media". */
        internal fun splitHost(host: String): Pair<String, Int> {
            val bare = host.trim().substringAfter("://").trimStart('/', '\\').substringBefore('/').substringBefore('\\')
            val port = bare.substringAfterLast(':', "").toIntOrNull()?.takeIf { it in 1..65535 && bare.count { c -> c == ':' } == 1 }
            return if (port == null) bare.removeSuffix(":") to SMB_PORT else bare.substringBeforeLast(':') to port
        }
    }
}

/**
 * The saved login. The password is encrypted with a key that never leaves the Android Keystore; the app is not backed
 * up, so nothing of it gets off the box.
 */
class Accounts(context: Context) {
    private val prefs = context.getSharedPreferences("account", Context.MODE_PRIVATE)

    /** Quick answer without touching the Keystore. */
    val saved: Boolean get() = prefs.contains(HOST)

    /** Null when nothing is saved or the key is gone (a factory reset of the Keystore): sign in again. */
    fun load(): Nas? {
        val host = prefs.getString(HOST, null) ?: return null
        val secret = prefs.getString(PASSWORD, null) ?: return null
        val password = runCatching { decrypt(secret) }.getOrNull() ?: return null
        return Nas(
            kind = prefs.getString(KIND, null) ?: "smb",
            host = host,
            share = prefs.getString(SHARE, null).orEmpty(),
            user = prefs.getString(USER, null).orEmpty(),
            password = password,
        )
    }

    /** With a broken Keystore the login works until the app is closed: better than a password in plain text. */
    fun save(nas: Nas) {
        val secret = runCatching { encrypt(nas.password) }.recoverCatching {
            // a key that got damaged does not heal: make a new one
            keys().deleteEntry(ALIAS)
            encrypt(nas.password)
        }.getOrNull()
        prefs.edit().clear().apply {
            if (secret != null) {
                putString(KIND, nas.kind)
                putString(HOST, nas.host)
                putString(SHARE, nas.share)
                putString(USER, nas.user)
                putString(PASSWORD, secret)
            }
        }.commit()
    }

    fun clear() {
        prefs.edit().clear().commit()
        runCatching { keys().deleteEntry(ALIAS) }
    }

    private fun keys(): KeyStore = KeyStore.getInstance(STORE).apply { load(null) }

    private fun key(): SecretKey {
        (keys().getKey(ALIAS, null) as? SecretKey)?.let { return it }
        val spec = KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .setKeySize(256)
            .build()
        return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, STORE).apply { init(spec) }.generateKey()
    }

    /** iv length, iv, encrypted text. */
    private fun encrypt(text: String): String {
        val cipher = Cipher.getInstance(TRANSFORMATION).apply { init(Cipher.ENCRYPT_MODE, key()) }
        val body = cipher.doFinal(text.toByteArray())
        return Base64.encodeToString(byteArrayOf(cipher.iv.size.toByte()) + cipher.iv + body, Base64.NO_WRAP)
    }

    private fun decrypt(secret: String): String {
        val bytes = Base64.decode(secret, Base64.NO_WRAP)
        val body = 1 + bytes[0]
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(128, bytes, 1, body - 1))
        return String(cipher.doFinal(bytes, body, bytes.size - body))
    }

    private companion object {
        const val STORE = "AndroidKeyStore"
        const val ALIAS = "nas-password"
        const val TRANSFORMATION = "AES/GCM/NoPadding"
        const val KIND = "kind"
        const val HOST = "host"
        const val SHARE = "share"
        const val USER = "user"
        const val PASSWORD = "secret"
    }
}
