package cn.nynu.campusdemo.core.model

import java.time.LocalDate

/** Academic term key shared by timetable, assessment and learning modules. */
fun termKey(start: LocalDate): String =
    if (start.monthValue >= 8) "${start.year}-1" else "${start.year - 1}-2"
