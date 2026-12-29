package cn.nynu.campusdemo

import org.junit.Assert.*
import org.junit.Test
import cn.nynu.campusdemo.common.CampusNet

class CampusNetTest {
    private val campus = listOf("211.84.0.1")
    private val other = listOf("211.840.0.1", "2001:db8::42", "192.0.2.10")

    @Test fun vpnTransportOrMissingNotVpnCapabilityOverridesCampusHints() {
        assertTrue(CampusNet.isVpn(true, true))
        assertTrue(CampusNet.isVpn(false, false))
        assertFalse(CampusNet.isVpn(false, true))
        assertFalse(CampusNet.isVpn(null, null))
        val tunneled = CampusNet.classify(true, campus, campus)
        assertTrue(tunneled.campusDns && tunneled.campusAddress)
        assertFalse(tunneled.campus)
    }

    @Test fun dnsAndAddressAreIndependentHintsOnDirectNetworks() {
        val dnsOnly = CampusNet.classify(false, other + campus, other)
        assertTrue(dnsOnly.campus && dnsOnly.campusDns && !dnsOnly.campusAddress)
        val addrOnly = CampusNet.classify(false, other, campus)
        assertTrue(addrOnly.campus && !addrOnly.campusDns && addrOnly.campusAddress)
        assertEquals("vpn=false campusDns=false campusAddr=true dns=$other", addrOnly.toString())
        assertFalse(CampusNet.classify(false, other, other).campus)
        assertFalse(CampusNet.classify(false, emptyList(), emptyList()).campus)
    }
}
