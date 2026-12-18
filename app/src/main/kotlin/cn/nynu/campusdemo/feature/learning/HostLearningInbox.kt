package cn.nynu.campusdemo

import java.util.function.BiConsumer
import java.util.function.Consumer
import java.util.function.Predicate
import java.util.function.Supplier
import org.json.JSONArray
import org.json.JSONObject
import org.json.JSONTokener

/** Local page ownership and inbox display only. The supplied reader determines authorization and retrieval. */
internal class HostLearningInbox<Page : Any, Reader : Any>(private val closeReader: Consumer<Reader>) {
    fun interface Read<Reader> {
        fun deliver(reader: Reader, result: Consumer<String?>, seen: Set<String>)
    }

    private class Active<Page, Reader>(val page: Page, val reader: Reader)
    private var active: Active<Page, Reader>? = null
    private var disposed = false

    fun request(
        seenJson: String?,
        postToUi: Consumer<Runnable>,
        currentPage: Supplier<Page?>,
        ownsLocalPage: Predicate<Page>,
        createReader: Supplier<Reader>,
        read: Read<Reader>,
        render: BiConsumer<Page, String>,
    ) {
        val seen = seenIds(seenJson)
        postToUi.accept(Runnable {
            if (disposed) return@Runnable
            val page = currentPage.get() ?: return@Runnable
            if (!ownsLocalPage.test(page)) return@Runnable
            val owned = active?.takeIf { it.page === page } ?: run {
                clearActive()
                if (disposed || currentPage.get() !== page || !ownsLocalPage.test(page)) return@Runnable
                Active(page, createReader.get()).also { active = it }
            }
            read.deliver(owned.reader, Consumer { data ->
                if (!disposed && active === owned && currentPage.get() === page && ownsLocalPage.test(page)) {
                    render.accept(page, "window.learningInboxResult?.(${objectOrNull(data)})")
                }
            }, seen)
        })
    }

    fun dispose() {
        disposed = true
        clearActive()
    }

    private fun clearActive() {
        val previous = active ?: return
        active = null
        closeReader.accept(previous.reader)
    }

    internal companion object {
        private const val SEEN_POSITION_LIMIT = 500

        private fun isExactAsciiHex32(value: String): Boolean {
            if (value.length != 32) return false
            return value.all { ch -> ch in '0'..'9' || ch in 'A'..'F' || ch in 'a'..'f' }
        }

        fun seenIds(source: String?): Set<String> {
            val valid = HashSet<String>()
            try {
                val ids = JSONArray(source ?: "[]")
                val endExclusive = minOf(ids.length(), SEEN_POSITION_LIMIT)
                for (i in 0 until endExclusive) {
                    val id = ids.optString(i)
                    if (isExactAsciiHex32(id)) valid.add(id)
                }
            } catch (_: Exception) {
                // Existing compatibility behavior: unread/legacy input never blocks the inbox.
            }
            return valid
        }

        fun objectOrNull(raw: String?): String {
            if (raw == null) return "null"
            return try {
                val input = JSONTokener(raw)
                val value = input.nextValue()
                if (value is JSONObject && input.nextClean() == '\u0000') value.toString() else "null"
            } catch (_: Exception) {
                "null"
            }
        }
    }
}
