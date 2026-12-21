package cn.nynu.campusdemo

import org.junit.Assert.assertEquals
import org.junit.Test

class AccountHistoryTest {
    @Test
    fun currentAccountIsFirstNormalizedAndDuplicatesAreRemoved() {
        val result = accountHistory(
            " STU001A ",
            listOf(" STU002A ", " stu001a ", "STU002A", " STU003A ")
        )
        assertEquals(listOf("stu001a", "stu002a", "stu003a"), result)
    }

    @Test
    fun savedOrderIsPreserved() {
        val result = accountHistory(
            "stu001a",
            listOf("stu003a", "stu002a", "stu001a")
        )
        assertEquals(listOf("stu001a", "stu003a", "stu002a"), result)
    }

    @Test
    fun removeSavedAccount() {
        val result = accountHistory(
            "stu001a",
            listOf("stu002a", "stu003a"),
            "stu002a"
        )
        assertEquals(listOf("stu001a", "stu003a"), result)
    }

    @Test
    fun removeCurrentAccount() {
        val result = accountHistory(
            "stu001a",
            listOf("stu002a"),
            "stu001a"
        )
        assertEquals(listOf("stu002a"), result)
    }

    @Test
    fun resultIsLimitedToTwelveEntries() {
        val saved = (2..14).map { index ->
            "stu" + index.toString().padStart(3, '0') + "a"
        }
        val result = accountHistory("stu001a", saved)
        assertEquals(12, result.size)
        assertEquals("stu001a", result.first())
        assertEquals("stu012a", result.last())
    }
}
