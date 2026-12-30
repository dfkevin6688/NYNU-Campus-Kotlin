package cn.nynu.campusdemo.widget

import android.content.Context
import cn.nynu.campusdemo.feature.laundry.HOME_LAUNDRY_TTL
import cn.nynu.campusdemo.feature.laundry.LaundryServiceWindow
import cn.nynu.campusdemo.feature.laundry.UjingFavoritesStore
import cn.nynu.campusdemo.feature.laundry.UjingSessionRules
import cn.nynu.campusdemo.feature.laundry.decodeLaundryLegacyFavorites
import cn.nynu.campusdemo.feature.laundry.widgetKey
import cn.nynu.campusdemo.feature.power.displayLabel
import org.json.JSONObject
import java.time.Instant
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.util.Locale
import cn.nynu.campusdemo.feature.learning.JournalGroup
import cn.nynu.campusdemo.feature.learning.LEARNING_CACHE
import cn.nynu.campusdemo.feature.learning.LEARNING_IDENTITY_LEASE
import cn.nynu.campusdemo.feature.learning.LEARNING_PRINCIPAL
import cn.nynu.campusdemo.feature.learning.LearningVault
import cn.nynu.campusdemo.feature.power.MeterCache
import cn.nynu.campusdemo.feature.power.NativeDormBinding
import cn.nynu.campusdemo.feature.power.PowerLedger
import cn.nynu.campusdemo.feature.power.PowerLedgerView
import cn.nynu.campusdemo.feature.timetable.Schedule
import cn.nynu.campusdemo.feature.learning.studyJournal
import cn.nynu.campusdemo.feature.home.homeTaskSummary
import cn.nynu.campusdemo.feature.power.powerTime
import cn.nynu.campusdemo.feature.home.homeWaterTotals
import cn.nynu.campusdemo.feature.power.nativeDormScope
import cn.nynu.campusdemo.feature.power.recentPowerUsage
import cn.nynu.campusdemo.feature.power.powerAmount
import cn.nynu.campusdemo.feature.power.powerBalanceDays
import cn.nynu.campusdemo.core.model.campusZone
import cn.nynu.campusdemo.feature.home.washerCountdown
import cn.nynu.campusdemo.core.model.validOwner
import cn.nynu.campusdemo.feature.learning.localLearningDashboard
import cn.nynu.campusdemo.feature.learning.learningLoginPending
import cn.nynu.campusdemo.feature.learning.activeLearningTerm
import cn.nynu.campusdemo.Panel
import cn.nynu.campusdemo.services

internal data class WidgetContent(
    val heading: String, val title: String, val detail: String = "", val note: String = "",
    val tail: String = "", val chart: List<Double?> = emptyList(),
    val boundary: Long = Long.MAX_VALUE, val time: String = ""
)

internal fun taskContent(data: JSONObject, now: Long, tall: Boolean, wide: Boolean, hidden: Boolean): WidgetContent {
    val journal = studyJournal(data, now)
    val ready = data.optBoolean("connected") && data.optBoolean("ready") &&
        !data.optBoolean("authRequired") && data.optLong("synced") > 0
    if (!ready || journal.tasks.isEmpty()) return WidgetContent("学习待办", homeTaskSummary(data, journal),
        if (ready) "上次同步没有未交作业" else "轻触查看同步状态")
    val stamp = data.optLong("synced")
    val stale = now - stamp !in 0..86400000L
    val count = "未交 ${journal.tasks.size} 项"
    val due = if (stale) "上次同步 ${powerTime(stamp).take(5)}" else "今日截止 ${journal.today} 项"
    val deadline = journal.tasks.mapNotNull { it.endAt }.filter { it > now }.minOfOrNull {
        val urgent = it - 180 * 60000L
        if (urgent > now) urgent else it
    } ?: Long.MAX_VALUE
    val end = if (stale) deadline else minOf(deadline,stamp + 86400001L)
    if (!tall || hidden) return WidgetContent(due, count, if (hidden) "已隐藏作业详情" else "", boundary = end)
    fun line(i: Int, label: Boolean): String {
        val row = journal.tasks.getOrNull(i) ?: return ""
        if (label) return if (wide && row.course.isNotEmpty()) "${row.course} · ${row.shortTitle}" else row.shortTitle
        val urgency = buildString {
            if (row.overdue) append("已逾期 · ")
            if (row.previous && wide) append("上次查到 · ")
            else if (!row.overdue && row.group == JournalGroup.Soon && wide) append("即将截止 · ")
        }
        val whenText = when {
            row.overdue -> row.dateLabel
            row.endAt == null -> row.dateLabel.takeUnless {
                it.isBlank() || it == "暂无截止时间" || it == "未显示截止时间"
            } ?: "截止时间待定"
            else -> row.dateLabel
        }
        return urgency + whenText
    }
    return WidgetContent(if (wide) "$count   $due" else if (stale) "待更新 · ${journal.tasks.size} 项" else count, line(0,true), line(0,false),
        line(1,true), line(1,false), boundary = end)
}

internal fun waterContent(day: LocalDate, measured: String, estimated: String, cost: String, issue: String): WidgetContent {
    val totals = homeWaterTotals(day, measured, estimated)
    val cents = cost.takeIf { it.startsWith("$day|") }?.substringAfter('|')?.toLongOrNull()?.takeIf { it >= 0 }
    val price = cents?.let { String.format(Locale.CHINA, "¥%.2f", it / 100.0) }
    val amount = totals?.let { (if (it.estimated) "约 " else "") + String.format(Locale.CHINA, "%.2f L", it.ml / 1000.0) }
    val partial = issue == day.toString()
    val title = amount ?: when {
        partial -> "账单不完整"
        cents == null -> "今日待同步"
        cents == 0L -> "今日暂无记录"
        else -> "消费 $price"
    }
    val detail = when {
        partial -> if (amount == null) "轻触重新查看" else "账单不完整"
        amount != null -> price?.let { "消费 $it" } ?: "消费待同步"
        cents == null -> "打开饮水页同步"
        cents == 0L -> "消费 ¥0.00"
        else -> "暂无可靠水量"
    }
    return WidgetContent("今日饮水", title, detail, "扫码接水 ›")
}

internal fun Context.powerContent(owner: String, scope: String, now: Long, wide: Boolean, hide: Boolean): WidgetContent {
    val prefs = services()
    val base = nativeDormScope(owner, scope) ?: return WidgetContent("宿舍电量", "选择宿舍")
    val room = NativeDormBinding.from(prefs.getString(base, "").orEmpty()) ?: return WidgetContent("宿舍电量", "选择宿舍")
    val key = MeterCache(scope, { null }) { _, _ -> false }.readStoreKey(room.raw)
    val raw = key?.let { prefs.getString(it, null) }
    val failed = prefs.getLong("$base.failedAtSelection", 0) == room.selectedAt
    val model = PowerLedgerView(raw?.let { PowerLedger.restore(JSONObject(it)) })
    val reading = model.current ?: return WidgetContent("宿舍电量", if (failed) "查询失败" else "暂无读数", "轻触查询余电")
    val stale = now - reading.at !in 0L..172800000L
    val usage = recentPowerUsage(model, now)
    val status = when {
        stale -> "读数已过期"
        failed -> "刷新失败"
        else -> "宿舍电量"
    }
    val heading = if (wide && !hide) "$status · ${room.displayLabel()}" else status
    val days = usage?.daysLeft?.let { String.format(Locale.CHINA,"预计可用 %.1f 天", it) }
    val daily = usage?.let { "日均 ${powerAmount(it.daily)} 度" }
    val detail = if (stale) "请更新余电" else days ?: "有效记录不足"
    val trend = if (wide) powerBalanceDays(model.points, now, 7).map { it.reading?.power } else emptyList()
    return WidgetContent(heading, "${powerAmount(reading.power)} 度", detail, powerTime(reading.at) + " 更新",
        if (wide) daily.orEmpty() else "", trend, if (stale) Long.MAX_VALUE else reading.at + 172800001L)
}

internal fun laundryContent(title: String, status: String, at: Long, until: Long, now: Long, tall: Boolean): WidgetContent {
    fun clock(ms: Long) = Instant.ofEpochMilli(ms).atZone(campusZone).format(DateTimeFormatter.ofPattern("HH:mm"))
    val running = washerCountdown(until, now) != null
    val closed = LaundryServiceWindow.closedAt(now)
    val fresh = !closed && status.isNotEmpty() && now - at in 0 until HOME_LAUNDRY_TTL
    val clockNow = Instant.ofEpochMilli(now).atZone(campusZone)
    val morning = clockNow.toLocalDate().atTime(6,0).atZone(campusZone)
    val evening = clockNow.toLocalDate().atTime(22,30).atZone(campusZone)
    val change = when {
        clockNow < morning -> morning
        clockNow < evening -> evening
        else -> morning.plusDays(1)
    }.toInstant().toEpochMilli()
    val label = when {
        closed -> "服务已暂停"
        fresh -> status
        at > 0 -> "状态已过期"
        title.isBlank() -> "去收藏设备"
        else -> "空闲待查询"
    }
    val end = if (running) "预计 ${clock(until)} 结束" else ""
    return WidgetContent(if (!tall && !running)
        (if (fresh) "${clock(at)} " else "") + title.ifBlank { "洗衣机" } else "常用洗衣机",
        if (running) end else if (!tall && fresh) status else label,
        title, when {
            fresh -> (if (running) "$label · " else "") + "${clock(at)} 查询"
            running -> label
            closed -> "06:00 恢复服务"
            at > 0 -> "上次 ${powerTime(at)}"
            else -> "查看洗衣房 ›"
        },
        boundary = minOf(change, if (running) until else Long.MAX_VALUE, if (fresh) at + HOME_LAUNDRY_TTL else Long.MAX_VALUE))
}

internal fun Context.lifeContent(panel: Panel, owner: String, schedule: Schedule?, now: Long,
                                 tall: Boolean, wide: Boolean, hidden: Boolean): WidgetContent {
    val prefs = services()
    fun read(key: String) = prefs.getString(key, "").orEmpty()
    val scope = read("scope")
    val day = Instant.ofEpochMilli(now).atZone(campusZone).toLocalDate()
    if (!validOwner(owner)) return WidgetContent(panel.title, "请先登录")
    return when (panel) {
        Panel.Homework -> taskContent(localLearningDashboard(read(LEARNING_CACHE), scope, owner,
            !learningLoginPending(read(LEARNING_IDENTITY_LEASE)), activeLearningTerm(schedule, day), day,
            read(LEARNING_PRINCIPAL)), now, tall, wide, hidden)
        Panel.Power -> powerContent(owner, scope, now, wide, hidden)
        Panel.Water -> waterContent(day, read("waterPours"), read("waterEstimatedPours"), read("waterCost"), read("waterBillIssue"))
        Panel.Laundry -> {
            // U净 preferences outlive school logout. Never read a favourite/order without a saved U净 session.
            if (LearningVault(this, UjingSessionRules.PREFS).status() and 1 == 0)
                return WidgetContent("常用洗衣机", "登录 U净", "查看收藏与洗衣进度")
            val raw = UjingFavoritesStore.read(this)
            val items = decodeLaundryLegacyFavorites(JSONObject().put("washers",raw.washers).put("stores",raw.stores)).items
            val last = read("washerObservation").takeIf { it.isNotBlank() }?.let(::JSONObject)
            val row = last?.let { sample -> items.find { it.widgetKey() == sample.optString("key") } }
                ?: items.firstOrNull()
            val sample = last?.takeIf { it.optString("key") == row?.widgetKey() }
            val until = cn.nynu.campusdemo.feature.laundry.UjingVaultSessionBackend(this).activeOrderUntil()
            laundryContent(row?.title.orEmpty(), sample?.optString("status").orEmpty(), sample?.optLong("at") ?: 0,
                until, now, tall)
        }
        else -> error("Not a service widget")
    }
}
