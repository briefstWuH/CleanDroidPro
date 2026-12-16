# CleanDroid Pro — Natives Android-Projekt (Android 14+ (API 34/35) / Google Pixel 8 Pro)

Vollständig offline arbeitende native Android-App zur sicheren Speicherbereinigung ohne Root-Zwang, ohne Werbung, ohne Telemetrie und ohne `INTERNET`-Berechtigung.

## Architektur & Sicherheitsgarantien

- **Kotlin + Jetpack Compose + Material 3 (Dark Mode) + MVVM + Coroutines**
- **Room Database** (`cleandroid_pro_offline.db`) für Bereinigungshistorie, Statistiken und Ausschlussliste
- **WorkManager** (`ScheduledCleanWorker`) für optionale tägliche/wöchentliche sichere Bereinigung
- **Shizuku API 13.1.5** via `ICleanDroidShellService.aidl` + `CleanDroidShizukuUserService` (UID 2000 ohne Root)
- **Strikte Shell-Allowlist** (`ShellCommandValidator`): erlaubt ausschließlich `pm clear --user 0 --cache-only <pkg>` und `pm trim-caches`; blockiert `pm clear` ohne `--cache-only`, Shell-Metazeichen, Systempakete und Arbeitsprofile
- **Dateischutz** (`FileSafetyGuard`): schützt Systemverzeichnisse, `DCIM`, `Pictures`, `Movies`, `Documents`, `Android/data`, `Android/obb`, Symlinks und unbekannte Dateitypen
- **Pflicht-Dry-Run** (`CleaningOrchestrator`) mit realer `StatFs`-Vorher/Nachher-Messung

## Funktionen

- **Prüf-Hub** zur manuellen Kontrolle von Duplikaten, großen Dateien und Ordnern, Messenger-Medien sowie lokaler Papierkorb-Quarantäne
- **Ausschluss-Manager** zur gezielten Ausnahme einzelner Pfade und Apps von Scans und Bereinigungen
- **Trend-Historie** für lokale Speicherverläufe und App-Wachstumsanalyse
- **Quick-Settings-Tile & Homescreen-Widget** (`CleanDroidTileService`, `StorageWidgetProvider`) für schnellen Offline-Scan und Speicherübersicht

## Build & Installation auf dem Google Pixel 8 Pro

1. Projekt-ZIP entpacken und in **Android Studio Ladybug / Meerkat** (JDK 17) öffnen – oder im Terminal:
   ```bash
   ./gradlew testDebugUnitTest
   ./gradlew assembleDebug
   ```
2. APK per USB-Debugging (ADB) installieren:
   ```bash
   adb install -r app/build/outputs/apk/debug/app-debug.apk
   ```
3. In CleanDroid Pro den **Einrichtungsassistenten** öffnen:
   - Nutzungszugriff (`PACKAGE_USAGE_STATS`) für `StorageStatsManager` aktivieren
   - Speicherzugriff (`MANAGE_EXTERNAL_STORAGE`) freigeben
   - Optional: **Shizuku** per Wireless Debugging starten und Berechtigung erteilen (ohne Shizuku greift automatisch der native Android-Dialog-Fallback)
