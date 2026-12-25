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

- **Fire TV / Android TV (v1.9.0)**: APK **release firmato** pronto in
  [`dist/AnimeStream-1.9.0-firetv.apk`](dist/AnimeStream-1.9.0-firetv.apk) (~6,8 MB, minSdk 22,
  targetSdk 35, `versionCode 12`). Porta su Android TV le funzioni desktop 1.9.0:
  - **Home**: hero con frecce e indicatori, righe orizzontali con frecce laterali, riga
    "Continua a guardare" con rimozione, stati vuoti/errore e trailer AniList.
  - **Ricerca**: debounce 250 ms, filtro Tutti / Doppiati / Sottotitolati, filtri avanzati per
    genere, anno, studio e ordinamento, suggerimenti, stato risultati e paginazione.
  - **Scheda anime**: edizioni Italiano · DUB / Originale · SUB derivate dalle tracce degli
    episodi, fascia "La saga" con stagioni collegate, riepilogo e ricerca/filtri episodi,
    stati cella (visto, riprendi, disponibile, non disponibile) e cache SWR.
  - **Player**: volume fino al 150% con LoudnessEnhancer, muto, riquadro "prossimo episodio"
    all'inizio dell'ending con avvio manuale o automatico (inizio/fine ending, preavviso 5 s),
    countdown a fine episodio, retry e **AniSkip v2** (Off / Pulsante flottante / Automatico,
    più toggle per ED e recap).
  - **La mia lista**: riepilogo raccolta con 4 contatori, tab `Continua` / `In visione` /
    `Da vedere` / `Conclusi`, badge di stato, sottotitolo "Episodi da riprendere" e stati vuoti
    con CTA verso la ricerca.
  - **Impostazioni**: profilo Google Drive (nickname + immagine profilo), qualità predefinita,
    AniSkip, boost audio 150%, tempi di avvio automatico dell'episodio successivo e sezione
    `Dati locali`.
  - **Icona e banner 16:9** (fiori di ciliegio in tutte le densità `mdpi`…`xxxhdpi` + `nodpi`,
    `LEANBACK_LAUNCHER` e `LAUNCHER` separati, icona quadrata arancione opaca senza bordi).
  - **Sync Google Drive + profilo**: login device-code OAuth con `drive.file`, nickname e immagine
    profilo personalizzata sincronizzati tra dispositivi, inclusa la rimozione dell'immagine.
  Dettagli della chiave di firma in [`signing/README.md`](signing/README.md).
- **Build locali**: `assembleRelease` → `app/build/outputs/apk/release/app-release.apk` (firmato
  con la chiave in `signing/`); `assembleDebug` → `app/build/outputs/apk/debug/app-debug.apk`
  (anch'esso firmato con la stessa chiave, così il debug si aggiorna in place con la release).
- **Grafica**: sorgenti in `branding/` (`ic_launcher-512.png`, `ic_launcher-1024.png`,
  `banner-1280x720.png`, `banner-320x180.png`), rigenerabili con
  `tools/generate-branding.ps1`.
- **PC (Windows)**: app Electron 1.9.0 in `desktop/` → build locale
  `desktop/dist/win-unpacked/AnimeStream.exe` e ZIP portabile
  `desktop/dist/AnimeStream-1.9.0-win-x64.zip`. Gli eseguibili non sono versionati per le
  dimensioni; vedi [`desktop/README.md`](desktop/README.md).
- **Release GitHub**: https://github.com/Marcu08/animestream/releases/latest — asset
  `AnimeStream-1.9.0-firetv.apk` e `AnimeStream-1.9.0-firetv.apk.sha256`.
- **Test Android**: 167 test JVM/Robolectric verdi (`testDebugUnitTest`), build `release` con
  R8 + resource shrinking (~6,9 MB firmato).
- **Test desktop**: 16 unitari (`npm test`) e 40 controlli E2E con playback reale
  (`npm run test:e2e`); il test live API si esegue separatamente (`npm run test:live`).
- Verificato dal vivo: catalogo → episodi → rendition → redirect firmato → prima richiesta
  `Range` al CDN; e sul Fire TV reale il flusso completo home → scheda → player → ripresa.
- **Account**: opzionale e offline-first. Android e desktop supportano login tramite codice e
  sincronizzazione Google Drive di cronologia, lista, nickname e indice della cache episodi
  (payload JSON compressi GZIP). I video non vengono sincronizzati. Vedi
  [Sincronizzazione tra dispositivi](#sincronizzazione-tra-dispositivi).

## Cosa fa

| Schermata | Contenuto |
|---|---|
| **Home** | Hero a scorrimento automatico (banner, trama, metadati, "▶ Guarda ora", "Trailer"), riga "Continua a guardare", righe "Di tendenza", "Ultimi aggiunti", "Doppiati in italiano", "In corso" |
| **Cerca** | Campo di ricerca con debounce + filtri Tutti / Doppiati (ITA) / Sottotitolati, filtri avanzati per genere, anno, studio e ordinamento, suggerimenti; a campo vuoto mostra i titoli di tendenza; infinite scroll sulle pagine successive (30 risultati per pagina) |
| **Scheda anime** | Banner, locandina, trama, generi, edizioni Italiano · DUB / Originale · SUB derivate dalle tracce degli episodi, fascia "La saga" con stagioni collegate, "▶ Guarda ora", "Trailer", riepilogo con ricerca e filtri episodi (Tutti / Non visti / Visti), griglia con stati visto / riprendi / disponibile / non disponibile. Cache locale su disco (stale-while-revalidate): apertura immediata, verifica della prima pagina in background, blocchi successivi caricati scorrendo. Tocco su episodio → scelta qualità (con dimensione) → player |
| **Player** | ExoPlayer su MP4 firmato o HLS (`.m3u8`): **niente file**, buffer adattivo in RAM (15–30 s / 24 MB sotto 2 GB, 45–60 s / 64 MB oltre); SeekBar selezionabile e trascinabile (◀ ▶ ±10–60 s), OK play/pausa, tieni premuto ▶ = +85 s, volume fino al 150% (LoudnessEnhancer) e muto, **AniSkip v2** (OP/ED/recap con modalità Off / Pulsante / Automatico), auto-hide rapido, ▼ apre barra, ▲ sale sulla SeekBar e poi chiude; riquadro "prossimo episodio" all'inizio dell'ending, avvio manuale o automatico all'inizio/alla fine dell'ending con preavviso 5 s; rinnovo automatico URL scaduto |
| **La mia lista** | Riepilogo raccolta con 4 contatori, tab `Continua` (griglia con tempo trascorso/totale, tempo rimanente e tasto **Rimuovi** con tombstone cloud, sottotitolo "Episodi da riprendere"), `In visione`, `Da vedere`, `Conclusi` (ordine desktop), badge di stato e stati vuoti con CTA verso la ricerca |
| **Impostazioni** | Profilo Google Drive (nickname + immagine profilo), qualità predefinita (Auto/1080p/720p/480p), **Salto intro AniSkip** (Off / Pulsante / Automatico + toggle ED/Recap), **Boost audio 150%**, avvio episodio successivo (Richiedi OK / Automatico con preavviso 5 s, inizio o fine ending), `Dati locali` |

Tasti del telecomando:

- **Home/Liste**: D-pad per muoversi, OK per aprire; Back torna alla Home, Back sulla Home esce.
- **Cerca**: OK sul campo di testo apre la tastiera di sistema; "Cerca" o Invio avviano.
- **Player**: OK/Play-Pausa = play/pausa, ◀ ▶ = ±10 s, tieni premuto ▶ (o tasto skip) = +85 s (salta sigla), ▼ = focus su "Salta sigla" (OK per saltare, ▲ per tornare ai controlli), Indietro = esci (salva il punto). A fine episodio: OK avvia subito il successivo, Indietro annulla.

## Come si usa (Fire TV / Android TV)

1. Abilita le app da fonti sconosciute (Fire TV: *Impostazioni → My Fire TV → Opzioni sviluppatore →
   App da fonti sconosciute*; su Fire OS 5: *Impostazioni → Sistema → Opzioni sviluppatore*).
2. Con **Downloader** (o un browser) apri il link dell'APK, oppure via computer:
   ```bash
   adb install -r dist/AnimeStream-1.9.0-firetv.apk
   ```
   Se hai installato la vecchia v1.0.0 (firmata con una chiave di debug diversa) disinstallala
   una volta con `adb uninstall com.animestream.tv` prima di installare questa release; dai
   prossimi aggiornamenti basta `adb install -r` (stessa firma, i dati restano).
3. L'app compare tra le app e nel launcher TV (intent `LEANBACK_LAUNCHER`, banner 16:9, icona
   adattiva/rotonda).
4. Per aggiornare in futuro serve la stessa chiave in `signing/` (backup di
   `signing/animestream-release.jks` + `signing/keystore.properties`).

## Come si compila

Requisiti: JDK 17+ (qui JDK 21), Android SDK con platform 35 e build-tools 35
(`local.properties` con `sdk.dir` che punta al proprio SDK, es. `C:\Users\<utente>\AppData\Local\Android\Sdk`;
il file è in `.gitignore`), Gradle wrapper 8.13 (incluso).

```powershell
.\gradlew.bat assembleDebug          # -> app/build/outputs/apk/debug/app-debug.apk
.\gradlew.bat assembleRelease        # R8 + shrinkResources -> app/build/outputs/apk/release/app-release.apk
.\gradlew.bat testDebugUnitTest      # 167 test (parser, politiche, cache, sync, TLS, UI Robolectric, API live)
.\gradlew.bat lintDebug              # 0 errori
```

Con `signing/keystore.properties` presente, `debug` e `release` vengono firmati con la stessa
chiave release (vedi [`signing/README.md`](signing/README.md)); senza quel file si ottengono
debug con chiave standard e release non firmato.

Per rigenerare icona e banner (PowerShell 5.1+ con GDI+):

```powershell
powershell -NoProfile -ExecutionPolicy Bypass -File tools\generate-branding.ps1
```

## Icona, banner e firma

- **Icona launcher**: `mipmap-{mdpi..xxxhdpi}/ic_launcher.png` (48–192 px) e `ic_launcher_round.png`,
  più icona adattiva API 26+ (`mipmap-anydpi-v26/ic_launcher*.xml` con
  `drawable-nodpi/ic_launcher_fg.png` opaco e `drawable/ic_launcher_background.xml` `#0B0915`).
- **Banner Fire TV**: `banner.png` 16:9 opaco (fiori di ciliegio, senza bordi) generato in tutte
  le densità (`drawable-mdpi` 320×180 … `drawable-xxxhdpi` 1280×720 + `drawable-nodpi` 1280×720),
  collegato tramite `android:banner` e `android:logo` con intent-filter `LEANBACK_LAUNCHER` e `LAUNCHER` separati.
- **Firma**: `app/build.gradle.kts` legge `signing/keystore.properties` (non versionato) e crea
  `signingConfigs.release` con v1+v2+v3; i file sensibili (`*.jks`, `keystore.properties`,
  `legacy-backup/`) sono in `.gitignore`. La chiave va conservata: è l'unica cosa che permette
  di aggiornare l'app già installata sul Fire TV.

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
│   ├── ArchiveCache.kt        cache locale del catalogo/ricerca (risposte archive)
│   ├── SearchCache.kt         cache della ricerca e delle pagine
│   ├── TrailerCache.kt        cache degli URL trailer AniList
│   ├── PagingPolicy.kt        regola di prefetch su scroll condivisa
│   ├── WatchStore.kt          "continua a guardare", episodi visti, lista salvata, qualità, boost audio, autoplay, timestamp e dirty flag (SharedPreferences)
│   ├── Sync.kt                SyncPayload GZIP+JSON, AuthTokenCodec, SyncMergePolicy, SyncEngine, CloudSyncBackend
│   ├── AuthRepository.kt      sessione account persistente, import/export token, device-code login
│   ├── SyncManager.kt         orchestrazione offline-first su scope applicativo (nessun Context/Activity trattenuto)
│   ├── GoogleDriveSyncBackend.kt sync Drive con device-code OAuth
│   ├── HttpCloudSyncBackend.kt implementazione HTTP alternativa (SYNC_BASE_URL)
│   ├── QualityPolicy.kt       scelta/ordine qualità + StreamExpiry (margine 120 s)
├── ui/
│   ├── MainActivity.kt        top bar (Home/Cerca/La mia lista/Impostazioni) + 4 schermate
│   ├── Screen.kt              interfaccia Screen + openDetail
│   ├── HomeScreen.kt          hero, trailer, righe orizzontali con frecce, continua a guardare
│   ├── SearchScreen.kt        ricerca con debounce, filtri avanzati, suggerimenti, griglia con infinite scroll
│   ├── SearchControls.kt      logica pura di filtro/ordinamento/stato ricerca (allineata a desktop search.js)
│   ├── ListScreen.kt          la mia lista con riepilogo, contatori, tab e stati vuoti
│   ├── ListControls.kt        testi/regole pure della lista (desktop list.js)
│   ├── SettingsScreen.kt      qualità, AniSkip, boost audio, autoplay, dati locali, account/sync
│   ├── DetailActivity.kt      scheda anime, edizioni, stagioni collegate, episodi filtrabili con cache SWR, dialog qualità
│   ├── DetailControls.kt      regole pure di scheda/edizioni/stagioni/episodi (desktop detail.js)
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
    ├── PlayerKeyPolicy.kt     politica tasti D-pad del player (desktop player.js)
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
- **Account Google Drive facoltativo**: login con codice, import/export del token e sync
  automatica/offline-first di "Continua a guardare", episodi visti, lista salvata, nickname e
  indice cache. Il payload è compresso GZIP+JSON; i conflitti vengono risolti in modo
  deterministico. Android e desktop possono condividere questi dati con lo stesso account.
- Le immagini e i video non fanno parte del payload. La cache episodi locale conserva solo
  metadati; i video restano in streaming e non vengono scaricati.

### Sincronizzazione tra dispositivi

Il login Google Drive è facoltativo: senza account le app continuano a funzionare offline e
salvano i dati localmente. Collegando lo stesso account, Android e desktop sincronizzano
cronologia, progressi, lista salvata, nickname e indice della cache episodi tramite un payload
GZIP+JSON. Le modifiche vengono unite deterministicamente; immagini e video non vengono caricati.
Per la build desktop il client secret OAuth va configurato nell'ambiente come
`ANIMESTREAM_GOOGLE_DRIVE_CLIENT_SECRET` e non va inserito nei sorgenti.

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
- `SearchCacheTest` (5), `ArchiveCacheStoreTest` (5), `TrailerCacheTest` (6),
  `AnimeUnityStreamResolutionTest` (3), `StreamMirrorPolicyTest` (3), `PrefetchPolicyTest` (3):
  cache ricerca/archivio/trailer, failover mirror e streaming.
- `PlayerKeyPolicyTest` (4), `PlayerActivityKeyTest` (5), `AniSkipAndFormatTest` (7):
  controlli D-pad del player, chiavi extra, countdown e formattazione.
- `UiSmokeTest` (5), `UiParitySmokeTest` (4), `UiControlsTest` (8, Robolectric/JVM):
  MainActivity con cambio tab, DetailActivity con edizioni/stagioni/episodi filtrabili, Lista
  con riepilogo/contatori/tab/stati vuoti, Impostazioni con boost audio e autoplay, e regole pure
  di ricerca/scheda/lista allineate al desktop.
- `LiveAnimeUnityTest` (1): end-to-end sul portale reale, si salta da solo se manca la rete.

## Limiti noti / non fatti

- La sync Google Drive è facoltativa; senza account lo stato resta locale. La build desktop
  richiede `ANIMESTREAM_GOOGLE_DRIVE_CLIENT_SECRET` nell'ambiente per abilitare il login.
- Il backend HTTP (`HttpCloudSyncBackend`) resta un'alternativa per chi configura
  `-Panimestream.syncBaseUrl=https://...` con gli endpoint previsti.
- Download completi: `episodes()` scarica tutte le pagine in sequenza con pacing; la UI usa
  `episodePage()` + cache, quindi il problema si presenta solo per chiamate legacy.
- Stream HLS: viene riconosciuto dall'estensione `.m3u8` dell'URL risolto; il backend AnimeUnity
  attuale restituisce MP4 firmati, quindi il percorso HLS è pronto ma non esercitato dal vivo.
- Conscrypt aggiunge librerie native (~5 MB nell'APK debug, ridotte dalla release R8: APK
  firmato ~5,2 MB): è il prezzo per un TLS moderno su Fire OS 5 senza Google Play Services.
- Solo AnimeUnity (AnimeSaturn richiederebbe la decodifica base64+XOR del suo player).
- Verificato su Fire TV Stick reale (AFTSS, Fire OS 9, 1080p) con l'APK release firmato; non
  testato su Fire OS 5 / Android 5.1 né su emulatori Android TV.
- `targetSdk 35`: su Android 15 il sistema forza l'edge-to-edge; i layout radice usano
  `fitsSystemWindows` per non finire sotto le barre.

## Versione PC (Windows)

La build Electron 1.9.0 in `desktop/` porta su PC Home, ricerca, scheda con selezione DUB/SUB,
player e lista. Supporta caroselli con frecce, scroll verticale, ricerca seek trascinando la
barra del player, fullscreen e nascondimento del puntatore dopo l'inattività. La ripresa, i
preferiti e le preferenze sono locali; la sync Google Drive è opzionale.

Il player Chromium riproduce il flusso firmato senza salvare il video. Le API passano dal
processo principale Electron; cache delle immagini e contenuti video sono solo in memoria.
Per eseguire o compilare:

```powershell
cd desktop
npm install
npm start
npm run dist:dir       # cartella portabile Windows
npm run dist:zip       # ZIP della cartella generata
npm test               # 16 test unitari
npm run test:e2e       # 40 controlli end-to-end con playback
```

Non aggiungere al repository eseguibili o cartelle build: sono grandi e si generano localmente.
Dettagli, variabili di configurazione e comandi sono in [`desktop/README.md`](desktop/README.md).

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
