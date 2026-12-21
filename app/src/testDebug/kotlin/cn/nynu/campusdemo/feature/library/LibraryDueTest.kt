package cn.nynu.campusdemo.feature.library

import org.junit.Assert.assertEquals
import org.junit.Test
import java.time.LocalDate

class LibraryDueTest {
    private val today = LocalDate.of(2026, 12, 28)

    @Test fun campusDaysAndYearRollover() {
        assertEquals("逾期 1 天", libraryDue("2026-12-27", today).remaining)
        assertEquals("今天到期", libraryDue("2026/12/28", today).remaining)
        assertEquals("剩余 3 天", libraryDue("2026年12月31日", today).remaining)
        assertEquals(LibraryDue("2027年1月1日 20:30:00", 4L), libraryDue("2027-01-01 20:30:00", today))
    }

    @Test fun unknownTimesAndInvalidDatesAreNotGuessed() {
        listOf("2026-02-29", "2026年12-31", "2026-12-28T23:20:00Z", "2026-12-28 24:00", "以馆方为准")
            .forEach { assertEquals(LibraryDue(it, null), libraryDue(it, today)) }
        assertEquals(LibraryDue("未提供", null), libraryDue("", today))
    }
}
