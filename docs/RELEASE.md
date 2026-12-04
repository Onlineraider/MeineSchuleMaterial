# Release veröffentlichen

Der Workflow `.github/workflows/release.yml` baut bei einem Tag `vX.Y.Z` eine **signierte Release-APK** (mit R8-Verkleinerung), prüft die Signatur und legt ein GitHub-Release mit APK und SHA-256 an.

## Versionsnummern
Aus dem Tag `v1.4.2` wird `versionName = 1.4.2` und `versionCode = 10402` (Major·10000 + Minor·100 + Patch). Der Code steigt damit mit jeder neuen Version, wie Android es für Updates verlangt. Minor und Patch müssen kleiner als 100 sein. Tags mit Zusatz (`v1.5.0-beta1`) werden als Vorabversion markiert.

## Einmalig: eigenen Schlüssel erzeugen
**Lokal auf deinem Rechner** (der Schlüssel soll nie in ein Repository oder ein Chat-Fenster):

```bash
keytool -genkeypair -v -keystore meineschule-release.jks -alias meineschule \
  -keyalg RSA -keysize 4096 -validity 10000
```
Passwörter notieren und die `.jks` zusätzlich sicher sichern (Passwortmanager/Backup). **Geht der Schlüssel verloren, können installierte Apps nicht mehr aktualisiert werden.**

## Einmalig: Secrets setzen
Repository → Settings → Secrets and variables → Actions (oder mit `gh`):

```bash
base64 -w0 meineschule-release.jks | gh secret set RELEASE_KEYSTORE_BASE64 -R Onlineraider/MeineSchuleMaterial
gh secret set RELEASE_KEYSTORE_PASSWORD -R Onlineraider/MeineSchuleMaterial
gh secret set RELEASE_KEY_ALIAS         -R Onlineraider/MeineSchuleMaterial   # z. B. meineschule
gh secret set RELEASE_KEY_PASSWORD      -R Onlineraider/MeineSchuleMaterial
```
(`MSD_ORIGIN` ist optional und wie im CI-Workflow vorbelegt.)

## Neue Version
```bash
git tag v1.0.0 && git push origin v1.0.0
```
Oder in GitHub: Actions → *Release* → *Run workflow* und den Tag eintragen. Nach wenigen Minuten steht das Release mit `MeineSchule-Expressive-v1.0.0.apk` bereit.

Der Workflow bricht mit einer klaren Fehlermeldung ab, wenn Secrets fehlen oder der Tag nicht zu `vX.Y.Z` passt. Der Schlüssel liegt nur während des Laufs im temporären Verzeichnis des Runners und wird danach gelöscht.

Hinweis: Der normale CI-Build (`android.yml`) prüft zusätzlich, dass sich die Release-Variante (R8) unsigniert bauen lässt.
