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
- **Test Android**: 83 test JVM/Robolectric verdi (`testDebugUnitTest`), lint senza errori (`lintDebug`), build `release` con R8 + resource shrinking (~4,7 MB).
- **Test desktop**: 10 unitari + 1 live (`npm test`, `npm run test:live`) + 26 controlli E2E
  con playback reale (`npm run test:e2e`), verdi anche sul pacchetto `AnimeStream.exe`.
- Verificato dal vivo: catalogo → episodi → rendition → redirect firmato → prima richiesta
  `Range` al CDN.
- **Account**: opzionale e offline-first. L'app funziona senza login; con un backend configurato
  (`-Panimestream.syncBaseUrl=...`) offre login device-code/QR, import/export token e sync di
  cronologia, "Continua a guardare" e indice cache episodi (payload JSON compressi GZIP).
  La parte desktop non ha ancora sync account.

## Cosa fa

| Schermata | Contenuto |
|---|---|
| **Home** | Hero a scorrimento automatico (banner, trama, metadati, "▶ Guarda ora", "Trailer"), riga "Continua a guardare", righe "Di tendenza", "Ultimi aggiunti", "Doppiati in italiano", "In corso" |
| **Cerca** | Campo di ricerca + filtri Tutti / Doppiati (ITA) / Sottotitolati; a campo vuoto mostra i titoli di tendenza; infinite scroll sulle pagine successive (30 risultati per pagina) |
| **Scheda anime** | Banner, locandina, trama, generi, chip edizione (Italiano · DUB / Originale · SUB) quando l'anime ha entrambe le tracce, "▶ Guarda ora", "Trailer", griglia episodi con ✓ (visto) e ▶ (in corso). Cache locale su disco (stale-while-revalidate): apertura immediata, verifica della prima pagina in background, blocchi successivi caricati scorrendo. Tocco su episodio → scelta qualità (con dimensione) → player |
| **Player** | ExoPlayer su MP4 firmato o HLS (`.m3u8`): **niente file**, buffer adattivo in RAM (15–30 s / 24 MB sotto 2 GB, 45–60 s / 64 MB oltre); OK play/pausa, ◀ ▶ ±10 s, tieni premuto ▶ o "Salta sigla" = +85 s, ▼ porta il focus su "Salta sigla", Indietro esci; salva il punto di ripresa; autoplay dell'episodio successivo con countdown 5 s (OK avvia subito, Back annulla); rinnova da solo l'URL se scade |
| **La mia lista** | "Continua a guardare": OK riprende dall'ultimo secondo, tieni premuto OK per rimuovere |
| **Impostazioni** | Qualità predefinita (Auto/1080p/720p/480p), cancella cronologia locale, account e sincronizzazione (device code, import/export token, sync manuale), info |

Tasti del telecomando:

- **Home/Liste**: D-pad per muoversi, OK per aprire; Back torna alla Home, Back sulla Home esce.
- **Cerca**: OK sul campo di testo apre la tastiera di sistema; "Cerca" o Invio avviano.
- **Player**: OK/Play-Pausa = play/pausa, ◀ ▶ = ±10 s, tieni premuto ▶ (o tasto skip) = +85 s (salta sigla), ▼ = focus su "Salta sigla" (OK per saltare, ▲ per tornare ai controlli), Indietro = esci (salva il punto). A fine episodio: OK avvia subito il successivo, Indietro annulla.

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
.\gradlew.bat assembleRelease        # R8 + shrinkResources -> app/build/outputs/apk/release/app-release-unsigned.apk
.\gradlew.bat testDebugUnitTest      # 83 test (parser, politiche, cache, sync, TLS, UI Robolectric, API live)
.\gradlew.bat lintDebug              # 0 errori
```

## Architettura

```
app/src/main/java/com/animestream/tv/
├── App.kt                     init TLS legacy, store, cache episodi, image loader, auth, sync
├── data/
│   ├── Models.kt              AnimeRecord, Episode, VideoTrack, Rendition, ResolvedStream (+ codec JSON)
│   ├── AnimeUnityParser.kt    parsing puro dei payload JSON (testabile su JVM)
│   ├── Tls.kt                 TlsPolicy, CompositeTrustManager (system + ISRG Root X1), LegacyTls (Conscrypt su API 22-23)
│   ├── HttpClient.kt          OkHttp condiviso (connection pool, timeout, TLS legacy) per API, immagini, sync e player
│   ├── RateLimiter.kt         token bucket adattivo + RetryPolicy (Retry-After / backoff esponenziale)
│   ├── AnimeUnityApi.kt       client API: archive, episodePage, renditions, resolve; failover domini
│   ├── AniListApi.kt          trailer YouTube per anilist_id (GraphQL, best-effort)
│   ├── EpisodeCache.kt        cache episodi JSON su disco con LRU, EpisodeCachePolicy (SWR/paginazione) e singleton
│   ├── EpisodeRepository.kt   rivalidazione SWR, caricamento blocchi, episodio successivo (+ EpisodeSequence)
│   ├── PagingPolicy.kt        regola di prefetch su scroll condivisa
│   ├── WatchStore.kt          "continua a guardare", episodi visti, qualità, timestamp e dirty flag (SharedPreferences)
│   ├── Sync.kt                SyncPayload GZIP+JSON, AuthTokenCodec, SyncMergePolicy, SyncEngine, CloudSyncBackend
│   ├── AuthRepository.kt      sessione account persistente, import/export token, device-code login
│   ├── SyncManager.kt         orchestrazione offline-first su scope applicativo (nessun Context/Activity trattenuto)
│   ├── HttpCloudSyncBackend.kt implementazione HTTP opzionale (SYNC_BASE_URL)
│   ├── QualityPolicy.kt       scelta/ordine qualità + StreamExpiry (margine 120 s)
├── ui/
│   ├── MainActivity.kt        top bar (Home/Cerca/La mia lista/Impostazioni) + 4 schermate
│   ├── Screen.kt              interfaccia Screen + openDetail
│   ├── HomeScreen.kt          hero, trailer, righe orizzontali, continua a guardare
│   ├── SearchScreen.kt        ricerca + filtri + griglia con infinite scroll
│   ├── ListScreen.kt          la mia lista
│   ├── SettingsScreen.kt      qualità, dati locali, account/sync
│   ├── DetailActivity.kt      scheda anime, edizioni, episodi paginati con cache SWR, dialog qualità
│   ├── PlayerActivity.kt      ExoPlayer, buffer adattivo, HLS/MP4, overlay D-pad, autoplay, skip intro, ripresa
│   ├── StreamRefresher.kt     refresh automatico dell'URL firmato (senza toccare i segmenti HLS)
│   ├── TrailerActivity.kt     embed YouTube con fallback ad app esterna su errore
│   ├── PlayerRequest.kt       dati passati al player
│   ├── ResumeHelper.kt        riprende una voce di "Continua a guardare"
│   └── *Adapter.kt            AnimeCardAdapter, ContinueAdapter, EpisodeAdapter
└── util/
    ├── Format.kt              durata, dimensioni, etichette lingua
    ├── Ui.kt                  tvFocus (scala + elevazione), colore hex
    ├── MemoryPolicy.kt        ImageCachePolicy, BitmapSizePolicy, PlayerBufferPolicy
    ├── StreamFormat.kt        StreamFormat (HLS), StreamUriPolicy, PlaybackPolicy (skip intro)
    └── ImageLoader.kt         LRU dinamica (1/8 heap, 16-64 MB), RGB_565, inSampleSize sui target reali, cancel su recycle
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
60 richieste/minuto per IP → `AnimeUnityApi` usa un token bucket adattivo (burst di 8, poi una
richiesta ogni 1,05 s) e su 429 aspetta `Retry-After` o un backoff esponenziale (2–60 s).
Tutto passa da un unico `OkHttpClient` con pool condiviso e stack TLS legacy (Conscrypt su
API 22–23 + ISRG Root X1 bundled + TLS 1.2 forzato). Domini: `animeunity.cv` e, in caso di
rete/5xx, i mirror `.co`, `.to`, `.it`.

### Cache episodi e sincronizzazione

- **Cache episodi su disco** (`filesDir/episode-cache/anime_<id>.json`, LRU max 40 serie):
  metadati, totale episodi noto, `tab_size` e blocchi già scaricati. Aprendo una scheda i
  dati in cache compaiono subito; in background si chiede solo la prima pagina. Se il totale
  non cambia non si scarica altro; se cresce si aggiorna solo il blocco di coda; scorrendo la
  griglia si caricano i blocchi mancanti su richiesta.
- **Account opzionale** (`SyncManager`/`AuthRepository`): device code da confermare su
  telefono/PC oppure import/export di un token compatto. La sync scambia un `SyncPayload`
  GZIP+JSON con cronologia/minutaggi, episodi visti e indice della cache episodi; i conflitti
  sono risolti in modo deterministico (timestamp più recente, poi avanzamento maggiore, poi
  chiave stabile) e l'app resta 100% offline-first. Senza `SYNC_BASE_URL` il backend non è
  configurato e la sezione account lo dice chiaramente.

### "Memoria volatile": cosa significa qui

- ExoPlayer riproduce l'MP4/HLS in streaming con `DefaultLoadControl` adattivo: 15–30 s di
  buffer e tetto 24 MB sotto 2 GB di RAM; 45–60 s e 64 MB da 2 GB in su. Solo RAM, nessun
  `DownloadService`, nessun permesso di storage, nessun file video.
- Le immagini passano da una `LruCache` in memoria dimensionata su `ActivityManager.getMemoryClass()`
  (1/8 della heap, minimo 16 MB, massimo 64 MB), bitmap RGB_565 sottocampionate sulle
  dimensioni reali della view; le richieste in volo vengono cancellate quando la view viene
  riciclata.
- Su disco restano solo: preferenze (ripresa, episodi visti, qualità), cache episodi JSON
  (piccola, LRU, cancellabile) e sessione account opzionale.
- L'URL firmato dura 24 h: `ResolvingDataSource` + `StreamRefresher` lo rinnovano se una
  richiesta cade negli ultimi 120 s (per HLS riscrive solo la playlist, non i segmenti); su
  errore del player c'è un retry con rinnovo.

## Test

- `AnimeUnityParserTest` (8): payload modellati sull'API vera (conteggio episodi in corso,
  fallback banner, colore non valido, tracce ITA/JPN/CHN, rendition ordinate, trappola video
  id, Location con `expires`/`filename`).
- `QualityPolicyTest` (4), `StreamExpiryTest` (2), `FormatTest` (3), `RecordCodecTest` (2).
- `RateLimiterTest` (3): token bucket (burst, refill, penalità) e `RetryPolicyTest` (2):
  Retry-After e backoff esponenziale.
- `EpisodeCachePolicyTest` (10), `EpisodeCacheStoreTest` (7), `EpisodeSequenceTest` (3):
  rivalidazione SWR, blocchi lazy, LRU su disco, merge indice, episodio successivo.
- `PagingPolicyTest` (3), `MemoryPolicyTest` (3), `StreamFormatTest` (3): infinite scroll,
  cache immagini/inSampleSize/buffer, HLS/URI/skip intro.
- `TlsTest` (5): protocolli TLS, trust manager composito, certificato ISRG Root X1 bundled.
- `SyncCodecTest` (5), `SyncMergePolicyTest` (3), `SyncEngineTest` (4),
  `HttpCloudSyncBackendTest` (1), `AuthRepositoryTest` (2), `WatchStoreSyncTest` (6):
  payload GZIP, token, merge deterministico, sync offline-first e modifiche concorrenti.
- `UiSmokeTest` (3, Robolectric): MainActivity con cambio tab, DetailActivity con
  intestazione e chip edizione, Impostazioni.
- `LiveAnimeUnityTest` (1): end-to-end sul portale reale, si salta da solo se manca la rete.

## Limiti noti / non fatti

- Account/sync: il backend HTTP (`HttpCloudSyncBackend`) è incluso ma va configurato con
  `-Panimestream.syncBaseUrl=https://...` (endpoint `/device/code`, `/device/token`, `/sync`);
  senza backend l'app funziona in locale e lo indica. La cancellazione locale della cronologia
  non cancella la copia già sincronizzata nell'account (al prossimo sync tornerebbe).
- Sync: le cancellazioni non hanno tombstone; il merge è un'unione deterministica (timestamp
  più recente / avanzamento maggiore), quindi "vince" chi ha lo stato più recente.
- Download completi: `episodes()` scarica tutte le pagine in sequenza con pacing; la UI usa
  `episodePage()` + cache, quindi il problema si presenta solo per chiamate legacy.
- Stream HLS: viene riconosciuto dall'estensione `.m3u8` dell'URL risolto; il backend AnimeUnity
  attuale restituisce MP4 firmati, quindi il percorso HLS è pronto ma non esercitato dal vivo.
- Conscrypt aggiunge librerie native (~5 MB nell'APK debug, rimosse/compresse nella release
  R8 a ~4,7 MB): è il prezzo per un TLS moderno su Fire OS 5 senza Google Play Services.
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
