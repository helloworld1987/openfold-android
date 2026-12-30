# OpenFold

Schlanke, 100 % self-hosted Android-App für **Echtzeit-Zwei-Wege-Ordnersync** direkt zwischen deinem Android-Gerät und deiner **OpenCloud**-Instanz (ohne fremde Zwischenserver).

Konzipiert für gezielte Ordnerpaare (z. B. **Obsidian Vault**, KeePassDX, Dokumente) direkt auf normalem lokalem Android-Speicher (`/storage/emulated/0/...`).

## Features

- **Direktes OIDC (PKCE S256):** Discovery über `/.well-known/openid-configuration`, verschlüsselte Token-Ablage im Android Keystore, Mutex-geschützter Token-Refresh.
- **Gezielte Ordnerpaare:** Spaces per LibreGraph (`/graph/v1.0/me/drives`) auflisten, beliebige Unterordner per WebDAV auswählen – keine ganzen Spaces nötig.
- **Schneller 3-Wege-Sync mit OpenCloud Tree-ETags:** 1 einzelner `PROPFIND (Depth: 0)` erkennt sofort, ob remote etwas geändert wurde; selektiver Abstieg nur in Unterordner mit verändertem ETag.
- **Datensicherheit:** Atomare Downloads, `If-Match`-Uploads gegen Race-Conditions, SHA-1-Inhaltsabgleich, automatische Konflikt-Kopien (`<name>.conflict-<timestamp>.<ext>`), 2-Wege-Löschen (pro Paar konfigurierbar).
- **Echtzeiterkennung:** Foreground-Service mit rekursivem `FileObserver` (2s Debounce für Obsidian-Autosaves, Self-Write-Unterdrückung), Netzwerk-Recovery, leichtem Remote-Tree-ETag-Polling + WorkManager-Fallback (15 Min.).
- **Komfort:** Quick-Settings-Tile (*OpenFold Sync*), Obsidian-Ignore-Preset, Aktivitäten-/Konflikt-Log und Broadcast-Intent für Tasker/MacroDroid (`dev.openfold.app.ACTION_SYNC_NOW`).

## Authentik / OIDC Setup

Lege in Authentik für OpenCloud einen **OAuth2/OIDC Public Client** an (oder ergänze die Redirect-URI beim bestehenden OpenCloud-Client):

- **Client Type:** `Public`
- **Client ID:** `OpenFold` *(in der App unter „OIDC-Client-Einstellungen“ frei anpassbar)*
- **Redirect URI:** `openfold://callback`
- **Scopes:** `openid profile email offline_access groups`
- **PKCE:** `S256` (Standard)

## Build & Installation

```bash
export JAVA_HOME="$HOME/Android/jdk-21"
export ANDROID_HOME="$HOME/Android/Sdk"

# Unit-Tests + Debug-APK bauen
./gradlew testDebugUnitTest assembleDebug

# Per USB-Debugging direkt aufs Handy installieren
"$ANDROID_HOME/platform-tools/adb" install -r app/build/outputs/apk/debug/app-debug.apk
```

Die gebaute APK liegt unter:
`app/build/outputs/apk/debug/app-debug.apk`

## Tasker / MacroDroid Trigger

- **Action:** `dev.openfold.app.ACTION_SYNC_NOW`
- **Optionales Extra (Long):** `pair_id` (ohne Extra werden alle aktiven Paare synchronisiert)
