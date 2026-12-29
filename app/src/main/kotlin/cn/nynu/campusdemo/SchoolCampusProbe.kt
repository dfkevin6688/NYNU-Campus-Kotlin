package cn.nynu.campusdemo

import android.content.Context
import android.net.ConnectivityManager
import android.net.LinkProperties
import android.net.Network
import android.net.NetworkCapabilities
import android.os.SystemClock
import java.io.IOException
import java.net.CookieHandler
import java.util.concurrent.atomic.AtomicBoolean
import cn.nynu.campusdemo.core.network.Http

/** Existing physical-network hints and bounded anonymous reachability; does not authenticate. */
internal class SchoolCampusProbe(private val campusRoot: String) {
    @Volatile private var observation: SchoolLoginPolicy.Probe? = null
    private val probing = AtomicBoolean()

    fun route(context: Context, now: Long, waitExpired: Boolean): SchoolLoginPolicy.Route =
        SchoolLoginPolicy.initialRoute(networkHint(context), observation, now, waitExpired)

    private fun placement(manager: ConnectivityManager, network: Network,
                          caps: NetworkCapabilities?): SchoolLoginPolicy.Placement {
        if (caps == null ||
            !caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN) ||
            caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN) ||
            !(caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) ||
                caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) ||
                caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR))) return SchoolLoginPolicy.Placement.UNKNOWN
        val link: LinkProperties = manager.getLinkProperties(network) ?: return SchoolLoginPolicy.Placement.UNKNOWN
        val validated = caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
        val campusAddress = link.linkAddresses.any { it.address.hostAddress?.startsWith("211.84.") == true }
        val campusDns = link.dnsServers.any { it.hostAddress?.startsWith("211.84.") == true }
        return SchoolLoginPolicy.physicalPlacement(true, validated, campusAddress, campusDns)
    }

    @Suppress("DEPRECATION")
    private fun networkHint(context: Context): SchoolLoginPolicy.NetworkHint {
        try {
            val manager = context.getSystemService(ConnectivityManager::class.java)
            val active = manager?.activeNetwork
            if (manager != null && active != null) {
                val caps = manager.getNetworkCapabilities(active)
                if (caps != null) {
                    val systemRoute = active.networkHandle
                    if (!caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN) &&
                        caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN)) {
                        return SchoolLoginPolicy.NetworkHint(systemRoute, systemRoute, placement(manager, active, caps))
                    }
                    // TUN is not location evidence. Inspect independent physical metadata without binding to it.
                    var outside: Network? = null
                    for (link in manager.allNetworks) {
                        val location = placement(manager, link, manager.getNetworkCapabilities(link))
                        if (location == SchoolLoginPolicy.Placement.CAMPUS)
                            return SchoolLoginPolicy.NetworkHint(systemRoute, link.networkHandle, location)
                        if (location == SchoolLoginPolicy.Placement.OFF_CAMPUS && outside == null) outside = link
                    }
                    if (outside != null) return SchoolLoginPolicy.NetworkHint(
                        systemRoute, outside.networkHandle, SchoolLoginPolicy.Placement.OFF_CAMPUS
                    )
                }
            }
        } catch (_: RuntimeException) { }
        return SchoolLoginPolicy.NetworkHint(0L, 0L, SchoolLoginPolicy.Placement.UNKNOWN)
    }

    fun warm(context: Context) {
        val app = context.applicationContext
        val network = networkHint(app)
        val cached = observation
        if (!network.canProbe() ||
            (cached != null && cached.freshFor(network, SystemClock.elapsedRealtime())) ||
            !probing.compareAndSet(false, true)) return
        Thread(Runnable {
            try {
                if (!network.overlaps(networkHint(app))) return@Runnable
                val reachable = anonymous()
                if (network.overlaps(networkHint(app)))
                    observation = SchoolLoginPolicy.Probe(network, SystemClock.elapsedRealtime(), reachable)
            } catch (_: Exception) {
                // A transient failure does not overwrite an earlier observation.
            } finally {
                probing.set(false)
            }
        }, "nynu-campus-probe").start()
    }

    @Throws(IOException::class)
    fun anonymous(): Boolean {
        if (CookieHandler.getDefault() != null) return false
        val connection = Http.openPlain("GET", campusRoot, 1_200, 1_200, null)
        return try {
            SchoolLoginPolicy.probeAccepted(connection.responseCode)
        } finally {
            connection.disconnect()
        }
    }
}
