package cn.nynu.campusdemo

import org.junit.Assert.*
import org.junit.Test

class HomeworkCourseKeyTest {
    @Test fun noNumericConversionAndLastValidAliasWinsInEncounterOrder() {
        val values = linkedMapOf(
            "COURSEID" to "0002", "CLASSID" to "323", "ClazzID" to "004",
            "classid" to "５", "cpi" to "005", "CPI" to "",
        )
        assertEquals("0002:004:005", HomeworkCourseKey.project(values.keys, values::get))
        assertEquals("0002:323:005", HomeworkCourseKey.project(values.keys.reversed(), values::get))
    }

    @Test fun requiresTwoAsciiComponentsAndAcceptsExactTwentyDigitLimit() {
        val long = "00123456789012345678"
        assertEquals(20, long.length)
        assertEquals("$long:0", HomeworkCourseKey.project(listOf("courseid","classid")) {
            if (it == "courseid") long else "0"
        })
        for (rejected in listOf(null, "", "1\n", " 1", "１", "1".repeat(21))) {
            assertEquals("", HomeworkCourseKey.project(listOf("courseid","clazzid","cpi")) {
                if (it == "clazzid") rejected else "1"
            })
        }
        assertEquals("", HomeworkCourseKey.project(listOf("classid","cpi")) { "1" })
    }

    @Test fun ignoresMalformedOptionalIndexAndStillReadsEachSuppliedNameInOrder() {
        val calls = mutableListOf<String>()
        val keys = listOf("unused1", "courseid", "gone", "clazzid","cpi")
        val out = HomeworkCourseKey.project(keys) {
            calls.add(it)
            when (it) {
                "courseid" -> "3"
                "clazzid" -> "4"
                "cpi" -> "+5"
                else -> null
            }
        }
        assertEquals(keys,calls)
        assertEquals("3:4",out)
    }
}
