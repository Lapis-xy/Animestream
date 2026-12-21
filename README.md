# AnimeStream — AnimeUnity su Android TV / Fire TV

App Android nativa (Kotlin + Media3/ExoPlayer) per guardare gli anime di **AnimeUnity**
in streaming su TV **vecchie** (Fire OS 5 / Android 5.1, minSdk 22) e su Android TV /
Fire TV Stick, pensata per il **telecomando** (D-pad) e per **non salvare nulla**:
nessun download, nessun file video, solo un piccolo buffer in RAM.

Lo stile (hero con banner, righe di locandine, pillola verde "Guarda ora", trailer
AniList, palette GitHub-dark) è ispirato al sito/app [AnimeTV](https://animetv-fork.github.io);
il flusso API di AnimeUnity è quello documentato dal downloader desktop
[piciolo/AnimeSaturn-AnimeUnity-Downloader](https://github.com/piciolo/AnimeSaturn-AnimeUnity-Downloader).
Le due repo sono state scaricate in `reference/` solo come riferimento (vedi in fondo).

## Stato

- **Android / TV**: APK pronto in `app/build/outputs/apk/debug/app-debug.apk` (~5,8 MB, firma di debug).
- **PC (Windows)**: app Electron in `desktop/` → `desktop/dist/win-unpacked/AnimeStream.exe`
  e zip portabile `desktop/dist/AnimeStream-1.0.0-win-x64.zip` (~151 MB). Dettagli in
  [`desktop/README.md`](desktop/README.md).
- **Release GitHub**: https://github.com/Marcu08/animestream/releases/latest — asset:
  `AnimeStream-1.0.0-android-debug.apk` e `AnimeStream-1.0.0-win-x64.zip`.
- **Test Android**: 23 test JVM verdi (`testDebugUnitTest`), lint senza errori (`lintDebug`).
- **Test desktop**: 10 unitari + 1 live (`npm test`, `npm run test:live`) + 26 controlli E2E
  con playback reale (`npm run test:e2e`), verdi anche sul pacchetto `AnimeStream.exe`.
- Verificato dal vivo: catalogo → episodi → rendition → redirect firmato → prima richiesta
  `Range` al CDN.
- **Account**: nessuno. Né su Android né su PC esiste login o sincronizzazione: lo stato
  ("Continua a guardare", episodi visti, qualità) è solo locale al dispositivo.

## Cosa fa

| Schermata | Contenuto |
|---|---|
| **Home** | Hero a scorrimento automatico (banner, trama, metadati, "▶ Guarda ora", "Trailer"), riga "Continua a guardare", righe "Di tendenza", "Ultimi aggiunti", "Doppiati in italiano", "In corso" |
| **Cerca** | Campo di ricerca + filtri Tutti / Doppiati (ITA) / Sottotitolati; a campo vuoto mostra i titoli di tendenza |
| **Scheda anime** | Banner, locandina, trama, generi, chip edizione (Italiano · DUB / Originale · SUB) quando l'anime ha entrambe le tracce, "▶ Guarda ora", "Trailer", griglia episodi con ✓ (visto) e ▶ (in corso). Tocco su episodio → scelta qualità (con dimensione) → player |
| **Player** | ExoPlayer su MP4 firmato: **niente file**, buffer 15–30 s / max 24 MB in RAM; OK play/pausa, ◀ ▶ ±10 s, Indietro esci; salva il punto di ripresa; rinnova da solo l'URL se scade |
| **La mia lista** | "Continua a guardare": OK riprende dall'ultimo secondo, tieni premuto OK per rimuovere |
| **Impostazioni** | Qualità predefinita (Auto/1080p/720p/480p), cancella cronologia, info |

Tasti del telecomando:

- **Home/Liste**: D-pad per muoversi, OK per aprire; Back torna alla Home, Back sulla Home esce.
- **Cerca**: OK sul campo di testo apre la tastiera di sistema; "Cerca" o Invio avviano.
- **Player**: OK/Play-Pausa = play/pausa, ◀ ▶ / Rewind-FF = ±10 s, Indietro = esci (salva il punto).

## Come si usa (Fire TV / Android TV)

1. Abilita le app da fonti sconosciute (Fire TV: *Impostazioni → My Fire TV → Opzioni sviluppatore →
   App da fonti sconosciute*; su Fire OS 5: *Impostazioni → Sistema → Opzioni sviluppatore*).
2. Con **Downloader** (o un browser) apri il link dell'APK, oppure via computer:
   ```bash
   adb install -r app/build/outputs/apk/debug/app-debug.apk
   ```
3. L'app compare tra le app e nel launcher TV (intent `LEANBACK_LAUNCHER`, banner 320×180, icona).

## Come si compila

Requisiti: JDK 17+ (qui JDK 21), Android SDK con platform 35 e build-tools 35
(`local.properties` con `sdk.dir` che punta al proprio SDK, es. `C:\Users\<utente>\AppData\Local\Android\Sdk`;
il file è in `.gitignore`), Gradle wrapper 8.13 (incluso).

```powershell
.\gradlew.bat assembleDebug          # -> app/build/outputs/apk/debug/app-debug.apk
.\gradlew.bat testDebugUnitTest      # 23 test (parser, politiche, smoke UI Robolectric, API live)
.\gradlew.bat lintDebug              # 0 errori
```

## Architettura

```
app/src/main/java/com/animestream/tv/
├── App.kt                     init di WatchStore
├── data/
│   ├── Models.kt              AnimeRecord, Episode, VideoTrack, Rendition, ResolvedStream (+ codec JSON)
│   ├── AnimeUnityParser.kt    parsing puro dei payload JSON (testabile su JVM)
│   ├── AnimeUnityApi.kt       client HTTP (HttpURLConnection) con pacing 1,05 s, retry 429, failover domini
│   ├── AniListApi.kt          trailer YouTube per anilist_id (GraphQL, best-effort)
│   ├── QualityPolicy.kt       scelta/ordine qualità + StreamExpiry (margine 120 s)
│   └── WatchStore.kt          "continua a guardare", episodi visti, qualità predefinita (SharedPreferences)
├── ui/
│   ├── MainActivity.kt        top bar (Home/Cerca/La mia lista/Impostazioni) + 4 schermate
│   ├── Screen.kt              interfaccia Screen + openDetail
│   ├── HomeScreen.kt          hero, trailer, righe orizzontali, continua a guardare
│   ├── SearchScreen.kt        ricerca + filtri + griglia
│   ├── ListScreen.kt          la mia lista
│   ├── SettingsScreen.kt      impostazioni
│   ├── DetailActivity.kt      scheda anime, edizioni, episodi, dialog qualità
│   ├── PlayerActivity.kt      ExoPlayer, overlay D-pad, ripresa, rinnovo URL
│   ├── StreamRefresher.kt     refresh automatico dell'URL firmato
│   ├── TrailerActivity.kt     YouTube embed (WebView) per il trailer
│   ├── PlayerRequest.kt       dati passati al player
│   ├── ResumeHelper.kt        riprende una voce di "Continua a guardare"
│   └── *Adapter.kt            AnimeCardAdapter, ContinueAdapter, EpisodeAdapter
└── util/
    ├── Format.kt              durata, dimensioni, etichette lingua
    ├── Ui.kt                  tvFocus (scala + elevazione), colore hex
    └── ImageLoader.kt         LRU solo in RAM (max 16 MB), RGB_565, 3 thread, niente disco
```

### Flusso AnimeUnity (verificato dal vivo il 21/12/2026)

| Passo | Chiamata | Note |
|---|---|---|
| Catalogo / ricerca | `GET /api/archive?page=&query=&sort_by=&language=&status=` | 30 record per pagina; `query` è la ricerca |
| Episodi | `GET /api/anime/{id}/episodes?start=N` | `start` è un filtro d'intervallo, `total` è il numero d'episodio più alto; si avanza di `tab_size` finché `start > total` |
| Rendition | `GET /api/episodes/{episodeId}/downloads` | si verifica che la voce con `id == videoId` esista (altrimenti il payload è di un altro anime) |
| File | `GET /episode-videos/{videoId}/download?quality=N` | 302 verso un MP4 firmato (`token`, `expires` = +24 h, `filename`); il `Location` si legge senza seguire il redirect |
| Trailer | `POST https://graphql.anilist.co` con `anilist_id` | `trailer.id` se `site == youtube` |

Dettagli: header `User-Agent` Firefox + `Accept-Language it-IT`; il CDN risponde anche senza
`Referer` (verificato: 206 con il solo UA), ma il player li manda comunque. Limite portale:
60 richieste/minuto per IP → `AnimeUnityApi` cadenza ogni chiamata a 1,05 s con un `Mutex`
e su 429 aspetta `Retry-After` e riprova una volta. Domini: `animeunity.cv` e, in caso di
rete/5xx, i mirror `.co`, `.to`, `.it`.

### "Memoria volatile": cosa significa qui

- ExoPlayer riproduce l'MP4 in streaming con `DefaultLoadControl` tarato: 15–30 s di buffer,
  tetto 24 MB, solo RAM. Nessun `DownloadService`, nessun permesso di storage, nessun file.
- Le immagini passano da una `LruCache` in memoria (max 16 MB, bitmap RGB_565 sottocampionate).
- L'unica cosa persistita sono poche preferenze: posizione di ripresa, episodi visti, qualità
  predefinita (SharedPreferences).
- L'URL firmato dura 24 h: `ResolvingDataSource` + `StreamRefresher` lo rinnovano se una
  richiesta cade negli ultimi 120 s; su errore del player c'è un retry con rinnovo.

## Test

- `AnimeUnityParserTest` (8): payload modellati sull'API vera (conteggio episodi in corso,
  fallback banner, colore non valido, tracce ITA/JPN/CHN, rendition ordinate, trappola video
  id, Location con `expires`/`filename`).
- `QualityPolicyTest` (4), `StreamExpiryTest` (2), `FormatTest` (3), `RecordCodecTest` (2).
- `UiSmokeTest` (3, Robolectric): MainActivity con cambio tab, DetailActivity con
  intestazione e chip edizione, Impostazioni. (Le chiamate di rete in background sono
  irrilevanti per le asserzioni; il test impiega ~1 minuto.)
- `LiveAnimeUnityTest` (1): end-to-end sul portale reale, si salta da solo se manca la rete.

## Limiti noti / non fatti

- Ricerca: solo la prima pagina (30 risultati) di AnimeUnity; i "Sottotitolati" sono
  filtrati lato client sulla pagina ricevuta (l'API non esprime "non doppiato").
- Nessun autoplay dell'episodio successivo (a fine episodio si torna alla scheda anime,
  con l'episodio segnato ✓).
- Il trailer passa dalla WebView di sistema su YouTube: su Fire OS 5 molto vecchio il
  player embed potrebbe non partire; il resto dell'app non dipende dal trailer.
- Solo AnimeUnity (AnimeSaturn richiederebbe la decodifica base64+XOR del suo player).
- Nessun test su device fisico in questo ambiente (nessun emulatore/device collegato):
  APK compilato, lint e test JVM/Robolectric verdi; il primo avvio su Fire TV va provato lì.
- `targetSdk 35`: su Android 15 il sistema forza l'edge-to-edge; i layout radice usano
  `fitsSystemWindows` per non finire sotto le barre.

## Versione PC (Windows)

In `desktop/` c'è l'app **Electron** con la stessa UX (Home con hero, Cerca, scheda anime con
edizioni DUB/SUB e dialog qualità, player, "La mia lista", Impostazioni) ma per tastiera e mouse:

- il player è `<video>` Chromium sullo stesso MP4 firmato: **niente file salvati**, sessione
  non persistente (cache solo in RAM), watchdog a 12 s che rinnova l'URL se il CDN si blocca;
- tutto il traffico API passa dal processo principale (`desktop/src/api.js`, stesse regole:
  pacing 1,05 s, retry 429, failover domini, verifica video id);
- unico stato su disco: `%APPDATA%\AnimeStream\animestream-state.json` (ripresa, visti, qualità);
- trailer: si apre nel browser predefinito.

```powershell
cd desktop
npm install
npm start              # dal sorgente
npm run dist:zip       # ricrea il pacchetto portabile
```

Comandi: frecce + Invio (focus spaziale), Esc/Backspace indietro; nel player Spazio play/pausa,
← → ±10 s, ↑ ↓ volume, M muto, F schermo intero, Esc esci; nella lista Canc rimuove la voce.
Dettagli e mappa dei file in [`desktop/README.md`](desktop/README.md).

## Licenze e riferimento

- `reference/animetv-site/` — sito AnimeTV (GPL-3.0): da lì vengono palette (`Design.md`),
  nomi dei componenti e screenshot usati come riferimento visivo. Nessun file del sito è
  incluso nell'APK (icone e banner sono generati).
- `reference/animetv-apk/` — APK AnimeTV 5.15.4 scaricato da `AnimeTV-Fork/rc-store` per
  capire come funzionano trailer e navigazione D-pad; non è stato decompilato né copiato.
- `reference/animeunity-downloader/` — downloader desktop di piciolo (senza licenza): usato
  solo come documentazione del flusso AnimeUnity. L'implementazione Kotlin è nuova.
- `reference/` è in `.gitignore`: non fa parte del progetto Android.
- `desktop/` usa Electron (MIT) e electron-builder (MIT); nessuna dipendenza runtime oltre a Electron.

Avvertenza: AnimeUnity distribuisce contenuti senza autorizzazione. L'app non ospita né
salva video; usala solo per contenuti che hai il diritto di guardare e rispettando le leggi
sul diritto d'autore e i termini del servizio.
