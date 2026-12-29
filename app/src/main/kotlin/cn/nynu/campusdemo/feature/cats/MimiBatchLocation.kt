package cn.nynu.campusdemo.feature.cats

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.os.Build
import android.os.Bundle
import android.os.CancellationSignal
import android.os.Handler
import android.os.Looper
import java.util.concurrent.Executor

/**
 * One foreground location fix. It does not retain or schedule location after completion.
 *
 * GPS and network providers are asked in parallel and the first usable fix wins: indoors the
 * GPS provider often stays enabled without ever producing a fix, so waiting on it alone made
 * the one-shot request appear broken until the timeout fired.
 */
internal class MimiBatchLocationReader(context: Context) {
    private val app = context.applicationContext
    private val manager = app.getSystemService(Context.LOCATION_SERVICE) as LocationManager
    private val main = Handler(Looper.getMainLooper())
    private val mainExecutor = Executor { command -> main.post(command) }
    private val cancellations = mutableListOf<CancellationSignal>()
    private val listeners = mutableListOf<LocationListener>()
    private var waitingProviders = 0
    private var completion: ((Location?) -> Unit)? = null
    private var timeout: Runnable? = null

    fun isLocationEnabled(): Boolean = runCatching {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) manager.isLocationEnabled
        else manager.isProviderEnabled(LocationManager.GPS_PROVIDER) ||
            manager.isProviderEnabled(LocationManager.NETWORK_PROVIDER)
    }.getOrDefault(true)

    fun request(onResult: (Location?) -> Unit) {
        cancel()
        if (app.checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) != PackageManager.PERMISSION_GRANTED) {
            onResult(null)
            return
        }
        if (!isLocationEnabled()) {
            onResult(null)
            return
        }
        val providers = listOf(LocationManager.NETWORK_PROVIDER, LocationManager.GPS_PROVIDER)
            .filter { candidate -> runCatching { manager.isProviderEnabled(candidate) }.getOrDefault(false) }
        if (providers.isEmpty()) {
            onResult(null)
            return
        }
        completion = onResult
        waitingProviders = providers.size
        timeout = Runnable { complete(null) }.also { main.postDelayed(it, LOCATION_TIMEOUT_MS) }
        for (provider in providers) {
            try {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                    val signal = CancellationSignal()
                    cancellations.add(signal)
                    manager.getCurrentLocation(provider, signal, mainExecutor) { location ->
                        providerResult(location)
                    }
                } else {
                    requestLegacySingleFix(provider)
                }
            } catch (_: SecurityException) {
                providerFinished()
            } catch (_: IllegalArgumentException) {
                providerFinished()
            }
        }
        if (completion != null && waitingProviders <= 0) complete(null)
    }

    fun cancel() {
        completion = null
        waitingProviders = 0
        timeout?.let(main::removeCallbacks)
        timeout = null
        cancellations.forEach { signal -> runCatching { signal.cancel() } }
        cancellations.clear()
        listeners.forEach { listener -> runCatching { manager.removeUpdates(listener) } }
        listeners.clear()
    }

    private fun providerResult(location: Location?) {
        if (location != null) complete(location) else providerFinished()
    }

    private fun providerFinished() {
        if (completion == null) return
        waitingProviders--
        if (waitingProviders <= 0) complete(null)
    }

    @Suppress("DEPRECATION")
    private fun requestLegacySingleFix(provider: String) {
        if (app.checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) != PackageManager.PERMISSION_GRANTED) {
            providerFinished()
            return
        }
        val listener = object : LocationListener {
            override fun onLocationChanged(location: Location) = providerResult(location)
            override fun onProviderEnabled(provider: String) = Unit
            override fun onProviderDisabled(provider: String) = providerFinished()
            override fun onStatusChanged(provider: String?, status: Int, extras: Bundle?) = Unit
        }
        listeners.add(listener)
        manager.requestSingleUpdate(provider, listener, Looper.getMainLooper())
    }

    private fun complete(location: Location?) {
        val callback = completion ?: return
        completion = null
        waitingProviders = 0
        timeout?.let(main::removeCallbacks)
        timeout = null
        cancellations.forEach { signal -> runCatching { signal.cancel() } }
        cancellations.clear()
        listeners.forEach { listener -> runCatching { manager.removeUpdates(listener) } }
        listeners.clear()
        callback(location.takeIf { hasFineLocationPermission() })
    }

    private fun hasFineLocationPermission(): Boolean =
        app.checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED

    private companion object {
        const val LOCATION_TIMEOUT_MS = 15_000L
    }
}
