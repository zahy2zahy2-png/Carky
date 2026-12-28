# Čárky – aplikace pro Android (.apk) · verze 12.7 (28. 12. 2026)

Uvnitř běží stejná aplikace jako v Chrome (`app/src/main/assets/carky-demo.html`). Navíc:

1. **Čtečka RFID na USB** (přes OTG redukci) – STM32 Black Pill, ESP32-C3, ESP-WROOM-32 (CP2102), ESP32D (CH340). Funguje od Androidu 5, tedy i na **Androidu 8.1**.
2. Po připojení čtečky se Android zeptá „Otevřít aplikaci Čárky?“ – zaškrtněte **Ve výchozím nastavení používat** a už se ptát nebude.
3. **Ukládání souborů** (záloha, synchronizace souborem, export CSV) do **Stažené soubory / Carky**.
4. Načtení souboru, kamera pro čárové kódy a QR párování, celá obrazovka, nezhasíná, **Zpět** se musí stisknout 2× (aby se terminál nezavřel omylem).

Data (hosté, objednávky…) jsou uložena uvnitř aplikace. **Odinstalování aplikace data smaže** – předtím NASTAVENÍ → uložit soubor.

---

## A) Sestavení bez instalace čehokoliv – GitHub (doporučeno, ~10 min)

1. Přihlaste se na **github.com** (účet zdarma).
2. Vpravo nahoře **+ → New repository** → název třeba `carky-android` → **Private** → Create repository.
3. Na stránce repozitáře klepněte na **uploading an existing file**.
4. Z rozbaleného zipu přetáhněte do okna **obsah** složky `carky-android` (složky `app`, `gradle` a soubory `build.gradle`, `settings.gradle`, `gradle.properties`, …) → dole **Commit changes**.
5. Složka `.github` je na Macu skrytá a přetažením se nenahraje. Proto: **Add file → Create new file**, do názvu napište přesně `.github/workflows/build.yml` a do obsahu zkopírujte text souboru `build.yml` (je níže) → **Commit changes**.
6. Nahoře záložka **Actions** – běží „Sestavit APK“ (asi 5–8 min). Zelená fajfka = hotovo.
7. Klepněte na doběhlý běh → dole **Artifacts → carky-apk** → stáhne se zip s `app-debug.apk`.

Obsah `.github/workflows/build.yml`:
```yaml
name: Sestavit APK
on:
  push:
  workflow_dispatch:
jobs:
  build:
    runs-on: ubuntu-latest
    steps:
      - uses: actions/checkout@v4
      - uses: actions/setup-java@v4
        with:
          distribution: temurin
          java-version: '17'
      - uses: gradle/actions/setup-gradle@v3
        with:
          gradle-version: '8.7'
      - name: Sestavení
        run: gradle assembleDebug --no-daemon
      - uses: actions/upload-artifact@v4
        with:
          name: carky-apk
          path: app/build/outputs/apk/debug/*.apk
```

Když sestavení skončí červeně: klepněte na běh → „build“ → rozbalte červený krok a pošlete mi text chyby.

## B) Sestavení v Android Studiu (velká instalace, několik GB)

1. Nainstalujte **Android Studio** (developer.android.com/studio).
2. **Open** → vyberte složku `carky-android` → nechte doběhnout synchronizaci (stáhne Gradle a SDK).
3. Menu **Build → Build App Bundle(s) / APK(s) → Build APK(s)** → „locate“ → `app-debug.apk`.

## Instalace do tabletu (Android 8.1)

1. `app-debug.apk` dostaňte do tabletu (flash disk přes OTG, e-mail, Google Disk) do složky **Download**.
2. V aplikaci **Soubory** klepněte na `app-debug.apk`.
3. Android se zeptá na povolení instalace z neznámých zdrojů → **Nastavení** → povolit pro aplikaci Soubory → zpět → **Instalovat**.
4. Spusťte **Čárky** (ikona půllitru).
5. Povolte přístup k úložišti a kameře (kvůli zálohám a čárovým kódům).
6. Připojte čtečku přes **OTG redukci** (datový kabel!) → „Otevřít aplikaci Čárky?“ → zaškrtnout **Ve výchozím nastavení** → OK.
7. V aplikaci: S-04 → NASTAVENÍ → čtečky (O-17) – čtečka ČT-xxxx se objeví sama (případně **+ připojit čtečku (USB)**) → funkce **hlavní (SKLO)**.

## Poznámky

1. Aktualizace aplikace (nové `carky-demo.html`): nahradit soubor v `app/src/main/assets/`, zvýšit `versionCode` v `app/build.gradle`, znovu sestavit a nainstalovat přes starou verzi – **data zůstanou** (stejný podpis = stejné sestavení na stejném GitHubu / počítači).
2. Debug APK je podepsané testovacím klíčem – pro test stačí. Pro ostrý provoz připravím podepsané „release“ sestavení.
3. Když by sestavení hlásilo, že nenajde `usb-serial-for-android`, v `app/build.gradle` změňte verzi na `3.8.1` (nebo `v3.7.0`).
4. Ladění: Chrome na počítači → `chrome://inspect` ukáže stránku z tabletu (tablet přes USB s ladicím režimem).
