package cn.nynu.campusdemo.common

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities

/** Network hints only. AccountSync additionally checks connectivity before choosing a route. */
internal object CampusNet {
    private const val CAMPUS_PREFIX = "211.84."

    class State(
        @JvmField val vpn: Boolean = false,
        @JvmField val campusDns: Boolean = false,
        @JvmField val campusAddress: Boolean = false,
        @JvmField val detail: String = ""
    ) {
        @JvmField val campus = !vpn && (campusDns || campusAddress)
        override fun toString() = detail
    }

    @JvmStatic fun inspect(context: Context): State {
        var vpn = false
        return try {
            val manager = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
            val active = manager?.activeNetwork ?: return State(detail = "no-network")
            val caps = manager.getNetworkCapabilities(active)
            val links = manager.getLinkProperties(active)
            vpn = isVpn(caps?.hasTransport(NetworkCapabilities.TRANSPORT_VPN),
                caps?.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN))
            classify(vpn, links?.dnsServers.orEmpty().mapNotNull { it?.hostAddress },
                links?.linkAddresses.orEmpty().mapNotNull { it.address.hostAddress })
        } catch (error: Exception) {
            State(vpn = vpn, detail = "inspect-failed:" + error.message)
        }
    }

    // Preserve the previous behavior if Android did not supply capabilities.
    fun isVpn(transport: Boolean?, notVpn: Boolean?) = transport == true || notVpn == false

    fun classify(vpn: Boolean, dns: List<String>, addresses: List<String>): State {
        val campusDns = dns.any { it.startsWith(CAMPUS_PREFIX) }
        val campusAddress = addresses.any { it.startsWith(CAMPUS_PREFIX) }
        return State(vpn, campusDns, campusAddress,
            "vpn=$vpn campusDns=$campusDns campusAddr=$campusAddress dns=$dns")
    }
}
