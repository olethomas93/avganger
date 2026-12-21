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

    private class Factory(private val ctx: Context, private val widgetId: Int) : RemoteViewsFactory {
        private var items: List<Item> = emptyList()
        private var now = 0L
        private var large = false

        override fun onCreate() {}
        override fun onDestroy() {}

        override fun onDataSetChanged() {
            now = System.currentTimeMillis()
            val cfg = Store.loadConfig(ctx, widgetId)
            val deps = if (cfg == null) emptyList() else Store.upcoming(ctx, widgetId, cfg, now)
            large = cfg?.count == 1
            items = if (cfg?.isHome == true) {
                Store.upcomingTrips(ctx, widgetId, cfg, now).map { Item.TripItem(it) }
            } else if (cfg?.isNearest == true) {
                deps.groupBy { it.stopId }.values.flatMap { group ->
                    listOf(Item.Section(group.first().stopName.orEmpty(), group.first().distance)) + group.map { Item.Dep(it) }
                }
            } else {
                deps.map { Item.Dep(it) }
            }
        }

        override fun getCount() = items.size

        override fun getViewAt(position: Int): RemoteViews = when (val item = items.getOrNull(position)) {
            is Item.Section -> WidgetRenderer.section(ctx, item.name, item.distance)
            is Item.Dep -> WidgetRenderer.row(ctx, item.d, now, large).apply {
                setOnClickFillInIntent(R.id.row_root, MapActivity.extras(item.d))
            }
            is Item.TripItem -> WidgetRenderer.tripRow(ctx, item.t, now, large).apply {
                WidgetRenderer.tripMapExtras(item.t)?.let { setOnClickFillInIntent(R.id.row_root, it) }
            }
            null -> RemoteViews(ctx.packageName, R.layout.widget_row)
        }

        override fun getLoadingView(): RemoteViews? = null
        override fun getViewTypeCount() = 3
        override fun getItemId(position: Int) = position.toLong()
        override fun hasStableIds() = false
    }
}
