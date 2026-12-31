package io.github.nomadcxx.duck

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import java.security.GeneralSecurityException
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/** Keeps the connection on the phone, with the API key encrypted by a key that never leaves it. */
class Store(context: Context) {
    private val prefs = context.getSharedPreferences("connection", Context.MODE_PRIVATE)

    // NZBduck came first and its entries have no prefix.
    private fun name(kind: Kind, field: String) = if (kind == Kind.NZBduck) field else "${kind.name}_$field"

    /** Null when nothing is saved, or when the phone can no longer read the saved key. */
    fun load(kind: Kind): Connection? {
        val sealed = prefs.getString(name(kind, "key"), null) ?: return null
        val key = try {
            open(sealed)
        } catch (_: GeneralSecurityException) {
            return null
        }
        fun field(f: String) = prefs.getString(name(kind, f), "")!!
        val headers = field("headers").ifEmpty { null }?.let { runCatching { json.decodeFromString<Map<String, String>>(open(it)) }.getOrNull() }.orEmpty()
        return Connection(field("home"), field("away"), key, field("user"), headers)
    }

    fun save(kind: Kind, c: Connection) = prefs.edit().putString(name(kind, "home"), c.home).putString(name(kind, "away"), c.away)
        .putString(name(kind, "user"), c.user).putString(name(kind, "key"), seal(c.key))
        .putString(name(kind, "headers"), if (c.headers.isEmpty()) "" else seal(json.encodeToString(c.headers))).apply()

    fun clear(kind: Kind) = prefs.edit().apply { for (f in listOf("home", "away", "user", "key", "headers")) remove(name(kind, f)) }.apply()

    /** The owner's TMDB key, or null. */
    var tmdb: String?
        get() = prefs.getString("tmdb", null)?.let { try { open(it) } catch (_: GeneralSecurityException) { null } }
        set(v) = prefs.edit().putString("tmdb", v?.let { seal(it) }).apply()

    var theme: String
        get() = prefs.getString("theme", "system")!!
        set(v) = prefs.edit().putString("theme", v).apply()
    var firstTab: String
        get() = prefs.getString("first_tab", "Home")!!
        set(v) = prefs.edit().putString("first_tab", v).apply()

    /** Home rows the person switched off. */
    var hidden: Set<String>
        get() = prefs.getStringSet("hidden", emptySet())!!.toSet()
        set(v) = prefs.edit().putStringSet("hidden", v).apply()
    var lock: Boolean
        get() = prefs.getBoolean("lock", false)
        set(v) = prefs.edit().putBoolean("lock", v).apply()

    fun remembered(kind: Kind): Pair<Int, String> = prefs.getInt("${kind.name}_profile", 0) to prefs.getString("${kind.name}_folder", "")!!
    fun remember(kind: Kind, profile: Int, folder: String) = prefs.edit().putInt("${kind.name}_profile", profile).putString("${kind.name}_folder", folder).apply()

    private fun secret(): SecretKey {
        val ks = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (ks.getKey(ALIAS, null) as? SecretKey)?.let { return it }
        return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore").run {
            init(
                KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                    .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                    .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                    .setKeySize(256).build(),
            )
            generateKey()
        }
    }

    fun seal(text: String): String {
        val c = Cipher.getInstance(MODE).apply { init(Cipher.ENCRYPT_MODE, secret()) }
        return Base64.encodeToString(c.iv + c.doFinal(text.toByteArray()), Base64.NO_WRAP)
    }

    fun open(sealed: String): String {
        val b = Base64.decode(sealed, Base64.NO_WRAP)
        val c = Cipher.getInstance(MODE).apply { init(Cipher.DECRYPT_MODE, secret(), GCMParameterSpec(128, b, 0, 12)) }
        return String(c.doFinal(b, 12, b.size - 12))
    }

    private companion object {
        const val ALIAS = "duck"
        const val MODE = "AES/GCM/NoPadding"
    }
}
