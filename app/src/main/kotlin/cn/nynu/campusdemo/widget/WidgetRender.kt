package cn.nynu.campusdemo

import android.app.PendingIntent
import android.content.Context
import android.graphics.Bitmap
import android.graphics.drawable.Icon
import android.os.Build
import android.content.Intent
import android.util.TypedValue
import android.view.View
import android.widget.RemoteViews
import androidx.compose.ui.graphics.toArgb
import kotlin.math.roundToInt
import cn.nynu.campusdemo.feature.home.Scene
import cn.nynu.campusdemo.feature.power.powerAmount
import cn.nynu.campusdemo.widget.PANEL_ACTION
import cn.nynu.campusdemo.widget.CampusShortcut
import cn.nynu.campusdemo.widget.WidgetContent

internal data class PanelSize(val width: Int, val height: Int) {
    val tall get() = height >= 110
    val wide get() = width >= 224
}

internal fun Panel.breakpoints(actual: PanelSize): Map<PanelSize, PanelSize> {
    val compact = PanelSize(90,36)
    val tall = PanelSize(90,110)
    val wide = PanelSize(224,110)
    val row = PanelSize(194,36)
    val sizes = when (this) {
        Panel.Next -> linkedMapOf(row to PanelSize(250,56), wide to PanelSize(266,128))
        Panel.Quick -> linkedMapOf(compact to PanelSize(160,48), tall to PanelSize(128,126),
            row to PanelSize(250,60), wide to PanelSize(265,120))
        Panel.Homework, Panel.Power -> linkedMapOf(compact to PanelSize(120,52),
            tall to PanelSize(132,124),wide to PanelSize(260,130))
        Panel.Water, Panel.Laundry -> linkedMapOf(compact to PanelSize(120,52),tall to PanelSize(132,124))
        else -> return emptyMap()
    }
    val key = sizes.keys.lastOrNull { it.width <= actual.width && it.height <= actual.height }
    if (key != null) sizes[key] = actual
    return sizes
}

internal fun widgetTap(context: Context, id: Int, slot: Int, route: CampusShortcut): PendingIntent {
    val intent = Intent(context, CampusActivity::class.java).setAction(PANEL_ACTION)
        .putExtra("page", route.page)
        .setFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        .addCategory("cn.nynu.campusdemo.panel.$id.$slot.${route.page}")
    return PendingIntent.getActivity(context, slot, intent, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
}

internal fun RemoteViews.show(id: Int, visible: Boolean) =
    setViewVisibility(id, if (visible) View.VISIBLE else View.GONE)

// When a cached RemoteViews is reinflated, the launcher can change theme without
// waking our process. Let the host select both artwork and text from the same palette.
private fun RemoteViews.picture(target: Int, dark: Boolean, paint: (Boolean) -> Bitmap) {
    if (Build.VERSION.SDK_INT >= 31) setIcon(target, "setImageIcon",
        Icon.createWithBitmap(paint(false)), Icon.createWithBitmap(paint(true)))
    else setImageViewBitmap(target,paint(dark))
}

internal fun renderLinks(context: Context, id: Int, config: WidgetSettings, size: PanelSize, dark: Boolean): RemoteViews {
    val row = !size.tall || size.width >= size.height * 2
    val view = RemoteViews(context.packageName, if (row) R.layout.widget_links_row else R.layout.widget_links_grid)
    val cells = intArrayOf(R.id.link_0,R.id.link_1,R.id.link_2,R.id.link_3)
    val labels = intArrayOf(R.id.label_0,R.id.label_1,R.id.label_2,R.id.label_3)
    val icons = intArrayOf(R.id.icon_0,R.id.icon_1,R.id.icon_2,R.id.icon_3)
    config.links.forEachIndexed { i, link ->
        val entry = widgetDirectory.getValue(widgetLinks.getValue(link))
        view.picture(icons[i],dark) { night ->
            WidgetArt.glyph(entry.icon,entry.tint.ink(night).toArgb(),entry.tint.back(night).toArgb())
        }
        view.setTextViewText(labels[i],link.linkTitle)
        view.show(labels[i], if (row) size.height >= 52 && size.width >= 194 else size.height >= 115)
        view.setContentDescription(cells[i],link.linkTitle)
        view.setOnClickPendingIntent(cells[i],widgetTap(context,id,i,link))
    }
    return view
}

internal fun renderPanel(context: Context, panel: Panel, id: Int, size: PanelSize, dark: Boolean,
                         now: Long, scene: Scene, data: WidgetContent): RemoteViews {
    val view = RemoteViews(context.packageName,R.layout.widget_panel)
    val scenic = panel == Panel.Scenic
    val tasks = panel == Panel.Homework
    val course = panel == Panel.Next || panel == Panel.Mini || scenic
    val tiny = !size.tall && panel != Panel.Scenic && panel != Panel.Mini
    val illustrated = panel in listOf(Panel.Power,Panel.Water,Panel.Laundry)
    val art = illustrated && size.height >= 125 && size.width >= 140 && (!data.chart.any { it != null } || size.height >= 177)
    val chart = data.chart.any { it != null } && size.width >= 258
    val density = context.resources.displayMetrics.density
    fun dp(value: Int) = (value*density).roundToInt()
    fun tint(dark: Boolean) = when (panel) {
        Panel.Homework -> if (dark) 0xffcbc3ff else 0xff5549a6
        Panel.Laundry -> if (dark) 0xff8be6cd else 0xff106855
        else -> if (dark) 0xffa7d6ff else 0xff095b99
    }.toInt()
    val bg = when (panel) {
        Panel.Homework -> R.drawable.widget_purple
        Panel.Water -> R.drawable.widget_lake
        Panel.Laundry -> R.drawable.widget_mint
        else -> R.drawable.widget_sky
    }
    view.setInt(R.id.panel_root,"setBackgroundResource",bg)
    view.setOnClickPendingIntent(R.id.panel_root,widgetTap(context,id,0,panel.route))
    view.show(R.id.panel_scene,scenic)
    if (scenic) view.picture(R.id.panel_scene,dark) { WidgetArt.scene(context,scene,it,size.width,size.height) }
    val left = if (size.wide) 16 else 11
    val inset = if (scenic) (size.width * .43).roundToInt() else left
    view.setViewPadding(R.id.panel_body,dp(left),0,dp(inset),0)
    view.show(R.id.panel_art,art)
    if (art) view.picture(R.id.panel_art,dark) { WidgetArt.illustration(panel,it,now) }
    view.show(R.id.panel_chart,chart)
    if (chart) {
        view.picture(R.id.panel_chart,dark) { WidgetArt.chart(data.chart,tint(it)) }
        view.setContentDescription(R.id.panel_chart,"近七天余电（度） " + data.chart.joinToString { it?.let(::powerAmount) ?: "缺测" })
    }
    val spacious = size.height >= 184 && !tiny
    if (art && spacious) {
        view.setViewPadding(R.id.panel_art,0,dp(3),0,0)
    }
    val icon = !art && !scenic && (size.width >= 148 || !tasks)
    view.show(R.id.panel_icon,icon)
    if (icon) view.picture(R.id.panel_icon,dark) { WidgetArt.glyph(when (panel) {
        Panel.Homework -> Glyph.tasks
        Panel.Power -> Glyph.bolt
        Panel.Water -> Glyph.drop
        Panel.Laundry -> Glyph.washer
        else -> Glyph.grid
    },tint(it)) }
    val factor = context.resources.configuration.fontScale
    val compact = size.height < 125
    val gap = when {
        spacious && panel != Panel.Next -> 10
        tiny -> if (size.height >= 62) 4 else 1
        compact -> 2
        size.height < 155 -> 4
        else -> 7
    }
    val shortCourse = tiny && course && data.time.isNotEmpty()
    val heading = if (shortCourse) data.heading.substringBefore("    ") + "   " + data.time else data.heading
    val reserve = if (chart) 100 else 0
    val budget = when {
        tiny -> size.height / 48f
        course && panel == Panel.Next && size.height >= 136 -> (size.height - 5 * gap) / 118f
        else -> (size.height - 4 * gap) / 102f
    }
    val textScale = minOf(1f, budget.coerceIn(.80f,1.25f) / factor)
    fun line(target: Int, text: String, sp: Int, accent: Boolean, end: Int = 0, top: Int = gap, lines: Int = 1) {
        view.show(target,text.isNotBlank())
        view.setTextViewText(target,text.take(150))
        if (Build.VERSION.SDK_INT >= 31) {
            view.setColorInt(target,"setTextColor",
                if (accent) tint(false) else 0xff153451.toInt(), if (accent) tint(true) else 0xffe3eeff.toInt())
        } else if (scenic) {
            view.setTextColor(target, if (accent) tint(dark) else if (dark) 0xffe3eeff.toInt() else 0xff153451.toInt())
        }
        view.setTextViewTextSize(target,TypedValue.COMPLEX_UNIT_SP,sp*textScale)
        view.setInt(target,"setMaxLines",lines)
        view.setViewPadding(target,0,dp(top),dp(end),0)
    }
    val small = when {
        compact || size.width < 150 -> 12
        spacious && factor <= 1.1f -> 14
        else -> 13
    }
    line(R.id.panel_heading,heading,small,true,if (art && !spacious) 40 else 0,0)
    line(R.id.panel_status,if (scenic) data.note else "",small,true)
    val title = if (shortCourse) {
        val limit = ((size.width - 40) / (if (factor > 1.1f) 36 else 32)).coerceAtLeast(4)
        val name = if (data.title.length > limit) data.title.take(limit) + "…" else data.title
        "$name   ·   ${data.detail}"
    } else data.title
    val titleSize = when {
        shortCourse && size.height > 68 -> 18
        tasks && !tiny -> if (size.wide || spacious) 16 else 14
        data.title.firstOrNull()?.isDigit() == true && illustrated && !tiny -> if (spacious) 28 else 21
        tiny -> if (size.wide) 16 else 15
        compact -> 16
        course -> if (size.wide) (if (spacious) 24 else 21) else (if (spacious) 21 else 18)
        data.title.length >= 8 -> 15
        data.title.length >= 5 && size.width < 180 -> 17
        else -> 22
    }
    line(R.id.panel_title,title,titleSize,!course && !tasks,
        maxOf(reserve,if (art && size.height < 152) 33 else 0),
        lines = if (course && !tiny && size.height >= 155 && panel != Panel.Next &&
            (factor <= 1.15f || size.height >= 190)) 2 else 1)
    line(R.id.panel_detail,if (!tiny) data.detail else "",small,tasks,reserve)
    line(R.id.panel_time,if (!tiny) data.time else "",small,true)
    line(R.id.panel_note,if (!tiny && !scenic) data.note else "",if (tasks && spacious) 16 else if (tasks) 14 else small,
        !tasks && !course, if (chart && size.height < 150) reserve else 0)
    line(R.id.panel_tail,if (!tiny && (tasks || size.height >= 136)) data.tail else "",small,true)
    return view
}
