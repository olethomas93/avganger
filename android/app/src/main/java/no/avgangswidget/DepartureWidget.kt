package no.avgangswidget

import android.app.AlarmManager
import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.os.PowerManager

class DepartureWidget : AppWidgetProvider() {

    override fun onUpdate(ctx: Context, mgr: AppWidgetManager, ids: IntArray) {
        Store.adoptOrphans(ctx, WidgetRenderer.allIds(ctx))
        ids.forEach { WidgetRenderer.render(ctx, mgr, it) }
        RefreshWorker.schedulePeriodic(ctx)
        scheduleTick(ctx)
        RefreshWorker.refreshNow(ctx, ids)
    }

    override fun onAppWidgetOptionsChanged(ctx: Context, mgr: AppWidgetManager, id: Int, newOptions: Bundle) {
        WidgetRenderer.render(ctx, mgr, id)
    }

    /** Hjemskjermen/sikkerhetskopien har gitt widgetene nye id-er: flytt oppsettet med. */
    override fun onRestored(ctx: Context, oldIds: IntArray, newIds: IntArray) {
        oldIds.zip(newIds).forEach { (from, to) -> Store.move(ctx, from, to) }
        WidgetRenderer.renderAll(ctx)
        RefreshWorker.refreshNow(ctx, newIds)
    }

    override fun onDeleted(ctx: Context, ids: IntArray) {
        ids.forEach { Store.delete(ctx, it) }
    }

    override fun onEnabled(ctx: Context) {
        RefreshWorker.schedulePeriodic(ctx)
        scheduleTick(ctx)
    }

    override fun onDisabled(ctx: Context) {
        RefreshWorker.cancelPeriodic(ctx)
        ctx.getSystemService(AlarmManager::class.java).cancel(tickIntent(ctx))
    }

    override fun onReceive(ctx: Context, intent: Intent) {
        when (intent.action) {
            ACTION_REFRESH -> {
                val id = intent.getIntExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, AppWidgetManager.INVALID_APPWIDGET_ID)
                val live = WidgetRenderer.allIds(ctx)
                if (id != AppWidgetManager.INVALID_APPWIDGET_ID && id !in live) {
                    // Knappen tilhører en gammel id (hjemskjermen har gitt widgeten ny id):
                    // flytt oppsettet til den nye id-en og oppdater alle widgets.
                    Store.adoptOrphans(ctx, live)
                    live.forEach { WidgetRenderer.showRefreshing(ctx, it) }
                    RefreshWorker.refreshFromReceiver(ctx, goAsync(), live)
                    return
                }
                if (id != AppWidgetManager.INVALID_APPWIDGET_ID) {
                    WidgetRenderer.showRefreshing(ctx, id)
                    // Hent direkte – WorkManager kan utsette jobben lenge for apper som sjelden åpnes
                    RefreshWorker.refreshFromReceiver(ctx, goAsync(), intArrayOf(id))
                }
            }
            ACTION_TICK -> onTick(ctx)
            else -> super.onReceive(ctx, intent)
        }
    }

    /**
     * Kjøres omtrent hvert minutt, men bare når telefonen er våken (ikke-vekkende alarm).
     * Teller ned minuttene lokalt, og henter nye data hvis de er eldre enn 3 min.
     */
    private fun onTick(ctx: Context) {
        if (!ctx.getSystemService(PowerManager::class.java).isInteractive) return
        Store.adoptOrphans(ctx, WidgetRenderer.allIds(ctx))
        WidgetRenderer.renderAll(ctx)
        val now = System.currentTimeMillis()
        val stale = WidgetRenderer.allIds(ctx).filter { id ->
            Store.loadConfig(ctx, id) ?: return@filter false
            val cache = Store.loadCache(ctx, id)
            // Gamle data, eller en avgang har gått og listen bør fylles på (høyst hvert minutt).
            now - cache.updatedAt > 3 * 60_000 ||
                (now - cache.updatedAt > 60_000 &&
                    (cache.departures.any { it.expected < now - 30_000 } || cache.trips.any { it.start < now - 30_000 }))
        }
        if (stale.isNotEmpty()) RefreshWorker.refreshFromReceiver(ctx, goAsync(), stale.toIntArray())
    }

    companion object {
        const val ACTION_REFRESH = "no.avgangswidget.REFRESH"
        const val ACTION_TICK = "no.avgangswidget.TICK"

        private fun tickIntent(ctx: Context): PendingIntent = PendingIntent.getBroadcast(
            ctx, 0, Intent(ctx, DepartureWidget::class.java).setAction(ACTION_TICK),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)

        /** Ber widgeten oppdatere seg med en gang (samme vei som ↻). Ugyldig id = alle widgets. */
        fun requestRefresh(ctx: Context, id: Int) {
            val ids = if (id != AppWidgetManager.INVALID_APPWIDGET_ID) intArrayOf(id) else WidgetRenderer.allIds(ctx)
            ids.forEach { wid ->
                ctx.sendBroadcast(Intent(ctx, DepartureWidget::class.java).setAction(ACTION_REFRESH)
                    .putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, wid))
            }
        }

        fun scheduleTick(ctx: Context) {
            ctx.getSystemService(AlarmManager::class.java).setRepeating(
                AlarmManager.RTC, System.currentTimeMillis() + 60_000, 60_000, tickIntent(ctx))
        }
    }
}
