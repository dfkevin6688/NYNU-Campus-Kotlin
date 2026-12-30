package cn.nynu.campusdemo.host

/** The host's app-owned visual layers only; the official verifier and page policy stay outside this owner. */
internal class HostServiceLayers<Layer : Any>(
    private val allowPageAccessibility: (Layer, Boolean) -> Unit,
    private val setLayerVisible: (Layer, Boolean) -> Unit,
    private val raise: (Layer) -> Unit,
) {
    private data class Slots<L : Any>(val content: L, val back: L)
    private var mounted: Slots<Layer>? = null

    fun mount(content: Layer, back: Layer, attachContent: (Layer) -> Unit, attachBack: (Layer) -> Unit) {
        if (mounted != null) return
        attachContent(content)
        attachBack(back)
        mounted = Slots(content, back)
    }

    fun present(page: Layer?, web: Boolean, verifying: Boolean) {
        val slots = mounted ?: return
        val current = page ?: return
        val showWeb = web && !verifying
        allowPageAccessibility(current, showWeb)
        setLayerVisible(slots.content, !web && !verifying)
        setLayerVisible(slots.back, showWeb)
        if (!verifying) raise(if (web) slots.back else slots.content)
    }

    fun presentVerification(
        visible: Boolean,
        currentPage: () -> Layer?,
        web: () -> Boolean,
        showUnderlay: (Layer?, Boolean) -> Unit,
        publishVerification: (Boolean) -> Unit,
    ) {
        showUnderlay(currentPage(), visible)
        publishVerification(visible)
        present(currentPage(), web(), visible)
    }

    fun forget() { mounted = null }
}
