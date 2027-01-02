package io.github.nomadcxx.duck

import kotlinx.serialization.Serializable
import java.security.GeneralSecurityException
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.PBEKeySpec
import javax.crypto.spec.SecretKeySpec

/** Everything DUCK keeps, for moving to another phone. */
@Serializable
data class Backup(
    val services: Map<Kind, Connection> = emptyMap(),
    val tmdb: String? = null,
    val theme: String = "system",
    val firstTab: String = "Home",
    val hidden: Set<String> = emptySet(),
    val layout: LayoutPrefs = LayoutPrefs(),
    val widgets: WidgetPrefs = WidgetPrefs(),
    val archived: Set<String> = emptySet(),
    val abook: AbookConfig? = null,
) {
    override fun toString() = "Backup(services=${services.keys})"
}

@Serializable
data class LayoutPrefs(
    val rows: List<String> = emptyList(),
    val compact: Boolean = false,
    val month: Boolean = false,
    val tabs: List<String> = emptyList(),
    val swipe: Boolean = true,
)

@Serializable
data class WidgetPrefs(
    val upcomingKind: String = "all",
    val upcomingDays: Int = 14,
    val upcomingTitles: Boolean = true,
    val upcomingPosters: Boolean = true,
    val downloadDetails: Boolean = true,
    /** How see-through the glass is, in percent. */
    val clear: Int = 40,
)

/** Missing or new sections keep their default order. Ignore stale and repeated names from backups. */
fun List<String>.orderedBy(saved: List<String>) = (saved.filter { it in this } + this).distinct()

private val MARK = "DUCK1".toByteArray()
private const val ROUNDS = 600_000

private fun cipher(mode: Int, password: String, salt: ByteArray, iv: ByteArray) = Cipher.getInstance("AES/GCM/NoPadding").apply {
    val key = SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(PBEKeySpec(password.toCharArray(), salt, ROUNDS, 256)).encoded
    init(mode, SecretKeySpec(key, "AES"), GCMParameterSpec(128, iv))
    updateAAD(MARK)
}

/** Locks a backup with a password, because it holds every key and login. */
fun Backup.lock(password: String): ByteArray {
    val salt = ByteArray(16).also { SecureRandom().nextBytes(it) }; val iv = ByteArray(12).also { SecureRandom().nextBytes(it) }
    return MARK + salt + iv + cipher(Cipher.ENCRYPT_MODE, password, salt, iv).doFinal(json.encodeToString(this).toByteArray())
}

/** Throws [IllegalArgumentException] with a message for the person. */
fun openBackup(data: ByteArray, password: String): Backup {
    val at = MARK.size
    require(data.size > at + 28 && data.copyOf(at).contentEquals(MARK)) { "That is not a DUCK backup." }
    val text = try { cipher(Cipher.DECRYPT_MODE, password, data.copyOfRange(at, at + 16), data.copyOfRange(at + 16, at + 28)).doFinal(data, at + 28, data.size - at - 28) }
    catch (_: GeneralSecurityException) { throw IllegalArgumentException("Wrong password, or the file is damaged.") }
    return try { json.decodeFromString(String(text)) } catch (_: kotlinx.serialization.SerializationException) { throw IllegalArgumentException("That backup is from a version DUCK does not know.") }
}
