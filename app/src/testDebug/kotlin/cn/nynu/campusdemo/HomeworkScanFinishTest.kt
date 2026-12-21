package cn.nynu.campusdemo

import java.util.function.IntFunction
import org.junit.Assert.*
import org.junit.Test

class HomeworkScanFinishTest {
    @Test fun fullFailureAndPartialRetainDistinctOutcomes() {
        assertEquals(HomeworkScanFinish.Status.FAILED, HomeworkScanFinish.status(true, 0, 3, "reader error"))
        assertEquals(HomeworkScanFinish.Status.FAILED, HomeworkScanFinish.status(true, 0, 0, " "))
        assertEquals(HomeworkScanFinish.Status.PARTIAL, HomeworkScanFinish.status(true, 1, 3, "reader error"))
        assertEquals(HomeworkScanFinish.Status.PARTIAL, HomeworkScanFinish.status(true, 0, 3, ""))
        assertEquals(HomeworkScanFinish.Status.COMPLETE, HomeworkScanFinish.status(true, 0, 0, ""))
        assertEquals(HomeworkScanFinish.Status.COMPLETE, HomeworkScanFinish.status(true, 3, 3, "earlier error"))
        assertEquals(HomeworkScanFinish.Status.COMPLETE, HomeworkScanFinish.status(false, 0, 3, "reader error"))
    }

    @Test fun checkedCourseKeysPreserveOrderDuplicatesAndExactAsciiShape() {
        val maximum = "1".repeat(20) + ":1:2"
        val keys = listOf("01:02", "1:2:3", "", "01:02", "１:2", "1:2\n", "1:2:3:4", " " + maximum, maximum, maximum + "9".repeat(20))
        assertEquals(listOf("01:02", "1:2:3", "01:02", maximum),
            HomeworkScanFinish.checkedKeys(false, keys.size, IntFunction(keys::get)))
        assertTrue(HomeworkScanFinish.validKey("0:0")) // Scope/authorization is checked elsewhere.
    }

    @Test fun fullScanDoesNotParseANonConfirmedList() {
        assertEquals(emptyList<String>(), HomeworkScanFinish.checkedKeys(true, 50) { error("must not read") })
        assertEquals(emptyList<String>(), HomeworkScanFinish.checkedKeys(false, 0) { error("empty list") })
    }

    @Test fun malformedSelectedRowDoesNotReturnAPartialArray() {
        val expected = IllegalStateException("synthetic malformed selected row")
        try {
            HomeworkScanFinish.checkedKeys(false, 2) { index ->
                if (index == 0) "1:2" else throw expected
            }
            fail("malformed row was accepted")
        } catch (caught: IllegalStateException) {
            assertSame(expected, caught)
        }
    }
}
