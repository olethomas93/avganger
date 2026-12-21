package no.avgangswidget

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.os.Build
import android.os.CancellationSignal
import android.os.Looper
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.coroutines.resume

/**
 * Henter posisjon med Androids egen LocationManager, uten Google Play-tjenester.
 * Appen har bare tillatelse «mens appen er i bruk». Fersk posisjon hentes derfor fra en aktivitet,
 * når brukeren trykker ↻ eller åpner oppsettet. Bakgrunnsoppdateringer bruker siste kjente posisjon.
 */
object LocationHelper {
    val PERMISSIONS = arrayOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION)

    fun hasPermission(ctx: Context) = PERMISSIONS.any {
        ctx.checkSelfPermission(it) == PackageManager.PERMISSION_GRANTED
    }

    private fun manager(ctx: Context) = ctx.getSystemService(LocationManager::class.java)

    /** Nyeste posisjon systemet allerede kjenner (kan være null eller gammel). */
    @SuppressLint("MissingPermission")
    fun lastKnown(ctx: Context): Location? {
        if (!hasPermission(ctx)) return null
        return try {
            val lm = manager(ctx)
            lm.getProviders(true).mapNotNull { lm.getLastKnownLocation(it) }.maxByOrNull { it.time }
        } catch (e: SecurityException) {
            null
        }
    }

    /** Ny posisjon (maks [timeoutMs]); faller tilbake på siste kjente. */
    @SuppressLint("MissingPermission")
    suspend fun current(ctx: Context, timeoutMs: Long = 12_000): Location? {
        if (!hasPermission(ctx)) return null
        val lm = manager(ctx)
        val provider = when {
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && lm.hasProvider(LocationManager.FUSED_PROVIDER) &&
                lm.isProviderEnabled(LocationManager.FUSED_PROVIDER) -> LocationManager.FUSED_PROVIDER
            lm.isProviderEnabled(LocationManager.NETWORK_PROVIDER) -> LocationManager.NETWORK_PROVIDER
            lm.isProviderEnabled(LocationManager.GPS_PROVIDER) -> LocationManager.GPS_PROVIDER
            else -> return lastKnown(ctx)
        }
        val fresh = withTimeoutOrNull(timeoutMs) {
            suspendCancellableCoroutine<Location?> { cont ->
                try {
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                        val signal = CancellationSignal()
                        cont.invokeOnCancellation { signal.cancel() }
                        lm.getCurrentLocation(provider, signal, ctx.mainExecutor) { cont.resume(it) }
                    } else {
                        val listener = object : LocationListener {
                            override fun onLocationChanged(location: Location) {
                                if (cont.isActive) cont.resume(location)
                            }
                        }
                        cont.invokeOnCancellation { lm.removeUpdates(listener) }
                        @Suppress("DEPRECATION")
                        lm.requestSingleUpdate(provider, listener, Looper.getMainLooper())
                    }
                } catch (e: SecurityException) {
                    cont.resume(null)
                }
            }
        }
        return fresh ?: lastKnown(ctx)
    }

    /** Lagrer posisjonen hvis den er nyere enn den lagrede. */
    fun remember(ctx: Context, loc: Location?) {
        if (loc == null) return
        val saved = Store.loadPosition(ctx)
        if (saved == null || loc.time > saved.time) Store.savePosition(ctx, loc.latitude, loc.longitude, loc.time)
    }
}
