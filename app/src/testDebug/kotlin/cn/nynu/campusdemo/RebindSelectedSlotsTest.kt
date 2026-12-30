package cn.nynu.campusdemo

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import cn.nynu.campusdemo.core.model.SlotIdentity
import cn.nynu.campusdemo.core.model.rebindSelectedSlots

class RebindSelectedSlotsTest {
    private data class Metadata(val display: String, val slot: SlotIdentity)

    private fun slot(
        code: String,
        name: String = "Math",
        room: String = "R1",
        teacher: String = "T1"
    ) = SlotIdentity(1, 2, 3, 4, name, room, teacher, code)

    private fun row(
        display: String,
        code: String,
        name: String = "Math",
        room: String = "R1",
        teacher: String = "T1"
    ) = Metadata(display, slot(code, name, room, teacher))

    private val identity: (Metadata) -> SlotIdentity = { it.slot }

    @Test
    fun blankSelectionCodeMatchesFilledFreshCodeAndPreservesSelectedOrder() {
        val selected = listOf(
            slot(code = ""),
            slot(code = "", name = "Physics", room = "R2", teacher = "T2")
        )
        val latest = listOf(
            row("fresh-Physics", code = "NEW2", name = "Physics", room = "R2", teacher = "T2"),
            row("fresh-Math", code = "NEW1")
        )

        val result = rebindSelectedSlots(selected, latest, identity)

        assertEquals(
            listOf("fresh-Math", "fresh-Physics"),
            result?.map { it.display }
        )
    }

    @Test
    fun duplicateFreshMatchesFailClosed() {
        val selected = listOf(slot(code = ""))
        val latest = listOf(
            row("fresh-A", code = "A"),
            row("fresh-B", code = "B")
        )

        assertNull(rebindSelectedSlots(selected, latest, identity))
    }

    @Test
    fun existingDifferingCodeDoesNotReopen() {
        val selected = listOf(slot(code = "A"))
        val latest = listOf(row("fresh-B", code = "B"))

        assertNull(rebindSelectedSlots(selected, latest, identity))
    }

    @Test
    fun sameSlotWithOtherCourseOrTeacherCannotTakeAnExistingSelection() {
        val selected = listOf(slot(code = ""))
        assertNull(rebindSelectedSlots(selected, listOf(row("other", "", "Physics")), identity))
        assertNull(rebindSelectedSlots(selected, listOf(row("other", "", teacher = "T2")), identity))
        assertNull(rebindSelectedSlots(selected, listOf(row("other", "", room = "R2")), identity))
    }

    @Test
    fun unrelatedDuplicatesDoNotHideValidSelection() {
        val selected = listOf(slot(code = "a"))
        val duplicate = row("other", "B", name = "Physics")
        val matching = row("expected", "A")
        assertEquals(listOf(matching), rebindSelectedSlots(selected, listOf(duplicate, matching, duplicate), identity))
        assertNull(rebindSelectedSlots(selected + selected, listOf(matching), identity))
    }
}
