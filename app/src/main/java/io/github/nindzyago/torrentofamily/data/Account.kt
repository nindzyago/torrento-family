package io.github.nindzyago.torrentofamily.data

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyPermanentlyInvalidatedException
import android.security.keystore.KeyProperties
import android.util.Base64
import java.security.KeyStore
import java.security.UnrecoverableKeyException
import javax.crypto.AEADBadTagException
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import org.json.JSONArray
import org.json.JSONObject

/**
 * A place the pictures come from. [kind] "smb": [host] is a name or an address, with ":port" when it is not 445, and [share]
 * a share or a folder in it, "Public/Photos". "folder": [host] is the path of a folder of the box or of a stick, and [share]
 * its name. "dir": a folder that poses as the NAS (demo and tests).
 */
data class Nas(
    val kind: String,
    val host: String,
    val share: String,
    val user: String,
    val password: String,
    /** the name it is shown under when that is not simply [share] */
    val shown: String? = null,
    /** what the server calls itself in the home network: by that name it is found again when its address changes */
    val server: String? = null,
) {
    /** The first part of all paths of this source; no two sources have the same. */
    val name: String get() = shown ?: share.trim('/')

    /** Shown as it is, so links in it may lead to other shares. */
    internal val open get() = shown == null && kind != "folder"

    /** No password in logs and crash reports. */
    override fun toString() = "Nas($kind, $share)"

    /** The configuration of FamilyCore.open. */
    internal fun config(cacheDir: String): String {
        val json = JSONObject().put("kind", kind).put("share", share.trim('/')).put("cache", cacheDir).put("pictures", false)
        if (shown != null) json.put("as", shown)
        if (kind != "smb") return json.put("dir", host).toString()
        val (name, port) = splitHost(host)
        if (server != null) json.put("server", server)
        return json.put("host", name).put("port", port).put("user", user).put("password", password).toString()
    }

    /** For a look at the folders of the server, to choose one: nothing is kept on the box. */
    internal fun look(): String {
        val (name, port) = splitHost(host)
        return JSONObject().put("kind", kind).put("host", name).put("port", port).put("user", user).put("password", password)
            .put("share", "").put("pictures", false).toString()
    }

    /** One of them shows files of the other: a file must have one path only. */
    internal fun overlaps(other: Nas): Boolean {
        // a computer has one address by cable and another one by Wi-Fi
        val same = server != null && server == other.server
        fun place(n: Nas) = if (n.kind == "smb") {
            (if (same) "" else splitHost(n.host).let { (host, port) -> "$host:$port/" }) + n.share.trim('/') + "/"
        } else n.host.trimEnd('/') + "/"
        if ((kind == "smb") != (other.kind == "smb")) return false
        val (a, b) = place(this).lowercase() to place(other).lowercase()
        return a.startsWith(b) || b.startsWith(a)
    }

    /** A part of a library of Final Cut or Photos: under a name of its own nobody would see that its files must not be deleted. */
    internal val insideLibrary get() = (if (kind == "smb") share else host).split('/', '\\').any(::isLibrary)

    /** With a name that none of [others] has. The same share instead of [old] keeps its name, and with it hearts and history. */
    internal fun named(others: List<Nas>, old: Nas? = null): Nas {
        if (old != null && old.kind == kind && old.share == share) return copy(shown = old.shown)
        val plain = share.trim('/')
        if (others.isEmpty() && '/' !in plain) return copy(share = plain, shown = null)
        // characters that a server puts in place of `/` and `?` belong to no alphabet
        val base = plain.substringAfterLast('/').map { if (it in '\uE000'..'\uF8FF') '-' else it }.joinToString("").trim('-', ' ').ifEmpty { "NAS" }
        val taken = others.flatMapTo(HashSet()) { listOf(it.name.lowercase(), it.name.substringBefore('/').lowercase()) }
        val free = generateSequence(1) { it + 1 }.map { if (it == 1) base else "$base $it" }.first { it.lowercase() !in taken }
        return if (kind == "folder") copy(share = free, shown = null) else copy(share = plain, shown = free)
    }

    companion object {
        const val SMB_PORT = 445

        internal fun isLibrary(folder: String) = folder.endsWith(".fcpbundle", ignoreCase = true) || folder.endsWith(".imovielibrary", ignoreCase = true) ||
            folder.endsWith(".photoslibrary", ignoreCase = true)

        /** "nas.local:4450" -> name and port; also takes what people copy: "smb://nas.local/Media". */
        internal fun splitHost(host: String): Pair<String, Int> {
            val bare = host.trim().substringAfter("://").trimStart('/', '\\').substringBefore('/').substringBefore('\\')
            val port = bare.substringAfterLast(':', "").toIntOrNull()?.takeIf { it in 1..65535 && bare.count { c -> c == ':' } == 1 }
            return if (port == null) bare.removeSuffix(":") to SMB_PORT else bare.substringBeforeLast(':') to port
        }
    }
}

private const val STORE = "AndroidKeyStore"
private const val ALIAS = "nas-password"
private const val TRANSFORMATION = "AES/GCM/NoPadding"
private const val SOURCES = "sources"

/**
 * The saved sources. Passwords are encrypted with a key that never leaves the Android Keystore; the app is not backed up, so
 * nothing of them gets off the box.
 */
class Accounts(context: Context) {
    private val prefs = context.getSharedPreferences("account", Context.MODE_PRIVATE)

    /** All sources without their passwords; quick, the Keystore is not touched. */
    @Synchronized
    fun names(): List<Nas> = saved().map { it.nas }

    /** Null when there is no such source or the key is gone (a factory reset of the Keystore): sign in again. */
    @Synchronized
    fun load(name: String): Nas? {
        val found = saved().firstOrNull { it.nas.name == name } ?: return null
        if (found.nas.kind != "smb") return found.nas
        return runCatching { found.nas.copy(password = decrypt(found.secret)) }.getOrNull()
    }

    /** In place of [instead], or as one more. With a broken Keystore the login works until the app is closed: better than a password in plain text. */
    @Synchronized
    fun save(nas: Nas, instead: String?) {
        val old = saved()
        val others = old.filter { it.nas.name != instead }
        // without a password there is nothing to keep secret, and no need to touch the key of the others
        val secret = if (nas.kind != "smb") "" else runCatching { encrypt(nas.password) }.recoverCatching {
            // a key that got damaged does not heal: make a new one, unless other passwords still need it
            if (others.any { o -> o.nas.kind == "smb" && runCatching { decrypt(o.secret) }.exceptionOrNull().let { e -> e == null || !damaged(e) } }) throw it
            keys().deleteEntry(ALIAS)
            encrypt(nas.password)
        }.getOrNull()
        val new = secret?.let { Saved(nas.copy(password = ""), it) }
        write(if (old.any { it.nas.name == instead }) old.mapNotNull { if (it.nas.name == instead) new else it } else others + listOfNotNull(new))
    }

    /** The server of a source is at another address now; nothing else about it has changed. */
    @Synchronized
    fun moved(there: Nas) = write(saved().map { if (it.nas.copy(host = there.host) == there) it.copy(nas = there) else it })

    @Synchronized
    fun remove(name: String) = write(saved().filter { it.nas.name != name })

    internal data class Saved(val nas: Nas, val secret: String)

    private fun saved(): List<Saved> {
        prefs.getString(SOURCES, null)?.let { return decode(it) }
        // up to 0.5 there was one login, in these fields
        val host = prefs.getString("host", null) ?: return emptyList()
        val nas = Nas(prefs.getString("kind", null) ?: "smb", host, prefs.getString("share", null).orEmpty(), prefs.getString("user", null).orEmpty(), "")
        return listOf(Saved(nas, prefs.getString("secret", null) ?: return emptyList()))
    }

    /** The old fields go away only now, together with the first change. */
    private fun write(all: List<Saved>) {
        prefs.edit().clear().apply { if (all.isNotEmpty()) putString(SOURCES, encode(all)) }.commit()
        if (all.isEmpty()) runCatching { keys().deleteEntry(ALIAS) }
    }

    /** For good, and not only at this moment. */
    private fun damaged(e: Throwable) = e is AEADBadTagException || e is KeyPermanentlyInvalidatedException || e is UnrecoverableKeyException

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

    internal companion object {
        fun encode(all: List<Saved>): String = JSONArray(all.map { (nas, secret) ->
            JSONObject().put("kind", nas.kind).put("host", nas.host).put("share", nas.share).put("user", nas.user).put("shown", nas.shown).put("server", nas.server).put("secret", secret)
        }).toString()

        fun decode(text: String): List<Saved> = runCatching {
            val all = JSONArray(text)
            List(all.length()) { i ->
                val o = all.getJSONObject(i)
                fun text(key: String) = o.optString(key)
                Saved(Nas(text("kind"), text("host"), text("share"), text("user"), "", text("shown").ifEmpty { null }, text("server").ifEmpty { null }), text("secret"))
            }
        }.getOrDefault(emptyList())
    }
}
