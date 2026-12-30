package cn.nynu.campusdemo

import java.util.function.Consumer
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import cn.nynu.campusdemo.feature.library.LibraryLoanReadLoop
import cn.nynu.campusdemo.feature.library.LibraryLoanReadPort

class LibraryLoanReadLoopTest {
    private class Page : LibraryLoanReadPort {
        val scripts = mutableListOf<String>()
        val replies = ArrayDeque<Consumer<String?>>()
        val wake = mutableListOf<Long>()
        val snapshots = mutableListOf<JSONObject>()
        val errors = mutableListOf<String>()
        var valid = true
        var signins = 0
        override fun active() = valid
        override fun evaluate(script: String, callback: Consumer<String?>) {
            scripts.add(script)
            replies.add(callback)
        }
        override fun wake(ms: Long) { wake.add(ms) }
        override fun officialLogin() { signins++ }
        override fun error(code: String) { errors += code }
        override fun done(data: JSONObject) { snapshots += data }
        fun reply(value: String?) = replies.removeFirst().accept(value)
    }

    private val page = "local synthetic page"
    private val raw = """{"current":{"rows":[],"size":0,"total":0},"history":{"rows":[],"size":0,"total":0}}"""

    @Test fun injectOnceThenPollUntilKnownEmptyData() {
        val engine = LibraryLoanReadLoop("reader()")
        val port = Page()
        engine.ready(page)
        engine.step(page, port)
        engine.ready(page) // duplicate completion
        engine.step(page, port)
        assertEquals(1, port.scripts.size)
        assertTrue(port.scripts.single().contains("reader()"))
        port.reply(null)
        assertEquals(listOf(300L), port.wake)
        engine.step(page, port)
        assertEquals("window.__nynuLib || null", port.scripts.last())
        port.reply("null")
        engine.step(page, port)
        port.reply(raw)
        engine.step(page, port)
        assertEquals(3, port.scripts.size)
        assertEquals(1, port.snapshots.size)
        assertEquals(0, port.snapshots.single().getJSONArray("current").length())
        assertEquals(emptyList<String>(), port.errors)
    }

    @Test fun personalReaderDeliversNormalizedProviderRowsToItsHost() {
        val engine = LibraryLoanReadLoop("reader()")
        val port = Page()
        engine.ready(page); engine.step(page, port); port.reply(null)
        engine.step(page, port)
        port.reply("""{"current":{"rows":[{"bookTitle":" 示例书 ","loanId":"L","normReturnDate":"2027-01-02"}],"size":1,"total":"4"},"history":{"rows":[{"bookName":"示例书","returnDate":"2026-12-10"}],"size":1,"total":1}}""")
        val data = port.snapshots.single()
        assertEquals(4, data.getInt("currentTotal"))
        val loan = data.getJSONArray("current").getJSONObject(0)
        assertEquals("示例书", loan.getString("title"))
        assertEquals("L", loan.getString("id"))
        assertTrue(loan.getBoolean("renewable"))
        assertEquals("2027-01-02", loan.getString("dueDate"))
        assertEquals("2026-12-10", data.getJSONArray("history").getJSONObject(0).getString("returnedDate"))
    }

    @Test fun lateResultFromReloadOrClosedServiceIsNeverDelivered() {
        val engine = LibraryLoanReadLoop("reader()")
        val port = Page()
        engine.ready(page)
        engine.step(page, port)
        port.reply(null)
        engine.step(page, port)
        engine.navigating()
        engine.ready(page)
        engine.step(page, port)
        port.reply(raw) // reply from prior page, even though URL is identical
        assertTrue(port.snapshots.isEmpty())
        port.reply(null)
        engine.step(page, port)
        port.valid = false
        port.reply("""{"error":"login"}""")
        assertEquals(0, port.signins)
        assertTrue(port.errors.isEmpty())
    }

    @Test fun explicitLoginAndMalformedResponseAreDifferentTerminalStates() {
        for ((value, login) in listOf("""{"error":"login"}""" to true, "{}" to false, null to false)) {
            val engine = LibraryLoanReadLoop("reader()")
            val port = Page()
            engine.ready(page)
            engine.step(page, port)
            port.reply(null)
            engine.step(page, port)
            port.reply(value)
            assertEquals(if (login) 1 else 0, port.signins)
            assertEquals(if (login) emptyList() else listOf("response"), port.errors)
            assertTrue(port.snapshots.isEmpty())
            engine.step(page, port)
            assertEquals(2, port.scripts.size)
        }
    }
}
