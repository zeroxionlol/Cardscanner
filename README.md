# Cardscanner

Android-App zum Scannen von Pokémon-Karten: Karte fotografieren, die App erkennt sie,
zeigt den aktuellen Cardmarket-Preis und speichert Foto und Karte in deiner Sammlung.

## Funktionen

- **Scannen** – Foto mit der Kamera (oder aus der Galerie). Die Texterkennung läuft direkt
  auf dem Handy und liest Kartenname und Kartennummer – als `125/197` oder, bei Promos und
  Energien ohne Setgröße, als Set-Kürzel mit Nummer (`MEP DE 094`). Die untersten Kartenzeilen
  werden dafür vergrößert gelesen, egal wo die Karte im Foto liegt. Die App sucht dazu die Karte im
  Foto und richtet sie gerade, auch wenn sie schräg, quer oder auf dem Kopf liegt. Bleibt die Nummer
  auf Holo- und Full-Art-Karten unlesbar, folgen weitere Durchgänge gegen Farbreflexe und Glanz.
- **Zuordnung** – Aus Nummer, Setgröße oder Set-Kürzel und Name wird die Karte gesucht; die
  Pokédex-Nummer (`Nr. 0103`) hilft, wenn der Name nicht passt. Fehlt eine neue Karte in der
  deutschen Datenbank, wird der englische Eintrag genommen. Bei mehreren Treffern wählst du aus
  (beim Jubiläums-Nachdruck fragt die App direkt nach dem 30-Jahre-Logo); findet die App nichts, kannst du
  nach dem Namen suchen.
- **Bildvergleich** – Ist die Nummer nicht lesbar, vergleicht die App das Motiv auf dem Foto mit den
  Bildern gleichnamiger Karten. Dafür lädt sie höchstens 40 kleine Kartenbilder; dein Foto bleibt
  auf dem Handy.
- **Cardmarket-Preis** – Preistrend, günstigstes Angebot sowie Durchschnitt über 1, 7 und 30 Tage,
  getrennt für Normal und Holo/Reverse.
- **Sammlung** – Deine Fotos, Anzahl pro Karte, Gesamtwert, Suche und Sortierung.
- **Preise aktualisieren** – Ein Button für die ganze Sammlung, einer pro Karte. Im WLAN kommen
  alle Preise in einem Zug aus dem Preisführer von Cardmarket, unterwegs Karte für Karte über TCGdex.
- **Kategorien** – Eigene Kategorien (z. B. „Lenas Karten“). Oben in der Kamera wählst du per
  Dropdown, in welche Kategorie die nächsten Scans kommen. Liegt eine gescannte Karte dort schon,
  zeigt das Scan-Ergebnis es an; andere Kategorien zählen dabei nicht.
- **Export und Import** – Über das Pfeil-Symbol auf der Wert-Kachel sicherst du die ganze Sammlung mit
  Fotos, Kategorien und Bindern in eine Datei und holst sie auf demselben oder einem neuen Handy zurück.
  Vor dem Import zeigt die App, was neu ist. Karten und Binder, die auf dem Handy anders sind als in der
  Datei, ersetzt sie nur, wenn du es ausdrücklich wählst; gelöscht wird beim Import nichts.
- **Farbwelten** – Klassik, Feuer, Wasser, Pflanze, Elektro, Psycho oder Neutral: über das Paletten-Symbol
  auf der Wert-Kachel umschalten. Die App färbt sich um und zeigt animierte Motive im Hintergrund
  (Wellen und Blasen, Flammen und Funken, Gras und Blätter, Blitze, Wellenringe, Glitzer).
  Neutral ist die ruhige Variante: Grautöne, keine Motive, keine Animationen.
- **Binder** – Binder mit eigenem Coverfoto aus der Galerie und 2 × 2, 3 × 3 oder 4 × 3 Taschen
  pro Seite. Eine leere Tasche antippen und eine Karte aus der Sammlung einstecken; lange drücken
  zum Verschieben, Seiten hinzufügen und entfernen.

## Woher die Preise kommen

Cardmarket vergibt derzeit keine neuen API-Zugänge. Die App nutzt deshalb zwei freie Quellen:

- Die [TCGdex-API](https://tcgdex.dev) liefert die Kartendaten (Name, Set, Nummer, Bild) und zu jeder
  Karte die Cardmarket-Produktnummer samt Preisen.
- Den öffentlichen Preisführer von Cardmarket, eine täglich erneuerte Datei mit den Preisen aller
  Pokémon-Produkte. Beim Aktualisieren der Sammlung lädt die App sie im WLAN einmal am Tag (rund 16 MB)
  und liest daraus die Preise aller Karten, deren Produktnummer bekannt ist. Über Mobilfunk bleibt es
  bei einzelnen Abfragen an TCGdex; nur wenn TCGdex nicht antwortet, wird die Datei auch dort geladen.

Die Preise sind also Tageswerte von Cardmarket (Euro), keine Live-Angebote.

## Installieren

Jeder Push auf `main` baut die App automatisch (GitHub Actions) und legt sie unter
**Releases → latest** als `Cardscanner.apk` ab. Auf dem Handy herunterladen, öffnen und
die Installation aus dieser Quelle erlauben.

Alle Builds sind mit demselben Schlüssel signiert (`app/debug.keystore`), damit sich
Updates über die alte Version installieren lassen und die Sammlung erhalten bleibt.

## Selbst bauen

```
./gradlew assembleDebug
```

Die APK liegt danach in `app/build/outputs/apk/debug/`.

## Aufbau

| Ordner | Inhalt |
| --- | --- |
| `app/src/main/java/.../data` | Kartenmodelle, TCGdex-Client, Speicherung der Sammlung |
| `app/src/main/java/.../scan` | Fotoimport, Texterkennung, Auswertung des Kartentexts, Kartensuche |
| `app/src/main/java/.../ui` | Oberfläche (Jetpack Compose, Material 3) |

Die Sammlung liegt nur auf dem Gerät (App-Speicher), es gibt kein Konto und keinen eigenen Server.
Die Exportdatei ist ein ZIP mit `sammlung.json` und den Fotos in `photos/` und `covers/`.

Dies ist ein privates Fan-Projekt und steht in keiner Verbindung zu Nintendo, The Pokémon Company oder Cardmarket.
