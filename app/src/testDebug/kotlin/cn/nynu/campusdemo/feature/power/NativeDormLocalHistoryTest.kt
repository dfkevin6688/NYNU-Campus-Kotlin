package cn.nynu.campusdemo.feature.power

import org.junit.Assert.*
import org.junit.Test
import cn.nynu.campusdemo.feature.power.MeterCache
import cn.nynu.campusdemo.feature.power.NativeDormBinding
import cn.nynu.campusdemo.feature.power.PowerLedger
import cn.nynu.campusdemo.feature.power.PowerPoint
import cn.nynu.campusdemo.feature.power.prepareNativeDormLocalHistory

class NativeDormLocalHistoryTest {
    private val a = """{"areaId":"1","areaName":"示例区","buildId":"2","buildName":"示例楼","roomId":"3","roomName":"示例房","compCode":"x","savedAt":200}"""
    private val other = a.replace("\"roomId\":\"3\"","\"roomId\":\"4\"")
    private val history = PowerLedger(PowerPoint(300L,25.5),listOf(PowerPoint(220L,29.0),PowerPoint(300L,25.5))).json()
    private val owner = "student-fixture"

    @Test fun consumesExactOriginalLocalMeterSlotWithoutWriteOrChangingActions() {
        val reads=mutableListOf<String>(); var writes=0
        val meter=MeterCache("scope-a",{ key -> reads.add(key);history }) { _,_ -> writes++;false }
        val chosen=NativeDormBinding.from(a)!!
        val rendered=prepareNativeDormLocalHistory(owner,"scope-a",5,{true},{chosen},meter)!!
        assertEquals(listOf("meter.scope-a.1:2:3"),reads)
        assertEquals(0,writes)
        val overview=rendered.overview()
        assertEquals(25.5,overview.display.ledger!!.last!!.power,0.0)
        assertEquals(2,overview.display.ledger!!.points.size)
        assertEquals("示例区 · 示例楼 · 示例房",overview.display.room)
        assertTrue(overview.historyReady)
        assertFalse(overview.actionsReady)
    }

    @Test fun rejectsUnknownOwnerUnboundAndLogoutBeforeReadingAnyMeter() {
        var prefs=0; var reads=0
        val meter=MeterCache("scope-a",{ reads++;history }) { _,_ -> error("Never persist from cold history") }
        val chosen=NativeDormBinding.from(a)!!
        assertNull(prepareNativeDormLocalHistory("","scope-a",5,{true},{prefs++;chosen},meter))
        assertNull(prepareNativeDormLocalHistory(owner,"scope-a",5,{false},{prefs++;chosen},meter))
        assertEquals(0,prefs)
        assertNull(prepareNativeDormLocalHistory(owner,"scope-a",5,{true},{null},meter))
        assertEquals(0,reads)
    }

    @Test fun presentationFenceRejectsDifferentRoomOwnerEpochAndChangedEncodedSnapshot() {
        val meter=MeterCache("scope-a",{ history }) { _,_ -> false }
        val chosen=NativeDormBinding.from(a)!!
        val replacement=NativeDormBinding.from(other)!!
        val rendered=prepareNativeDormLocalHistory(owner,"scope-a",5,{true},{chosen},meter)!!
        assertTrue(rendered.matches(owner,"scope-a",5,chosen.raw,history))
        assertFalse(rendered.matches(owner,"scope-a",5,replacement.raw,history))
        assertFalse(rendered.matches("student-other","scope-a",5,chosen.raw,history))
        assertFalse(rendered.matches(owner,"scope-b",5,chosen.raw,history))
        assertFalse(rendered.matches(owner,"scope-a",6,chosen.raw,history))
        assertFalse(rendered.matches(owner,"scope-a",5,chosen.raw,null))
        assertFalse(rendered.matches(owner,"scope-a",5,chosen.raw,history+" "))
    }

    @Test fun rebindDuringRestoreAndMissingReadingCannotPublishHistory() {
        val chosen=NativeDormBinding.from(a)!!
        val replacement=NativeDormBinding.from(other)!!
        var selected=chosen
        val rebind=MeterCache("scope-a",{ selected=replacement;history }) { _,_ -> false }
        assertNull(prepareNativeDormLocalHistory(owner,"scope-a",5,{true},{selected},rebind))
        val absent=MeterCache("scope-a",{ null }) { _,_ -> false }
        assertNull(prepareNativeDormLocalHistory(owner,"scope-a",5,{true},{chosen},absent))
    }
}
