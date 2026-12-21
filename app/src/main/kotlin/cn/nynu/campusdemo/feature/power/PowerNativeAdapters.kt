package cn.nynu.campusdemo.feature.power

import cn.nynu.campusdemo.DormArea
import cn.nynu.campusdemo.DormBuilding
import cn.nynu.campusdemo.DormDirectory
import cn.nynu.campusdemo.DormFloor
import cn.nynu.campusdemo.DormGroup
import cn.nynu.campusdemo.MeterCache
import cn.nynu.campusdemo.NativeDormBinding
import cn.nynu.campusdemo.NativeDormPreference
import cn.nynu.campusdemo.PowerLedger
import cn.nynu.campusdemo.StaticDormLevels
import cn.nynu.campusdemo.nativeDormScope
import cn.nynu.campusdemo.powerAmount
import org.json.JSONObject

/**
 * 目录端口 ← 既有资产目录：`DormDirectory`（`power-dorms.json`：校区/楼栋/西11房间）与
 * `StaticDormLevels`（`power-static-floors.json`：3 栋静态楼层）。没有内置楼层/房间的楼栋交由
 * [PowerNativeFlow] 走官方 `rooms` 读，不再回退旧选择器；本适配器不补造任何楼层。
 */
internal class BundledDormDirectory(
    private val directory: DormDirectory,
    private val staticLevels: StaticDormLevels? = null,
) : PowerDormDirectoryPort {
    override val areas: List<DormArea> get() = directory.areas

    override fun buildings(area: DormArea): List<DormBuilding> = directory.buildings(area)

    override fun bundledGroups(building: DormBuilding): List<DormGroup>? = directory.groups(building)

    override fun staticFloors(building: DormBuilding): List<DormFloor>? = staticLevels?.forBuilding(building)
}

/** 绑定端口 ← `NativeDormPreference`；写入门禁（账号/退出代次/页面存活）由宿主构造 preference 时保留。 */
internal class PowerNativeBindingStore(
    private val preference: NativeDormPreference,
) : PowerBindingStore {
    override fun load(): NativeDormBinding? = preference.load()

    override fun save(binding: NativeDormBinding): Boolean = preference.choose(binding)
}

/** 读数端口 ← `MeterCache`；写入门禁由宿主构造 MeterCache 时保留，读路径不写任何东西。 */
internal class PowerNativeReadingStore(
    private val meters: MeterCache,
) : PowerReadingStore {
    override fun snapshot(binding: NativeDormBinding): MeterCache.Snapshot? = meters.currentSnapshot(binding.raw)

    override fun record(binding: NativeDormBinding, reading: JSONObject): MeterCache.Snapshot? =
        meters.updateSnapshot("record", binding.raw, reading.toString())
}

/** 展示用「校区 · 楼栋 · 房间」标签；字段来自已校验的 [NativeDormBinding]，不参与授权判断。 */
internal fun NativeDormBinding.displayLabel(): String = runCatching {
    val room = JSONObject(raw)
    listOf("areaName", "buildName", "roomName").mapNotNull { field ->
        (room.opt(field) as? String)?.trim()?.takeIf { it.isNotEmpty() && it.length <= 160 && it.none(Char::isISOControl) }
    }.joinToString(" · ")
}.getOrDefault("")

/**
 * 首页电量摘要的键/值：沿用旧 `ServiceActivity.publishNativePower` 的
 * `nativeDormScope(owner, epoch) + ".summary"` 键、`powerAmount` 两位小数格式与「选房后尚无读数先清空」
 * 语义（`roomSelected=true` 且无读数时写空串；未选房/无合法 owner-epoch 时不写）。
 * 写入门禁与页面代次仍由宿主负责。
 */
internal fun powerHomeSummary(
    owner: String,
    epoch: String,
    roomSelected: Boolean,
    ledger: PowerLedger?,
): Pair<String, String>? {
    if (!roomSelected) return null
    val key = nativeDormScope(owner, epoch)?.plus(".summary") ?: return null
    return key to (ledger?.last?.let { powerAmount(it.power) } ?: "")
}
