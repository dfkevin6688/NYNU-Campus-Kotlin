package cn.nynu.campusdemo.feature.cats

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Test
import cn.nynu.campusdemo.common.CatInstallationBinding

class CatInstallationBindingTest {
    @Test fun oldFormatRemainsExactAndPackageScoped() {
        val first = CatInstallationBinding.derive({ "fake1234" }, { "example.fixture.one" })
        assertEquals("bind-6247cded72ef6df0d834eeebf5c8fee570f0dc2d571d7cd0d1d81061ca0badd2", first)
        val second = CatInstallationBinding.derive({ "fake1234" }, { "example.fixture.two" })
        assertEquals("bind-b0410b5670400dd9aac09a54c82d3aec244f264aa428aef9bde55471f1283603", second)
        assertNotEquals(first, second)
    }

    @Test fun oldReaderDoesNotNormalizeAcceptedRawCharacters() {
        assertEquals("bind-6486f154f6991fa36b3ed03ec23f6e340cb0ab74ba74ac23a719d11af17815f5", CatInstallationBinding.derive({ " 測A " }, { "example.fixture.one" }))
        assertEquals("bind-fedd3f450cd59d12261c6eb3ad6bb7e147d3702ecc642945cb2936f537b757a8", CatInstallationBinding.derive({ "    " }, { "example.fixture.one" }))
    }

    @Test fun absentOrShortIdAndPlatformFailuresStillReturnEmpty() {
        var packageReads = 0
        val pkg = { packageReads++; "example.fixture.one" }
        for (id in listOf(null, "", "abc")) {
            assertEquals("", CatInstallationBinding.derive({ id }, pkg))
        }
        assertEquals("", CatInstallationBinding.derive({ throw SecurityException("fixture") }, pkg))
        assertEquals(0, packageReads)
        assertEquals("", CatInstallationBinding.derive({ "fake1234" }, { throw IllegalStateException("fixture") }))
    }
}
