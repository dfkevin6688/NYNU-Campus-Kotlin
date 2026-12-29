package cn.nynu.campusdemo.feature.learning
import cn.nynu.campusdemo.R

import androidx.core.content.edit

import android.app.Application
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.CancellationException
import org.json.JSONObject
import java.time.LocalDate
import cn.nynu.campusdemo.core.network.ClientHeaders
import cn.nynu.campusdemo.core.network.Http
import cn.nynu.campusdemo.core.model.AssessmentMeta
import cn.nynu.campusdemo.core.model.termKey
import cn.nynu.campusdemo.feature.timetable.Schedule
import cn.nynu.campusdemo.feature.feedback.feedbackEndpoint

internal fun Schedule.withRules(rules: Map<String, String>): Schedule {
    if (rules.isEmpty()) return this
    return copy(rows = rows.map { row ->
        val method = rules[row.code.lowercase()] ?: return@map row
        row.copy(method = method, meta = row.meta.copy(note = "考核方式已审核校正"))
    })
}

private fun assessmentRequest(app: Application, term: String, proposal: JSONObject?): JSONObject? {
    val origin = app.getString(R.string.campus_service_origin).trimEnd('/')
    if (feedbackEndpoint(origin, false) == null || !term.matches(Regex("[0-9]{4}-[12]"))) return null
    val endpoint = if (proposal == null) "/v1/rules?term=$term" else "/v1/feedback"
    val headers = ClientHeaders.headers(app, mapOf("Content-Type" to "application/json"))
    val connection = Http.openPlain(if (proposal == null) "GET" else "POST", origin + endpoint, 6000, 10000, headers)
    return try {
        connection.instanceFollowRedirects = false
        if (proposal != null) {
            val bytes = proposal.toString().toByteArray()
            connection.doOutput = true
            connection.setFixedLengthStreamingMode(bytes.size)
            connection.outputStream.use { it.write(bytes) }
        }
        if (connection.responseCode in 200..299) JSONObject(Http.text(connection)) else null
    } finally { connection.disconnect() }
}

internal suspend fun postCorrection(app: Application, term: String, code: String, method: String, name: String = "") =
    withContext(Dispatchers.IO) {
        val proposal = assessmentProposal(term, code, method, name) ?: return@withContext false
        assessmentRequest(app, term, proposal)?.opt("accepted") == true
    }

// Only public, approved rules are cached. Never overwrite source classifications.
internal suspend fun refreshAssessmentRules(app: Application, term: String) = withContext(Dispatchers.IO) {
    val prefs = app.getSharedPreferences("course_rules", 0)
    val now = System.currentTimeMillis()
    if (now - prefs.getLong("updated-$term", 0L) in 0L until 300_000L) return@withContext
    try {
        val reply = assessmentRequest(app, term, null) ?: return@withContext
        val rules = assessmentRules(term, reply) ?: return@withContext
        val clean = org.json.JSONArray()
        for ((code, method) in rules) clean.put(assessmentProposal(term, code, method))
        prefs.edit {
            putString(term, JSONObject().put("term", term).put("rules", clean).toString())
            putLong("updated-$term", now)
        }
    } catch (e: CancellationException) { throw e }
    catch (_: Exception) { /* Offline schedules keep the previous rules. */ }
}

internal fun cachedAssessmentRules(app: Application, term: String): Map<String, String> = runCatching {
    val raw = app.getSharedPreferences("course_rules", 0).getString(term, null) ?: return@runCatching null
    assessmentRules(term, JSONObject(raw))
}.getOrNull().orEmpty()
