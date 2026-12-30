package cn.nynu.campusdemo.feature.laundry

import org.junit.Assert.assertEquals
import org.junit.Test

class LaundrySunshineTest {
    @Test fun queueTimeAndMissingDataAreNotCountdowns() {
        listOf("预计等 2 分钟", "状态待确认", "剩余 0 分钟", "暂无可查设备").forEach {
            assertEquals(WasherScene.Unknown, washerScene(it))
        }
        assertEquals(WasherScene.Free, washerScene("空闲"))
        assertEquals(WasherScene.Busy, washerScene("占用"))
        assertEquals(WasherScene.Busy, washerScene("剩余 23 分钟"))
        assertEquals(WasherScene.Soon, washerScene("剩余 5 分钟"))
        assertEquals(WasherScene.Offline, washerScene("离线"))
        assertEquals(WasherScene.Fault, washerScene("故障"))
        assertEquals(WasherScene.Busy, washerScene("所在洗衣房 · 占用"))
        assertEquals(WasherScene.Free, washerScene("所在洗衣房 · 空闲"))
        assertEquals(WasherScene.Busy, washerScene("空闲 0 占用 1"))
        assertEquals(WasherScene.Free, washerScene("空闲 1 占用 1"))
    }
}
