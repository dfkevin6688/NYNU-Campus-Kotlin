package cn.nynu.campusdemo

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import cn.nynu.campusdemo.feature.academic.FitnessItem
import cn.nynu.campusdemo.feature.academic.FitnessResult
import cn.nynu.campusdemo.feature.academic.decodeFitnessCache
import cn.nynu.campusdemo.feature.academic.encodeFitnessCache

class FitnessGradesCacheTest {
    private val scores = FitnessResult.Scores(
        total = "64.8",
        grade = "及格",
        incomplete = false,
        items = listOf(
            FitnessItem("身高体重（BMI）", "171.5 / 67.7", "正常", "171.5/67.7"),
            FitnessItem("引体向上／仰卧起坐", null, null, null),
            FitnessItem("50 米跑", "0", "及格", null),
        ),
    )

    @Test fun roundTripKeepsScoresEmptyAndPerYearValues() {
        val source = mapOf(2025 to FitnessResult.Empty, 2026 to scores)
        assertEquals(source, decodeFitnessCache(encodeFitnessCache(source)))
    }

    @Test fun incompleteScoresKeepNullTotalAndGrade() {
        val incomplete = FitnessResult.Scores(
            total = null, grade = null, incomplete = true,
            items = listOf(FitnessItem("50 米跑", "0", "及格", null)),
        )
        val decoded = decodeFitnessCache(encodeFitnessCache(mapOf(2026 to incomplete)))
        assertEquals(mapOf(2026 to incomplete), decoded)
        assertTrue((decoded.getValue(2026) as FitnessResult.Scores).incomplete)
    }

    @Test fun failuresAndOutOfRangeYearsAreNeverPersisted() {
        val payload = encodeFitnessCache(mapOf(
            1999 to scores,
            2101 to scores,
            2026 to scores,
            2024 to FitnessResult.Failure.Login,
            2023 to FitnessResult.Failure.Network,
        ))
        assertEquals(mapOf(2026 to scores), decodeFitnessCache(payload))
    }

    @Test fun versionOneCacheIsIgnoredSoPreFixScoresAreRefetched() {
        val stale = """{"version":1,"years":{"2026":{"kind":"scores","total":"64.8","grade":"及格","incomplete":false,"items":[]}}}"""
        assertEquals(emptyMap<Int, FitnessResult>(), decodeFitnessCache(stale))
    }

    @Test fun encodingIsStableForSameContent() {
        val first = encodeFitnessCache(mapOf(2026 to scores, 2025 to FitnessResult.Empty))
        val second = encodeFitnessCache(mapOf(2025 to FitnessResult.Empty, 2026 to scores))
        assertEquals(first, second)
    }

    @Test fun malformedOrUnknownPayloadsDecodeToEmptyWithoutThrowing() {
        for (payload in listOf(
            "", "null", "[]", "{}", "{\"version\":99,\"years\":{}}",
            "{\"version\":1,\"years\":\"bad\"}",
            "{\"version\":1,\"years\":{\"x\":{},\"1999\":{\"kind\":\"empty\"}}}",
            "not json at all",
        )) {
            assertEquals(emptyMap<Int, FitnessResult>(), decodeFitnessCache(payload))
        }
        // A score entry whose rows are all unusable degrades to an explicit empty result.
        assertEquals(
            mapOf(2026 to FitnessResult.Empty),
            decodeFitnessCache("{\"version\":2,\"years\":{\"2026\":{\"kind\":\"scores\",\"items\":[{\"score\":\"1\"}]}}}"),
        )
    }

    @Test fun scoreEntriesWithoutUsableValuesFallBackToEmpty() {
        val longText = "x".repeat(200)
        val payload = """{"version":2,"years":{"2026":{"kind":"scores","items":[]},"2025":{"kind":"scores","total":"$longText"}}}"""
        assertEquals(
            mapOf(2026 to FitnessResult.Empty, 2025 to FitnessResult.Empty),
            decodeFitnessCache(payload),
        )
    }
}
