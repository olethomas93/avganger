# Google Play – butikkoppføring (forslag)

**Appnavn (maks 30 tegn):** Avganger – buss i sanntid

**Kort beskrivelse (maks 80 tegn):**
Widget med sanntidsavganger for dine linjer – og se bussen live i kartet.

**Full beskrivelse:**
Avganger gir deg de neste avgangene fra holdeplassen din rett på hjemskjermen, med sanntidsdata for hele Norge.

• «Reise hjem»: neste buss hjem fra der du er, med bytter og når du er hjemme
• «Nærmeste holdeplasser»: avganger fra holdeplassene der du er akkurat nå
• Velg holdeplass, linjer og retning: bare avgangene du faktisk bruker
• Velg hvor mange avganger du vil se, fra én stor «neste buss» til en lang liste du kan skrolle i
• Trykk på en avgang for å se bussen i kartet: live GPS der selskapet deler den, ellers beregnet posisjon ut fra sanntid
• Forsinkelser og innstilte avganger vises tydelig
• Linjene vises i sine egne farger, og widgeten følger telefonens fargetema og mørk modus
• Ingen konto, ingen reklame, ingen sporing

Data: Entur (NLOD). Kart: © Kartverket.
Appen er ikke laget av eller tilknyttet Entur.

**Kategori:** Kart og navigasjon (eller Reise og lokalt)

---

## Datasikkerhet (Data safety), svar
- Samler appen inn brukerdata? **Ja: posisjon (omtrentlig og nøyaktig)**, bare i «nærmeste holdeplasser»-modus
  - Formål: **Appfunksjonalitet**
  - Behandles midlertidig (ephemeral): **Ja**. Den sendes til Entur for å finne holdeplasser og lagres ikke på noen server.
  - Valgfritt for brukeren: **Ja**, appen virker uten posisjon med fast holdeplass
  - Deles med tredjeparter: **Nei** (sendes til Entur bare for å utføre handlingen brukeren ba om)
- Er data kryptert under overføring? **Ja** (bare HTTPS)
- Kan brukeren be om sletting? Ikke relevant: ingen data lagres utenfor telefonen

## Andre skjema i Play Console
- Annonser: **Nei**
- Målgruppe: **13+** (eller 18+ for å unngå krav for barn)
- Innholdsvurdering: fyll ut spørreskjemaet (ingen voldsomt innhold → «Alle»)
- Tilgang til appen: alle funksjoner er tilgjengelige uten innlogging
- Tillatelser: INTERNET og posisjon (mens appen er i bruk). **Ingen** bakgrunnsposisjon, så du trenger ikke fylle ut skjemaet for bakgrunnsposisjon.

## Grafikk du trenger
- Appikon 512×512: `icon-512.png` (ferdig)
- Funksjonsgrafikk 1024×500: må lages
- Minst 2 skjermbilder fra telefon: ta skjermbilder av widgeten og kartet
