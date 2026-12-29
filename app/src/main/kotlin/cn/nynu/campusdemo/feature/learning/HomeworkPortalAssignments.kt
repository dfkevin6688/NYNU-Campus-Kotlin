package cn.nynu.campusdemo.feature.learning

import java.text.Normalizer
import java.util.Locale
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject

/** Converts DOM fields into the existing pending-page contract; no account, requests, or writes. */
internal object HomeworkPortalAssignments {
    // Pending work, including rows whose deadline already passed. Only explicit completion
    // states are dropped; an overdue row still belongs to the student's to-do list.
    private val statuses = setOf(
        "未交", "未完成", "待提交", "待重做", "打回重做",
        "已截止", "已过期", "已逾期", "逾期", "过期", "已结束",
        // AND-019：明确表达“未交”的逾期组合，与 StudyJournal.overdueCues 的既有契约一致。
        "逾期未交", "过期未交"
    )
    private val blankRuns = Regex("[\u0009-\u000D \u00A0\u1680\u2000-\u200A\u2028\u2029\u202F\u205F\u3000\uFEFF]+")
    // 相对倒计时/状态词会随时间变化，不能作为跨页去重或区分任务的稳定标识。
    private val unstableDue = Regex("剩余|分钟|小时|天后|今天|明天|后天|即将|已截止|已过期")

    fun normalize(observed: JSONObject): JSONObject {
        if (!observed.has("assignmentFields")) return observed
        return try {
            val source = observed.getJSONArray("assignmentFields")
            if (source.length() > 1000) throw JSONException("size")
            fun field(row: JSONObject, name: String) = row.opt(name) as? String ?: throw JSONException(name)
            val section = field(observed,"section")
            val pending = JSONArray()
            for (i in 0 until source.length()) {
                val row = source.getJSONObject(i)
                val title = field(row,"title")
                val raw = field(row,"rawStatus")
                if (title.isEmpty() || raw.isEmpty()) throw JSONException("field")
                val key = Normalizer.normalize(raw, Normalizer.Form.NFKC)
                    .replace(blankRuns," ").trim(' ').lowercase(Locale.ROOT)
                val compact = key.replace(" ", "")
                val status = when {
                    key == "to be submitted" -> "待提交"
                    key in statuses -> key
                    compact in statuses -> compact
                    else -> key
                }
                if (status !in statuses) continue
                val work = field(row,"workId") // missing marks an unreadable official URL
                val due = field(row,"due")
                val deadline = field(row,"deadline")
                // 真实作业编号与回退标识分开：无编号时用标题 + 稳定截止文本区分同名异期任务；
                // 纯数字标题即使与某个 workId 同值也不会碰撞（由读回层按类别加前缀）。
                val stableStamp = deadline.trim().ifEmpty {
                    due.trim().takeIf { it.isNotEmpty() && it.any(Char::isDigit) && !unstableDue.containsMatchIn(it) }.orEmpty()
                }
                val fallback = if (stableStamp.isEmpty()) title else title + '\u001F' + stableStamp
                // Keep overdue rows: "已截止"/"已结束" describe the deadline, not a completed task.
                pending.put(JSONObject().put("title",title).put("status",status).put("due",due)
                    .put("deadline",deadline)
                    .put("workId", work)
                    .put("fallbackKey", if (work.isEmpty()) fallback else "")
                    .put("key", work.ifEmpty { fallback }).put("section",section))
            }
            JSONObject().put("pending",pending).put("index",observed.getInt("index"))
                .put("more",observed.getBoolean("more"))
        } catch (_: JSONException) {
            JSONObject().put("error","学习通作业列表格式发生变化")
        }
    }
}
