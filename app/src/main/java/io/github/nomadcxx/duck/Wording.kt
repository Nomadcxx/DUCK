package io.github.nomadcxx.duck

import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

/** How far an item is: download, unpack, library. */
data class Track(val step: Int, val fraction: Float, val failed: Boolean = false, /** One bar, for a download with nothing to unpack. */ val single: Boolean = false)

fun QueueItem.track(): Track = when (state) {
    // NZBduck reports no percentage after the download, so these mark the step, not a measurement.
    "verifying" -> if (percentage >= 100 || remainingBytes <= 0) Track(1, .25f) else Track(0, 1f)
    "repairing" -> Track(1, .5f)
    "extracting" -> Track(1, .75f)
    "publishing" -> Track(2, .5f)
    else -> if (needsPassword) Track(1, .5f) else Track(0, (percentage / 100).toFloat().coerceIn(0f, 1f))
}

fun HistoryItem.track(): Track = when (state) {
    "failed" -> if (failedAfterDownload) Track(1, .5f, true) else Track(0, .7f, true)
    else -> Track(3, 0f)
}

private val HistoryItem.failedAfterDownload
    get() = postSeconds > 0 || stages.orEmpty().any { it.stage in setOf("Verify", "Repair", "Extract", "Publish") }

val QueueItem.moving get() = state in setOf("checking", "downloading", "verifying", "repairing", "extracting", "publishing", "discarding")

fun QueueItem.says(queue: Queue): String {
    val beforeDownload = state == "waiting" || state == "checking" || state == "downloading"
    return when {
        beforeDownload && queue.paused -> "Paused with the queue"
        state == "waiting" && reason.startsWith("waiting for disk space") -> "Waiting for disk space"
        state == "waiting" -> "Waiting"
        state == "checking" -> "Getting ready"
        state == "downloading" -> "Downloading ${percentage.toInt()}%"
        state == "verifying" && queue.pausedPostProcessing -> "Downloaded, unpacking is paused"
        state == "verifying" && queue.postJob != 0L && queue.postJob != id -> "Downloaded, next to unpack"
        state == "verifying" -> "Checking"
        state == "repairing" -> "Repairing"
        state == "extracting" -> "Unpacking"
        state == "publishing" -> "Moving into place"
        state == "discarding" -> "Removing files"
        needsPassword -> "Needs a password"
        "repeat-failure cap" in reason -> "Held, this title keeps failing"
        "retries exhausted" in reason -> "Gave up retrying"
        (holdUntil ?: 0) > 0 -> "Retries at ${clock(holdUntil!!)}"
        state == "held" -> "Paused"
        else -> status
    }
}

fun HistoryItem.says(): String = when (state) {
    "failed" -> if (failedAfterDownload) "Stopped after downloading" else "Stopped while downloading"
    "claimed" -> "In your library"
    else -> "Finished"
}

fun size(bytes: Long): String {
    var v = bytes.coerceAtLeast(0).toDouble()
    val units = listOf("B", "KiB", "MiB", "GiB", "TiB")
    var i = 0
    while (v >= 1024 && i < units.lastIndex) { v /= 1024; i++ }
    return if (i < 2 || v >= 100) "${v.toLong()} ${units[i]}" else String.format(Locale.US, "%.1f %s", v, units[i])
}

fun duration(seconds: Long): String = when {
    seconds < 60 -> "$seconds s"
    seconds < 3600 -> "${(seconds + 30) / 60} min"
    else -> "${seconds / 3600} h ${seconds % 3600 / 60} min"
}

private val clockFormat = DateTimeFormatter.ofPattern("HH:mm")
private val dayFormat = DateTimeFormatter.ofPattern("EEEE d MMMM", Locale.UK)

private fun local(epoch: Long) = Instant.ofEpochSecond(epoch).atZone(ZoneId.systemDefault())
fun clock(epoch: Long): String = local(epoch).format(clockFormat)

fun day(epoch: Long, today: LocalDate = LocalDate.now()): String = when (val d = local(epoch).toLocalDate()) {
    today -> "Today"
    today.minusDays(1) -> "Yesterday"
    else -> d.format(dayFormat)
}
