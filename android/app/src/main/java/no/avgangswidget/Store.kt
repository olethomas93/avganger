package no.avgangswidget

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject

/** Lagrer oppsett og siste avganger per widget i SharedPreferences. */
object Store {
    const val DEFAULT_COUNT = 5
    const val MAX_COUNT = 20

    data class Selection(val lineId: String, val quayId: String?, val label: String)
    const val MODE_STOP = "stop"
    const val MODE_NEAREST = "nearest"
    const val MODE_HOME = "home"

    data class Config(
        val stopId: String,
        val stopName: String,
        val selections: List<Selection>,
        val count: Int = DEFAULT_COUNT,
        /** "stop" = fast holdeplass, "nearest" = holdeplassene nærmest brukeren. */
        val mode: String = MODE_STOP,
        val maxStops: Int = 2,
        val radius: Int = 600,
        val onlyBus: Boolean = false,
        /** Hjemadresse i «hjem»-modus. */
        val home: EnturApi.Place? = null,
    ) {
        val isNearest get() = mode == MODE_NEAREST
        val isHome get() = mode == MODE_HOME
        /** Modusene som bruker brukerens posisjon. */
        val usesLocation get() = isNearest || isHome
    }

    data class Position(val lat: Double, val lon: Double, val time: Long)
    data class Cache(
        val departures: List<EnturApi.Departure>,
        val updatedAt: Long,
        val error: String?,
        val trips: List<EnturApi.Trip> = emptyList(),
    )

    private fun prefs(ctx: Context) = ctx.getSharedPreferences("widgets", Context.MODE_PRIVATE)

    fun saveConfig(ctx: Context, id: Int, cfg: Config) {
        val sels = JSONArray()
        cfg.selections.forEach {
            sels.put(JSONObject().put("lineId", it.lineId).put("quayId", it.quayId ?: JSONObject.NULL).put("label", it.label))
        }
        val json = JSONObject().put("stopId", cfg.stopId).put("stopName", cfg.stopName)
            .put("selections", sels).put("count", cfg.count)
            .put("mode", cfg.mode).put("maxStops", cfg.maxStops).put("radius", cfg.radius).put("onlyBus", cfg.onlyBus)
        cfg.home?.let { json.put("home", placeJson(it)) }
        prefs(ctx).edit().putString("cfg_$id", json.toString()).remove("cache_$id").apply()
    }

    fun loadConfig(ctx: Context, id: Int): Config? {
        val s = prefs(ctx).getString("cfg_$id", null) ?: return null
        val json = JSONObject(s)
        val arr = json.optJSONArray("selections") ?: JSONArray()
        val sels = (0 until arr.length()).map {
            val o = arr.getJSONObject(it)
            Selection(o.getString("lineId"), if (o.isNull("quayId")) null else o.getString("quayId"), o.optString("label"))
        }
        return Config(json.getString("stopId"), json.getString("stopName"), sels,
            json.optInt("count", DEFAULT_COUNT).coerceIn(1, MAX_COUNT),
            json.optString("mode", MODE_STOP), json.optInt("maxStops", 2), json.optInt("radius", 600),
            json.optBoolean("onlyBus", false), json.optJSONObject("home")?.let(::parsePlace))
    }

    fun saveDepartures(ctx: Context, id: Int, deps: List<EnturApi.Departure>, updatedAt: Long) {
        val arr = JSONArray()
        deps.forEach { d ->
            arr.put(JSONObject()
                .put("lineId", d.lineId).put("publicCode", d.publicCode).put("mode", d.mode)
                .put("destination", d.destination).put("quayId", d.quayId).put("quayCode", d.quayCode ?: "")
                .put("expected", d.expected).put("aimed", d.aimed)
                .put("realtime", d.realtime).put("cancelled", d.cancelled)
                .put("color", d.color ?: "").put("textColor", d.textColor ?: "")
                .put("sj", d.serviceJourneyId ?: "").put("dsj", d.datedServiceJourneyId ?: "")
                .put("stopId", d.stopId ?: "").put("stopName", d.stopName ?: "").put("distance", d.distance ?: -1))
        }
        val json = JSONObject().put("departures", arr).put("updatedAt", updatedAt)
        prefs(ctx).edit().putString("cache_$id", json.toString()).apply()
    }

    fun saveTrips(ctx: Context, id: Int, trips: List<EnturApi.Trip>, updatedAt: Long) {
        val arr = JSONArray()
        trips.forEach { t ->
            val legs = JSONArray()
            t.legs.forEach { l ->
                legs.put(JSONObject().put("mode", l.mode).put("code", l.publicCode ?: "").put("color", l.color ?: "")
                    .put("text", l.textColor ?: "").put("from", l.fromName).put("quayId", l.quayId ?: "")
                    .put("quayCode", l.quayCode ?: "").put("dest", l.destination ?: "").put("sj", l.serviceJourneyId ?: "")
                    .put("dsj", l.datedServiceJourneyId ?: "").put("start", l.start).put("aimed", l.aimedStart)
                    .put("end", l.end).put("rt", l.realtime).put("cancelled", l.cancelled).put("dist", l.distance)
                    .put("to", l.toName).put("toQuay", l.toQuayCode ?: ""))
            }
            arr.put(JSONObject().put("start", t.start).put("end", t.end).put("legs", legs))
        }
        val json = JSONObject().put("departures", JSONArray()).put("trips", arr).put("updatedAt", updatedAt)
        prefs(ctx).edit().putString("cache_$id", json.toString()).apply()
    }

    private fun parseTrips(arr: JSONArray?): List<EnturApi.Trip> = if (arr == null) emptyList() else
        (0 until arr.length()).map { i ->
            val t = arr.getJSONObject(i)
            val legs = t.getJSONArray("legs")
            EnturApi.Trip(t.getLong("start"), t.getLong("end"), (0 until legs.length()).map { j ->
                val l = legs.getJSONObject(j)
                fun str(k: String) = l.optString(k).ifBlank { null }
                EnturApi.Leg(l.getString("mode"), str("code"), str("color"), str("text"), l.optString("from"),
                    str("quayId"), str("quayCode"), str("dest"), str("sj"), str("dsj"), l.getLong("start"),
                    l.getLong("aimed"), l.getLong("end"), l.optBoolean("rt"), l.optBoolean("cancelled"), l.optInt("dist"),
                    l.optString("to"), str("toQuay"))
            })
        }

    /** Reiser hjem som ikke har startet ennå. */
    fun upcomingTrips(ctx: Context, id: Int, cfg: Config, now: Long = System.currentTimeMillis()) =
        loadCache(ctx, id).trips.filter { it.start > now - 30_000 }.take(cfg.count)

    private fun placeJson(p: EnturApi.Place) = JSONObject().put("label", p.label).put("lat", p.lat).put("lon", p.lon)
    private fun parsePlace(j: JSONObject) = EnturApi.Place(j.optString("label"), j.getDouble("lat"), j.getDouble("lon"))

    /** Sist brukte hjemadresse, så den kan foreslås i neste widget. */
    fun saveLastHome(ctx: Context, p: EnturApi.Place) {
        prefs(ctx).edit().putString("last_home", placeJson(p).toString()).apply()
    }

    fun loadLastHome(ctx: Context): EnturApi.Place? =
        prefs(ctx).getString("last_home", null)?.let { parsePlace(JSONObject(it)) }

    fun saveError(ctx: Context, id: Int, error: String) {
        val json = prefs(ctx).getString("cache_$id", null)?.let(::JSONObject)
            ?: JSONObject().put("departures", JSONArray()).put("updatedAt", 0L)
        json.put("error", error)
        prefs(ctx).edit().putString("cache_$id", json.toString()).apply()
    }

    fun loadCache(ctx: Context, id: Int): Cache {
        val s = prefs(ctx).getString("cache_$id", null) ?: return Cache(emptyList(), 0, null)
        val json = JSONObject(s)
        val arr = json.optJSONArray("departures") ?: JSONArray()
        val deps = (0 until arr.length()).map {
            val o = arr.getJSONObject(it)
            EnturApi.Departure(
                o.getString("lineId"), o.getString("publicCode"), o.getString("mode"), o.getString("destination"),
                o.getString("quayId"), o.optString("quayCode").ifBlank { null },
                o.getLong("expected"), o.getLong("aimed"), o.getBoolean("realtime"), o.getBoolean("cancelled"),
                o.optString("color").ifBlank { null }, o.optString("textColor").ifBlank { null },
                o.optString("sj").ifBlank { null }, o.optString("dsj").ifBlank { null },
                o.optString("stopId").ifBlank { null }, o.optString("stopName").ifBlank { null },
                o.optInt("distance", -1).takeIf { it >= 0 },
            )
        }
        return Cache(deps, json.optLong("updatedAt"), if (json.has("error")) json.getString("error") else null,
            parseTrips(json.optJSONArray("trips")))
    }

    /** Avganger som ikke har gått ennå, begrenset til valgt antall (per holdeplass i nærmeste-modus). */
    fun upcoming(ctx: Context, id: Int, cfg: Config, now: Long = System.currentTimeMillis()): List<EnturApi.Departure> {
        val deps = loadCache(ctx, id).departures.filter { it.expected > now - 30_000 }
        if (!cfg.isNearest) return deps.take(cfg.count)
        // Behold rekkefølgen på holdeplassene (etter avstand), og maks «count» avganger per holdeplass.
        return deps.groupBy { it.stopId }.values.flatMap { it.take(cfg.count) }
    }

    // ---------- Sist kjente posisjon (delt av alle widgets) ----------

    fun savePosition(ctx: Context, lat: Double, lon: Double, time: Long) {
        prefs(ctx).edit().putString("position", JSONObject().put("lat", lat).put("lon", lon).put("time", time).toString()).apply()
    }

    fun loadPosition(ctx: Context): Position? {
        val s = prefs(ctx).getString("position", null) ?: return null
        val j = JSONObject(s)
        return Position(j.getDouble("lat"), j.getDouble("lon"), j.getLong("time"))
    }

    fun delete(ctx: Context, id: Int) {
        prefs(ctx).edit().remove("cfg_$id").remove("cache_$id").apply()
    }

    /** Flytter oppsett og data til en ny widget-id (når hjemskjermen gir widgeten ny id). */
    fun move(ctx: Context, from: Int, to: Int) {
        if (from == to) return
        val p = prefs(ctx)
        val cfg = p.getString("cfg_$from", null) ?: return
        p.edit().putString("cfg_$to", cfg)
            .apply { p.getString("cache_$from", null)?.let { putString("cache_$to", it) } }
            .remove("cfg_$from").remove("cache_$from").commit()
    }

    /** Widget-id-er som har lagret oppsett. */
    fun configuredIds(ctx: Context): List<Int> =
        prefs(ctx).all.keys.mapNotNull { k -> k.removePrefix("cfg_").takeIf { k.startsWith("cfg_") }?.toIntOrNull() }

    /**
     * Gir widgets uten oppsett det «foreldreløse» oppsettet fra en widget-id som ikke finnes lenger.
     * Hjemskjermen kan gi en widget ny id (gjenoppretting, oppdatering) uten at appen varsles.
     */
    fun adoptOrphans(ctx: Context, liveIds: IntArray) {
        val live = liveIds.toSet()
        val orphans = configuredIds(ctx).filter { it !in live }.sortedDescending().toMutableList()
        if (orphans.isEmpty()) return
        liveIds.filter { loadConfig(ctx, it) == null }.sorted().forEach { id ->
            val from = orphans.removeFirstOrNull() ?: return
            move(ctx, from, id)
        }
    }
}
