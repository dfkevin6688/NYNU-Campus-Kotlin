package cn.nynu.campusdemo

internal data class SchoolDocument(val generation: Int, val url: String) {
    fun matches(generation: Int, url: String?) =
        this.generation == generation && this.url == url?.substringBefore('#')
}

/** One academic reader per top-level document. Finish is the fallback for missing commits and redirects. */
internal class SchoolAcademicDocument {
    private var started: SchoolDocument? = null
    var read: SchoolDocument? = null
        private set

    fun onStarted(generation: Int, url: String) {
        started = SchoolDocument(generation, url.substringBefore('#'))
        read = null
    }

    fun begin(document: SchoolDocument, committed: Boolean): Boolean {
        if (read != null || (committed && started != document)) return false
        read = document
        return true
    }

    fun isCurrent(document: SchoolDocument, generation: Int, url: String?): Boolean =
        read === document && document.matches(generation, url)

    fun clear() {
        started = null
        read = null
    }
}

/** Check promptly after injection and identity, then back off while waiting on the school. */
internal class SchoolResultPoll {
    var checks = 0
        private set
    private var delayIndex = 0

    fun checked() {
        checks++
    }

    fun nextDelay(madeProgress: Boolean = false): Long {
        if (madeProgress) delayIndex = 0
        val delay = delays[delayIndex]
        if (delayIndex < delays.lastIndex) delayIndex++
        return delay
    }

    private companion object {
        val delays = longArrayOf(50, 100, 150, 250, 400, 600)
    }
}
