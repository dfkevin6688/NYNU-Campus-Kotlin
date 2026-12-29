package cn.nynu.campusdemo.feature.library
import cn.nynu.campusdemo.LibrarySync

/** The read-only lending poller. The Java host alone retains official page and login handling. */
internal class LibraryLoanReadLoop(reader: String) : LibrarySync.LoanReadLoop {
    private enum class Phase { Opening, Ready, Injecting, Waiting, Polling, Finished }

    private val inject = "window.__nynuLib=null;" + reader.trim { it <= ' ' } +
        ".then(v=>{window.__nynuLib=v}).catch(()=>{window.__nynuLib={error:'response'}});void 0"
    private var generation = 0L
    private var phase = Phase.Opening
    private var url: String? = null

    override fun navigating() {
        generation++
        url = null
        phase = Phase.Opening
    }

    override fun ready(address: String) {
        if (url == address) return
        generation++
        url = address
        phase = Phase.Ready
    }

    override fun step(address: String, port: LibrarySync.LoanReadPort) {
        if (url != address || !port.active()) return
        val ticket = generation
        fun accepts(expected: Phase) = generation == ticket && phase == expected && port.active()
        when (phase) {
            Phase.Ready -> {
                phase = Phase.Injecting
                port.evaluate(inject) {
                    if (accepts(Phase.Injecting)) {
                        phase = Phase.Waiting
                        port.wake(300L)
                    }
                }
            }
            Phase.Waiting -> {
                phase = Phase.Polling
                port.evaluate("window.__nynuLib || null") { raw ->
                    if (!accepts(Phase.Polling)) return@evaluate
                    if (raw == "null") {
                        phase = Phase.Waiting
                        port.wake(300L)
                    } else {
                        phase = Phase.Finished
                        val data = if (raw == null) null else LibraryLoanContract.read(raw)
                        if (data == null || data.has("error")) {
                            if (data?.optString("error") == "login") port.officialLogin()
                            else port.error("response")
                        } else port.done(data)
                    }
                }
            }
            else -> Unit
        }
    }
}
