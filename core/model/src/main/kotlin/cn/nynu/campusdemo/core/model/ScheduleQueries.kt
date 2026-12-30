package cn.nynu.campusdemo.core.model

fun agenda(rows: List<Occurrence>, week: Int, day: Int? = null) =
    rows.filter { it.week == week && (day == null || it.day == day) }
        .sortedWith(compareBy(Occurrence::day, Occurrence::start))

fun conflicts(rows: List<Occurrence>, row: Occurrence) = rows.any {
    it !== row && row.day == it.day && row.week == it.week &&
        it.start < row.start + row.length && row.start < it.start + it.length
}
