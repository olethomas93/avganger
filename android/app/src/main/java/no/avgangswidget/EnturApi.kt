package no.avgangswidget

import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.time.OffsetDateTime

/**
 * Minimal klient for Enturs åpne API-er (ingen API-nøkkel nødvendig).
 * - Geocoder: søk etter holdeplasser
 * - JourneyPlanner v3 (GraphQL): avganger fra en holdeplass
 *
 * Entur ber om at alle klienter sender headeren ET-Client-Name på formen "<organisasjon>-<app>".
 */
object EnturApi {
    // Endre gjerne til noe som identifiserer deg, f.eks. "dittnavn-avgangswidget".
    const val CLIENT_NAME = "privat-avgangswidget"

    private const val GRAPHQL_URL = "https://api.entur.io/journey-planner/v3/graphql"
    private const val GEOCODER_URL = "https://api.entur.io/geocoder/v1/autocomplete"

    data class Stop(val id: String, val name: String, val locality: String?)

    /** Et sted fra adressesøk (f.eks. hjemadresse). */
    data class Place(val label: String, val lat: Double, val lon: Double)

    /** Én etappe i en reise: gange eller en tur med et transportmiddel. */
    data class Leg(
        val mode: String,
        val publicCode: String?,
        val color: String?,
        val textColor: String?,
        val fromName: String,
        val quayId: String?,
        val quayCode: String?,
        val destination: String?,
        val serviceJourneyId: String?,
        val datedServiceJourneyId: String?,
        val start: Long,
        val aimedStart: Long,
        val end: Long,
        val realtime: Boolean,
        val cancelled: Boolean,
        val distance: Int,
        /** Holdeplassen etappen ender på (der du går av / bytter). */
        val toName: String = "",
        val toQuayCode: String? = null,
        /** Holdeplassen (StopPlace) du går på ved – brukes bare mens reisene sammenlignes. */
        val fromStopPlaceId: String? = null,
    ) {
        // Ferger mangler ofte linjenummer, så transportmiddelet avgjør – ikke om det finnes et nummer
        val isTransit get() = mode !in setOf("foot", "bicycle", "car", "scooter", "")
    }

    /** Et reisealternativ fra posisjonen din til hjemmet. */
    data class Trip(val start: Long, val end: Long, val legs: List<Leg>) {
        val firstTransit get() = legs.firstOrNull { it.isTransit }
        val firstStopPlaceId get() = firstTransit?.fromStopPlaceId
    }

    /** En linje som går fra en bestemt plattform (quay) på holdeplassen – plattformen gir retningen. */
    data class LineChoice(
        val lineId: String,
        val publicCode: String,
        val mode: String,
        val quayId: String,
        val quayCode: String?,
        val destinations: List<String>,
        val color: String? = null,
        val textColor: String? = null,
    )

    data class Departure(
        val lineId: String,
        val publicCode: String,
        val mode: String,
        val destination: String,
        val quayId: String,
        val quayCode: String?,
        val expected: Long,
        val aimed: Long,
        val realtime: Boolean,
        val cancelled: Boolean,
        val color: String? = null,
        val textColor: String? = null,
        val serviceJourneyId: String? = null,
        val datedServiceJourneyId: String? = null,
        // Bare i «nærmeste holdeplasser»-modus:
        val stopId: String? = null,
        val stopName: String? = null,
        val distance: Int? = null,
    )

    fun searchStops(text: String): List<Stop> {
        val q = URLEncoder.encode(text, "UTF-8")
        val json = JSONObject(get("$GEOCODER_URL?text=$q&layers=venue&size=15&lang=no"))
        val features = json.optJSONArray("features") ?: return emptyList()
        return (0 until features.length()).mapNotNull { i ->
            val p = features.getJSONObject(i).getJSONObject("properties")
            val id = p.optString("id")
            if (!id.startsWith("NSR:StopPlace:")) null
            else Stop(id, p.optString("name"), p.optString("locality").ifBlank { null })
        }.distinctBy { it.id }
    }

    /** Adressesøk (gater, steder, holdeplasser) – brukes til hjemadresse. */
    fun searchAddresses(text: String): List<Place> {
        val q = URLEncoder.encode(text, "UTF-8")
        val json = JSONObject(get("$GEOCODER_URL?text=$q&size=10&lang=no"))
        val features = json.optJSONArray("features") ?: return emptyList()
        return (0 until features.length()).mapNotNull { i ->
            val f = features.getJSONObject(i)
            val c = f.optJSONObject("geometry")?.optJSONArray("coordinates") ?: return@mapNotNull null
            Place(f.getJSONObject("properties").optString("label"), c.getDouble(1), c.getDouble(0))
        }.distinctBy { it.label }
    }

    /** Reisealternativer fra en posisjon til hjemmet, sortert etter avreise. */
    private val TRIP_FIELDS = """
        tripPatterns { expectedStartTime expectedEndTime
          legs { mode distance expectedStartTime expectedEndTime aimedStartTime realtime
            line { publicCode transportMode presentation { colour textColour } }
            fromPlace { name quay { id publicCode stopPlace { id parent { id } } } }
            toPlace { name quay { publicCode } }
            serviceJourney { id } datedServiceJourney { id }
            fromEstimatedCall { destinationDisplay { frontText } cancellation }
          }
        }
    """.trimIndent()

    /** Hvor langt unna en holdeplass kan ligge for å bli prøvd som alternativ (meter). */
    private const val ALT_STOP_RADIUS = 1000.0
    private const val ALT_STOPS = 4

    /**
     * Reiser hjem. Entur straffer gange hardt og foreslår helst nærmeste holdeplass. Derfor spør vi også via
     * holdeplassene i nærheten: det kan lønne seg å gå litt lenger til en buss som kommer raskere hjem.
     * Til slutt fjernes reiser der et annet alternativ både går senere og kommer like tidlig eller før frem.
     */
    fun tripsHome(lat: Double, lon: Double, home: Place, count: Int): List<Trip> {
        fun loc(la: Double, lo: Double, name: String? = null) = JSONObject()
            .put("coordinates", JSONObject().put("latitude", la).put("longitude", lo))
            .apply { if (name != null) put("name", name) }
        val from = loc(lat, lon, "Din posisjon")
        val to = loc(home.lat, home.lon, home.label)

        val main = runCatching { tripQuery(from, to, count + 3, null) }
        val alternatives = runCatching { nearbyStopIds(lat, lon) }.getOrDefault(emptyList())
            .let { ids ->
                // Holdeplasser som allerede er med i hovedsøket trenger ikke eget søk
                val used = main.getOrNull().orEmpty().mapNotNull { it.firstStopPlaceId }.toSet()
                ids.filter { it !in used }.take(ALT_STOPS)
            }
        val pool = java.util.concurrent.Executors.newFixedThreadPool(ALT_STOPS.coerceAtLeast(1))
        val viaTrips = try {
            pool.invokeAll(alternatives.map { stopId ->
                java.util.concurrent.Callable {
                    runCatching { tripQuery(from, to, 3, stopId) }.getOrDefault(emptyList())
                        // Bare reiser der du går til holdeplassen og går på der – ikke kjører innom den
                        .filter { it.firstStopPlaceId == stopId }
                }
            }, 20, java.util.concurrent.TimeUnit.SECONDS).flatMap { f -> runCatching { f.get() }.getOrDefault(emptyList()) }
        } finally {
            pool.shutdownNow()
        }

        val all = main.getOrElse { if (viaTrips.isEmpty()) throw it else emptyList() } + viaTrips
        val unique = all.distinctBy { t -> t.legs.joinToString("|") { "${it.mode}:${it.publicCode}:${it.start}" } }
        // Pareto: dropp en reise hvis en annen går senere (eller samtidig) og er hjemme før (eller samtidig)
        val best = unique.filter { b ->
            unique.none { a -> a !== b && a.start >= b.start && a.end <= b.end && (a.start > b.start || a.end < b.end) }
        }
        return best.sortedBy { it.start }.take(count)
    }

    private fun nearbyStopIds(lat: Double, lon: Double): List<String> {
        val query = """
            query(${'$'}lat: Float!, ${'$'}lon: Float!, ${'$'}dist: Float!) {
              nearest(latitude: ${'$'}lat, longitude: ${'$'}lon, maximumDistance: ${'$'}dist, maximumResults: 10,
                      filterByPlaceTypes: [stopPlace], filterByInUse: true, multiModalMode: parent) {
                edges { node { place { ... on StopPlace { id } } } }
              }
            }
        """.trimIndent()
        val edges = graphql(query, JSONObject().put("lat", lat).put("lon", lon).put("dist", ALT_STOP_RADIUS))
            .getJSONObject("data").optJSONObject("nearest")?.optJSONArray("edges") ?: return emptyList()
        return (0 until edges.length()).mapNotNull {
            edges.getJSONObject(it).optJSONObject("node")?.optJSONObject("place")?.optString("id")?.ifBlank { null }
        }.distinct()
    }

    private fun tripQuery(from: JSONObject, to: JSONObject, n: Int, viaStopId: String?): List<Trip> {
        val viaArg = if (viaStopId != null) ", via: [{ visit: { stopLocationIds: [\"$viaStopId\"] } }]" else ""
        val query = """
            query(${'$'}from: Location!, ${'$'}to: Location!, ${'$'}n: Int!) {
              trip(from: ${'$'}from, to: ${'$'}to, numTripPatterns: ${'$'}n, walkReluctance: 2.0$viaArg) {
                $TRIP_FIELDS
              }
            }
        """.trimIndent()
        val vars = JSONObject().put("from", from).put("to", to).put("n", n)
        val patterns = graphql(query, vars).getJSONObject("data").optJSONObject("trip")
            ?.optJSONArray("tripPatterns") ?: return emptyList()

        return (0 until patterns.length()).map { i ->
            val p = patterns.getJSONObject(i)
            val legs = p.getJSONArray("legs")
            Trip(
                start = parseTime(p.getString("expectedStartTime")),
                end = parseTime(p.getString("expectedEndTime")),
                legs = (0 until legs.length()).map { j ->
                    val l = legs.getJSONObject(j)
                    val line = l.optJSONObject("line")
                    val quay = l.optJSONObject("fromPlace")?.optJSONObject("quay")
                    val call = l.optJSONObject("fromEstimatedCall")
                    Leg(
                        mode = l.optString("mode"),
                        publicCode = line?.optString("publicCode")?.ifBlank { null },
                        color = line?.let { colour(it, "colour") } ?: line?.optString("transportMode")?.let(LineColors::fallbackHex),
                        textColor = line?.let { colour(it, "textColour") },
                        fromName = l.optJSONObject("fromPlace")?.optString("name").orEmpty(),
                        quayId = quay?.optString("id")?.ifBlank { null },
                        quayCode = quay?.optString("publicCode")?.ifBlank { null },
                        destination = call?.optJSONObject("destinationDisplay")?.optString("frontText"),
                        serviceJourneyId = l.optJSONObject("serviceJourney")?.optString("id"),
                        datedServiceJourneyId = l.optJSONObject("datedServiceJourney")?.optString("id"),
                        start = parseTime(l.getString("expectedStartTime")),
                        aimedStart = parseTime(l.optString("aimedStartTime").ifBlank { l.getString("expectedStartTime") }),
                        end = parseTime(l.getString("expectedEndTime")),
                        realtime = l.optBoolean("realtime"),
                        cancelled = call?.optBoolean("cancellation") == true,
                        distance = l.optDouble("distance", 0.0).toInt(),
                        toName = l.optJSONObject("toPlace")?.optString("name").orEmpty(),
                        toQuayCode = l.optJSONObject("toPlace")?.optJSONObject("quay")?.optString("publicCode")?.ifBlank { null },
                        fromStopPlaceId = quay?.optJSONObject("stopPlace")?.let { sp ->
                            sp.optJSONObject("parent")?.optString("id")?.ifBlank { null } ?: sp.optString("id").ifBlank { null }
                        },
                    )
                },
            )
        }
    }

    /** Linjer + plattformer ved en holdeplass, med eksempler på destinasjoner det neste døgnet. */
    fun lineChoices(stopId: String): List<LineChoice> {
        val query = """
            query(${'$'}id: String!) {
              stopPlace(id: ${'$'}id) {
                quays { id publicCode lines { id publicCode transportMode presentation { colour textColour } } }
                estimatedCalls(numberOfDepartures: 300, timeRange: 86400, arrivalDeparture: departures) {
                  destinationDisplay { frontText }
                  quay { id publicCode }
                  serviceJourney { line { id publicCode transportMode presentation { colour textColour } } }
                }
              }
            }
        """.trimIndent()
        val stop = graphql(query, JSONObject().put("id", stopId))
            .getJSONObject("data").optJSONObject("stopPlace") ?: return emptyList()

        data class Key(val lineId: String, val quayId: String)
        val choices = LinkedHashMap<Key, LineChoice>()

        val calls = stop.optJSONArray("estimatedCalls") ?: JSONArray()
        for (i in 0 until calls.length()) {
            val c = calls.getJSONObject(i)
            val line = c.getJSONObject("serviceJourney").getJSONObject("line")
            val quay = c.getJSONObject("quay")
            val key = Key(line.getString("id"), quay.getString("id"))
            val dest = c.optJSONObject("destinationDisplay")?.optString("frontText").orEmpty()
            val existing = choices[key]
            choices[key] = LineChoice(
                lineId = key.lineId,
                publicCode = line.optString("publicCode"),
                mode = line.optString("transportMode"),
                quayId = key.quayId,
                quayCode = quay.optString("publicCode").ifBlank { null },
                destinations = ((existing?.destinations ?: emptyList()) + dest).filter { it.isNotBlank() }.distinct(),
                color = colour(line, "colour"),
                textColor = colour(line, "textColour"),
            )
        }
        // Ta også med linjer som ikke har avganger det neste døgnet.
        val quays = stop.optJSONArray("quays") ?: JSONArray()
        for (i in 0 until quays.length()) {
            val q = quays.getJSONObject(i)
            val lines = q.optJSONArray("lines") ?: continue
            for (j in 0 until lines.length()) {
                val l = lines.getJSONObject(j)
                val key = Key(l.getString("id"), q.getString("id"))
                choices.getOrPut(key) {
                    LineChoice(key.lineId, l.optString("publicCode"), l.optString("transportMode"),
                        key.quayId, q.optString("publicCode").ifBlank { null }, emptyList(),
                        colour(l, "colour"), colour(l, "textColour"))
                }
            }
        }
        return choices.values.sortedWith(
            compareBy<LineChoice>({ it.publicCode.takeWhile(Char::isDigit).toIntOrNull() ?: Int.MAX_VALUE },
                { it.publicCode }, { it.quayCode ?: "" })
        )
    }

    /** Henter avganger og filtrerer på valgte linje/plattform-kombinasjoner (tom liste = alle). */
    fun departures(stopId: String, selections: List<Store.Selection>, count: Int): List<Departure> {
        val lineIds = selections.map { it.lineId }.distinct()
        val whiteList = if (lineIds.isEmpty()) "" else ", whiteListed: { lines: ${'$'}lines }"
        val query = """
            query(${'$'}id: String!, ${'$'}n: Int!${if (lineIds.isEmpty()) "" else ", ${'$'}lines: [ID!]"}) {
              stopPlace(id: ${'$'}id) {
                estimatedCalls(numberOfDepartures: ${'$'}n, timeRange: 86400, arrivalDeparture: departures,
                               includeCancelledTrips: true$whiteList) {
                  expectedDepartureTime aimedDepartureTime realtime cancellation
                  destinationDisplay { frontText }
                  quay { id publicCode }
                  serviceJourney { id line { id publicCode transportMode presentation { colour textColour } } }
                  datedServiceJourney { id }
                }
              }
            }
        """.trimIndent()
        val vars = JSONObject().put("id", stopId).put("n", (if (selections.isEmpty()) count + 5 else count * 4 + 10).coerceAtMost(200))
        if (lineIds.isNotEmpty()) vars.put("lines", JSONArray(lineIds))

        val calls = graphql(query, vars).getJSONObject("data").optJSONObject("stopPlace")
            ?.optJSONArray("estimatedCalls") ?: return emptyList()

        return (0 until calls.length()).map { i -> parseCall(calls.getJSONObject(i)) }
            .filter { d ->
            selections.isEmpty() || selections.any { s -> s.lineId == d.lineId && (s.quayId == null || s.quayId == d.quayId) }
        }.sortedBy { it.expected }.take(count)
    }

    private val CALL_FIELDS = """
        expectedDepartureTime aimedDepartureTime realtime cancellation
        destinationDisplay { frontText }
        quay { id publicCode }
        serviceJourney { id line { id publicCode transportMode presentation { colour textColour } } }
        datedServiceJourney { id }
    """

    /**
     * Avganger fra holdeplassene nærmest en posisjon, sortert etter avstand.
     * Holdeplasser uten avganger det neste døgnet hoppes over.
     */
    fun nearestDepartures(lat: Double, lon: Double, radius: Int, maxStops: Int, perStop: Int, onlyBus: Boolean): List<Departure> {
        val modes = if (onlyBus) ", filterByModes: [bus, coach]" else ""
        val modeFilter = if (onlyBus) ", whiteListedModes: [bus, coach]" else ""
        val query = """
            query(${'$'}lat: Float!, ${'$'}lon: Float!, ${'$'}dist: Float!, ${'$'}n: Int!) {
              nearest(latitude: ${'$'}lat, longitude: ${'$'}lon, maximumDistance: ${'$'}dist, maximumResults: 15,
                      filterByPlaceTypes: [stopPlace], filterByInUse: true, multiModalMode: parent$modes) {
                edges { node { distance place { ... on StopPlace { id name
                  estimatedCalls(numberOfDepartures: ${'$'}n, timeRange: 86400, arrivalDeparture: departures,
                                 includeCancelledTrips: true$modeFilter) { $CALL_FIELDS }
                } } } }
              }
            }
        """.trimIndent()
        val vars = JSONObject().put("lat", lat).put("lon", lon).put("dist", radius.toDouble()).put("n", perStop + 2)
        val edges = graphql(query, vars).getJSONObject("data").optJSONObject("nearest")
            ?.optJSONArray("edges") ?: return emptyList()

        val result = mutableListOf<Departure>()
        var stops = 0
        val seen = mutableSetOf<String>()
        for (i in 0 until edges.length()) {
            if (stops >= maxStops) break
            val node = edges.getJSONObject(i).getJSONObject("node")
            val place = node.optJSONObject("place") ?: continue
            val id = place.optString("id")
            if (id.isBlank() || !seen.add(id)) continue
            val calls = place.optJSONArray("estimatedCalls") ?: continue
            if (calls.length() == 0) continue
            val dist = node.optDouble("distance", 0.0).toInt()
            val deps = (0 until calls.length()).map {
                parseCall(calls.getJSONObject(it)).copy(stopId = id, stopName = place.optString("name"), distance = dist)
            }.sortedBy { it.expected }.take(perStop)
            result += deps
            stops++
        }
        return result
    }

    private fun parseCall(c: JSONObject): Departure {
        val line = c.getJSONObject("serviceJourney").getJSONObject("line")
        val quay = c.getJSONObject("quay")
        return Departure(
            lineId = line.getString("id"),
            publicCode = line.optString("publicCode"),
            mode = line.optString("transportMode"),
            destination = c.optJSONObject("destinationDisplay")?.optString("frontText").orEmpty(),
            quayId = quay.getString("id"),
            quayCode = quay.optString("publicCode").ifBlank { null },
            expected = parseTime(c.getString("expectedDepartureTime")),
            aimed = parseTime(c.getString("aimedDepartureTime")),
            realtime = c.optBoolean("realtime"),
            cancelled = c.optBoolean("cancellation"),
            color = colour(line, "colour"),
            textColor = colour(line, "textColour"),
            serviceJourneyId = c.getJSONObject("serviceJourney").optString("id").ifBlank { null },
            datedServiceJourneyId = c.optJSONObject("datedServiceJourney")?.optString("id")?.ifBlank { null },
        )
    }

    /** Linjefarge fra Entur ("E60000") eller null. */
    private fun colour(line: JSONObject, field: String): String? =
        line.optJSONObject("presentation")?.optString(field)?.takeIf { it.matches(Regex("[0-9A-Fa-f]{6}")) }

    private fun parseTime(s: String) = OffsetDateTime.parse(s).toInstant().toEpochMilli()

    private fun graphql(query: String, variables: JSONObject): JSONObject {
        val body = JSONObject().put("query", query).put("variables", variables).toString()
        val json = JSONObject(request(GRAPHQL_URL, body))
        json.optJSONArray("errors")?.let { errs ->
            if (errs.length() > 0) throw RuntimeException(errs.getJSONObject(0).optString("message", "GraphQL-feil"))
        }
        return json
    }

    private fun get(url: String) = request(url, null)

    private fun request(url: String, postBody: String?): String {
        val conn = URL(url).openConnection() as HttpURLConnection
        try {
            conn.connectTimeout = 8_000
            conn.readTimeout = 12_000
            conn.setRequestProperty("ET-Client-Name", CLIENT_NAME)
            conn.setRequestProperty("Accept", "application/json")
            if (postBody != null) {
                conn.requestMethod = "POST"
                conn.doOutput = true
                conn.setRequestProperty("Content-Type", "application/json")
                conn.outputStream.use { it.write(postBody.toByteArray(Charsets.UTF_8)) }
            }
            val code = conn.responseCode
            val stream = if (code in 200..299) conn.inputStream else conn.errorStream
            val text = stream?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }.orEmpty()
            if (code !in 200..299) throw RuntimeException("HTTP $code fra Entur")
            return text
        } finally {
            conn.disconnect()
        }
    }
}
