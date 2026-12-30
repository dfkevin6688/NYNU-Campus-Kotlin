package cn.nynu.campusdemo.feature.cats

/** Main-thread only. It owns exactly one compatibility startup and at most one initial action. */
internal class MimiEntryHost<Page : Any>(private val startExistingHost: () -> Unit) {
    data class Scope(val ownerEpoch: String, val revision: Long)
    sealed interface Input {
        data object Refresh : Input
        data class Album(val id: String) : Input
        enum class Feature(val wire: String) : Input {
            Ranking("ranking"), Review("review"), Mine("mine"), More("more"), Full("complete");
            companion object { fun from(value: String) = entries.firstOrNull { it.wire == value } }
        }
    }
    enum class Phase { NotStarted, Local, Starting, Ordinary, Live, Failed, Closed }
    sealed interface Delivery {
        data object None : Delivery
        data object MissingAlbum : Delivery
        data class Execute(val input: Input) : Delivery
    }
    var phase = Phase.NotStarted
        private set
    private var scope: Scope? = null
    private var source: Page? = null
    private var queued: Input? = null

    fun enter(scope: Scope, nativeOnly: Boolean) {
        if (phase != Phase.NotStarted) return
        this.scope = scope
        phase = if (nativeOnly) Phase.Local else Phase.Ordinary
        if (!nativeOnly) startExistingHost()
    }

    fun request(current: Scope?, input: Input): Boolean {
        if (phase != Phase.Local || current == null || scope != current) return false
        queued = input
        phase = Phase.Starting
        startExistingHost()
        return true
    }

    /** A renderer replacement may load ordinarily, but cannot inherit an unexecuted tap. */
    fun attach(page: Page): Boolean {
        if (phase != Phase.Starting) return false
        if (source == null) source = page
        else if (source !== page) return fail()
        return false
    }

    fun ready(page: Page, current: Scope?, onList: Boolean, complete: Boolean, ids: Set<String>): Delivery {
        if (phase != Phase.Starting || source !== page || current == null || current != scope || !onList)
            return Delivery.None
        val input = queued ?: return Delivery.None
        // The old model's first paint can precede its first catalogue read/restore.
        if (input is Input.Album && !complete) return Delivery.None
        queued = null
        phase = Phase.Live
        return when {
            input == Input.Refresh -> Delivery.None // boot already owns the real normal refresh
            input is Input.Album && input.id !in ids -> Delivery.MissingAlbum
            else -> Delivery.Execute(input)
        }
    }

    fun fail(): Boolean {
        if (phase != Phase.Starting) return false
        queued = null
        source = null
        phase = Phase.Failed
        return true
    }

    fun close() {
        queued = null
        scope = null
        source = null
        phase = Phase.Closed
    }
}
