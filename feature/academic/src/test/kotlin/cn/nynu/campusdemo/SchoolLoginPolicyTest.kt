package cn.nynu.campusdemo

import cn.nynu.campusdemo.SchoolLoginPolicy.NetworkHint
import cn.nynu.campusdemo.SchoolLoginPolicy.Probe
import cn.nynu.campusdemo.SchoolLoginPolicy.Placement
import cn.nynu.campusdemo.SchoolLoginPolicy.Route
import org.junit.Assert.*
import org.junit.Test

class SchoolLoginPolicyTest {
    private val campus = NetworkHint(1, 1, Placement.CAMPUS)
    private val outside = NetworkHint(2, 2, Placement.OFF_CAMPUS)
    private val campusTun = NetworkHint(3, 1, Placement.CAMPUS)
    private val outsideTun = NetworkHint(4, 2, Placement.OFF_CAMPUS)
    private val unknown = NetworkHint(5, 0, Placement.UNKNOWN)

    @Test fun physicalEvidenceIsIndependentOfTunneledTransport() {
        assertEquals(Placement.CAMPUS, SchoolLoginPolicy.physicalPlacement(true, true, false, true))
        assertEquals(Placement.CAMPUS, SchoolLoginPolicy.physicalPlacement(true, false, true, false))
        assertEquals(Placement.OFF_CAMPUS, SchoolLoginPolicy.physicalPlacement(true, true, false, false))
        assertEquals(Placement.UNKNOWN, SchoolLoginPolicy.physicalPlacement(true, false, false, true))
        assertEquals(Placement.UNKNOWN, SchoolLoginPolicy.physicalPlacement(false, true, true, true))
    }

    @Test fun physicalCampusWithAndWithoutTunSelectsTheSameCampusEntry() {
        for (hint in listOf(campus, campusTun)) {
            assertTrue(hint.canProbe())
            assertEquals(Route.CAMPUS, SchoolLoginPolicy.initialRoute(hint, Probe(hint, 1, true), 2, false))
        }
    }

    @Test fun knownOffCampusWithAndWithoutTunSelectsTheSameSchoolPortal() {
        for (hint in listOf(outside, outsideTun)) {
            assertFalse(hint.canProbe())
            assertEquals(Route.PORTAL, SchoolLoginPolicy.initialRoute(hint, Probe(campus, 1, true), 2, false))
        }
    }

    @Test fun confirmedCampusNeverFailsOverToTheSchoolPortal() {
        for (hint in listOf(campus, campusTun)) {
            assertEquals(Route.WAIT, SchoolLoginPolicy.initialRoute(hint, null, 10, false))
            assertEquals(Route.WAIT, SchoolLoginPolicy.initialRoute(hint, Probe(hint, 10, false), 10_010, false))
            assertEquals(Route.CAMPUS_UNAVAILABLE, SchoolLoginPolicy.initialRoute(hint, Probe(hint, 1, false), 5_000, false))
            assertEquals(Route.CAMPUS_UNAVAILABLE, SchoolLoginPolicy.initialRoute(hint, null, 1_510, true))
        }
    }

    @Test fun unknownPhysicalNetworkDoesNotGuessAnAuthenticationEntry() {
        assertEquals(Route.UNKNOWN, SchoolLoginPolicy.initialRoute(unknown, Probe(campus, 1, true), 2, false))
        assertEquals(Route.UNKNOWN, SchoolLoginPolicy.initialRoute(unknown, null, 5_000, true))
    }

    @Test fun aRecentPositiveCanOutlastATransientProbeButNotADifferentSystemOrPhysicalRoute() {
        val cached = Probe(campus, 120_000, true)
        assertEquals(Route.WAIT, SchoolLoginPolicy.initialRoute(campus, cached, 180_001, false))
        assertEquals(Route.CAMPUS, SchoolLoginPolicy.initialRoute(campus, cached, 180_001, true))
        assertEquals(Route.CAMPUS_UNAVAILABLE, SchoolLoginPolicy.initialRoute(campus, cached, 300_001, true))
        assertEquals(Route.CAMPUS_UNAVAILABLE, SchoolLoginPolicy.initialRoute(campusTun, cached, 180_001, true))
        assertEquals(Route.CAMPUS_UNAVAILABLE, SchoolLoginPolicy.initialRoute(NetworkHint(1, 6, Placement.CAMPUS), cached, 180_001, true))
        assertEquals(Route.WAIT, SchoolLoginPolicy.initialRoute(campus, cached, 10, false))
    }

    @Test fun reachabilityCannotTreatDeniedOrBrokenHttpAsEvidence() {
        assertTrue(SchoolLoginPolicy.probeAccepted(200))
        assertTrue(SchoolLoginPolicy.probeAccepted(302))
        for (status in listOf(-1, 0, 400, 401, 403, 404, 500)) {
            assertFalse(SchoolLoginPolicy.probeAccepted(status))
        }
    }

    @Test fun entryRetryRequiresTheExistingExactUntriedPreAuthGet() {
        assertTrue(SchoolLoginPolicy.mayRetryEntry("GET", true, true, true))
        assertFalse(SchoolLoginPolicy.mayRetryEntry("POST", true, true, true))
        assertFalse(SchoolLoginPolicy.mayRetryEntry(null, true, true, true))
        assertFalse(SchoolLoginPolicy.mayRetryEntry("GET", false, true, true))
        assertFalse(SchoolLoginPolicy.mayRetryEntry("GET", true, false, true))
        assertFalse(SchoolLoginPolicy.mayRetryEntry("GET", true, true, false))
    }

    @Test fun officialNoticeRequiresTheFixedPortalBeforeAuthAndOnlyOnce() {
        assertTrue(SchoolLoginPolicy.mayReadCampusNotice(true, true, false))
        assertFalse(SchoolLoginPolicy.mayReadCampusNotice(false, true, false))
        assertFalse(SchoolLoginPolicy.mayReadCampusNotice(true, false, false))
        assertFalse(SchoolLoginPolicy.mayReadCampusNotice(true, true, true))
    }

    @Test fun onlyCurrentSameDocumentCasPost401IsAnAuthenticationDenial() {
        assertTrue(SchoolLoginPolicy.casSubmissionDenied(401, true, "POST", true, 22, 22))
        assertTrue(SchoolLoginPolicy.casSubmissionDenied(401, true, "POST", true, 22, 23))
        assertFalse(SchoolLoginPolicy.casSubmissionDenied(401, true, "POST", true, 22, 21))
        assertFalse(SchoolLoginPolicy.casSubmissionDenied(401, true, "POST", true, 22, 24))
        assertFalse(SchoolLoginPolicy.casSubmissionDenied(401, false, "POST", true, 22, 23))
        assertFalse(SchoolLoginPolicy.casSubmissionDenied(401, true, "GET", true, 22, 23))
        assertFalse(SchoolLoginPolicy.casSubmissionDenied(401, true, "POST", false, 22, 23))
        assertFalse(SchoolLoginPolicy.casSubmissionDenied(403, true, "POST", true, 22, 23))
        assertFalse(SchoolLoginPolicy.casSubmissionDenied(200, true, "POST", true, 22, 23))
    }
}
