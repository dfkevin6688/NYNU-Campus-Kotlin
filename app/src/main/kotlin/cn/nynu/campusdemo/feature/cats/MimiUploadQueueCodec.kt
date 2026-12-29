package cn.nynu.campusdemo.feature.cats

import org.json.JSONArray
import org.json.JSONObject

/** Pure JSON persistence codec for the Mimi upload queue (`items` preference value). */
internal object MimiUploadQueueCodec {
    fun encode(item: MimiQueuedUpload): JSONObject = JSONObject().apply {
        put("id", item.id)
        put("cat_id", item.catId)
        put("cat_name", item.catName)
        put("marks", JSONArray(item.marks))
        put("unknown_cats", item.unknownCats)
        put("sighting", item.sighting ?: JSONObject.NULL)
        put("status", item.status.name)
        put("attempts", item.attempts)
        put("sent_at", item.sentAt)
        put("created_at", item.createdAt)
        put("run_at", item.runAt)
        put("cancel_requested", item.cancelRequested)
        put("may_have_committed", item.mayHaveCommitted)
        put("issue", item.issue?.name ?: JSONObject.NULL)
        put("receipt", item.receipt?.let { JSONObject().put("photo_id", it.photoId).put("status", it.status) } ?: JSONObject.NULL)
        put("announced", item.announced)
        put("origin", item.origin)
        put("batch_id", item.batchId)
        put("batch_index", item.batchIndex)
        put("batch_size", item.batchSize)
    }

    fun decode(value: JSONObject, now: Long? = null): MimiQueuedUpload? {
        val id = value.optString("id")
        if (!mimiUploadKeyValid(id)) return null
        val catId = value.optString("cat_id")
        if (!panelCatId.matches(catId)) return null
        val marks = value.optJSONArray("marks")?.let { array ->
            (0 until array.length()).mapNotNull { array.opt(it) as? String }
        }.orEmpty().filter(panelCatId::matches)
        val status = runCatching { MimiUploadStatus.valueOf(value.optString("status")) }
            .getOrDefault(MimiUploadStatus.Expired)
        val issue = value.optString("issue").takeIf { it.isNotEmpty() && it != "null" }
            ?.let { runCatching { MimiUploadIssue.valueOf(it) }.getOrNull() }
        val receipt = value.optJSONObject("receipt")?.let { raw ->
            val photoId = raw.optString("photo_id")
            val state = raw.optString("status")
            if (panelPhotoId.matches(photoId) && state in setOf("pending", "approved")) {
                MimiUploadReceipt(photoId, state)
            } else null
        }
        val sighting = value.optJSONObject("sighting")
        return MimiQueuedUpload(
            id = id,
            catId = catId,
            catName = value.optString("cat_name"),
            marks = marks,
            unknownCats = value.optBoolean("unknown_cats"),
            sighting = sighting,
            status = status,
            attempts = value.optInt("attempts"),
            sentAt = value.optLong("sent_at"),
            createdAt = value.optLong("created_at", now ?: System.currentTimeMillis()),
            runAt = value.optLong("run_at"),
            cancelRequested = value.optBoolean("cancel_requested"),
            mayHaveCommitted = value.optBoolean("may_have_committed"),
            issue = issue,
            receipt = receipt,
            announced = value.optBoolean("announced"),
            origin = value.optString("origin"),
            batchId = value.optString("batch_id"),
            batchIndex = value.optInt("batch_index", 1).coerceAtLeast(1),
            batchSize = value.optInt("batch_size", 1).coerceAtLeast(1),
        )
    }

    fun encodeRows(value: List<MimiQueuedUpload>): String =
        JSONArray().apply { value.forEach { put(encode(it)) } }.toString()

    /** Malformed storage decodes as an empty queue; invalid rows are skipped and duplicate ids keep the first. */
    fun decodeRows(raw: String?, now: Long? = null): List<MimiQueuedUpload> {
        if (raw == null) return emptyList()
        return runCatching {
            val json = JSONArray(raw)
            buildList {
                for (index in 0 until json.length()) {
                    val value = json.optJSONObject(index) ?: continue
                    decode(value, now)?.let(::add)
                }
            }.distinctBy { it.id }
        }.getOrDefault(emptyList())
    }

    /**
     * 区分“没有索引 / 显式空表 / 可解析行 / 损坏索引”：恢复与孤儿文件对账必须
     * 在损坏索引时保持文件原样，不能把坏 JSON 当作空表清空整个目录。
     */
    fun inspect(raw: String?, now: Long? = null): MimiUploadQueueIndex {
        if (raw == null) return MimiUploadQueueIndex.Absent
        val json = runCatching { JSONArray(raw) }.getOrNull() ?: return MimiUploadQueueIndex.Malformed
        if (json.length() == 0) return MimiUploadQueueIndex.Empty
        val rows = LinkedHashMap<String, MimiQueuedUpload>()
        var malformed = false
        for (index in 0 until json.length()) {
            val value = json.optJSONObject(index)
            val decoded = value?.let { decode(it, now) }
            if (decoded == null) {
                malformed = true
                continue
            }
            rows.putIfAbsent(decoded.id, decoded)
        }
        if (malformed || rows.isEmpty()) return MimiUploadQueueIndex.Malformed
        return MimiUploadQueueIndex.Rows(rows.values.toList())
    }
}

internal sealed interface MimiUploadQueueIndex {
    data object Absent : MimiUploadQueueIndex
    data object Empty : MimiUploadQueueIndex
    data class Rows(val rows: List<MimiQueuedUpload>) : MimiUploadQueueIndex
    data object Malformed : MimiUploadQueueIndex
}
