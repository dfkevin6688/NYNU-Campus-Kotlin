package cn.nynu.campusdemo.feature.home

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.text.TextAutoSize
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import org.json.JSONObject
import cn.nynu.campusdemo.Glyph
import cn.nynu.campusdemo.Mark
import cn.nynu.campusdemo.designsystem.WallClimateIllustration
import cn.nynu.campusdemo.designsystem.climateLook

internal data class Climate(
    val power: Boolean = true,
    val mode: String = "cool",
    val temp: Int = 26,
    val fan: String = "auto",
    val swingV: Int = 1,
    val swingH: Int = 0,
    val variant: Int = 1,
    val modelA: Boolean = true,
    val options: Int = 2,
    val displayTemp: Int = 1
) {
    fun json(): String = JSONObject().apply {
        put("power", power)
        put("mode", mode)
        put("temp", temp)
        put("fan", fan)
        put("swingV", swingV)
        put("swingH", swingH)
        put("variant", variant)
        put("modelA", modelA)
        put("options", options)
        put("displayTemp", displayTemp)
        put("repeat", 1)
    }.toString()

    companion object {
        fun restore(raw: String): Climate = try {
            val o = JSONObject(raw)
            val d = Climate()
            Climate(
                power = o.optBoolean("power", d.power),
                mode = o.optString("mode", d.mode).takeIf { it in setOf("auto", "cool", "heat", "fan", "dry") } ?: d.mode,
                temp = o.optInt("temp", d.temp).coerceIn(16, 30),
                fan = o.optString("fan", d.fan).takeIf { it in setOf("auto", "low", "mid", "high") } ?: d.fan,
                swingV = o.optInt("swingV", d.swingV).takeIf { it in setOf(0, 1, 2, 3, 4, 5, 6, 11, 9, 7) } ?: d.swingV,
                swingH = o.optInt("swingH", d.swingH).takeIf { it in 0..6 } ?: d.swingH,
                variant = o.optInt("variant", d.variant).takeIf { it in 0..1 } ?: d.variant,
                modelA = o.optBoolean("modelA", d.modelA),
                options = o.optInt("options", d.options).coerceIn(0, 31),
                displayTemp = o.optInt("displayTemp", d.displayTemp).takeIf { it in 0..2 } ?: d.displayTemp
            )
        } catch (e: Exception) { Climate() }
    }
}

private const val acPower = "M12 2V12M6.2 5.6A8.5 8.5 0 1 0 17.8 5.6"
private const val acCool = "M12 2V22M3.34 7L20.66 17M3.34 17L20.66 7M9 4L12 7L15 4M9 20L12 17L15 20M3.6 10.5L7.6 9.5L6.6 5.5M17.4 18.5L16.4 14.5L20.4 13.5M3.6 13.5L7.6 14.5L6.6 18.5M17.4 5.5L16.4 9.5L20.4 10.5"
private const val acHeat = "M17 12A5 5 0 1 1 7 12A5 5 0 1 1 17 12ZM12 2V4M12 20V22M2 12H4M20 12H22M4.9 4.9L6.3 6.3M17.7 17.7L19.1 19.1M4.9 19.1L6.3 17.7M17.7 6.3L19.1 4.9"
private const val acWind = "M3 8H15A2.5 2.5 0 1 0 12.5 5.5M3 12H20A2.5 2.5 0 1 1 17.5 14.5M3 16H12A2.5 2.5 0 1 1 9.5 18.5"
private const val acAuto = "M20 4V9H15M20 9A8 8 0 0 0 5 7M4 20V15H9M4 15A8 8 0 0 0 19 17"
private const val acScreen = "M3 6H21V18H3ZM7 14H9M13 14H17"
private const val acVertical = "M12 3V21M8 7L12 3L16 7M8 17L12 21L16 17"
private const val acHorizontal = "M3 12H21M7 8L3 12L7 16M17 8L21 12L17 16"
private const val acEco = "M5 19C9 10 14 7 20 5C20 15 16 19 10 19C5 19 5 15 8 11C10 7 15 5 20 5"
private const val acSleep = "M20 15A8 8 0 0 1 9 4A8.5 8.5 0 1 0 20 15Z"
private const val acAux = "M5 17C2 12 8 12 5 7M12 17C9 12 15 12 12 7M19 17C16 12 22 12 19 7"
private const val acChevron = "M9 6L15 12L9 18"
private const val acCheck = "M5 12L10 17L19 7"

private val choices = listOf(
    "cool" to acCool, "heat" to acHeat, "dry" to Glyph.drop, "fan" to acWind, "auto" to acAuto,
)
private val fans = listOf("auto" to "自动", "low" to "低风", "mid" to "中风", "high" to "高风")
private val swingVOpts = listOf(0 to "关闭", 1 to "自动", 2 to "上", 3 to "中上", 4 to "中", 5 to "中下", 6 to "下", 11 to "上摆", 9 to "中摆", 7 to "下摆")
private val swingHOpts = listOf(0 to "关闭", 1 to "自动", 2 to "最左", 3 to "左", 4 to "中", 5 to "右", 6 to "最右")
private val displayOpts = listOf(1 to "设定温度", 2 to "室内温度", 0 to "关闭")
private val modeCn = mapOf("auto" to "自动", "cool" to "制冷", "heat" to "制热", "fan" to "送风", "dry" to "除湿")
private val switches = listOf(
    Triple(1, "强力", Glyph.bolt), Triple(8, "节能", acEco),
    Triple(16, "睡眠", acSleep), Triple(4, "干燥/辅热", acAux),
)

private enum class ClimateChoice(val label: String, val icon: String) {
    Fan("风速", acWind), Display("屏显", acScreen), Vertical("垂直扫风", acVertical), Horizontal("水平扫风", acHorizontal),
}

private fun <T> List<Pair<T, String>>.labelOf(value: T): String = firstOrNull { it.first == value }?.second ?: "—"

@Composable
internal fun ClimatePanel(state: Climate, message: String, edit: ((Climate) -> Climate) -> Unit) {
    val colors = MaterialTheme.colorScheme
    val dark = colors.surface.luminance() < .45f
    var choice by rememberSaveable { mutableStateOf<ClimateChoice?>(null) }

    // 一屏占满、不可上下滑动：各区块按权重填满剩余高度，不再使用整页 scroll。
    Column(
        Modifier.widthIn(max = 580.dp).fillMaxSize().padding(start = 16.dp, end = 16.dp, top = 2.dp, bottom = 8.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        ClimateHero(state, message, dark, edit, Modifier.weight(1.65f))

        ClimateControlCard("运行模式", Modifier.weight(.72f)) {
            Row(Modifier.fillMaxWidth().weight(1f).selectableGroup(),
                horizontalArrangement = Arrangement.spacedBy(3.dp)) {
                choices.forEach { (mode, icon) ->
                    val selected = mode == state.mode
                    val tint = climateLook(mode, true, dark).ink
                    ClimateTile(
                        icon = icon, label = modeCn.getValue(mode),
                        modifier = Modifier.weight(1f).fillMaxHeight().clip(RoundedCornerShape(13.dp))
                            .background(if (selected) tint.copy(alpha = .12f) else Color.Transparent)
                            .selectable(selected = selected, role = Role.Tab,
                                onClick = { edit { it.copy(mode = mode) } }),
                        color = if (selected) tint else colors.onSurfaceVariant,
                    )
                }
            }
        }

        val labels = listOf(fans.labelOf(state.fan), displayOpts.labelOf(state.displayTemp),
            swingVOpts.labelOf(state.swingV), swingHOpts.labelOf(state.swingH))
        ClimateChoice.entries.chunked(2).forEach { row ->
            Row(Modifier.fillMaxWidth().weight(.52f), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                row.forEach { entry ->
                    ClimateSetting(entry, labels[entry.ordinal], Modifier.weight(1f).fillMaxHeight()) { choice = entry }
                }
            }
        }

        ClimateControlCard("更多功能", Modifier.weight(.72f)) {
            Row(Modifier.fillMaxWidth().weight(1f), horizontalArrangement = Arrangement.spacedBy(3.dp)) {
                switches.forEach { (bit, label, icon) ->
                    val on = state.options and bit != 0
                    ClimateTile(
                        icon = icon, label = label,
                        modifier = Modifier.weight(1f).fillMaxHeight().clip(RoundedCornerShape(13.dp))
                            .background(if (on) colors.primaryContainer else Color.Transparent)
                            .toggleable(value = on, role = Role.Switch) { edit { it.copy(options = it.options xor bit) } },
                        color = if (on) colors.primary else colors.onSurfaceVariant,
                    )
                }
            }
        }
    }

    val picker = choice
    val dismiss = { choice = null }
    when (picker) {
        ClimateChoice.Fan -> ClimateValueSheet(picker.label, fans, state.fan, dismiss) { fan -> edit { it.copy(fan = fan) } }
        ClimateChoice.Display -> ClimateValueSheet(picker.label, displayOpts, state.displayTemp, dismiss) { display ->
            edit { it.copy(displayTemp = display, options = if (display == 0) it.options and 2.inv() else it.options or 2) }
        }
        ClimateChoice.Vertical -> ClimateValueSheet(picker.label, swingVOpts, state.swingV, dismiss) { swing ->
            edit { it.copy(swingV = swing) }
        }
        ClimateChoice.Horizontal -> ClimateValueSheet(picker.label, swingHOpts, state.swingH, dismiss) { swing ->
            edit { it.copy(swingH = swing) }
        }
        null -> Unit
    }
}

@Composable
private fun ClimateHero(state: Climate, message: String, dark: Boolean, edit: ((Climate) -> Climate) -> Unit,
                        modifier: Modifier = Modifier) {
    val colors = MaterialTheme.colorScheme
    val look = climateLook(state.mode, state.power, dark)
    val buttonColors = IconButtonDefaults.filledIconButtonColors(containerColor = look.button, contentColor = look.ink)
    val shape = RoundedCornerShape(24.dp)
    Column(
        modifier.fillMaxWidth().clip(shape).background(Brush.verticalGradient(listOf(look.start, look.end)))
            .border(1.dp, look.ink.copy(alpha = .1f), shape).padding(horizontal = 18.dp, vertical = 12.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text("格力空调", color = colors.onSurface, style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold)
                Text(
                    if (state.power) "遥控器设定 · " + modeCn.getValue(state.mode) else "遥控器设定 · 关机",
                    color = look.ink, style = MaterialTheme.typography.bodySmall,
                    modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                )
            }
            val powerAction = if (state.power) "关机" else "开机"
            FilledIconButton(
                onClick = { edit { it.copy(power = !it.power) } }, colors = if (state.power) IconButtonDefaults.filledIconButtonColors(
                    containerColor = look.ink, contentColor = look.start) else buttonColors,
                modifier = Modifier.size(48.dp).semantics { contentDescription = powerAction },
            ) { Mark(acPower, 23.dp) }
        }

        WallClimateIllustration(state.mode, state.power, dark, look.ink,
            Modifier.fillMaxWidth().weight(1f).padding(vertical = 2.dp))
        Row(
            Modifier.fillMaxWidth().padding(top = 2.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            FilledIconButton(
                onClick = { edit { it.copy(temp = (it.temp - 1).coerceAtLeast(16)) } }, colors = buttonColors,
                modifier = Modifier.size(56.dp).semantics { contentDescription = "降低设定温度" },
            ) { Mark("M5 12H19", 24.dp) }
            Column(Modifier.weight(1f), horizontalAlignment = Alignment.CenterHorizontally) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    BasicText(state.temp.toString(), Modifier.weight(1f, fill = false).alignByBaseline(),
                        style = MaterialTheme.typography.displayLarge.copy(
                            color = look.ink, lineHeight = androidx.compose.ui.unit.TextUnit.Unspecified,
                            fontWeight = FontWeight.Bold,
                        ),
                        autoSize = TextAutoSize.StepBased(minFontSize = 22.sp, maxFontSize = 60.sp), maxLines = 1)
                    Text("°C", Modifier.alignByBaseline().padding(start = 3.dp),
                        style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold, color = look.ink)
                }
                Text("设定温度", style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant)
            }
            FilledIconButton(
                onClick = { edit { it.copy(temp = (it.temp + 1).coerceAtMost(30)) } }, colors = buttonColors,
                modifier = Modifier.size(56.dp).semantics { contentDescription = "升高设定温度" },
            ) { Mark("M5 12H19M12 5V19", 24.dp) }
        }
        Text("单向红外 · 仅显示遥控器设定", Modifier.padding(top = 8.dp),
            color = colors.onSurfaceVariant, style = MaterialTheme.typography.bodySmall, textAlign = TextAlign.Center)
        if (message.isNotBlank()) {
            Text(message, Modifier.padding(top = 4.dp).semantics { liveRegion = LiveRegionMode.Polite },
                color = if (message.startsWith("发送失败")) colors.error else colors.onSurfaceVariant,
                style = MaterialTheme.typography.bodySmall, textAlign = TextAlign.Center)
        }
    }
}

@Composable
private fun ClimateControlCard(label: String, modifier: Modifier = Modifier, content: @Composable ColumnScope.() -> Unit) {
    val colors = MaterialTheme.colorScheme
    val shape = RoundedCornerShape(20.dp)
    Column(
        modifier.fillMaxWidth().clip(shape).background(colors.surface).border(1.dp, colors.outlineVariant, shape)
            .padding(horizontal = 12.dp, vertical = 10.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Text(label, Modifier.padding(start = 2.dp).semantics { heading() },
            style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold, color = colors.onSurface)
        content()
    }
}

@Composable
private fun ClimateTile(icon: String, label: String, modifier: Modifier, color: Color) {
    Column(modifier.heightIn(min = 60.dp).padding(horizontal = 1.dp, vertical = 7.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(3.dp, Alignment.CenterVertically)) {
        Mark(icon, 22.dp, color)
        Text(label.replace("/", "/\u200B"), color = color, style = MaterialTheme.typography.labelMedium,
            fontWeight = FontWeight.SemiBold, textAlign = TextAlign.Center)
    }
}

@Composable
private fun ClimateSetting(choice: ClimateChoice, value: String, modifier: Modifier, open: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    val shape = RoundedCornerShape(20.dp)
    Column(
        modifier.heightIn(min = 72.dp).clip(shape).background(colors.surface).border(1.dp, colors.outlineVariant, shape)
            .clickable(role = Role.Button, onClick = open).padding(horizontal = 14.dp, vertical = 10.dp),
        verticalArrangement = Arrangement.spacedBy(5.dp, Alignment.CenterVertically),
    ) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(5.dp)) {
            Mark(choice.icon, 19.dp, colors.primary)
            Text(choice.label, Modifier.weight(1f), color = colors.onSurfaceVariant,
                style = MaterialTheme.typography.bodySmall)
            Mark(acChevron, 14.dp, colors.onSurfaceVariant)
        }
        Text(value, color = colors.onSurface, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold)
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun <T> ClimateValueSheet(
    label: String, items: List<Pair<T, String>>, selected: T, dismiss: () -> Unit, choose: (T) -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    ModalBottomSheet(
        onDismissRequest = dismiss, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        containerColor = colors.surface, contentColor = colors.onSurface,
    ) {
        Text(label, Modifier.padding(start = 20.dp, end = 20.dp, bottom = 12.dp).semantics { heading() },
            style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
        Column(
            Modifier.fillMaxWidth().heightIn(max = 420.dp).selectableGroup()
                .verticalScroll(rememberScrollState()).padding(start = 16.dp, end = 16.dp, bottom = 16.dp),
            verticalArrangement = Arrangement.spacedBy(3.dp),
        ) {
            items.forEach { (value, name) ->
                val checked = value == selected
                Row(
                    Modifier.fillMaxWidth().heightIn(min = 48.dp).clip(RoundedCornerShape(14.dp))
                        .background(if (checked) colors.primaryContainer else Color.Transparent)
                        .selectable(selected = checked, role = Role.RadioButton, onClick = {
                            dismiss()
                            choose(value)
                        }).padding(horizontal = 14.dp, vertical = 9.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Text(name, Modifier.weight(1f), style = MaterialTheme.typography.bodyLarge)
                    if (checked) Mark(acCheck, 20.dp, colors.primary)
                }
            }
        }
    }
}
