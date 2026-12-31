package io.github.nomadcxx.duck

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

@Serializable
data class Queue(
    val paused: Boolean = false,
    @SerialName("pause_until") val pauseUntil: Long = 0,
    @SerialName("paused_pp") val pausedPostProcessing: Boolean = false,
    @SerialName("speed_bytes_per_sec") val speed: Long = 0,
    @SerialName("end_of_queue_action") val endAction: String = "none",
    @SerialName("rate_limit_bytes") val limit: Long = 0,
    @SerialName("post_job") val postJob: Long = 0,
    val items: List<QueueItem>? = null,
)

@Serializable
data class QueueItem(
    val id: Long,
    val category: String = "",
    val name: String = "",
    val state: String = "",
    @SerialName("sab_status") val status: String = "",
    val bytes: Long = 0,
    @SerialName("done_bytes") val doneBytes: Long = 0,
    @SerialName("remaining_bytes") val remainingBytes: Long = 0,
    val percentage: Double = 0.0,
    @SerialName("eta_seconds") val etaSeconds: Long = 0,
    val reason: String = "",
    @SerialName("hold_until") val holdUntil: Long? = null,
    @SerialName("password_until") val passwordUntil: Long? = null,
    val priority: Int = 0,
    val index: Int = 0,
) {
    val needsPassword get() = state == "held" && (passwordUntil ?: 0) > 0
}

@Serializable
data class History(val total: Int = 0, val items: List<HistoryItem>? = null)

@Serializable
data class HistoryItem(
    val id: Long,
    val category: String = "",
    val name: String = "",
    val state: String = "",
    @SerialName("completed_at") val completedAt: Long = 0,
    val bytes: Long = 0,
    @SerialName("download_seconds") val downloadSeconds: Long = 0,
    @SerialName("postproc_seconds") val postSeconds: Long = 0,
    val reason: String = "",
    val warning: String = "",
    @SerialName("can_retry") val canRetry: Boolean = false,
    @SerialName("stage_log") val stages: List<Stage>? = null,
) {
    val failed get() = state == "failed"
    val wantsPassword get() = failed && "password" in reason.lowercase()
}

@Serializable
data class HistoryDetail(val job: HistoryItem, val attempts: List<Attempt>? = null)

@Serializable
data class Attempt(val id: Long, val outcome: String = "", @SerialName("stage_log") val stages: List<Stage>? = null)

@Serializable
data class Stage(val stage: String = "", val time: Long = 0, val message: String = "")

@Serializable
data class JobFiles(val files: List<JobFile>? = null, @SerialName("stage_log") val stages: List<Stage>? = null)

@Serializable
data class JobFile(
    val name: String = "",
    val bytes: Long = 0,
    @SerialName("done_bytes") val doneBytes: Long = 0,
    val status: String = "",
)

@Serializable
data class Warnings(val warnings: List<Warning>? = null)

@Serializable
data class Warning(val level: String = "", val title: String = "", val message: String = "", val key: String = "")

@Serializable
data class Categories(val categories: List<Category>? = null)

@Serializable
data class Category(val name: String)

@Serializable
data class AuthStatus(@SerialName("setup_complete") val setupComplete: Boolean)
