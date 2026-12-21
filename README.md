# Avgangswidget – sanntidsavganger fra Entur

Hjemskjerm-widget som viser de neste avgangene for **valgte linjer (og retninger)** fra én holdeplass.
Data kommer fra Enturs åpne API (JourneyPlanner v3 + Geocoder) og dekker hele Norge.
Du trenger ingen API-nøkkel. Dataene er lisensiert under NLOD.

| Plattform | Mappe | Teknologi |
|---|---|---|
| Android | `android/` | Native Kotlin-app (AppWidget + WorkManager) |
| iOS | `ios-scriptable/Avganger.js` | Skript for gratisappen [Scriptable](https://scriptable.app). Du trenger ikke Mac eller Xcode |

Retning velges via **plattform** (quay): linje 31 fra plattform A og linje 31 fra plattform D går i hver sin retning.

---

## Android

### Bygg og installer
Du trenger Android SDK (Android Studio eller cmdline-tools) og JDK 17+.

```powershell
cd android
# første gang: godta SDK-lisensene (Android Studio gjør det automatisk)
sdkmanager --licenses
.\gradlew.bat assembleDebug          # APK: app\build\outputs\apk\debug\app-debug.apk
.\gradlew.bat installDebug           # installerer på tilkoblet telefon (USB-feilsøking på)
```

Du kan også åpne `android/` i Android Studio og trykke Run.

### Bruk
1. Hold fingeren på hjemskjermen, velg **Widgets** og dra **Avganger** ut. Du kan også åpne appen og trykke «Legg widget på hjemskjermen».
2. Søk opp holdeplassen, velg **antall avganger** (1–20) og kryss av linje/plattform-kombinasjonene. Trykk så **Lagre widget**.
3. I widgeten kan du:
   - **trykke på en avgang** for å se bussen i kart
   - **skrolle** i listen når det er flere avganger enn det er plass til
   - trykke på **holdeplassnavnet** for å endre oppsettet
   - trykke ↻ for å oppdatere nå

Med **1 avgang** vises den neste avgangen i stort format.

**Reise hjem:** velg «🏠 Reise hjem» i oppsettet og søk opp hjemadressen din. Widgeten viser de neste reisealternativene
fra der du er til hjemmet:
- når du må gå («om 8 min»)
- hvilken buss du tar og fra hvilken holdeplass
- bytter og gangetapper («🚶 2 min · 28 · 🚶 5 min»)
- når du er hjemme

Trykk på et alternativ for å se bussen du skal ta i kartet. Er du nærmere enn 250 m fra hjemmet, står det «Du er hjemme 🏠».
Posisjonen hentes på samme måte som for nærmeste holdeplasser: bare mens appen er i bruk, så trykk ↻ for ny posisjon.

**Nærmeste holdeplasser:** velg «📍 Nærmeste holdeplasser» øverst i oppsettet. Velg så antall holdeplasser (1–5), maks avstand og
antall avganger per holdeplass, og om du bare vil se buss. Avgangene vises under hver holdeplass med avstanden ved siden av.
Appen bruker bare posisjon *mens appen er i bruk*. Trykk ↻ i widgeten for å hente ny posisjon. De automatiske oppdateringene
bruker siste kjente posisjon.
Linjemerkene får linjens egen farge fra Entur. Uten farge brukes en farge per transportmiddel.
Widgeten følger telefonens fargetema (Material You) og mørk modus.

**Oppdatering:** minuttene teller ned hvert minutt mens skjermen er på. Nye data hentes høyst hvert 3. minutt mens du bruker telefonen,
og ellers hvert 15. minutt i bakgrunnen.
Oransje betyr forsinket mer enn 2 min, med forsinkelsen i parentes. Grønn prikk betyr sanntidsdata, og «ca.» betyr rutetid.

### Kart med bussens posisjon
- **Live GPS** når selskapet deler kjøretøyposisjoner via Entur, for eksempel Troms, AtB og Skyss. Bussen oppdateres hvert 5. sekund, og pilen viser kjøreretningen.
- **Beregnet posisjon** når selskapet ikke deler GPS (for eksempel Ruter). Ut fra sanntidstidene beregner kartet hvor langt bussen har kommet mellom to stopp, og plasserer den langs ruten. Markøren er stiplet.
- Kartet viser hele ruten i linjens farge, alle stopp og din holdeplass, og under kartet når bussen er ved neste stopp og ved din holdeplass.
- ◎ følger bussen, og ⤢ viser hele ruten.

Bakgrunnskart: Kartverkets åpne gråtonekart, uten nøkkel. Kartsiden ligger i `android/app/src/main/assets/map.html`.

---

## iOS (Scriptable)

1. Installer **Scriptable** fra App Store.
2. Lag et nytt skript som heter **`Avganger`** og lim inn innholdet i `ios-scriptable/Avganger.js`.
3. **Kjør skriptet i appen.** Søk opp holdeplassen, velg linjer og antall avganger. En parametertekst kopieres da til utklippstavlen.
4. Legg en Scriptable-widget (liten, middels eller stor) på hjemskjermen. Hold på den, velg **Rediger widget** og sett:
   - Script: `Avganger`
   - When Interacting: **Run Script**
   - Parameter: lim inn teksten

Parameterformat: `<holdeplass-nr>|<linje>[:<plattform>],...|<antall>`, for eksempel:

- `58366`: alle avganger fra Jernbanetorget
- `58366|31,37`: linje 31 og 37 i begge retninger
- `58366|31:A,37:D|6`: bare plattform A for linje 31 og plattform D for linje 37, inntil 6 avganger
- `58366|31:A|1`: bare neste avgang, i stort format
- `nær|2|3`: de 2 nærmeste holdeplassene, 3 avganger fra hver. Scriptable må ha tilgang til posisjon.
- `nær|3|2|buss`: de 3 nærmeste holdeplassene, bare buss
- `hjem|69.64629,18.95137|3`: de 3 neste reisene hjem. Kjør skriptet og velg «Reise hjem» for å lage denne parameteren fra en adresse.

Holdeplassnummeret er tallet i `NSR:StopPlace:<nr>`, som du ser i URL-en på entur.no.
**Trykk på en avgang** for å åpne det samme kartet som på Android. På liten widget åpnes kartet for neste avgang.
iOS-widgets kan ikke skrolle, så widgeten viser så mange avganger som får plass: 3 på middels og 8 på stor.
iOS bestemmer selv hvor ofte widgeten oppdateres, vanligvis hvert 5.–15. minutt.

> Kartsiden er bygd inn i `Avganger.js`. Kjør `python ios-scriptable/build_map.py` etter at du har endret `map.html`.

---

## Entur-klientnavn
Entur ber om at alle klienter sender `ET-Client-Name` på formen `<organisasjon>-<app>`.
Standardverdien er `privat-avgangswidget`. Du kan endre den i
`android/app/src/main/java/no/avgangswidget/EnturApi.kt` (`CLIENT_NAME`) og øverst i `Avganger.js`.

---

## Publisering på Google Play
```powershell
cd android
.\gradlew.bat bundleRelease assembleRelease
# AAB (last opp til Play): app\build\outputs\bundle\release\app-release.aab
# APK (signert, for direkte installasjon): app\build\outputs\apk\release\app-release.apk
```
- Pakkenavn: `com.northei.avganger`. Debug-bygg får `.debug` på slutten, så de kan ligge ved siden av.
- Signering leser `android/keystore.properties` og `android/keystore/upload.jks`. Begge holdes utenfor git. **Ta sikkerhetskopi av dem.**
- Øk `versionCode` (og `versionName`) i `android/app/build.gradle.kts` for hver ny opplasting.
- Butikktekst, svar til datasikkerhetsskjemaet og personvernerklæring ligger i `play/`.

---

## Last ned
- Google Play: https://play.google.com/store/apps/details?id=com.northei.avganger
- APK direkte: https://olethomas93.github.io/avganger/avganger.apk

## Personvern
Personvernerklæringen ligger i [`docs/personvern.html`](docs/personvern.html) og serveres med GitHub Pages
(Settings → Pages → «Deploy from a branch», `main`, mappen `/docs`):
**https://olethomas93.github.io/avganger/personvern.html**

## Lisens
[MIT](LICENSE). Data: Entur (NLOD). Kart: © Kartverket. Kartbibliotek: Leaflet (BSD-2).
