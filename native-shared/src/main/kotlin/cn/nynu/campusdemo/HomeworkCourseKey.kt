package cn.nynu.campusdemo

import java.util.function.Function

/** Local course-selection key. The caller still owns URI parsing and navigation admission. */
object HomeworkCourseKey {
    @JvmStatic
    fun project(names: Iterable<String>, lookup: Function<String, String?>): String {
        var course: String? = null
        var section: String? = null
        var extra: String? = null
        for (name in names) {
            val value = lookup.apply(name) ?: continue
            if (value.length !in 1..20 || !value.all { it in '0'..'9' }) continue
            when {
                name.equals("courseid", ignoreCase = true) -> course = value
                name.equals("clazzid", ignoreCase = true) || name.equals("classid", ignoreCase = true) -> section = value
                name.equals("cpi", ignoreCase = true) -> extra = value
            }
        }
        return if (course == null || section == null) ""
        else if (extra == null) "$course:$section"
        else "$course:$section:$extra"
    }
}
