package no.avgangswidget

import android.appwidget.AppWidgetManager
import android.content.Context
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.withContext
import java.util.concurrent.TimeUnit

/** Henter ferske avganger fra Entur og tegner widgetene på nytt. */
class RefreshWorker(ctx: Context, params: WorkerParameters) : CoroutineWorker(ctx, params) {

    override suspend fun doWork(): Result {
        val ids = inputData.getIntArray(KEY_IDS) ?: WidgetRenderer.allIds(applicationContext)
        refresh(applicationContext, ids)
        return Result.success()
    }

    companion object {
        private const val KEY_IDS = "ids"

        /**
         * Henter og tegner widgetene direkte (brukes også utenfor WorkManager, f.eks. når brukeren trykker ↻,
         * så oppdateringen ikke venter i Androids bakgrunnskø).
         */
        suspend fun refresh(ctx: Context, ids: IntArray) {
            val mgr = AppWidgetManager.getInstance(ctx)
            for (id in ids) {
                val cfg = Store.loadConfig(ctx, id)
                if (cfg == null) { WidgetRenderer.render(ctx, mgr, id); continue }
                try {
                    if (cfg.isHome) {
                        val trips = withContext(Dispatchers.IO) {
                            LocationHelper.remember(ctx, LocationHelper.lastKnown(ctx))
                            val pos = Store.loadPosition(ctx)
                                ?: throw IllegalStateException(ctx.getString(R.string.no_position))
                            val home = cfg.home ?: throw IllegalStateException(ctx.getString(R.string.no_home))
                            EnturApi.tripsHome(pos.lat, pos.lon, home, cfg.count)
                        }
                        Store.saveTrips(ctx, id, trips, System.currentTimeMillis())
                        continue
                    }
                    val deps = withContext(Dispatchers.IO) {
                        if (cfg.isNearest) {
                            // Bruk nyeste posisjon: lagret, eller det systemet kjenner fra før (f.eks. fra kartapper).
                            LocationHelper.remember(ctx, LocationHelper.lastKnown(ctx))
                            val pos = Store.loadPosition(ctx)
                                ?: throw IllegalStateException(ctx.getString(R.string.no_position))
                            EnturApi.nearestDepartures(pos.lat, pos.lon, cfg.radius, cfg.maxStops, cfg.count, cfg.onlyBus)
                        } else {
                            EnturApi.departures(cfg.stopId, cfg.selections, cfg.count)
                        }
                    }
                    Store.saveDepartures(ctx, id, deps, System.currentTimeMillis())
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    Store.saveError(ctx, id, e.message ?: "Ukjent feil")
                } finally {
                    // Tegnes alltid på nytt, så «Oppdaterer…» aldri blir hengende
                    WidgetRenderer.render(ctx, mgr, id)
                }
            }
        }

        /**
         * Oppdaterer med en gang fra en BroadcastReceiver (goAsync), med reserveløsning i WorkManager
         * hvis det ikke blir ferdig i tide.
         */
        fun refreshFromReceiver(ctx: Context, pending: android.content.BroadcastReceiver.PendingResult, ids: IntArray) {
            val app = ctx.applicationContext
            CoroutineScope(SupervisorJob() + Dispatchers.Default).launch {
                try {
                    val done = withTimeoutOrNull(40_000) { refresh(app, ids); true }
                    if (done == null) refreshNow(app, ids)
                } finally {
                    pending.finish()
                }
            }
        }
        private const val PERIODIC = "avganger-periodisk"

        fun refreshNow(ctx: Context, ids: IntArray? = null, replace: Boolean = true) {
            val req = OneTimeWorkRequestBuilder<RefreshWorker>()
                .apply { if (ids != null) setInputData(workDataOf(KEY_IDS to ids)) }
                .build()
            val name = "avganger-nå-" + (ids?.joinToString("-") ?: "alle")
            WorkManager.getInstance(ctx).enqueueUniqueWork(name, if (replace) ExistingWorkPolicy.REPLACE else ExistingWorkPolicy.KEEP, req)
        }

        /** 15 min er laveste intervall Android tillater for periodisk bakgrunnsarbeid. */
        fun schedulePeriodic(ctx: Context) {
            val req = PeriodicWorkRequestBuilder<RefreshWorker>(15, TimeUnit.MINUTES)
                .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
                .build()
            WorkManager.getInstance(ctx).enqueueUniquePeriodicWork(PERIODIC, ExistingPeriodicWorkPolicy.KEEP, req)
        }

        fun cancelPeriodic(ctx: Context) {
            WorkManager.getInstance(ctx).cancelUniqueWork(PERIODIC)
        }
    }
}
