package cn.nynu.campusdemo.feature.library

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue

/**
 * 宿主侧 [LibraryPersonalAdapterTest] 使用的状态机结果断言辅助。
 *
 * 库内测试夹具 `LibraryPersonalTestSupport.kt` 已随 `:feature:library` 迁到模块 `src/test`，Gradle 测试源集
 * 不跨模块共享，故在 app 测试源集保留同包同实现的 `applied` / `rejected` 两个函数；断言语义与库内版本一致。
 */
internal fun applied(result: LibraryPersonalResult): LibraryPersonalState {
    assertTrue("expected Applied but got $result", result is LibraryPersonalResult.Applied)
    return result.state
}

internal fun rejected(
    result: LibraryPersonalResult,
    reason: LibraryPersonalRejection,
): LibraryPersonalResult.Rejected {
    assertTrue("expected Rejected($reason) but got $result", result is LibraryPersonalResult.Rejected)
    val rejected = result as LibraryPersonalResult.Rejected
    assertEquals(reason, rejected.reason)
    return rejected
}
