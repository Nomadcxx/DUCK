package io.github.nomadcxx.duck

import okhttp3.MediaType.Companion.toMediaType
import okhttp3.MultipartBody
import okhttp3.RequestBody.Companion.toRequestBody

suspend fun Api.queue(): Queue = get("queue")
suspend fun Api.history(size: Int = 100): History = get("history?limit=$size")
suspend fun Api.historyDetail(id: Long): HistoryDetail = get("history/$id")
suspend fun Api.files(id: Long): JobFiles = get("queue/$id/files")
suspend fun Api.warnings(): Warnings = get("warnings")
suspend fun Api.categories(): Categories = get("categories")

suspend fun Api.addNzb(fileName: String, data: ByteArray, name: String, password: String, category: String, priority: Int?) {
    val form = MultipartBody.Builder().setType(MultipartBody.FORM)
        .addFormDataPart("category", category)
        .addFormDataPart("name_override", name)
        .addFormDataPart("password", password)
        .addFormDataPart("file", fileName, data.toRequestBody("application/x-nzb".toMediaType()))
    // Left out, NZBduck uses the category's own priority.
    if (priority != null) form.addFormDataPart("priority", "$priority")
    write("POST", "queue/add", form.build())
}
