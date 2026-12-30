package cn.nynu.campusdemo.feature.learning

import cn.nynu.campusdemo.HomeworkRequestOptions
import java.time.LocalDate
import java.util.function.UnaryOperator
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * P6-11 宿主测试：登录 catalog scope 的解码由 native-shared 的 `HomeworkRequestOptions` 完成，
 * 留在宿主执行；纯展示/入口/缓存映射规则已随 `:feature:learning` 的 LearningAccountUiModelTest。
 * 方法名与断言保持迁移前原样。
 */
class LearningAccountLoginOptionsHostTest {
    @Test
    fun loginOptionsSelectCatalogOnlyReadForAccountPage() {
        val raw = learningAccountLoginOptions(LocalDate.of(2026, 9, 7))
        val parsed = HomeworkRequestOptions.parse(raw, UnaryOperator { it })
        assertTrue("登录页只取课程目录/确认登录，不读作业", parsed.catalog)
        assertFalse(parsed.full)
        assertNull(parsed.selected)
        assertEquals(LocalDate.of(2026, 9, 7), parsed.scope?.start)
        assertTrue(parsed.scope!!.names.isEmpty())
    }
}
