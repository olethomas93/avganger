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
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.util.concurrent.TimeUnit

/** Henter ferske avganger fra Entur og tegner widgetene på nytt. */
class RefreshWorker(ctx: Context, params: WorkerParameters) : CoroutineWorker(ctx, params) {

    override suspend fun doWork(): Result {
        val ctx = applicationContext
        val ids = inputData.getIntArray(KEY_IDS) ?: WidgetRenderer.allIds(ctx)
        val mgr = AppWidgetManager.getInstance(ctx)
        for (id in ids) {
            val cfg = Store.loadConfig(ctx, id) ?: continue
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
                    WidgetRenderer.render(ctx, mgr, id)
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
            } catch (e: Exception) {
                Store.saveError(ctx, id, e.message ?: "Ukjent feil")
            }
            WidgetRenderer.render(ctx, mgr, id)
        }
        return Result.success()
    }

    companion object {
        private const val KEY_IDS = "ids"
        private const val PERIODIC = "avganger-periodisk"

        fun refreshNow(ctx: Context, ids: IntArray? = null) {
            val req = OneTimeWorkRequestBuilder<RefreshWorker>()
                .apply { if (ids != null) setInputData(workDataOf(KEY_IDS to ids)) }
                .build()
            val name = "avganger-nå-" + (ids?.joinToString("-") ?: "alle")
            WorkManager.getInstance(ctx).enqueueUniqueWork(name, ExistingWorkPolicy.REPLACE, req)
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
