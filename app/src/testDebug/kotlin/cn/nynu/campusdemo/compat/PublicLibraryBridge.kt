package cn.nynu.campusdemo.compat

import org.json.JSONObject
import cn.nynu.campusdemo.host.HostPageReadReply
import cn.nynu.campusdemo.ReadOnlyWebReply

/** App-local public catalogue request and reply; private library flows remain separate. */
internal class PublicLibraryBridge<Page : Any>(private val page: HostPageReadReply<Page>) {
    fun interface Start {
        fun read(id: String, operation: String, params: String?)
    }

    fun request(id: String?, operation: String?, params: String?, start: Start) {
        if (id == null || !READ_ID.matches(id) || operation == null || operation !in PUBLIC_CATALOG ||
            (params != null && params.length > 8192)) return
        start.read(id, operation, params)
    }

    fun complete(id: String?, data: JSONObject?, issue: String?) {
        page.post(Runnable {
            if (!page.allowsDisplay() || id.isNullOrEmpty()) return@Runnable
            page.deliver { ReadOnlyWebReply.librarySearch(id, data, issue) }
        })
    }

    private companion object {
        val READ_ID = Regex("[A-Za-z0-9_-]{1,64}")
        val PUBLIC_CATALOG = setOf("search", "items", "dict", "covers")
    }
}
