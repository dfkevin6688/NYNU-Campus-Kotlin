package cn.nynu.campusdemo.feature.library

import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject

/** Pure normalization of the allowlisted official read response, never of the renewal response. */
internal object LibraryLoanContract {
    const val MAX_RAW_RESULT = 96_000
    private const val PAGE_LIMIT = 20
    private val titleKeys = listOf("title", "bookTitle", "titleName", "bookName", "name")
    private val numericText = Regex("[+-]?(?:[0-9]+(?:\\.[0-9]*)?|\\.[0-9]+)(?:[eE][+-]?[0-9]+)?")

    @JvmStatic fun read(raw: String): JSONObject = try {
        if (raw.length > MAX_RAW_RESULT) throw JSONException("size")
        val reply = JSONObject(raw)
        if (reply.has("error")) {
            error(if (reply.opt("error") == "login") "login" else "response")
        } else {
            val current = page(reply.getJSONObject("current"), true)
            val history = page(reply.getJSONObject("history"), false)
            JSONObject().put("profile", JSONObject().put("name", "").put("status", "图书馆借阅已同步"))
                .put("current", current.first).put("history", history.first)
                .put("currentTotal", current.second).put("historyTotal", history.second)
        }
    } catch (_: JSONException) {
        error("response")
    }

    private fun error(code: String) = JSONObject().put("error", code)

    // ECMAScript trim set for parity with the removed JS formatter (incl. BOM, excl. U+0085).
    private fun jsTrim(value: String) = value.trim { it in '\u0009'..'\u000D' || it in '\u2000'..'\u200A' ||
        it in " \u00A0\u1680\u2028\u2029\u202F\u205F\u3000\uFEFF" }
    private fun field(value: Any?): String = (value as? String)?.let(::jsTrim)?.take(240).orEmpty()
    private fun truthy(value: Any?) = when (value) {
        null, JSONObject.NULL, false -> false
        is Number -> value.toDouble() != 0.0
        is String -> value.isNotEmpty()
        else -> true
    }

    private fun number(value: Any?): Double? = when (value) {
        is Number -> value.toDouble()
        true -> 1.0
        is String -> {
            val s = jsTrim(value)
            when {
                s.equals("Infinity", false) || s == "+Infinity" -> Double.POSITIVE_INFINITY
                s == "-Infinity" -> Double.NEGATIVE_INFINITY
                s.startsWith("0x", true) -> s.drop(2).toULongOrNull(16)?.toDouble()
                s.startsWith("0o", true) -> s.drop(2).toULongOrNull(8)?.toDouble()
                s.startsWith("0b", true) -> s.drop(2).toULongOrNull(2)?.toDouble()
                numericText.matches(s) -> s.toDoubleOrNull()
                else -> null
            }
        }
        else -> null
    }

    private fun page(data: JSONObject, current: Boolean): Pair<JSONArray, Int> {
        val source = data.getJSONArray("rows")
        val size = data.opt("size") as? Number ?: throw JSONException("size")
        val length = size.toInt()
        if (length < 0 || size.toDouble() != length.toDouble() || source.length() != minOf(PAGE_LIMIT, length)) {
            throw JSONException("rows")
        }
        val total = number(data.opt("total"))?.takeUnless { it == 0.0 || it.isNaN() } ?: length.toDouble()
        if (total != total.toInt().toDouble() || total < source.length()) throw JSONException("count")
        return JSONArray().apply {
            for (i in 0 until source.length()) {
                val entry = source.getJSONObject(i)
                val title = field(titleKeys.asSequence().map(entry::opt).firstOrNull(::truthy))
                if (title.isBlank()) throw JSONException("title")
                val row = JSONObject().put("title", title)
                if (current) {
                    val id = field(entry.opt("loanId"))
                    row.put("id", id).put("renewable", id.isNotEmpty())
                        .put("dueDate", field(entry.opt("normReturnDate")))
                } else row.put("returnedDate", field(entry.opt("returnDate")))
                put(row)
            }
        } to total.toInt()
    }
}
