package cn.nynu.campusdemo

import cn.nynu.campusdemo.widget.widgetPayload

import cn.nynu.campusdemo.widget.widgetWindow

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.time.LocalDate
import cn.nynu.campusdemo.feature.home.HomeLayout
import cn.nynu.campusdemo.feature.timetable.Occurrence
import cn.nynu.campusdemo.feature.home.Scene
import cn.nynu.campusdemo.feature.timetable.Schedule
import cn.nynu.campusdemo.feature.home.Tile
import cn.nynu.campusdemo.core.model.campusZone
import cn.nynu.campusdemo.feature.home.courseCountdown
import cn.nynu.campusdemo.feature.home.plan
import cn.nynu.campusdemo.feature.home.description
import cn.nynu.campusdemo.feature.home.strip
import cn.nynu.campusdemo.widget.PANEL_ACTION
import cn.nynu.campusdemo.widget.parseCampusShortcut
import cn.nynu.campusdemo.widget.courseContent
import cn.nynu.campusdemo.widget.taskContent
import cn.nynu.campusdemo.widget.waterContent
import cn.nynu.campusdemo.widget.laundryContent

class HomeWidgetRegressionTest {
    private val day = LocalDate.of(2026,9,7)
    private fun time(hour: Int, min: Int = 0, offset: Long = 0) =
        day.plusDays(offset).atTime(hour,min).atZone(campusZone).toInstant()
    private val first = Occurrence(1,1,1,2,"数学","A","08:00–09:40")
    private val second = first.copy(start = 3, room = "B", time = "10:00–11:40")
    private fun schedule(vararg rows: Occurrence) = Schedule("test",day,time(0),setOf(1,2),rows.toList())

    @Test fun naturalMinutes() {
        val values = listOf(0,1,5,59,60,61,90,120,372)
        assertEquals(listOf("正在上课","1 分钟后上课","5 分钟后上课","59 分钟后上课","1 小时后上课",
            "1 小时 1 分钟后上课","1 小时 30 分钟后上课","2 小时后上课","6 小时 12 分钟后上课"),
            values.map(::courseCountdown))
        assertEquals("6 小时 12 分钟后上课",plan(schedule(first),time(1,48)).status)
    }

    @Test fun sameNameAndExactBells() {
        val s = schedule(first,second)
        listOf(time(7),time(8),time(9,39)).forEach {
            val p = plan(s,it)
            assertSame(first,p.featured)
            assertSame(second,p.strip(it).course)
            assertEquals("之后还有 1 节",p.strip(it).hint)
        }
        val last = plan(s,time(9,40))
        assertSame(second,last.featured)
        assertNull(last.strip(time(9,40)).course)
        assertEquals("今日课程已结束",plan(s,time(11,40)).strip(time(11,40)).title)
    }

    @Test fun neverDuplicateTomorrowOrSkipUncoveredWeek() {
        val sun = time(23,59,6)
        val next = first.copy(week=2)
        val s = schedule(next)
        assertTrue(plan(s,sun).status.endsWith("明天"))
        assertEquals("今天没有课程",plan(s,sun).strip(sun).title)
        assertNull(plan(s.copy(covered=setOf(1)),sun).featured)
        assertSame(next,plan(s,time(0,0,7)).featured)
        assertEquals("待同步课表",plan(null,sun).strip(sun).title)
    }

    @Test fun conflictsAndUncertainBell() {
        val now = time(8)
        val other = first.copy(name="英语")
        assertTrue(plan(schedule(first,other),now).strip(now).hint.contains("冲突"))
        listOf("25:70–27:90","08:00–07:50","","08:00–09:40（所属时段）").forEach {
            val unknown = first.copy(time=it)
            assertNull(plan(schedule(unknown),now).featured)
            assertSame(unknown,plan(schedule(first,unknown),now).strip(now).course)
        }
    }

    @Test fun launcherKeepsCurrentUntilEnd() {
        val s = schedule(first,second)
        val data = JSONObject(widgetPayload(s))
        val start = time(8)
        val end = time(9,40)
        val window = widgetWindow(data,false,start.toEpochMilli())
        assertEquals(end.toEpochMilli()+1000,window.refresh)
        assertEquals("A",window.lessons.first().room)
        assertEquals("B",widgetWindow(data,false,end.toEpochMilli()).lessons.first().room)
        for (panel in listOf(Panel.Mini,Panel.Next,Panel.Scenic)) {
            val content = courseContent(panel,plan(s,start),window,start.toEpochMilli())
            assertEquals("A",content.detail)
            assertEquals(first.time,content.time)
            if (panel != Panel.Next) assertTrue(content.tail.isBlank())
        }
    }

    @Test fun taskPrivacyAndDeadline() {
        val now = time(9).toEpochMilli()
        val items = JSONArray()
        val snapshot = JSONObject().put("ready",true).put("connected",true).put("synced",now).put("items",items)
        assertEquals("暂无待办",taskContent(snapshot,now,true,true,false).title)
        items.put(JSONObject().put("title","完成").put("status","已提交"))
        items.put(JSONObject().put("title","过期").put("endAt",now))
        items.put(JSONObject().put("title","作业"))
        items.put(JSONObject().put("title","报告").put("endAt",now+120000))
        val data = taskContent(snapshot,now,true,true,false)
        assertEquals("过期",data.title)
        assertTrue(data.detail.startsWith("已逾期 · "))
        assertTrue(data.detail.contains("2026年9月7日 09:00"))
        assertEquals("报告",data.note)
        assertTrue(data.tail.contains("即将截止"))
        assertEquals("未交 3 项",taskContent(snapshot,now,true,true,true).title)
        assertFalse(taskContent(snapshot.put("authRequired",true),now,true,true,false).toString().contains("报告"))
        val untimed = JSONObject().put("ready",true).put("connected",true).put("synced",now)
            .put("items",JSONArray().put(JSONObject().put("title","只有标题")))
        assertEquals("截止时间待定", taskContent(untimed, now, true, true, false).detail)
    }

    @Test fun waterDayAndMissingVolume() {
        assertEquals("今日待同步", waterContent(day,"${day.minusDays(1)}|250|1","","","").title)
        assertEquals("今日暂无记录",waterContent(day,"","","$day|0","").title)
        assertEquals("消费 ¥0.75",waterContent(day,"","","$day|75","").title)
        assertEquals("账单不完整",waterContent(day,"","","$day|75","$day").title)
        assertEquals("1.25 L",waterContent(day,"$day|1250|2","","","").title)
    }

    @Test fun washerExpiryAndSize() {
        val now = time(12).toEpochMilli()
        fun status(age: Long) = laundryContent("A","空闲 3 台",now-age,0,now,true)
        assertTrue(status(119999).title.contains("空闲"))
        assertFalse(status(120000).title.contains("空闲"))
        assertFalse(status(-1).title.contains("空闲"))
        assertFalse(PanelSize(310,60).tall)
        assertFalse(PanelSize(150,150).wide)
        assertTrue(PanelSize(310,150).wide)
    }

    @Test fun noClassAndLongNamesNeverOverrideTodaysFocus() {
        val future = first.copy(day=3, name="教学与课程设计".repeat(15), room="张衡教学楼".repeat(12))
        val s = schedule(future)
        val now = time(12)
        val p = plan(s,now)
        assertTrue(p.status.contains("9月9日"))
        val window = widgetWindow(JSONObject(widgetPayload(s)),false,now.toEpochMilli())
        assertEquals("今天没有课程",courseContent(Panel.Next,p,window,now.toEpochMilli()).title)
        assertEquals(future.name,courseContent(Panel.Scenic,p,window,now.toEpochMilli()).title)
        assertEquals("今天没有课程",p.strip(now).title)
        assertEquals("今天没有课程",plan(schedule(),now).strip(now).title)
    }

    @Test fun homeLayoutsAndEditor() {
        val choices = HomeLayout.choices(Tile.Agenda)
        assertEquals(listOf(4 to 2,4 to 1,2 to 2,4 to 3),choices.map { it.width to it.height })
        choices.forEach {
            assertEquals(listOf(it),HomeLayout.decode(HomeLayout.encode(listOf(it))))
            assertTrue(it.description().isNotBlank())
        }
        assertTrue(choices.single { it.height == 1 }.description().contains("之后"))
    }

    @Test fun hostCanResizeBeforeNextBroadcast() {
        val compact = PanelSize(330,98)
        val standard = PanelSize(330,160)
        val sizes = Panel.Next.breakpoints(compact)
        assertTrue(compact in sizes.values)
        assertTrue(sizes.values.any { it.tall })
        assertTrue(Panel.Next.breakpoints(standard).values.any { !it.tall })
        assertTrue(Panel.Power.breakpoints(standard).values.any { it.tall && !it.wide })
        assertTrue(Panel.Scenic.breakpoints(standard).isEmpty())
    }

    @Test fun settingsAndRoutesAreIndependent() {
        val a = WidgetSettings(Scene.Sakura,true,widgetLinks.keys.toList().takeLast(4))
        val b = WidgetSettings()
        assertEquals(a,WidgetSettings.decode(a.encode()))
        assertEquals(b,WidgetSettings.decode("bad"))
        assertNotEquals(a,b)
        for (route in widgetLinks.keys) assertEquals(route,parseCampusShortcut(PANEL_ACTION,route.page))
        assertNull(parseCampusShortcut(PANEL_ACTION,"water/pay"))
    }
}
