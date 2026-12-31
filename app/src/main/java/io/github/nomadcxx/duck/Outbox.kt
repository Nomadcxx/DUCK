package io.github.nomadcxx.duck

import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import java.io.File
import java.io.IOException
import java.security.ProviderException
import javax.crypto.AEADBadTagException
import javax.crypto.BadPaddingException

/** Something to add, with every choice made for it. */
class Parcel(
    val kind: Kind, val link: String = "", val files: List<Taken> = emptyList(), val name: String = "", val password: String = "",
    val category: String = "", val priority: Int? = null, val tags: Set<String> = emptySet(), val paused: Boolean = false,
) {
    val title get() = when { name.isNotBlank() -> name; files.size > 1 -> "${files.size} files"; files.size == 1 -> files[0].name; else -> linkName(link) }
    fun with(rest: List<Taken>) = Parcel(kind, link, rest, name, password, category, priority, tags, paused)
}

/** What a link calls itself. Never the whole address, which can hold an indexer key. */
fun linkName(link: String): String {
    fun plain(s: String) = runCatching { java.net.URLDecoder.decode(s, "UTF-8") }.getOrDefault(s).trim()
    if (link.startsWith("magnet:", true)) return Regex("[?&]dn=([^&]+)").find(link)?.let { plain(it.groupValues[1]) }?.ifEmpty { null } ?: "A magnet link"
    return plain(link.substringBefore('?').substringAfterLast('/')).takeIf { it.endsWith(".nzb", true) || it.endsWith(".torrent", true) } ?: "A link"
}

/** The service was out of reach before [rest] was sent, so sending it later cannot add it twice. */
class Undelivered(val rest: Parcel, val partialError: String = "") : Exception()

suspend fun Api.deliver(p: Parcel) {
    if (kind == Kind.QBittorrent) { try { addTorrent(p.link, p.files, p.name, p.category, p.tags, p.paused) } catch (_: NotReached) { throw Undelivered(p) }; return }
    if (p.files.isEmpty()) {
        try { change("POST", "queue/addurl", body(*listOfNotNull("url" to p.link, "name" to p.name, "password" to p.password, "category" to p.category, p.priority?.let { "priority" to it }).toTypedArray())) } catch (_: NotReached) { throw Undelivered(p) }
        return
    }
    val n = p.files.size; var missed = 0; var why = ""
    p.files.forEachIndexed { at, f ->
        val (own, locked) = splitPassword(f.name)
        // One refused file should not stop the others.
        try { addNzb(f.name, f.data, if (n == 1) p.name else own, if (n == 1) p.password else locked.ifEmpty { p.password }, p.category, p.priority) }
        catch (e: Refused) { missed++; why = e.message.orEmpty() }
        catch (_: NotReached) {
            val note = if (missed > 0) "$missed file${if (missed == 1) "" else "s"} refused ($why). Remaining items saved." else ""
            throw Undelivered(p.with(p.files.drop(at)), note)
        }
    }
    if (missed > 0) throw Refused(400, if (n == 1) why else "$missed of $n NZBs were not added. $why")
}

/** A parcel kept on the phone. [why] is set once sending it went wrong, and it then waits for the person. */
class Kept(val id: String, val parcel: Parcel, val why: String)

/** Parcels that could not be sent yet. What describes them is sealed, because links can hold an indexer key. */
class Outbox(private val dir: File, private val seal: (String) -> String, private val open: (String) -> String) {
    @Serializable
    private data class Note(
        val kind: Kind, val link: String, val files: List<String>, val name: String, val password: String, val category: String, val priority: Int?,
        val tags: Set<String>, val paused: Boolean, val why: String = "",
    )

    fun add(p: Parcel): Kept {
        val id = "${System.currentTimeMillis()}-${System.nanoTime() % 100_000}"
        val making = File(dir, "$id.part").apply { if (!mkdirs()) throw IOException() }
        p.files.forEachIndexed { n, f -> File(making, "$n").writeBytes(f.data) }
        note(making, p, "")
        // Renamed when whole, so a half-written one is never sent.
        if (!making.renameTo(File(dir, id))) { making.deleteRecursively(); throw IOException() }
        return Kept(id, p, "")
    }

    // Written beside the old one first, so being closed halfway loses nothing.
    private fun note(at: File, p: Parcel, why: String) = File(at, "new").apply { writeText(seal(json.encodeToString(Note(p.kind, p.link, p.files.map { it.name }, p.name, p.password, p.category, p.priority, p.tags, p.paused, why)))) }.renameTo(File(at, "note")).let { if (!it) throw IOException() }

    fun all(): List<Kept> {
        val cutoff = System.currentTimeMillis() - 60_000L
        return dir.listFiles().orEmpty().filter { it.isDirectory }.sortedBy { it.name }.mapNotNull { d ->
            if (d.name.endsWith(".part")) {
                if (d.lastModified() < cutoff) d.deleteRecursively()
                return@mapNotNull null
            }
            if (!File(d, "note").exists()) {
                if (d.lastModified() < cutoff) d.deleteRecursively()
                return@mapNotNull null
            }
            try {
                val n = json.decodeFromString<Note>(open(File(d, "note").readText()))
                Kept(d.name, Parcel(n.kind, n.link, n.files.mapIndexed { i, name -> Taken(name, File(d, "$i").readBytes()) }, n.name, n.password, n.category, n.priority, n.tags, n.paused), n.why)
            } catch (_: IOException) {
                null
            } catch (_: ProviderException) {
                // Transient Keystore/TEE failure: leave queued parcel intact on disk.
                null
            } catch (_: AEADBadTagException) {
                d.deleteRecursively(); null
            } catch (_: BadPaddingException) {
                d.deleteRecursively(); null
            } catch (_: SerializationException) {
                d.deleteRecursively(); null
            } catch (_: IllegalArgumentException) {
                d.deleteRecursively(); null
            }
        }
    }

    fun mark(k: Kept, why: String): Kept { note(File(dir, k.id), k.parcel, why); return Kept(k.id, k.parcel, why) }
    /** Written before sending, so being closed halfway asks the person instead of adding it twice. */
    fun sending(k: Kept) = note(File(dir, k.id), k.parcel, "DUCK was closed while sending this. Check whether ${k.parcel.kind.label} has it before sending it again.")
    fun drop(k: Kept) { File(dir, k.id).deleteRecursively() }
}
