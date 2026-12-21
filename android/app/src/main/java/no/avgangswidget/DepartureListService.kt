package no.avgangswidget

import android.appwidget.AppWidgetManager
import android.content.Context
import android.content.Intent
import android.widget.RemoteViews
import android.widget.RemoteViewsService

/** Leverer radene til den skrollbare avgangslisten i widgeten. */
class DepartureListService : RemoteViewsService() {
    override fun onGetViewFactory(intent: Intent): RemoteViewsFactory =
        Factory(applicationContext, intent.getIntExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, AppWidgetManager.INVALID_APPWIDGET_ID))

    /** En rad i listen: enten en holdeplass-overskrift (nærmeste-modus) eller en avgang. */
    private sealed class Item {
        data class Section(val name: String, val distance: Int?) : Item()
        data class Dep(val d: EnturApi.Departure) : Item()
        data class TripItem(val t: EnturApi.Trip) : Item()
    }

    companion object {
        const val VIEW_TYPES = 4

        /** Alle radene i listen, ferdig tegnet. Brukes både av fabrikken og direkte av widgeten (Android 12+). */
        fun rows(ctx: Context, widgetId: Int, now: Long = System.currentTimeMillis()): List<RemoteViews> {
            val cfg = Store.loadConfig(ctx, widgetId) ?: return emptyList()
            val deps = Store.upcoming(ctx, widgetId, cfg, now)
            val large = cfg.count == 1
            val items: List<Item> = if (cfg.isHome) {
                Store.upcomingTrips(ctx, widgetId, cfg, now).map { Item.TripItem(it) }
            } else if (cfg.isNearest) {
                deps.groupBy { it.stopId }.values.flatMap { group ->
                    listOf(Item.Section(group.first().stopName.orEmpty(), group.first().distance)) + group.map { Item.Dep(it) }
                }
            } else {
                deps.map { Item.Dep(it) }
            }
            return items.map { item ->
                when (item) {
                    is Item.Section -> WidgetRenderer.section(ctx, item.name, item.distance)
                    is Item.Dep -> WidgetRenderer.row(ctx, item.d, now, large).apply {
                        setOnClickFillInIntent(R.id.row_root, MapActivity.extras(item.d))
                    }
                    is Item.TripItem -> WidgetRenderer.tripRow(ctx, item.t, now, large).apply {
                        WidgetRenderer.tripMapExtras(item.t)?.let { setOnClickFillInIntent(R.id.row_root, it) }
                    }
                }
            }
        }
    }

    private class Factory(private val ctx: Context, private val widgetId: Int) : RemoteViewsFactory {
        private var rows: List<RemoteViews> = emptyList()

        override fun onCreate() {}
        override fun onDestroy() {}

        override fun onDataSetChanged() {
            rows = rows(ctx, widgetId)
        }

        override fun getCount() = rows.size

        override fun getViewAt(position: Int): RemoteViews =
            rows.getOrNull(position) ?: RemoteViews(ctx.packageName, R.layout.widget_row)

        override fun getLoadingView(): RemoteViews? = null
        override fun getViewTypeCount() = VIEW_TYPES
        override fun getItemId(position: Int) = position.toLong()
        override fun hasStableIds() = false
    }
}
