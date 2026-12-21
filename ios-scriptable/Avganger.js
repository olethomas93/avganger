// Avganger – iOS-widget for Scriptable (https://scriptable.app)
// Sanntidsavganger for valgte linjer fra en holdeplass. Trykk på en avgang for å se bussen i kart.
// Data: Entur (NLOD) · Kart: Kartverket
//
// OPPSETT
// 1. Installer Scriptable fra App Store, lag et nytt skript som heter «Avganger» og lim inn hele denne filen.
// 2. Kjør skriptet i appen: søk opp holdeplass, velg antall avganger og kryss av linjene du vil se.
//    Til slutt kopieres en «parameter»-tekst til utklippstavlen.
// 3. Legg til en Scriptable-widget på hjemskjermen, hold på den → Rediger widget:
//      Script:     Avganger
//      When Interacting: Run Script
//      Parameter:  lim inn teksten (f.eks.  58366|31:A,37:D|6 )
//
// PARAMETERFORMAT:  <holdeplass-nr>|<linje>[:<plattform>],...|<antall>
//   58366              → alle avganger fra Jernbanetorget (NSR:StopPlace:58366)
//   58366|31,37        → linje 31 og 37, begge retninger
//   58366|31:A,37:D    → linje 31 fra plattform A og 37 fra plattform D (dvs. én retning)
//   58366|31:A|1       → bare neste avgang, i stort format
//   58366||8           → alle linjer, inntil 8 avganger
//   nær|2|3            → 2 nærmeste holdeplasser, 3 avganger fra hver (bruker posisjonen din)
//   nær|3|2|buss       → 3 nærmeste holdeplasser, bare buss
//   hjem|69.6463,18.9514|3   → de 3 neste reisene fra der du er til hjemmet (lages av oppsettet)
// iOS-widgets kan ikke skrolles: widgeten viser så mange avganger som får plass, inntil <antall>.

// Endre gjerne til noe som identifiserer deg, f.eks. "dittnavn-avgangswidget".
const CLIENT_NAME = "privat-avgangswidget";
const GRAPHQL_URL = "https://api.entur.io/journey-planner/v3/graphql";
const GEOCODER_URL = "https://api.entur.io/geocoder/v1/autocomplete";
const DEFAULT_COUNT = 5;

const COLORS = {
  bg: Color.dynamic(new Color("#F7F8FB"), new Color("#1B1C21")),
  row: Color.dynamic(new Color("#FFFFFF"), new Color("#26282E")),
  text: Color.dynamic(new Color("#1B1B1F"), new Color("#E8E8EC")),
  dim: Color.dynamic(new Color("#5F6368"), new Color("#A0A4AA")),
  delayed: Color.dynamic(new Color("#C25E00"), new Color("#FFB25B")),
  cancelled: Color.dynamic(new Color("#C62828"), new Color("#FF7A7A")),
  live: Color.dynamic(new Color("#1E8E3E"), new Color("#81C995")),
  mode: {
    bus: "D32F2F", coach: "7B1FA2", tram: "1976D2",
    metro: "EF6C00", rail: "2E7D32", water: "00838F",
  },
};

// ---------- Entur-API ----------

async function graphql(query, variables) {
  const req = new Request(GRAPHQL_URL);
  req.method = "POST";
  req.headers = { "ET-Client-Name": CLIENT_NAME, "Content-Type": "application/json" };
  req.body = JSON.stringify({ query, variables });
  const json = await req.loadJSON();
  if (json.errors && json.errors.length) throw new Error(json.errors[0].message);
  return json.data;
}

async function searchStops(text) {
  const url = `${GEOCODER_URL}?text=${encodeURIComponent(text)}&layers=venue&size=15&lang=no`;
  const req = new Request(url);
  req.headers = { "ET-Client-Name": CLIENT_NAME };
  const json = await req.loadJSON();
  const seen = new Set();
  return (json.features || [])
    .map(f => f.properties)
    .filter(p => p.id && p.id.startsWith("NSR:StopPlace:") && !seen.has(p.id) && seen.add(p.id));
}

const CALL_FIELDS = `
  expectedDepartureTime aimedDepartureTime realtime cancellation
  destinationDisplay { frontText }
  quay { id publicCode }
  serviceJourney { id line { id publicCode transportMode presentation { colour textColour } } }
  datedServiceJourney { id }`;

async function fetchDepartures(stopId, n) {
  const data = await graphql(`
    query($id: String!, $n: Int!) {
      stopPlace(id: $id) {
        name
        estimatedCalls(numberOfDepartures: $n, timeRange: 86400,
                       arrivalDeparture: departures, includeCancelledTrips: true) { ${CALL_FIELDS} }
      }
    }`, { id: stopId, n });
  if (!data.stopPlace) throw new Error("Fant ikke holdeplass " + stopId);
  return data.stopPlace;
}

async function fetchNearest(lat, lon, radius, maxStops, perStop, onlyBus) {
  const modes = onlyBus ? ", filterByModes: [bus, coach]" : "";
  const callModes = onlyBus ? ", whiteListedModes: [bus, coach]" : "";
  const data = await graphql(`
    query($lat: Float!, $lon: Float!, $dist: Float!, $n: Int!) {
      nearest(latitude: $lat, longitude: $lon, maximumDistance: $dist, maximumResults: 15,
              filterByPlaceTypes: [stopPlace], filterByInUse: true, multiModalMode: parent${modes}) {
        edges { node { distance place { ... on StopPlace { id name
          estimatedCalls(numberOfDepartures: $n, timeRange: 86400, arrivalDeparture: departures,
                         includeCancelledTrips: true${callModes}) { ${CALL_FIELDS} }
        } } } }
      }
    }`, { lat, lon, dist: radius, n: perStop + 2 });
  const seen = new Set();
  return (data.nearest?.edges || [])
    .map(e => ({ distance: Math.round(e.node.distance), stop: e.node.place }))
    .filter(x => x.stop && x.stop.estimatedCalls?.length && !seen.has(x.stop.id) && seen.add(x.stop.id))
    .slice(0, maxStops);
}

async function searchAddresses(text) {
  const req = new Request(`${GEOCODER_URL}?text=${encodeURIComponent(text)}&size=10&lang=no`);
  req.headers = { "ET-Client-Name": CLIENT_NAME };
  const json = await req.loadJSON();
  return (json.features || []).map(f => ({
    label: f.properties.label, lat: f.geometry.coordinates[1], lon: f.geometry.coordinates[0],
  }));
}

const TRIP_FIELDS = `
  tripPatterns { expectedStartTime expectedEndTime
    legs { mode distance expectedStartTime expectedEndTime aimedStartTime realtime
      line { publicCode transportMode presentation { colour textColour } }
      fromPlace { name quay { id publicCode stopPlace { id parent { id } } } }
      toPlace { name quay { publicCode } }
      serviceJourney { id } datedServiceJourney { id }
      fromEstimatedCall { destinationDisplay { frontText } cancellation }
    }
  }`;

async function tripQuery(from, to, n, viaStopId) {
  const via = viaStopId ? `, via: [{ visit: { stopLocationIds: ["${viaStopId}"] } }]` : "";
  const data = await graphql(`
    query($from: Location!, $to: Location!, $n: Int!) {
      trip(from: $from, to: $to, numTripPatterns: $n, walkReluctance: 2.0${via}) { ${TRIP_FIELDS} }
    }`, { from, to, n });
  return data.trip?.tripPatterns || [];
}

/** Holdeplassen du går på ved (forelder hvis den finnes). */
function boardingStop(t) {
  const sp = t.legs.find(l => l.line)?.fromPlace?.quay?.stopPlace;
  return sp ? (sp.parent?.id || sp.id) : null;
}

/**
 * Reiser hjem – også via holdeplasser litt lenger unna, siden det kan lønne seg å gå lenger til en
 * buss som kommer raskere hjem. Reiser som både går tidligere og er hjemme senere enn et annet
 * alternativ fjernes.
 */
async function fetchTripsHome(lat, lon, home, n) {
  const from = { coordinates: { latitude: lat, longitude: lon }, name: "Din posisjon" };
  const to = { coordinates: { latitude: home.lat, longitude: home.lon }, name: "Hjem" };
  const main = await tripQuery(from, to, n + 3).catch(() => []);
  let stops = [];
  try {
    const near = await graphql(`
      query($lat: Float!, $lon: Float!) {
        nearest(latitude: $lat, longitude: $lon, maximumDistance: 1000, maximumResults: 10,
                filterByPlaceTypes: [stopPlace], filterByInUse: true, multiModalMode: parent) {
          edges { node { place { ... on StopPlace { id } } } }
        }
      }`, { lat, lon });
    const used = new Set(main.map(boardingStop));
    stops = [...new Set((near.nearest?.edges || []).map(e => e.node?.place?.id).filter(Boolean))]
      .filter(id => !used.has(id)).slice(0, 4);
  } catch (e) { /* bare hovedsøket */ }
  const via = (await Promise.all(stops.map(id =>
    tripQuery(from, to, 3, id).then(r => r.filter(t => boardingStop(t) === id)).catch(() => [])))).flat();

  const seen = new Set();
  const all = [...main, ...via].filter(t => {
    const k = t.legs.map(l => `${l.mode}:${l.line?.publicCode}:${l.expectedStartTime}`).join("|");
    return seen.has(k) ? false : (seen.add(k), true);
  });
  const s = t => new Date(t.expectedStartTime).getTime(), e = t => new Date(t.expectedEndTime).getTime();
  return all
    .filter(b => !all.some(a => a !== b && s(a) >= s(b) && e(a) <= e(b) && (s(a) > s(b) || e(a) < e(b))))
    .sort((a, b) => s(a) - s(b))
    .slice(0, n);
}

/** Linjemerke: ferger/hurtigbåter får båtikon (de har ofte tomt eller langt internt rutenummer). */
function lineLabel(line) {
  const c = (line?.publicCode || "").trim();
  if (line?.transportMode === "water") return c && c.length <= 3 ? `⛴ ${c}` : "⛴";
  return c || "🚌";
}

/** Reisens steg som korte tekster: gange, linje med påstigning → avstigning, og bytter. */
function tripSteps(legs) {
  const out = [];
  let rides = 0;
  legs.forEach((l, i) => {
    const m = Math.round((new Date(l.expectedEndTime) - new Date(l.expectedStartTime)) / 60000);
    if (l.line) {
      const from = l.fromPlace?.name || "";
      const to = l.toPlace?.name || "";
      const quay = l.fromPlace?.quay?.publicCode ? ` ${l.mode === "water" ? "kai" : "pl."} ${l.fromPlace.quay.publicCode}` : "";
      const cancelled = l.fromEstimatedCall?.cancellation ? "✕ " : "";
      out.push(rides === 0
        ? `${cancelled}${lineLabel(l.line)} ${fmt.string(new Date(l.expectedStartTime))} ${from}${quay} → ${to}`
        : `bytt på ${from}${quay}: ${cancelled}${lineLabel(l.line)} → ${to}`);
      rides++;
    } else if (m >= 1) {
      out.push(`🚶 ${m} min`);
    }
  });
  return out;
}

// ---------- Parameter ----------

function parseParam(param) {
  if (!param || !param.trim()) return null;
  const parts = param.split("|").map(s => s.trim());
  if (/^(hjem|home)/i.test(parts[0])) {
    const [lat, lon] = (parts[1] || "").split(",").map(Number);
    return { home: { lat, lon }, count: Math.min(8, Math.max(1, parseInt(parts[2]) || 3)), filters: [] };
  }
  if (/^(nær|naer|near)/i.test(parts[0])) {
    return {
      nearest: true,
      maxStops: Math.min(5, Math.max(1, parseInt(parts[1]) || 2)),
      count: Math.min(10, Math.max(1, parseInt(parts[2]) || 3)),
      onlyBus: /buss|bus/i.test(parts[3] || ""),
      radius: 800,
      filters: [],
    };
  }
  const [stopPart, linePart, countPart] = parts;
  const stopId = stopPart.startsWith("NSR:") ? stopPart : `NSR:StopPlace:${stopPart}`;
  const filters = (linePart || "").split(",").map(s => s.trim()).filter(Boolean).map(s => {
    const [line, quay] = s.split(":").map(x => x.trim());
    return { line, quay: quay || null };
  });
  const count = Math.min(20, Math.max(1, parseInt(countPart) || DEFAULT_COUNT));
  return { stopId, filters, count };
}

function matches(call, filters) {
  if (!filters.length) return true;
  const line = call.serviceJourney.line.publicCode;
  const quay = call.quay.publicCode;
  return filters.some(f => f.line === line && (!f.quay || f.quay === quay));
}

const lineColor = line => line.presentation?.colour || COLORS.mode[line.transportMode] || COLORS.mode.bus;
const lineText = line => line.presentation?.textColour || "FFFFFF";

// ---------- Widget ----------

const fmt = new DateFormatter();
fmt.dateFormat = "HH:mm";

/** Hvor mange rader som får plass i hver widgetstørrelse. */
function capacity(family) {
  return { small: 3, medium: 3, large: 8, extraLarge: 8 }[family] || 3;
}

/** URL som åpner dette skriptet i Scriptable og viser bussen i kart. */
function mapUrl(c) {
  const line = c.serviceJourney.line;
  const q = {
    map: "1", sj: c.serviceJourney.id, dsj: c.datedServiceJourney?.id || "", quay: c.quay.id,
    line: line.publicCode || "", dest: c.destinationDisplay?.frontText || "",
    color: lineColor(line), text: lineText(line),
  };
  return `scriptable:///run/${encodeURIComponent(Script.name())}?` +
    Object.entries(q).map(([k, v]) => `${k}=${encodeURIComponent(v)}`).join("&");
}

async function buildNearestWidget(cfg, family) {
  const w = new ListWidget();
  w.backgroundColor = COLORS.bg;
  w.setPadding(12, 12, 10, 12);
  const now = Date.now();

  let groups = [], error = null;
  try {
    Location.setAccuracyToHundredMeters();
    const loc = await Location.current();
    groups = await fetchNearest(loc.latitude, loc.longitude, cfg.radius, cfg.maxStops, cfg.count, cfg.onlyBus);
  } catch (e) {
    error = (e.message || String(e)).includes("ocation") ? "Gi Scriptable tilgang til posisjon (Innstillinger → Personvern → Stedstjenester)." : (e.message || String(e));
  }

  const head = w.addStack();
  head.layoutHorizontally();
  const title = head.addText("📍 Nær deg");
  title.font = Font.boldSystemFont(family === "small" ? 13 : 15);
  title.textColor = COLORS.text;
  head.addSpacer();
  const upd = head.addText(fmt.string(new Date()));
  upd.font = Font.systemFont(10);
  upd.textColor = COLORS.dim;
  w.addSpacer(4);

  if (error || !groups.length) {
    const t = w.addText(error ? "⚠ " + error : "Ingen holdeplasser med avganger i nærheten");
    t.font = Font.systemFont(12);
    t.textColor = error ? COLORS.cancelled : COLORS.dim;
  }

  let rows = capacity(family) + (family === "large" || family === "extraLarge" ? 1 : 0);
  for (const g of groups) {
    if (rows <= 1) break;
    const sec = w.addStack();
    sec.layoutHorizontally();
    const n = sec.addText(g.stop.name);
    n.font = Font.boldSystemFont(11);
    n.textColor = Color.dynamic(new Color("#3558C8"), new Color("#B5C4FF"));
    n.lineLimit = 1;
    sec.addSpacer();
    const d = sec.addText(g.distance < 1000 ? `${g.distance} m` : `${(g.distance / 1000).toFixed(1)} km`);
    d.font = Font.systemFont(10);
    d.textColor = COLORS.dim;
    w.addSpacer(2);
    rows--;
    const calls = g.stop.estimatedCalls
      .filter(c => new Date(c.expectedDepartureTime).getTime() > now - 30000)
      .slice(0, Math.min(cfg.count, rows));
    calls.forEach(c => { addRow(w, c, now, family, false); w.addSpacer(3); rows--; });
    w.addSpacer(3);
  }
  const first = groups[0]?.stop.estimatedCalls[0];
  if (family === "small" && first) w.url = mapUrl(first);
  w.addSpacer();
  w.refreshAfterDate = new Date(now + 60 * 1000);
  return w;
}

async function buildHomeWidget(cfg, family) {
  const w = new ListWidget();
  w.backgroundColor = COLORS.bg;
  w.setPadding(12, 12, 10, 12);
  const now = Date.now();

  let trips = [], error = null, atHome = false;
  try {
    Location.setAccuracyToHundredMeters();
    const loc = await Location.current();
    const dLat = (loc.latitude - cfg.home.lat) * 111000;
    const dLon = (loc.longitude - cfg.home.lon) * 111000 * Math.cos(cfg.home.lat * Math.PI / 180);
    atHome = Math.hypot(dLat, dLon) < 250;
    if (!atHome) trips = await fetchTripsHome(loc.latitude, loc.longitude, cfg.home, cfg.count);
  } catch (e) {
    error = (e.message || String(e)).includes("ocation") ? "Gi Scriptable tilgang til posisjon." : (e.message || String(e));
  }

  const head = w.addStack();
  const title = head.addText("🏠 Hjem");
  title.font = Font.boldSystemFont(family === "small" ? 13 : 15);
  title.textColor = COLORS.text;
  head.addSpacer();
  const upd = head.addText(fmt.string(new Date()));
  upd.font = Font.systemFont(10);
  upd.textColor = COLORS.dim;
  w.addSpacer(6);

  if (error || atHome || !trips.length) {
    const t = w.addText(error ? "⚠ " + error : atHome ? "Du er hjemme 🏠" : "Fant ingen reiser hjem akkurat nå");
    t.font = Font.systemFont(13);
    t.textColor = error ? COLORS.cancelled : COLORS.dim;
  }

  const large = cfg.count === 1;
  trips.slice(0, capacity(family)).forEach((t, i) => {
    const first = t.legs.find(l => l.line);
    const row = w.addStack();
    row.layoutHorizontally();
    row.centerAlignContent();
    row.backgroundColor = COLORS.row;
    row.cornerRadius = 10;
    row.setPadding(large ? 10 : 5, 8, large ? 10 : 5, 10);

    const badge = row.addStack();
    badge.backgroundColor = first ? new Color("#" + lineColor(first.line)) : COLORS.row;
    badge.cornerRadius = 6;
    badge.setPadding(2, 5, 2, 5);
    badge.size = new Size(family === "small" ? 30 : 36, 20);
    badge.centerAlignContent();
    const bt = badge.addText(first ? lineLabel(first.line) : "🚶");
    bt.font = Font.boldSystemFont(12);
    bt.textColor = first ? new Color("#" + lineText(first.line)) : COLORS.text;
    row.addSpacer(8);

    const mid = row.addStack();
    mid.layoutVertically();
    const end = new Date(t.expectedEndTime);
    const top = mid.addText(first
      ? `${first.fromPlace.name} ${fmt.string(new Date(first.expectedStartTime))} → hjemme ${fmt.string(end)}`
      : `Gå hjem → hjemme ${fmt.string(end)}`);
    top.font = Font.semiboldSystemFont(family === "small" ? 11 : 12);
    top.textColor = COLORS.text;
    top.lineLimit = 1;
    if (family !== "small") {
      // Hvilken buss, hvor du går av og hvor du bytter – f.eks.
      // «🚶 4 min · 34 Jekta → Fagereng · bytt: 24 → Petersborggata · 🚶 3 min · 36 min»
      const steps = tripSteps(t.legs);
      const total = Math.round((end - new Date(t.expectedStartTime)) / 60000);
      const det = mid.addText([...steps, `${total} min`].join(" · "));
      det.font = Font.systemFont(10);
      det.textColor = COLORS.dim;
      det.lineLimit = family === "large" ? 3 : 2;
    }
    row.addSpacer();
    const leave = Math.floor((new Date(t.expectedStartTime) - now) / 60000);
    const rt = row.addText(leave <= 0 ? "gå nå" : leave < 60 ? `om ${leave} min` : fmt.string(new Date(t.expectedStartTime)));
    rt.font = Font.boldSystemFont(large ? 24 : 13);
    rt.textColor = leave <= 2 ? COLORS.delayed : COLORS.text;

    if (first) {
      // Gjenbruk kartet: lag et «estimatedCall»-lignende objekt for første buss.
      const call = {
        serviceJourney: { id: first.serviceJourney?.id, line: first.line },
        datedServiceJourney: first.datedServiceJourney,
        quay: first.fromPlace.quay || {},
        destinationDisplay: first.fromEstimatedCall?.destinationDisplay,
      };
      if (family === "small") { if (i === 0) w.url = mapUrl(call); } else row.url = mapUrl(call);
    }
    w.addSpacer(4);
  });
  w.addSpacer();
  w.refreshAfterDate = new Date(now + 60 * 1000);
  return w;
}

async function buildWidget(cfg, family) {
  if (cfg.home) return buildHomeWidget(cfg, family);
  if (cfg.nearest) return buildNearestWidget(cfg, family);
  const w = new ListWidget();
  w.backgroundColor = COLORS.bg;
  w.setPadding(12, 12, 10, 12);
  const now = Date.now();
  const large = cfg.count === 1;

  let stop, calls = [], error = null;
  try {
    stop = await fetchDepartures(cfg.stopId, cfg.filters.length ? 100 : cfg.count + 10);
    calls = stop.estimatedCalls
      .filter(c => matches(c, cfg.filters))
      .filter(c => new Date(c.expectedDepartureTime).getTime() > now - 30000)
      .slice(0, Math.min(cfg.count, capacity(family)));
  } catch (e) {
    error = e.message || String(e);
  }

  const head = w.addStack();
  head.layoutHorizontally();
  head.centerAlignContent();
  const title = head.addText(stop ? stop.name : "Avganger");
  title.font = Font.boldSystemFont(family === "small" ? 13 : 15);
  title.textColor = COLORS.text;
  title.lineLimit = 1;
  head.addSpacer();
  const upd = head.addText(fmt.string(new Date()));
  upd.font = Font.systemFont(10);
  upd.textColor = COLORS.dim;
  w.addSpacer(6);

  if (error) {
    const t = w.addText("⚠ " + error);
    t.font = Font.systemFont(12);
    t.textColor = COLORS.cancelled;
  } else if (!calls.length) {
    const t = w.addText("Ingen avganger de neste 24 timene");
    t.font = Font.systemFont(12);
    t.textColor = COLORS.dim;
  }

  calls.forEach((c, i) => {
    addRow(w, c, now, family, large);
    if (i < calls.length - 1) w.addSpacer(4);
  });
  // Liten widget kan bare ha én trykk-URL: åpne kartet for neste avgang.
  if (family === "small" && calls.length) w.url = mapUrl(calls[0]);

  w.addSpacer();
  // iOS bestemmer selv når widgeten faktisk oppdateres (typisk hvert 5.–15. minutt).
  w.refreshAfterDate = new Date(now + 60 * 1000);
  return w;
}

function addRow(w, c, now, family, large) {
  const row = w.addStack();
  row.layoutHorizontally();
  row.centerAlignContent();
  row.backgroundColor = COLORS.row;
  row.cornerRadius = 10;
  row.setPadding(large ? 10 : 5, 8, large ? 10 : 5, 10);
  if (family !== "small") row.url = mapUrl(c);

  const line = c.serviceJourney.line;
  const badge = row.addStack();
  badge.backgroundColor = new Color("#" + lineColor(line));
  badge.cornerRadius = 6;
  badge.setPadding(2, 5, 2, 5);
  badge.size = new Size(large ? 48 : family === "small" ? 30 : 36, large ? 28 : 20);
  badge.centerAlignContent();
  const lt = badge.addText(lineLabel(line));
  lt.font = Font.boldSystemFont(large ? 17 : 12);
  lt.textColor = new Color("#" + lineText(line));
  lt.minimumScaleFactor = 0.6;
  lt.lineLimit = 1;
  row.addSpacer(8);

  const expected = new Date(c.expectedDepartureTime);
  const delayMin = Math.round((expected - new Date(c.aimedDepartureTime)) / 60000);
  const minutes = Math.floor((expected.getTime() - now) / 60000);

  const mid = row.addStack();
  mid.layoutVertically();
  const dest = mid.addText(c.destinationDisplay?.frontText || "");
  dest.font = Font.semiboldSystemFont(large ? 16 : family === "small" ? 11 : 13);
  dest.textColor = c.cancellation ? COLORS.dim : COLORS.text;
  dest.lineLimit = 1;
  if (family !== "small") {
    const parts = [];
    if (c.quay.publicCode) parts.push(`${line.transportMode === "water" ? "Kai" : "Plattform"} ${c.quay.publicCode}`);
    parts.push((c.realtime ? "● " : "ca. ") + fmt.string(expected) + (delayMin >= 1 && !c.cancellation ? ` (+${delayMin})` : ""));
    const det = mid.addText(parts.join(" · "));
    det.font = Font.systemFont(10);
    det.textColor = delayMin >= 2 ? COLORS.delayed : c.realtime ? COLORS.live : COLORS.dim;
    det.lineLimit = 1;
  }
  row.addSpacer();

  const rel = c.cancellation ? "Innstilt"
    : minutes <= 0 ? "nå"
    : minutes < 60 ? `${minutes} min`
    : fmt.string(expected);
  const rt = row.addText(rel);
  rt.font = Font.boldSystemFont(large ? 26 : 14);
  rt.textColor = c.cancellation ? COLORS.cancelled : delayMin >= 2 ? COLORS.delayed : COLORS.text;
}

function placeholder(text) {
  const w = new ListWidget();
  w.backgroundColor = COLORS.bg;
  const t = w.addText(text);
  t.font = Font.systemFont(13);
  t.textColor = COLORS.text;
  return w;
}

// ---------- Kart (samme side som i Android-appen) ----------

async function showMap(params) {
  const inject = `<script>window.AVGANGER_PARAMS = ${JSON.stringify(params)};</script>`;
  const html = MAP_HTML.replace('<script src="https://unpkg.com/leaflet', inject + '<script src="https://unpkg.com/leaflet');
  const wv = new WebView();
  await wv.loadHTML(html, "https://avganger.local/");
  await wv.present(true);
}

// ---------- Oppsett i appen ----------

async function prompt(title, message, placeholderText, value) {
  const a = new Alert();
  a.title = title;
  a.message = message;
  a.addTextField(placeholderText, value || "");
  a.addAction("OK");
  a.addCancelAction("Avbryt");
  if ((await a.present()) === -1) return null;
  return a.textFieldValue(0);
}

async function choose(title, options) {
  const a = new Alert();
  a.title = title;
  options.forEach(o => a.addAction(o));
  a.addCancelAction("Avbryt");
  const i = await a.presentSheet();
  return i === -1 ? null : i;
}

async function setupNearest() {
  const stopsI = await choose("Hvor mange holdeplasser?", ["1", "2", "3", "4", "5"]);
  if (stopsI === null) return;
  const counts = [1, 2, 3, 4, 5];
  const ci = await choose("Avganger per holdeplass?", counts.map(String));
  if (ci === null) return;
  const busI = await choose("Transportmidler", ["Alle", "Bare buss"]);
  if (busI === null) return;
  const param = `nær|${stopsI + 1}|${counts[ci]}${busI === 1 ? "|buss" : ""}`;
  Pasteboard.copy(param);
  const w = await buildWidget(parseParam(param), "large");
  await w.presentLarge();
  await showMessage(`Parameteren «${param}» er kopiert.\n\nHold på Scriptable-widgeten → Rediger widget → velg dette skriptet, sett «When Interacting» til «Run Script» og lim inn i «Parameter».\n\nScriptable må ha tilgang til posisjon («Når appen er i bruk eller widgets»).`);
}

async function setupHome() {
  const text = await prompt("Hjemadresse", "Skriv gate og nummer", "f.eks. Storgata 10, Tromsø");
  if (!text) return;
  const places = await searchAddresses(text);
  if (!places.length) return showMessage("Fant ingen adresse for «" + text + "».");
  const pi = await choose("Velg hjemadresse", places.map(p => p.label));
  if (pi === null) return;
  const home = places[pi];
  const counts = [1, 2, 3, 4, 5];
  const ci = await choose("Hvor mange reiser?", counts.map(n => n === 1 ? "1 – neste reise i stort format" : `${n} reiser`));
  if (ci === null) return;
  const param = `hjem|${home.lat.toFixed(5)},${home.lon.toFixed(5)}|${counts[ci]}`;
  Pasteboard.copy(param);
  const w = await buildWidget(parseParam(param), "medium");
  await w.presentMedium();
  await showMessage(`Hjem: ${home.label}\n\nParameteren «${param}» er kopiert.\n\nHold på Scriptable-widgeten → Rediger widget → velg dette skriptet, sett «When Interacting» til «Run Script» og lim inn i «Parameter».`);
}

async function setup() {
  const kind = await choose("Hva skal widgeten vise?", ["🏠 Reise hjem", "📍 Nærmeste holdeplasser", "🔍 En bestemt holdeplass"]);
  if (kind === null) return;
  if (kind === 0) return setupHome();
  if (kind === 1) return setupNearest();
  const text = await prompt("Holdeplass", "Søk etter holdeplass", "f.eks. Jernbanetorget");
  if (!text) return;
  const stops = await searchStops(text);
  if (!stops.length) return showMessage("Fant ingen holdeplasser for «" + text + "».");
  const si = await choose("Velg holdeplass", stops.map(s => s.locality ? `${s.name}, ${s.locality}` : s.name));
  if (si === null) return;
  const stopId = stops[si].id;

  // Finn linje + plattform-kombinasjoner med destinasjoner det neste døgnet.
  const stop = await fetchDepartures(stopId, 300);
  const map = new Map();
  for (const c of stop.estimatedCalls) {
    const key = `${c.serviceJourney.line.publicCode}:${c.quay.publicCode || ""}`;
    if (!map.has(key)) map.set(key, { line: c.serviceJourney.line.publicCode, quay: c.quay.publicCode || null, dests: new Set() });
    map.get(key).dests.add(c.destinationDisplay?.frontText || "");
  }
  const options = [...map.values()].sort((a, b) =>
    (parseInt(a.line) || 1e9) - (parseInt(b.line) || 1e9) || a.line.localeCompare(b.line) || (a.quay || "").localeCompare(b.quay || ""));
  if (!options.length) return showMessage("Ingen avganger fra denne holdeplassen det neste døgnet.");

  const selected = new Set();
  while (true) {
    const a = new Alert();
    a.title = stop.name;
    a.message = "Trykk for å velge/fjerne linjer. Plattformen viser retningen. Ingen valgt = alle linjer.";
    a.addAction(`✅ Neste (${selected.size || "alle linjer"})`);
    options.forEach((o, i) => {
      const dests = [...o.dests].filter(Boolean).slice(0, 2).join(" / ");
      a.addAction(`${selected.has(i) ? "☑︎" : "☐"} ${o.line} → ${dests}${o.quay ? `  (${o.quay})` : ""}`);
    });
    a.addCancelAction("Avbryt");
    const i = await a.presentSheet();
    if (i === -1) return;
    if (i === 0) break;
    selected.has(i - 1) ? selected.delete(i - 1) : selected.add(i - 1);
  }

  const counts = [1, 2, 3, 4, 5, 6, 8, 10];
  const ci = await choose("Hvor mange avganger?", counts.map(n => n === 1 ? "1 – neste avgang i stort format" : `${n} avganger`));
  if (ci === null) return;
  const count = counts[ci];

  const nr = stopId.replace("NSR:StopPlace:", "");
  const lines = [...selected].map(i => options[i]).map(o => o.quay ? `${o.line}:${o.quay}` : o.line);
  const param = `${nr}|${lines.join(",")}|${count}`;
  Pasteboard.copy(param);

  const w = await buildWidget(parseParam(param), count > 3 ? "large" : "medium");
  await (count > 3 ? w.presentLarge() : w.presentMedium());
  await showMessage(`Parameteren «${param}» er kopiert.\n\nHold på Scriptable-widgeten → Rediger widget → velg dette skriptet, sett «When Interacting» til «Run Script» og lim inn i «Parameter».`);
}

async function showMessage(msg) {
  const a = new Alert();
  a.title = "Avganger";
  a.message = msg;
  a.addAction("OK");
  await a.present();
}

// Kartsiden (må stå før start-koden). Generert fra android/app/src/main/assets/map.html
// av build_map.py – ikke rediger for hånd.
const MAP_HTML = "<!DOCTYPE html>\n<html lang=\"no\">\n<head>\n<meta charset=\"utf-8\">\n<meta name=\"viewport\" content=\"width=device-width, initial-scale=1, maximum-scale=1, user-scalable=no, viewport-fit=cover\">\n<title>Bussen live</title>\n<link rel=\"stylesheet\" href=\"https://unpkg.com/leaflet@1.9.4/dist/leaflet.css\">\n<style>\n  :root {\n    --bg: #ffffff; --fg: #1b1b1f; --dim: #5f6368; --line: #d32f2f; --line-text: #fff;\n    --chip: #eef0f4; --shadow: 0 6px 24px rgba(0,0,0,.18); --ok: #1e8e3e; --warn: #c25e00;\n  }\n  @media (prefers-color-scheme: dark) {\n    :root { --bg: #1e1f24; --fg: #e8e8ec; --dim: #a0a4aa; --chip: #2b2d33; --shadow: 0 6px 24px rgba(0,0,0,.5); --ok: #81c995; --warn: #ffb25b; }\n  }\n  * { box-sizing: border-box; }\n  html, body { margin: 0; height: 100%; font-family: system-ui, -apple-system, \"Roboto\", sans-serif; background: var(--bg); color: var(--fg); }\n  #map { position: absolute; inset: 0; }\n  .leaflet-control-attribution { font-size: 9px; }\n  .leaflet-container { background: #f2f2f2; }\n  @media (prefers-color-scheme: dark) {\n    .tiles { filter: invert(1) hue-rotate(180deg) brightness(.85) contrast(.9); }\n    .leaflet-container { background: #1b1b1b; }\n    .leaflet-control-attribution { background: rgba(30,31,36,.8) !important; color: #aaa; }\n    .leaflet-control-attribution a { color: #ccc; }\n  }\n\n  .topbar { position: absolute; top: 12px; left: 12px; right: 12px; z-index: 1000; display: flex; gap: 8px; pointer-events: none; }\n  .fab { pointer-events: auto; width: 44px; height: 44px; border-radius: 22px; border: 0; background: var(--bg); color: var(--fg);\n         box-shadow: var(--shadow); font-size: 20px; display: grid; place-items: center; }\n  .fab.active { background: var(--line); color: var(--line-text); }\n  .spacer { flex: 1; }\n\n  .sheet { position: absolute; left: 0; right: 0; bottom: 0; z-index: 1000; background: var(--bg); border-radius: 20px 20px 0 0;\n           box-shadow: var(--shadow); padding: 14px 18px calc(16px + env(safe-area-inset-bottom)); }\n  .row { display: flex; align-items: center; gap: 12px; }\n  .badge { background: var(--line); color: var(--line-text); font-weight: 700; font-size: 18px; min-width: 48px; text-align: center;\n           border-radius: 8px; padding: 4px 8px; }\n  .dest { font-size: 18px; font-weight: 600; flex: 1; overflow: hidden; text-overflow: ellipsis; white-space: nowrap; }\n  .src { display: inline-flex; align-items: center; gap: 6px; font-size: 12px; color: var(--dim); background: var(--chip);\n         border-radius: 12px; padding: 3px 10px; margin-top: 10px; }\n  .dot { width: 8px; height: 8px; border-radius: 4px; background: var(--dim); }\n  .dot.live { background: var(--ok); animation: pulse 1.6s infinite; }\n  @keyframes pulse { 50% { opacity: .35; } }\n  .facts { display: grid; grid-template-columns: 1fr 1fr; gap: 10px; margin-top: 12px; }\n  .fact { background: var(--chip); border-radius: 12px; padding: 10px 12px; }\n  .fact .k { font-size: 11px; color: var(--dim); text-transform: uppercase; letter-spacing: .04em; }\n  .fact .v { font-size: 17px; font-weight: 700; margin-top: 2px; }\n  .fact .s { font-size: 12px; color: var(--dim); margin-top: 1px; white-space: nowrap; overflow: hidden; text-overflow: ellipsis; }\n  .late { color: var(--warn); }\n  .err { color: var(--warn); font-size: 13px; margin-top: 8px; }\n\n  .bus { display: grid; place-items: center; }\n  .bus .c { width: 38px; height: 38px; border-radius: 19px; background: var(--line); color: var(--line-text); font-weight: 800; font-size: 13px;\n            display: grid; place-items: center; border: 3px solid #fff; box-shadow: 0 2px 10px rgba(0,0,0,.35); }\n  .bus.est .c { opacity: .8; border-style: dashed; }\n  .bus .arrow { position: absolute; width: 0; height: 0; border-left: 7px solid transparent; border-right: 7px solid transparent;\n                border-bottom: 10px solid var(--line); top: -10px; left: 50%; margin-left: -7px; transform-origin: 7px 29px; }\n  .mystop { font-size: 11px; font-weight: 700; background: var(--bg); color: var(--fg); padding: 2px 6px; border-radius: 6px; box-shadow: var(--shadow); white-space: nowrap; }\n</style>\n</head>\n<body>\n<div id=\"map\"></div>\n\n<div class=\"topbar\">\n  <button class=\"fab\" id=\"back\" aria-label=\"Tilbake\">←</button>\n  <div class=\"spacer\"></div>\n  <button class=\"fab\" id=\"route\" aria-label=\"Vis hele ruten\">⤢</button>\n  <button class=\"fab active\" id=\"follow\" aria-label=\"Følg bussen\">◎</button>\n</div>\n\n<div class=\"sheet\">\n  <div class=\"row\">\n    <div class=\"badge\" id=\"badge\">–</div>\n    <div class=\"dest\" id=\"dest\">Laster …</div>\n  </div>\n  <div class=\"src\"><span class=\"dot\" id=\"dot\"></span><span id=\"source\">Henter posisjon …</span></div>\n  <div class=\"facts\">\n    <div class=\"fact\"><div class=\"k\" id=\"nextLabel\">Neste stopp</div><div class=\"v\" id=\"nextTime\">–</div><div class=\"s\" id=\"nextName\"></div></div>\n    <div class=\"fact\"><div class=\"k\" id=\"mineLabel\">Din avgang</div><div class=\"v\" id=\"mineTime\">–</div><div class=\"s\" id=\"mineName\"></div></div>\n  </div>\n  <div class=\"err\" id=\"err\" hidden></div>\n</div>\n\n<script src=\"https://unpkg.com/leaflet@1.9.4/dist/leaflet.js\"></script>\n<script>\n\"use strict\";\nconst CLIENT = \"privat-avgangswidget\";\nconst JP = \"https://api.entur.io/journey-planner/v3/graphql\";\nconst VEH = \"https://api.entur.io/realtime/v2/vehicles/graphql\";\n\n// Parametre fra Android-appen (Android.params) eller iOS/Scriptable (window.AVGANGER_PARAMS).\nconst P = new Map(Object.entries(window.AVGANGER_PARAMS || JSON.parse((window.Android && Android.params()) || \"{}\")));\nif (!window.Android) document.getElementById(\"back\").style.visibility = \"hidden\";\nconst SJ = P.get(\"sj\"), DSJ = P.get(\"dsj\"), MY_QUAY = P.get(\"quay\");\nconst COLOR = \"#\" + (P.get(\"color\") || \"D32F2F\"), TEXT = \"#\" + (P.get(\"text\") || \"FFFFFF\");\ndocument.documentElement.style.setProperty(\"--line\", COLOR);\ndocument.documentElement.style.setProperty(\"--line-text\", TEXT);\ndocument.getElementById(\"badge\").textContent = P.get(\"line\") || \"?\";\ndocument.getElementById(\"dest\").textContent = P.get(\"dest\") || \"\";\n\nconst $ = id => document.getElementById(id);\nconst hhmm = d => d.toLocaleTimeString(\"nb-NO\", { hour: \"2-digit\", minute: \"2-digit\" });\nconst mins = d => { const m = Math.round((d - Date.now()) / 60000); return m <= 0 ? \"nå\" : m < 60 ? `${m} min` : hhmm(d); };\n\n// ---------- Kart ----------\nconst dark = matchMedia(\"(prefers-color-scheme: dark)\").matches;\nconst map = L.map(\"map\", { zoomControl: false, attributionControl: true }).setView([59.91, 10.75], 13);\n// Kartverkets åpne gråtonekart (ingen nøkkel). I mørk modus inverteres flisene med CSS.\nL.tileLayer(\"https://cache.kartverket.no/v1/wmts/1.0.0/topograatone/default/webmercator/{z}/{y}/{x}.png\", {\n  maxZoom: 18, className: \"tiles\",\n  attribution: '&copy; <a href=\"https://www.kartverket.no/\">Kartverket</a> · Data: <a href=\"https://entur.no\">Entur</a>',\n}).addTo(map);\n\nlet follow = true;\n$(\"follow\").onclick = () => { follow = !follow; $(\"follow\").classList.toggle(\"active\", follow); if (follow && busPos) map.panTo(busPos); };\n$(\"route\").onclick = () => { follow = false; $(\"follow\").classList.remove(\"active\"); if (routeLine) map.fitBounds(routeLine.getBounds(), { padding: [40, 40] }); };\n$(\"back\").onclick = () => window.Android ? Android.close() : history.back();\nmap.on(\"dragstart\", () => { follow = false; $(\"follow\").classList.remove(\"active\"); });\n\n// ---------- API ----------\nasync function gql(url, query, variables) {\n  const r = await fetch(url, {\n    method: \"POST\",\n    headers: { \"Content-Type\": \"application/json\", \"ET-Client-Name\": CLIENT },\n    body: JSON.stringify({ query, variables }),\n  });\n  if (!r.ok) throw new Error(\"HTTP \" + r.status);\n  const j = await r.json();\n  if (j.errors && j.errors.length) throw new Error(j.errors[0].message);\n  return j.data;\n}\n\nfunction decodePolyline(str) {\n  let i = 0, lat = 0, lng = 0; const out = [];\n  while (i < str.length) {\n    for (const k of [0, 1]) {\n      let b, shift = 0, result = 0;\n      do { b = str.charCodeAt(i++) - 63; result |= (b & 0x1f) << shift; shift += 5; } while (b >= 0x20);\n      const d = (result & 1) ? ~(result >> 1) : (result >> 1);\n      if (k === 0) lat += d; else lng += d;\n    }\n    out.push([lat / 1e5, lng / 1e5]);\n  }\n  return out;\n}\n\nconst CALLS = `quay { id name latitude longitude }\n  aimedArrivalTime aimedDepartureTime expectedArrivalTime expectedDepartureTime\n  actualArrivalTime actualDepartureTime cancellation`;\n\nasync function loadJourney() {\n  if (!SJ && !DSJ) throw new Error(\"Mangler tur-ID – trykk ↻ i widgeten og prøv igjen\");\n  if (DSJ) {\n    const d = await gql(JP, `query($id: String!) { datedServiceJourney(id: $id) {\n        serviceJourney { pointsOnLink { points } } estimatedCalls { ${CALLS} } } }`, { id: DSJ });\n    if (d.datedServiceJourney) return { points: d.datedServiceJourney.serviceJourney.pointsOnLink?.points, calls: d.datedServiceJourney.estimatedCalls };\n  }\n  const d = await gql(JP, `query($id: String!) { serviceJourney(id: $id) {\n      pointsOnLink { points } estimatedCalls { ${CALLS} } } }`, { id: SJ });\n  if (!d.serviceJourney) throw new Error(\"Fant ikke turen\");\n  return { points: d.serviceJourney.pointsOnLink?.points, calls: d.serviceJourney.estimatedCalls };\n}\n\nconst VFIELDS = \"lastUpdated bearing location { latitude longitude } serviceJourney { id } datedServiceJourney { id }\";\nlet vehicleStrategy = null; // husker hvilken spørring som fant bussen\nasync function loadVehicle() {\n  const tries = vehicleStrategy ? [vehicleStrategy] : [\n    [\"serviceJourneyId\", SJ], [\"datedServiceJourneyId\", DSJ],\n  ];\n  for (const [arg, val] of tries) {\n    if (!val) continue;\n    try {\n      const d = await gql(VEH, `{ vehicles(${arg}: ${JSON.stringify(val)}) { ${VFIELDS} } }`, {});\n      const v = (d.vehicles || []).sort((a, b) => b.lastUpdated.localeCompare(a.lastUpdated))[0];\n      if (v) { vehicleStrategy = [arg, val]; return v; }\n    } catch (e) { /* argumentet støttes ikke / ingen data – prøv neste */ }\n  }\n  return null;\n}\n\n// ---------- Tegning ----------\nlet routeLine, routePts = [], cum = [], stops = [], calls = [], busMarker, busPos, myMarker;\n\nfunction buildRoute(points, callList) {\n  calls = callList;\n  routePts = points ? decodePolyline(points) : callList.map(c => [c.quay.latitude, c.quay.longitude]);\n  cum = [0];\n  for (let i = 1; i < routePts.length; i++) cum.push(cum[i - 1] + map.distance(routePts[i - 1], routePts[i]));\n\n  if (routeLine) routeLine.remove();\n  routeLine = L.polyline(routePts, { color: COLOR, weight: 5, opacity: .85 }).addTo(map);\n\n  // Plasser hvert stopp på ruten (monotont framover) så vi kan interpolere langs veien.\n  stops.forEach(s => s.marker.remove());\n  let from = 0;\n  stops = callList.map(c => {\n    const ll = [c.quay.latitude, c.quay.longitude];\n    let best = from, bestD = Infinity;\n    for (let i = from; i < routePts.length; i++) {\n      const d = map.distance(ll, routePts[i]);\n      if (d < bestD) { bestD = d; best = i; }\n    }\n    from = best;\n    const mine = c.quay.id === MY_QUAY;\n    const marker = L.circleMarker(ll, {\n      radius: mine ? 8 : 4, color: mine ? \"#fff\" : COLOR, weight: mine ? 3 : 2,\n      fillColor: mine ? COLOR : \"#fff\", fillOpacity: 1,\n    }).addTo(map).bindTooltip(c.quay.name, { direction: \"top\", offset: [0, -6] });\n    if (mine) marker.bindTooltip(`<span class=\"mystop\">${c.quay.name}</span>`, { permanent: true, direction: \"top\", offset: [0, -10], className: \"\", opacity: 1 });\n    return { call: c, dist: cum[best], marker };\n  });\n}\n\nconst t = s => s ? new Date(s) : null;\nconst depTime = c => t(c.actualDepartureTime) || t(c.expectedDepartureTime) || t(c.aimedDepartureTime);\nconst arrTime = c => t(c.actualArrivalTime) || t(c.expectedArrivalTime) || t(c.aimedArrivalTime) || depTime(c);\n\n/** Beregnet posisjon ut fra sanntidstidene: hvor langt mellom forrige og neste stopp bussen er nå. */\nfunction estimate(now) {\n  if (!stops.length) return null;\n  if (now < depTime(stops[0].call)) return { dist: stops[0].dist, idx: 0, state: \"start\" };\n  for (let i = 0; i < stops.length - 1; i++) {\n    const a = stops[i], b = stops[i + 1];\n    const dep = depTime(a.call), arr = arrTime(b.call);\n    if (now < arrTime(a.call)) return { dist: a.dist, idx: i, state: \"stop\" };\n    if (now <= dep) return { dist: a.dist, idx: i, state: \"stop\" };\n    if (now < arr) {\n      const f = Math.min(1, Math.max(0, (now - dep) / (arr - dep)));\n      return { dist: a.dist + f * (b.dist - a.dist), idx: i + 1, state: \"moving\" };\n    }\n  }\n  return { dist: stops[stops.length - 1].dist, idx: stops.length - 1, state: \"end\" };\n}\n\nfunction pointAt(dist) {\n  let i = cum.findIndex(c => c >= dist);\n  if (i <= 0) return routePts[Math.max(0, i)];\n  const f = (dist - cum[i - 1]) / ((cum[i] - cum[i - 1]) || 1);\n  return [routePts[i - 1][0] + f * (routePts[i][0] - routePts[i - 1][0]), routePts[i - 1][1] + f * (routePts[i][1] - routePts[i - 1][1])];\n}\n\nfunction busIcon(est, bearing) {\n  const arrow = bearing != null ? `<div class=\"arrow\" style=\"transform: rotate(${bearing}deg)\"></div>` : \"\";\n  return L.divIcon({ className: \"\", iconSize: [38, 38], iconAnchor: [19, 19],\n    html: `<div class=\"bus ${est ? \"est\" : \"\"}\">${arrow}<div class=\"c\">${P.get(\"line\") || \"\"}</div></div>` });\n}\n\nlet vehicle = null, firstFit = true;\nfunction draw() {\n  const now = new Date();\n  const est = estimate(now);\n  let pos, isGps = false;\n  const fresh = vehicle && (now - new Date(vehicle.lastUpdated)) < 3 * 60 * 1000;\n  if (fresh) { pos = [vehicle.location.latitude, vehicle.location.longitude]; isGps = true; }\n  else if (est && routePts.length) pos = pointAt(est.dist);\n  if (!pos) return;\n  busPos = pos;\n\n  if (!busMarker) busMarker = L.marker(pos, { zIndexOffset: 1000 }).addTo(map);\n  busMarker.setLatLng(pos).setIcon(busIcon(!isGps, isGps ? vehicle.bearing : null));\n\n  if (firstFit) {\n    firstFit = false;\n    const mine = stops.find(s => s.call.quay.id === MY_QUAY);\n    if (mine) map.fitBounds(L.latLngBounds([pos, mine.marker.getLatLng()]).pad(.35), { maxZoom: 16 });\n    else map.setView(pos, 15);\n  } else if (follow) map.panTo(pos, { animate: true });\n\n  // Infopanel\n  $(\"dot\").classList.toggle(\"live\", isGps);\n  if (isGps) {\n    const age = Math.round((now - new Date(vehicle.lastUpdated)) / 1000);\n    $(\"source\").textContent = `Live GPS · oppdatert ${age < 60 ? age + \" s\" : Math.round(age / 60) + \" min\"} siden`;\n  } else {\n    $(\"source\").textContent = est?.state === \"start\" ? \"Har ikke startet ennå · beregnet posisjon\"\n      : est?.state === \"end\" ? \"Fremme ved endeholdeplass\"\n      : \"Beregnet posisjon fra sanntidstider (selskapet deler ikke GPS)\";\n  }\n\n  // Venstre boks: før start viser vi når turen starter – eller, hvis den starter ved din holdeplass\n  // (typisk ferge), når den er fremme. Underveis: neste stopp.\n  const mine = stops.find(s => s.call.quay.id === MY_QUAY);\n  const last = stops[stops.length - 1];\n  let left = null, leftLabel = \"Neste stopp\", leftTime = null;\n  if (est?.state === \"start\" && stops.length) {\n    if (stops[0] === mine && last && last !== mine) { left = last; leftLabel = \"Fremme\"; leftTime = arrTime(last.call); }\n    else { left = stops[0]; leftLabel = \"Starter\"; leftTime = depTime(stops[0].call); }\n  } else if (est) {\n    left = stops[Math.min(est.idx + (est.state === \"stop\" ? 1 : 0), stops.length - 1)];\n    leftTime = left && arrTime(left.call);\n  }\n  if (left) {\n    $(\"nextLabel\").textContent = leftLabel;\n    $(\"nextTime\").textContent = mins(leftTime);\n    $(\"nextName\").textContent = `${left.call.quay.name} · ${hhmm(leftTime)}`;\n  }\n  if (mine) {\n    const d = depTime(mine.call), aimed = t(mine.call.aimedDepartureTime);\n    const passed = d < now - 30000;\n    $(\"mineLabel\").textContent = passed ? \"Har gått\" : \"Din avgang\";\n    $(\"mineTime\").textContent = passed ? hhmm(d) : mins(d);\n    $(\"mineTime\").classList.toggle(\"late\", aimed && d - aimed >= 120000);\n    const delay = aimed ? Math.round((d - aimed) / 60000) : 0;\n    $(\"mineName\").textContent = `${mine.call.quay.name} · ${hhmm(d)}${delay >= 1 ? ` (+${delay})` : \"\"}`;\n  }\n}\n\nfunction showError(e) { $(\"err\").hidden = false; $(\"err\").textContent = \"⚠ \" + (e.message || e); }\nfunction clearError() { $(\"err\").hidden = true; }\n\nasync function refreshJourney() {\n  try { const j = await loadJourney(); buildRoute(j.points, j.calls); clearError(); draw(); }\n  catch (e) { showError(e); }\n}\nasync function refreshVehicle() {\n  try { vehicle = await loadVehicle(); draw(); } catch (e) { /* GPS er valgfritt */ }\n}\n\n(async () => {\n  await refreshJourney();\n  await refreshVehicle();\n  setInterval(refreshVehicle, 5000);\n  setInterval(refreshJourney, 30000);\n  setInterval(draw, 1000);\n})();\n</script>\n</body>\n</html>\n";

// ---------- Start ----------

const query = args.queryParameters || {};
if (config.runsInWidget) {
  const cfg = parseParam(args.widgetParameter);
  const widget = cfg ? await buildWidget(cfg, config.widgetFamily)
                     : placeholder("Kjør skriptet i Scriptable-appen for å velge holdeplass og linjer.");
  Script.setWidget(widget);
} else if (query.map) {
  await showMap(query);
} else {
  await setup();
}
Script.complete();
