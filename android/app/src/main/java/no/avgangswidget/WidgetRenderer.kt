package no.avgangswidget

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.view.View
import android.widget.RemoteViews
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

object WidgetRenderer {
    private val clock = SimpleDateFormat("HH:mm", Locale("nb", "NO"))

    fun allIds(ctx: Context): IntArray =
        AppWidgetManager.getInstance(ctx).getAppWidgetIds(ComponentName(ctx, DepartureWidget::class.java))

    fun renderAll(ctx: Context) {
        val mgr = AppWidgetManager.getInstance(ctx)
        allIds(ctx).forEach { render(ctx, mgr, it) }
    }

    @Suppress("DEPRECATION") // setRemoteAdapter/notifyAppWidgetViewDataChanged virker fortsatt og støtter minSdk 26
    fun render(ctx: Context, mgr: AppWidgetManager, id: Int, status: String? = null) {
        val views = RemoteViews(ctx.packageName, R.layout.widget)
        views.setOnClickPendingIntent(R.id.header, configIntent(ctx, id))
        val cfg = Store.loadConfig(ctx, id)
        // I nærmeste-modus henter ↻ fersk posisjon (via en usynlig aktivitet) før oppdatering.
        val refresh = if (cfg?.usesLocation == true) locationIntent(ctx, id) else refreshIntent(ctx, id)
        views.setOnClickPendingIntent(R.id.refresh, refresh)
        views.setOnClickPendingIntent(R.id.empty, refresh)

        if (cfg == null) {
            views.setTextViewText(R.id.title, ctx.getString(R.string.tap_to_configure))
            views.setTextViewText(R.id.subtitle, ctx.getString(R.string.app_name))
            views.setTextViewText(R.id.empty, "")
            views.setViewVisibility(R.id.status, View.GONE)
            views.setOnClickPendingIntent(R.id.empty, configIntent(ctx, id))
            mgr.updateAppWidget(id, views)
            return
        }

        val cache = Store.loadCache(ctx, id)
        val now = System.currentTimeMillis()
        val upcoming = Store.upcoming(ctx, id, cfg, now)

        val updated = if (cache.updatedAt > 0) "  ·  " + clock.format(Date(cache.updatedAt)) else ""
        val pos = Store.loadPosition(ctx)
        if (cfg.isHome) {
            views.setTextViewText(R.id.title, ctx.getString(R.string.home_widget_title))
            val from = if (pos == null) ctx.getString(R.string.no_position_short)
                       else ctx.getString(R.string.position_at, clock.format(Date(pos.time)))
            views.setTextViewText(R.id.subtitle, (cfg.home?.label?.substringBefore(',') ?: "") + "  ·  " + from + updated)
        } else if (cfg.isNearest) {
            views.setTextViewText(R.id.title, ctx.getString(R.string.nearest_title))
            val posText = if (pos == null) ctx.getString(R.string.no_position_short)
                          else ctx.getString(R.string.position_at, clock.format(Date(pos.time)))
            views.setTextViewText(R.id.subtitle, posText + updated)
        } else {
            views.setTextViewText(R.id.title, cfg.stopName)
            val lines = if (cfg.selections.isEmpty()) "Alle linjer"
                        else cfg.selections.map { it.label.substringBefore(' ') }.distinct().joinToString(" · ")
            views.setTextViewText(R.id.subtitle, lines + updated)
        }

        if (status != null) {
            views.setViewVisibility(R.id.status, View.VISIBLE)
            views.setTextViewText(R.id.status, status)
        } else if (cache.error != null) {
            views.setViewVisibility(R.id.status, View.VISIBLE)
            views.setTextViewText(R.id.status, "⚠ " + cache.error)
        } else {
            views.setViewVisibility(R.id.status, View.GONE)
        }

        val atHome = cfg.isHome && pos != null && cfg.home != null &&
            distanceMeters(pos.lat, pos.lon, cfg.home.lat, cfg.home.lon) < 250
        val upcomingTrips = if (cfg.isHome) Store.upcomingTrips(ctx, id, cfg, now) else emptyList()
        views.setTextViewText(R.id.empty, when {
            atHome && upcomingTrips.isEmpty() -> ctx.getString(R.string.at_home)
            cfg.isHome && cache.updatedAt == 0L && cache.error == null -> ctx.getString(R.string.finding_trips)
            cfg.isHome && upcomingTrips.isEmpty() -> ctx.getString(R.string.no_trips)
            cfg.isHome -> ""
            cache.updatedAt == 0L && cache.error == null -> "Henter avganger…"
            upcoming.isEmpty() && cfg.isNearest -> ctx.getString(R.string.no_nearby)
            upcoming.isEmpty() -> "Ingen avganger de neste 24 timene"
            else -> ""
        })

        // Skrollbar liste. Android 12+: radene sendes med i samme oppdatering. Med en RemoteViewsService
        // holder Android 16 hele widget-oppdateringen tilbake til tjenesten har svart («deferred»),
        // og overskriften/«Oppdaterer…» ble da stående.
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            val items = RemoteViews.RemoteCollectionItems.Builder()
                .setViewTypeCount(DepartureListService.VIEW_TYPES)
            DepartureListService.rows(ctx, id, now).forEachIndexed { i, row -> items.addItem(i.toLong(), row) }
            views.setRemoteAdapter(R.id.list, items.build())
        } else {
            val svc = Intent(ctx, DepartureListService::class.java)
                .putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, id)
            svc.data = Uri.parse(svc.toUri(Intent.URI_INTENT_SCHEME)) // unik per widget
            @Suppress("DEPRECATION")
            views.setRemoteAdapter(R.id.list, svc)
        }
        views.setEmptyView(R.id.list, R.id.empty)
        views.setPendingIntentTemplate(R.id.list, mapTemplate(ctx, id))

        mgr.updateAppWidget(id, views)
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) {
            @Suppress("DEPRECATION")
            mgr.notifyAppWidgetViewDataChanged(id, R.id.list)
        }
    }

    /**
     * Viser «Oppdaterer…». Tegner hele widgeten (ikke partiallyUpdateAppWidget): på Android 16 kan en
     * utsatt delvis oppdatering havne etter den fulle, så teksten ble hengende.
     */
    fun showRefreshing(ctx: Context, id: Int, text: String = "Oppdaterer…") {
        render(ctx, AppWidgetManager.getInstance(ctx), id, status = text)
    }

    fun row(ctx: Context, d: EnturApi.Departure, now: Long, large: Boolean): RemoteViews {
        val r = RemoteViews(ctx.packageName, if (large) R.layout.widget_row_large else R.layout.widget_row)
        r.setTextViewText(R.id.line, LineColors.label(d.publicCode, d.mode))
        r.setTextColor(R.id.line, LineColors.text(d.textColor))
        r.setInt(R.id.line_bg, "setColorFilter", LineColors.background(d.color, d.mode))
        r.setTextViewText(R.id.destination, d.destination)
        r.setTextColor(R.id.destination, ctx.getColor(if (d.cancelled) R.color.text_secondary else R.color.text_primary))

        val minutes = ((d.expected - now) / 60_000).toInt()
        r.setTextViewText(R.id.relative, when {
            d.cancelled -> "Innstilt"
            minutes <= 0 -> "nå"
            minutes < 60 -> "$minutes min"
            else -> clock.format(Date(d.expected))
        })
        val delayMin = ((d.expected - d.aimed) / 60_000).toInt()
        r.setTextColor(R.id.relative, ctx.getColor(when {
            d.cancelled -> R.color.cancelled
            delayMin >= 2 -> R.color.delayed
            else -> R.color.text_primary
        }))

        val parts = mutableListOf<String>()
        d.quayCode?.let { parts += "${LineColors.quayLabel(d.mode)} $it" }
        parts += (if (d.realtime) "" else "ca. ") + clock.format(Date(d.expected)) +
            (if (delayMin >= 1 && !d.cancelled) "  (+$delayMin)" else "")
        r.setTextViewText(R.id.detail, parts.joinToString("  ·  "))
        r.setTextColor(R.id.detail, ctx.getColor(if (delayMin >= 2 && !d.cancelled) R.color.delayed else R.color.text_secondary))
        r.setViewVisibility(R.id.live, if (d.realtime && !d.cancelled) View.VISIBLE else View.GONE)
        return r
    }

    /**
     * En reise hjem, vist i samme radoppsett som avganger:
     * [linje] Fr. Langes gate 10:28 → hjemme 10:45     om 24 min
     *         🚶 2 min · 28 · 🚶 5 min · 21 min
     */
    /**
     * En reise hjem: oppsummering (når du må gå, når du er hjemme, antall bytter) og deretter hvert steg:
     * gå til holdeplassen, hvilken buss du tar og hvor du går av, hvor du bytter, og gå hjem.
     */
    fun tripRow(ctx: Context, t: EnturApi.Trip, now: Long, @Suppress("UNUSED_PARAMETER") large: Boolean): RemoteViews {
        val r = RemoteViews(ctx.packageName, R.layout.widget_trip)
        val first = t.firstTransit
        val transit = t.legs.filter { it.isTransit }
        val total = ((t.end - t.start) / 60_000).toInt()
        val changes = (transit.size - 1).coerceAtLeast(0)

        r.setTextViewText(R.id.destination, "Hjemme ${clock.format(Date(t.end))}")
        r.setTextViewText(R.id.detail, listOfNotNull(
            first?.let { "fra ${it.fromName}" },
            "$total min",
            when (changes) { 0 -> if (first != null) "direkte" else null; 1 -> "1 bytte"; else -> "$changes bytter" },
            first?.let { "gå ${clock.format(Date(t.start))}" },
        ).joinToString("  ·  "))

        val delayed = first != null && first.start - first.aimedStart >= 120_000
        val cancelled = t.legs.any { it.cancelled }
        r.setTextColor(R.id.detail, ctx.getColor(when {
            cancelled -> R.color.cancelled
            delayed -> R.color.delayed
            else -> R.color.text_secondary
        }))
        r.setViewVisibility(R.id.live, if (first?.realtime == true) View.VISIBLE else View.GONE)

        // Stort tall: når du må gå fra posisjonen din.
        val leaveMin = ((t.start - now) / 60_000).toInt()
        r.setTextViewText(R.id.relative, when {
            leaveMin <= 0 -> "gå nå"
            leaveMin < 60 -> "om $leaveMin min"
            else -> clock.format(Date(t.start))
        })
        r.setTextColor(R.id.relative, ctx.getColor(when {
            cancelled -> R.color.cancelled
            leaveMin <= 2 -> R.color.delayed
            else -> R.color.text_primary
        }))

        r.removeAllViews(R.id.steps)
        tripSteps(ctx, t).forEach { r.addView(R.id.steps, it) }
        return r
    }

    private fun stepView(ctx: Context, badge: String, color: Int, textColor: Int, main: String, sub: String?, mainColor: Int? = null): RemoteViews {
        val s = RemoteViews(ctx.packageName, R.layout.widget_trip_step)
        s.setTextViewText(R.id.line, badge)
        s.setTextColor(R.id.line, textColor)
        s.setInt(R.id.line_bg, "setColorFilter", color)
        s.setTextViewText(R.id.step_main, main)
        mainColor?.let { s.setTextColor(R.id.step_main, it) }
        s.setTextViewText(R.id.step_sub, sub.orEmpty())
        s.setViewVisibility(R.id.step_sub, if (sub.isNullOrBlank()) View.GONE else View.VISIBLE)
        return s
    }

    private fun place(name: String, quay: String?, mode: String = "bus") =
        if (quay.isNullOrBlank()) name else if (mode == "water") "$name (kai $quay)" else "$name (pl. $quay)"

    /** Stegene i en reise som egne små rader. */
    private fun tripSteps(ctx: Context, t: EnturApi.Trip): List<RemoteViews> {
        val walkBg = ctx.getColor(R.color.accent_container)
        val walkText = ctx.getColor(R.color.text_primary)
        val steps = mutableListOf<RemoteViews>()
        val legs = t.legs
        legs.forEachIndexed { i, l ->
            val min = ((l.end - l.start) / 60_000).toInt().coerceAtLeast(1)
            if (l.isTransit) {
                // Direkte bytte uten gange mellom to transportetapper
                val prev = legs.getOrNull(i - 1)
                if (prev != null && prev.isTransit) {
                    steps += stepView(ctx, "⇄", walkBg, walkText, "Bytt på ${prev.toName}", null)
                }
                val via = l.destination?.takeIf { it.isNotBlank() }?.let { "mot $it" }
                val ride = ((l.end - l.start) / 60_000).toInt()
                steps += stepView(ctx, LineColors.label(l.publicCode, l.mode),
                    LineColors.background(l.color, l.mode), LineColors.text(l.textColor),
                    "${clock.format(Date(l.start))} ${place(l.fromName, l.quayCode, l.mode)}",
                    listOfNotNull(via, "av ${l.toName} ${clock.format(Date(l.end))}", "$ride min").joinToString("  ·  "),
                    mainColor = if (l.cancelled) ctx.getColor(R.color.cancelled) else null)
            } else {
                val dist = if (l.distance >= 50) " (${l.distance} m)" else ""
                val isLast = i == legs.lastIndex
                val target = when {
                    isLast -> "hjem"
                    else -> legs.getOrNull(i + 1)?.let { n -> "til " + place(n.fromName, n.quayCode, n.mode) } ?: ""
                }
                val prevTransit = legs.getOrNull(i - 1)?.isTransit == true
                val nextTransit = legs.getOrNull(i + 1)?.isTransit == true
                val main = when {
                    prevTransit && nextTransit -> "Bytt: gå $min min $target"
                    else -> "Gå $min min $target"
                }
                if (l.end - l.start >= 30_000 || legs.size == 1) {
                    steps += stepView(ctx, "🚶", walkBg, walkText, main + dist, null)
                } else if (prevTransit && nextTransit) {
                    steps += stepView(ctx, "⇄", walkBg, walkText, "Bytt på ${l.fromName}", null)
                }
            }
        }
        return steps
    }

    /** Fill-in for kartet: bussen du skal ta (første transportetappe). */
    fun tripMapExtras(t: EnturApi.Trip): Intent? {
        val l = t.firstTransit ?: return null
        return Intent()
            .putExtra(MapActivity.EXTRA_SJ, l.serviceJourneyId)
            .putExtra(MapActivity.EXTRA_DSJ, l.datedServiceJourneyId)
            .putExtra(MapActivity.EXTRA_QUAY, l.quayId)
            .putExtra(MapActivity.EXTRA_LINE, l.publicCode)
            .putExtra(MapActivity.EXTRA_DEST, l.destination ?: "")
            .putExtra(MapActivity.EXTRA_COLOR, l.color ?: LineColors.fallbackHex(l.mode))
            .putExtra(MapActivity.EXTRA_TEXT, l.textColor ?: "FFFFFF")
    }

    fun distanceMeters(lat1: Double, lon1: Double, lat2: Double, lon2: Double): Float {
        val out = FloatArray(1)
        android.location.Location.distanceBetween(lat1, lon1, lat2, lon2, out)
        return out[0]
    }

    /** Overskrift for en holdeplass i nærmeste-modus: «Fr. Langes gate · 105 m». */
    fun section(ctx: Context, name: String, distance: Int?): RemoteViews {
        val r = RemoteViews(ctx.packageName, R.layout.widget_section)
        r.setTextViewText(R.id.section_name, name)
        r.setTextViewText(R.id.section_distance, when {
            distance == null -> ""
            distance < 1000 -> "$distance m"
            else -> String.format(Locale("nb", "NO"), "%.1f km", distance / 1000.0)
        })
        return r
    }

    private fun locationIntent(ctx: Context, id: Int): PendingIntent {
        val i = Intent(ctx, LocationActivity::class.java)
            .putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, id)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_NO_ANIMATION)
        return PendingIntent.getActivity(ctx, 20_000 + id, i,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
    }

    private fun refreshIntent(ctx: Context, id: Int): PendingIntent {
        val i = Intent(ctx, DepartureWidget::class.java)
            .setAction(DepartureWidget.ACTION_REFRESH)
            .putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, id)
        return PendingIntent.getBroadcast(ctx, id, i,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
    }

    /** Mal for radtrykk: hver rad fyller inn avgangen den gjelder (må være mutable). */
    private fun mapTemplate(ctx: Context, id: Int): PendingIntent {
        val mutable = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) PendingIntent.FLAG_MUTABLE else 0
        val i = MapActivity.template(ctx).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)
        return PendingIntent.getActivity(ctx, 10_000 + id, i, PendingIntent.FLAG_UPDATE_CURRENT or mutable)
    }

    private fun configIntent(ctx: Context, id: Int): PendingIntent {
        val i = Intent(ctx, ConfigActivity::class.java)
            .setAction(AppWidgetManager.ACTION_APPWIDGET_CONFIGURE)
            .putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, id)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)
        return PendingIntent.getActivity(ctx, id, i,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
    }
}
