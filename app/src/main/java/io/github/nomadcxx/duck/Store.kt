package io.github.nomadcxx.duck

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyPermanentlyInvalidatedException
import android.security.keystore.KeyProperties
import android.util.Base64
import androidx.core.content.edit
import java.io.IOException
import java.security.GeneralSecurityException
import java.security.KeyStore
import java.security.ProviderException
import java.security.UnrecoverableKeyException
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/** Whether the key itself is gone. Only then may it be replaced, because that makes everything sealed with it unreadable. */
internal fun lostForGood(e: GeneralSecurityException) = e is KeyPermanentlyInvalidatedException || e is UnrecoverableKeyException

/** Keeps the connection on the phone, with the API key encrypted by a key that never leaves it. */
class Store(context: Context) {
    private val prefs = context.getSharedPreferences("connection", Context.MODE_PRIVATE)

    // NZBduck came first and its entries have no prefix.
    private fun name(kind: Kind, field: String) = if (kind == Kind.NZBduck) field else "${kind.name}_$field"

    /** Null when nothing is saved, or when the phone can no longer read the saved key. */
    fun load(kind: Kind): Connection? {
        val sealed = prefs.getString(name(kind, "key"), null) ?: return null
        val key = openSafe(sealed) ?: return null
        fun field(f: String) = prefs.getString(name(kind, f), "")!!
        val headers = field("headers").ifEmpty { null }?.let { raw ->
            openSafe(raw)?.let { runCatching { json.decodeFromString<Map<String, String>>(it) }.getOrNull() }
        }.orEmpty()
        return Connection(field("home"), field("away"), key, field("user"), headers)
    }

    fun save(kind: Kind, c: Connection) = prefs.edit {
        putString(name(kind, "home"), c.home)
        putString(name(kind, "away"), c.away)
        putString(name(kind, "user"), c.user)
        putString(name(kind, "key"), seal(c.key))
        putString(name(kind, "headers"), if (c.headers.isEmpty()) "" else seal(json.encodeToString(c.headers)))
    }

    fun clear(kind: Kind) {
        prefs.edit { for (f in listOf("home", "away", "user", "key", "headers")) remove(name(kind, f)) }
        forgetDetails(kind)
    }

    /** What only makes sense for one server: its profile and folder, alerts already given and the local archive. */
    fun forgetDetails(kind: Kind) = prefs.edit {
        remove("${kind.name}_profile"); remove("${kind.name}_folder")
        remove("alert_seen_${kind.name}")
        if (kind == Kind.NZBduck) remove("archived_history")
    }

    /** The owner's TMDB key, or null. */
    var tmdb: String?
        get() = prefs.getString("tmdb", null)?.let { openSafe(it) }
        set(v) = prefs.edit { putString("tmdb", v?.let { seal(it) }) }

    /** Encrypted abook.link + NZB indexer settings, or null. */
    var abook: AbookConfig?
        get() = prefs.getString("abook", null)?.let { raw ->
            openSafe(raw)?.let { runCatching { json.decodeFromString<AbookConfig>(it) }.getOrNull() }
        }
        set(v) = prefs.edit {
            if (v == null) remove("abook") else putString("abook", seal(json.encodeToString(v)))
        }

    var theme: String
        get() = prefs.getString("theme", "system")!!
        set(v) = prefs.edit { putString("theme", v) }
    var firstTab: String
        get() = prefs.getString("first_tab", "Home")!!
        set(v) = prefs.edit { putString("first_tab", v) }

    /** Home rows the person switched off. */
    var hidden: Set<String>
        get() = prefs.getStringSet("hidden", emptySet())!!.toSet()
        set(v) = prefs.edit { putStringSet("hidden", v) }
    var layout: LayoutPrefs
        get() = runCatching { json.decodeFromString<LayoutPrefs>(prefs.getString("layout", null) ?: "{}") }.getOrDefault(LayoutPrefs())
        set(v) = prefs.edit { putString("layout", json.encodeToString(v)) }
    var widgets: WidgetPrefs
        get() = runCatching { json.decodeFromString<WidgetPrefs>(prefs.getString("widgets", null) ?: "{}") }.getOrDefault(WidgetPrefs())
        set(v) = prefs.edit { putString("widgets", json.encodeToString(v)) }
    var notify: NotifyPrefs
        get() = runCatching { json.decodeFromString<NotifyPrefs>(prefs.getString("notify", null) ?: "{}") }.getOrDefault(NotifyPrefs())
        set(v) = prefs.edit { putString("notify", json.encodeToString(v)) }
    var archivedHistory: Set<String>
        get() = prefs.getStringSet("archived_history", emptySet())!!.toSet()
        set(v) = prefs.edit { putStringSet("archived_history", v) }
    var lock: Boolean
        get() = prefs.getBoolean("lock", false)
        set(v) = prefs.edit { putBoolean("lock", v) }

    fun alertSeen(kind: Kind): AlertMemory =
        runCatching { json.decodeFromString<AlertMemory>(prefs.getString("alert_seen_${kind.name}", null) ?: "{}") }.getOrDefault(AlertMemory())
    fun saveAlertSeen(kind: Kind, memory: AlertMemory) = prefs.edit { putString("alert_seen_${kind.name}", json.encodeToString(memory)) }
    fun clearAlertSeen(kind: Kind) = prefs.edit { remove("alert_seen_${kind.name}") }
    fun clearAllAlertSeen() = prefs.edit { Kind.entries.forEach { remove("alert_seen_${it.name}") } }

    fun remembered(kind: Kind): Pair<Int, String> = prefs.getInt("${kind.name}_profile", 0) to prefs.getString("${kind.name}_folder", "")!!
    fun remember(kind: Kind, profile: Int, folder: String) = prefs.edit { putInt("${kind.name}_profile", profile).putString("${kind.name}_folder", folder) }

    private fun openSafe(sealed: String): String? = try {
        open(sealed)
    } catch (_: GeneralSecurityException) {
        null
    } catch (_: ProviderException) {
        null
    } catch (_: IllegalArgumentException) {
        null
    } catch (_: IOException) {
        null
    }

    fun seal(text: String): String {
        val bytes = text.toByteArray()
        return try {
            encryptWith(secret(), bytes)
        } catch (e: GeneralSecurityException) {
            encryptWith(if (lostForGood(e)) resetSecret() else reloadSecret(), bytes)
        } catch (_: ProviderException) {
            encryptWith(reloadSecret(), bytes)
        }
    }

    private fun encryptWith(key: SecretKey, bytes: ByteArray): String {
        val c = Cipher.getInstance(MODE).apply { init(Cipher.ENCRYPT_MODE, key) }
        return Base64.encodeToString(c.iv + c.doFinal(bytes), Base64.NO_WRAP)
    }

    fun open(sealed: String): String {
        val b = Base64.decode(sealed, Base64.NO_WRAP)
        // 12-byte GCM IV + 16-byte GCM auth tag minimum.
        if (b.size < 28) throw IllegalArgumentException("Corrupted sealed payload")
        val c = Cipher.getInstance(MODE).apply { init(Cipher.DECRYPT_MODE, secret(), GCMParameterSpec(128, b, 0, 12)) }
        return String(c.doFinal(b, 12, b.size - 12))
    }

    private companion object {
        const val ALIAS = "duck"
        const val MODE = "AES/GCM/NoPadding"

        @Volatile private var cachedKey: SecretKey? = null
        private val keyLock = Any()

        fun secret(): SecretKey {
            cachedKey?.let { return it }
            return synchronized(keyLock) {
                cachedKey?.let { return@synchronized it }
                val ks = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
                val key = (ks.getKey(ALIAS, null) as? SecretKey) ?: generateKey()
                cachedKey = key
                key
            }
        }

        /** Reads the same key again. The keystore can fail for a moment, and everything saved still needs this key. */
        fun reloadSecret(): SecretKey = synchronized(keyLock) { cachedKey = null; secret() }

        fun resetSecret(): SecretKey = synchronized(keyLock) {
            cachedKey = null
            try {
                val ks = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
                if (ks.containsAlias(ALIAS)) ks.deleteEntry(ALIAS)
            } catch (_: Exception) {}
            generateKey().also { cachedKey = it }
        }

        private fun generateKey(): SecretKey = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore").run {
            init(
                KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                    .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                    .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                    .setKeySize(256).build(),
            )
            generateKey()
        }
    }
}
