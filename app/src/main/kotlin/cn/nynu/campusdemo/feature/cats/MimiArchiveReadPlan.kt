package cn.nynu.campusdemo.feature.cats

import org.json.JSONArray
import org.json.JSONObject

/** Row references only. IO, decode readiness, scope and the existing conditional writer stay with the caller. */
internal data class MimiArchiveReadPlan(val rows: List<Int>, val updateCursor: Boolean) {
    companion object {
        private data class Media(val id: String, val thumb: String, val browse: String)

        private fun media(value: JSONArray?): List<Media>? {
            if (value == null || value.length() > 1500) return null
            return List(value.length()) { i ->
                val row = value.optJSONArray(i)?.takeIf { it.length() == 3 } ?: return null
                val id = (row.opt(0) as? String)?.takeIf { it.length in 1..96 && it.isNotBlank() } ?: return null
                val thumb = (row.opt(1) as? String)?.takeIf { it.length <= 1200 } ?: return null
                val browse = (row.opt(2) as? String)?.takeIf { it.length <= 1200 } ?: return null
                Media(id,thumb,browse)
            }
        }

        fun fromArguments(request: JSONObject, base: JSONObject): MimiArchiveReadPlan? {
            if (request.optInt("version") != 1) return null
            val mode = request.opt("mode") as? String ?: return null
            if (mode !in setOf("open","refresh","more","prefetch")) return null
            val previous = media(request.optJSONArray("previous")) ?: return null
            val incoming = media(request.optJSONArray("fresh")) ?: return null
            val sameRevision = request.opt("sameRevision") as? Boolean ?: return null
            val more = base.opt("hasNext") as? Boolean ?: return null
            val prefetch = mode == "prefetch"
            val append = !prefetch && base.optBoolean("append")
            val oldIndexes = previous.indices.map { -it - 1 }
            val known = if (append) previous.mapTo(hashSetOf()) { it.id } else hashSetOf()
            val dedupNew = incoming.indices.filter { known.add(incoming[it].id) }
            val first = if (prefetch) dedupNew else incoming.indices.toList()
            val keepTail = !append && (mode == "open" || prefetch) && more && sameRevision &&
                first.isNotEmpty() && previous.size > first.size &&
                first.withIndex().all { (i, index) -> previous[i] == incoming[index] }
            val sameFirst = !prefetch && base.optBoolean("sameFirst")
            val hadNext = base.optBoolean("hadNext")
            val rows = when {
                keepTail -> first + oldIndexes.drop(first.size)
                append -> {
                    val refreshById = incoming.indices.associateBy { incoming[it].id } // ordinary latest duplicate replaces its own row
                    oldIndexes.mapIndexed { i, old -> refreshById[previous[i].id] ?: old } + dedupNew
                }
                sameFirst && more -> oldIndexes
                else -> dedupNew
            }
            return MimiArchiveReadPlan(rows,prefetch || append || !sameFirst || !more || !hadNext)
        }
    }
}
