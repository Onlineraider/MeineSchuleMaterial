# Verstecken technischer Daten (ZW und „Stealth v1“) · Spezifikation

Status: **experimentell**, umgesetzt im Web-Client „MSDClient“ (`src/stealth.js`). Gedacht für jede andere Implementierung (z. B. die Android-App), damit beide Clients **drahtkompatibel** bleiben. Keine Serveränderungen: es sind normale Messenger-Nachrichten.

> **Zwei Verfahren, zwei Einstellungen (beide standardmäßig aus):**
> * **Nachrichten verstecken** → Verfahren **ZW** (§2a, Zero-Width wie parano-web) für E2E-Nachrichten, Schlüsselankündigungen und Datei-Verweise.
> * **Dateien unsichtbar senden** → Verfahren **VS** (§2, 1 Byte je Zeichen) für Dateiteile. Aus = bisheriges Format aus `file-to-text.md`.
> Der Name des Hilfs-Chats wird versteckt (VS, Art 4), sobald eine der beiden Optionen an ist. Empfangen funktioniert immer in allen Formaten.

## 1. Ziel
Die Funktionen E2E-Verschlüsselung (`e2e.md`), Datei-als-Text (`file-to-text.md`) und Schlüsselaustausch legen technische Marker (`⟦MSDF-…⟧`) und Nutzdaten in Nachrichtentexte. Normale Clients zeigen diese als Zeichensalat. Stealth v1 hängt sie als **unsichtbare Zeichen** hinter einen kurzen, lesbaren Text:

| Nachricht | Normaler Client sieht |
|---|---|
| E2E-Nachricht | `🔒 Verschlüsselte Nachricht` |
| Schlüsselankündigung (Hilfs-Chat) | `🔑 Schlüsselaustausch` |
| Datei-Verweis (Haupt-Chat) | `📦 name.pdf (12 KB) – Datei als Text` |
| Dateiteil (Hilfs-Chat) | `📦 Datenteil 3/12` |
| Name des Hilfs-Chats | `🛠 MSD-Client Hilfschat` |

**Grenzen (ehrlich):** Die Nachrichten bleiben sichtbar (eine leere Nachricht gäbe es nur mit Serverunterstützung). Der Hilfs-Chat steht weiterhin in der Chat-Liste normaler Clients, nur mit lesbarem Namen und ohne lesbaren Inhalt. Wer technisch nachschaut, kann die Zeichen finden; es ist **keine Verschlüsselung**.

## 2. Zeichenkodierung
Ein Byte `b` (0–255) wird **ein** Zeichen aus den 256 Variation Selectors (Unicode-Eigenschaft *Default_Ignorable*, werden nicht dargestellt):

* `b < 16` → `U+FE00 + b`
* sonst → `U+E0100 + (b − 16)`  (U+E0100 … U+E01EF)

Der Server (Messung Nov 2026, siehe `file-to-text.md` §1) gibt beliebige Unicode-Zeichen unverändert zurück. Clients **müssen** das beim Senden prüfen (§6).

## 2a. Verfahren ZW (parano-web-kompatibel)
Bit-Strom des Marker-Textes: je **UTF-16-Einheit** 16 Bit (MSB zuerst). Bit 1 → `U+200B`, Bit 0 → `U+200C`; zwischen allen Bits steht `U+200D` (genau wie `unicode_steganography.js` der Seite parano-web, Standardzeichen). Der Lauf wird hinter den lesbaren Text gehängt. Größe: **32 Zeichen je Textzeichen − 1** (E2E-Nachricht „Hallo“ ≈ 4 000 Zeichen).
* **Erkennung**: alle `U+200B/200C/200D` des Textes einsammeln (≥ 31), an `U+200D` trennen, jedes Stück muss genau ein Bit sein; der dekodierte Text muss mit `⟦MSDF-` beginnen (abgeschnittene Vorschau: mit einem Präfix davon), sonst ist es normaler Text (z. B. Emoji-Verbinder `👨‍👩‍👧`). Unvollständige letzte Einheit verwerfen.
* **Rückübersetzung**: `lesbarer Text (ohne ZW) + "\n" + dekodierter Marker` – identisch zum Alt-Format (wie Art 1). Ist der Marker nicht mit `⟧` abgeschlossen (abgeschnitten), nur den lesbaren Text.
* **Lange Nachrichten**: ist der Marker länger als `30000 / 32` Zeichen (≈ 937), wird automatisch das kompakte VS-Verfahren (Art 1) verwendet.
* **Kompatibilität**: die Seite parano-web kann unsere Nachrichten lesen (`decode` liefert den Marker) und wir ihre (`encode` mit beliebiger Position); `test/stealth.test.mjs` prüft beides mit deren Originalmodul (`test/fixtures`).

## 3. Nutzlast
```
'MSDF' (4 Byte: 4D 53 44 46) · Art (1 Byte) · Daten
```
Der unsichtbare Lauf steht **direkt hinter** dem lesbaren Text (oder allein). Empfänger suchen den ersten Lauf aus **mindestens 9** solcher Zeichen, dessen dekodierte Bytes mit `MSDF` beginnen. Einzelne Variation Selectors in normalem Text (z. B. `❤️`) bleiben unberührt. Abgeschnittene Läufe (serverseitig gekürzte Chat-Vorschau) werden ebenfalls erkannt.

| Art | Bedeutung | Daten | Rückübersetzung |
|---|---|---|---|
| 1 | Nachricht | UTF-8 des **Alt-Markers**, z. B. `⟦MSDF-E2E:1.…⟧`, `⟦MSDF-KEY:1.…⟧`, `⟦MSDF-REF:…⟧` | `sichtbarer Text + "\n" + Marker` – **identisch zum Alt-Format**, jeder bestehende Parser funktioniert unverändert |
| 2 | Name (Text ersetzt Namen) | UTF-8 | nur der Text |
| 3 | Dateiteil | `id` (6 ASCII-Bytes `[a-z0-9]`) · `i` (uint16 BE, ab 1) · `N` (uint16 BE) · Bytes | Teil ist `{id, i, N, bytes}`; Bytes = Ausschnitt des **Containers** aus `file-to-text.md` §3/§3a |
| 4 | Hilfs-Chat | 16 Byte: die Chat-GUID (Hex ohne Bindestriche) | Name `⟦MSDF-CH:<guid klein mit Bindestrichen>⟧` |

Ist der dekodierte Marker einer Art-1-Nachricht nicht mit `⟧` abgeschlossen (abgeschnitten), wird nur der lesbare Text verwendet.

## 4. Senden
* **E2E-Nachricht**: normal verschlüsseln (`e2e.md` §3), dann `lesbar = "🔒 Verschlüsselte Nachricht"`, Marker = Zeile `⟦MSDF-E2E:…⟧`, Art 1.
* **Schlüsselankündigung**: lesbar `🔑 Schlüsselaustausch`, Marker `⟦MSDF-KEY:1.<pub>.<flag>⟧`, Art 1.
* **Datei-Verweis**: erste Zeile (wie bisher) lesbar, Marker `⟦MSDF-REF:…⟧`, Art 1.
* **Dateiteile**: Container (v1/v2, CRC) unverändert **bytegenau** in Stücke zu `partBytes` Bytes teilen; Stück *i* wird `„📦 Datenteil i/N“` + Art 3. Der Web-Client wählt `partBytes = round(partCp × 2,5)` (gleiche Nachrichtenzahl wie der „Zeichen“-Modus). Kompression/CRC/Obergrenzen wie `file-to-text.md`.
* **Hilfs-Chat-Name**: `🛠 MSD-Client Hilfschat` + Art 4 (nur wenn die Chat-ID eine GUID ist; sonst Alt-Name).

## 5. Empfangen
Immer **beide** Formate verstehen (Alt-Format und Stealth). Nach dem Laden jeder Nachricht/jedes Chats: `content`, `contentTeaser`, `replyToMessage.content` mit Art 1/2 zurückübersetzen, `name` mit Art 2/4. Dateiteile (Art 3) direkt aus den Bytes lesen. Vorschauen und Benachrichtigungen zeigen nie die unsichtbaren Zeichen.

## 6. Schutz vor veränderndem Server
Nach dem Senden prüfen, dass der unsichtbare Lauf in der Serverantwort **zeichengleich** zurückkommt. Sonst: Funktion ausschalten, Nachricht löschen, im Alt-Format erneut senden (Dateien: abbrechen bzw. im Alt-Format neu erzeugen). Der Web-Client prüft jede Nachricht, bei Dateiteilen den ersten Teil, beim Hilfs-Chat den zurückgegebenen Namen.

## 7. Einstellungen
„Nachrichten verstecken“ (`localStorage msd-hide-msg`) und „Dateien unsichtbar senden“ (`msd-hide-files`), beide Standard **aus**. Aus = Alt-Format (z. B. für eine Android-App, die das Verfahren noch nicht versteht). Schlägt die Prüfung aus §6 fehl, schaltet der Client die betroffene Option selbst aus.

## 8. Testvektoren
`hideBytes(1, UTF-8("⟦A⟧"))` ergibt die Codepoints  
`E013D E0143 E0134 E0136 FE01 E01D2 E018F E0196 E0131 E01D2 E018F E0197`  
(`M S D F`, Art 1, `E2 9F A6 41 E2 9F A7`). Weitere Vektoren und Rundreisen: `test/stealth.test.mjs`.
