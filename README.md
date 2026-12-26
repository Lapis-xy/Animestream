# AnimeStream — AnimeUnity su Android TV / Fire TV

App Android nativa (**Kotlin + Media3/ExoPlayer**) per guardare gli anime di **AnimeUnity**
in streaming su TV **vecchie** (Fire OS 5 / Android 5.1, `minSdk 22`) e su Android TV /
Fire TV Stick, progettata per il **telecomando (D-pad)** e per **non salvare nulla**:
nessun download, nessun file video, solo un piccolo buffer in RAM.

Il repository contiene anche i **sorgenti** del client desktop Electron 1.9.0 in `desktop/`
(senza eseguibili: nessun `.exe`, installer o ZIP viene distribuito qui).

Repository: <https://github.com/Lapis-xy/Animestream>

---

## Indice

- [Release v1.0.0](#release-v100)
- [Caratteristiche](#caratteristiche)
- [Telecomando e navigazione D-pad](#telecomando-e-navigazione-d-pad)
- [Installazione su Fire TV / Android TV](#installazione-su-fire-tv--android-tv)
- [Compilazione dal sorgente](#compilazione-dal-sorgente)
- [Firma della release](#firma-della-release)
- [Architettura](#architettura)
- [Flusso AnimeUnity](#flusso-animeunity)
- [Cache, sincronizzazione e privacy](#cache-sincronizzazione-e-privacy)
- [Player e memoria volatile](#player-e-memoria-volatile)
- [Sorgenti desktop (Electron 1.9.0)](#sorgenti-desktop-electron-190)
- [Test](#test)
- [Limiti noti](#limiti-noti)
- [Crediti, licenze e avvertenze](#crediti-licenze-e-avvertenze)

---

## Release v1.0.0

Prima release pubblica di questo repository: porta su Android TV / Fire TV la parità
funzionale con il client desktop AnimeStream 1.9.0.

| Voce | Valore |
|---|---|
| Versione | `1.0.0` (`versionName`), `versionCode 19` |
| Compatibilità | `minSdk 22` (Android 5.1 / Fire OS 5), `targetSdk 35` |
| APK release firmato | [`dist/AnimeStream-1.0.0-firetv.apk`](dist/AnimeStream-1.0.0-firetv.apk) |
| Dimensione APK | `6912138` byte |
| SHA-256 APK | `5f6f52757de835497c996dfdbd42610ba56c3e06a3b45c5fea3f72e545b577c4` |
| Checksum | [`dist/AnimeStream-1.0.0-firetv.apk.sha256`](dist/AnimeStream-1.0.0-firetv.apk.sha256) |
| Firma | v1 + v2 + v3, certificato release SHA-256 `7d771300e3116e9cf404ba9499495a1fc95ae2c050b3aa13445fbd998079825b` |
| Release GitHub | <https://github.com/Lapis-xy/Animestream/releases/tag/v1.0.0> |

**Novità della v1.0.0**

- **Home** rinnovata: hero con frecce e indicatori, righe orizzontali con frecce laterali,
  riga "Continua a guardare" con rimozione, stati skeleton/vuoto/errore e trailer AniList.
- **Ricerca** completa: debounce di 250 ms, filtro Tutti / Doppiati (ITA) / Sottotitolati,
  filtri avanzati per genere, anno, studio e ordinamento, suggerimenti, stato risultati e
  paginazione infinita (30 titoli per pagina).
- **Scheda anime**: edizioni Italiano · DUB / Originale · SUB ricavate dalle tracce degli
  episodi, fascia "La saga" con stagioni collegate, riepilogo con ricerca e filtri episodi,
  stati cella (visto, riprendi, disponibile, non disponibile), cache SWR su disco.
- **Player**: volume fino al 150% con `LoudnessEnhancer`, muto, riquadro "prossimo episodio"
  all'inizio dell'ending, avvio manuale o automatico (inizio/fine ending con preavviso di 5 s),
  countdown, retry, AniSkip v2 e ripresa automatica.
- **La mia lista**: riepilogo raccolta con 4 contatori, tab `Continua` / `In visione` /
  `Da vedere` / `Conclusi`, badge di stato, sottotitolo "Episodi da riprendere", rimozione con
  tombstone e stati vuoti con CTA verso la ricerca.
- **Impostazioni**: profilo Google Drive (nickname + immagine), qualità predefinita, AniSkip,
  boost audio 150%, avvio automatico dell'episodio successivo, sezione `Dati locali`.
- **Sicurezza audio**: aggiunto il permesso `MODIFY_AUDIO_SETTINGS` per il boost del volume.

> **Nota aggiornamento/firma**: se sul dispositivo è installata un'altra versione di
> `com.animestream.tv` firmata con una chiave diversa (ad esempio build upstream dalla
> v1.3.5 in poi), disinstallala una volta (`adb uninstall com.animestream.tv`) prima di
> installare questa. Le installazioni con la stessa chiave si aggiornano invece con
> `adb install -r`.

---

## Caratteristiche

### Home
- Hero a scorrimento automatico con banner, titolo, trama, metadati, pulsanti "▶ Guarda ora"
  e "Trailer", frecce laterali e indicatori cliccabili.
- Riga **Continua a guardare**: card in griglia con anteprima, tempo trascorso/totale, tempo
  rimanente, barra di avanzamento e azione **Rimuovi** (con tombstone per la sync).
- Righe orizzontali curate con frecce di scorrimento, caricamento skeleton, stati vuoto e
  errore con retry: **Aggiornati di recente**, **Di tendenza**, **Doppiati in italiano**,
  **In corso**.
- Cache locale delle risposte catalogo per un'apertura immediata e aggiornamento in background.

### Ricerca
- Campo di ricerca con **debounce di 250 ms**, pulsante di cancellazione e gestione Invio.
- Filtri rapidi **Tutti / Doppiati (ITA) / Sottotitolati**.
- Filtri avanzati: **Genere**, **Anno**, **Studio** e ordinamento (**Rilevanza**, **Titolo
  A–Z**, **Anno più recente**, **Voto più alto**).
- Suggerimenti rapidi (One Piece, Naruto, Demon Slayer) a campo vuoto.
- Riga di stato con numero risultati / titoli caricati, paginazione a 30 risultati per pagina
  con infinite scroll, stati vuoto/errore con retry e voce "Nessun risultato trovato".

### Scheda anime
- Banner (mostrato solo se disponibile), locandina, titolo, metadati, trama, generi, studio.
- **Edizioni** ricavate dalle lingue delle tracce degli episodi: chip `Italiano · DUB` e
  `Originale · SUB` quando sono presenti più lingue; la scelta viene mantenuta finché la
  lingua resta disponibile. Fallback con segnaposto quando la lingua è solo d'archivio.
- **La saga**: fascia orizzontale con stagioni collegate (prequel → stagione corrente →
  sequel, ordinate anche per anno), stato per ogni card (`Stai guardando`, ecc.), frecce di
  scorrimento e ricerca su AnimeUnity archivio tramite MAL ID / titolo.
- **Episodi**: riepilogo (`12 episodi`, `30 episodi caricati · 120 totali`), campo di ricerca
  per numero, filtri **Tutti / Non visti / Visti** con conteggi, messaggio vuoto dedicato.
- Celle episodio con stato **Visto**, **Riprendi**, **Disponibile**, **Non disponibile**
  (disabilitata), lingua e qualità; apertura del dialog qualità con dimensione file e avvio
  del player.
- **Cache episodi SWR** su disco (`filesDir/episode-cache/`): visualizzazione immediata,
  rivalidazione della prima pagina in background e caricamento dei blocchi successivi su
  richiesta durante lo scroll.

### Player
- **Media3 ExoPlayer 1.8** su MP4 firmato o HLS (`.m3u8`); nessun file salvato, nessun
  `DownloadService`, nessun permesso di storage.
- Ripresa automatica dalla posizione salvata; salvataggio in uscita e periodico.
- **Barra di avanzamento** selezionabile e trascinabile con D-pad (◀ ▶ ±10 s), protezione
  durante il buffering, OK play/pausa, tieni premuto ▶ = +85 s, ▼ apre la barra, ▲ sale sulla
  barra e poi chiude; auto-hide rapido (1,8 s).
- **Volume** 0–100% diretto su ExoPlayer e fino al **150%** tramite `LoudnessEnhancer` (solo
  con Boost audio attivo e sessione audio pronta), **Muto** con tasto dedicato.
- **AniSkip v2**: intervalli OP / ED / recap con intervalli catturati da AniSkip; modalità
  Off / Pulsante / Automatico e toggle per ED e recap.
- **Prossimo episodio**: il riquadro arancione appare all'inizio dell'ending, scompare se si
  torna indietro e non precarica il video. Avvio manuale con OK oppure automatico:
  - **All'inizio dell'ending** (`ending-start`) con preavviso di 5 secondi;
  - **Alla fine dell'ending** (`ending-end`).
  A fine episodio senza avvio automatico compare il countdown di 5 secondi (OK avvia subito,
  Indietro annulla).
- Episodio segnato come visto all'inizio dell'ending; retry con rinnovo automatico dell'URL
  firmato scaduto (margine 120 s) e messaggi di errore leggibili.

### La mia lista
- Riepilogo della raccolta con **4 contatori** (Continua, In visione, Da vedere, Conclusi)
  in formato zero-padded (`00`, `01`, …).
- Tab nell'ordine desktop: **Continua** (`Riprendi la visione`), **In visione** (`I tuoi
  anime in corso`), **Da vedere** (`La prossima maratona`), **Conclusi** (`La collezione
  completata`).
- Riga "Episodi da riprendere" con conteggio e griglia "Continua" con copertine, tempo
  trascorso/rimanente e modalità **Rimuovi**.
- Card degli anime salvati con **badge di stato** (`In visione`, `Da vedere`, `Concluso`).
- Stati vuoti dedicati per ogni tab con testo desktop e CTA **Esplora gli anime** /
  **Scopri un anime** che apre la Ricerca.

### Impostazioni
- **Profilo Google Drive**: login tramite codice dispositivo (device-code OAuth), nickname e
  immagine del profilo (galleria o URL), logout e rimozione immagine.
- **Qualità predefinita**: Auto / 1080p / 720p / 480p.
- **Salto intro AniSkip**: Off / Pulsante / Automatico + inclusione ED e recap.
- **Amplificazione audio**: `Boost 150%: Off/On`.
- **Episodio successivo**: `Richiedi OK` / `Automatico · preavviso 5s` e scelta
  `All'inizio dell'ending` / `Alla fine dell'ending`.
- **Dati locali**: riepilogo versione, cancellazione cronologia locale, stato sync.
- Stato dell'account e sincronizzazione aggiornati a ogni apertura della schermata.

### Account e sincronizzazione (opzionale)
- Login Google Drive con device-code OAuth e scope `drive.file`.
- Sincronizzazione **offline-first** di "Continua a guardare", episodi visti, anime salvati
  con stato, nickname e immagine profilo, indice della cache episodi.
- Payload JSON compresso **GZIP**, merge deterministico dei conflitti, tombstone per le
  rimozioni; i video non vengono mai sincronizzati né caricati.
- Senza account tutto funziona regolarmente in locale; la sync parte all'avvio dell'app.

---

## Telecomando e navigazione D-pad

| Schermata | Comandi |
|---|---|
| **Globale / Home / Lista** | D-pad per spostare il focus, OK per aprire, Back torna alla Home (Back sulla Home esce). Su Lista: OK apre la scheda, tieni premuto OK apre sposta/rimuovi. |
| **Cerca** | OK sul campo di testo apre la tastiera di sistema; "Cerca" o Invio avviano la ricerca; D-pad sui filtri e sui risultati. |
| **Scheda anime** | D-pad tra edizioni, stagioni, ricerca/filtri ed episodi; OK su episodio → dialog qualità → player; Back torna indietro. |
| **Player** | OK/Play-Pausa = play/pausa; ◀ ▶ = ±10 s; tieni premuto ▶ (o tasto skip) = +85 s (salta sigla); ▲/▼ per barra e controlli; volume e muto dalla barra. |
| **Fine episodio** | OK avvia subito il successivo, Indietro annulla. |
| **Impostazioni** | D-pad tra i controlli, OK attiva/toggia, Back torna alla Home. |

---

## Installazione su Fire TV / Android TV

1. Abilita le app da fonti sconosciute:
   - **Fire TV**: *Impostazioni → My Fire TV → Opzioni sviluppatore → App da fonti sconosciute*;
   - **Fire OS 5**: *Impostazioni → Sistema → Opzioni sviluppatore*.
2. Installa l'APK:
   - con **Downloader** o browser, apri il link dell'asset della release
     [`AnimeStream-1.0.0-firetv.apk`](https://github.com/Lapis-xy/Animestream/releases/download/v1.0.0/AnimeStream-1.0.0-firetv.apk);
   - oppure via computer con ADB:

     ```bash
     adb install -r dist/AnimeStream-1.0.0-firetv.apk
     ```

     Se l'installazione fallisce per firma diversa (build precedente con altra chiave),
     disinstalla prima: `adb uninstall com.animestream.tv`.
3. L'app compare tra le app e nel launcher TV (`LEANBACK_LAUNCHER`, banner 16:9, icona
   adattiva/rotonda).

Verifica del checksum (PowerShell):

```powershell
Get-FileHash .\AnimeStream-1.0.0-firetv.apk -Algorithm SHA256
Get-Content .\AnimeStream-1.0.0-firetv.apk.sha256
```

---

## Compilazione dal sorgente

**Requisiti**

- JDK 17 (es. `C:\Program Files\Java\jdk-17`, impostare `JAVA_HOME`);
- Android SDK con **platform 35** e **build-tools 35**;
- `local.properties` nella radice con `sdk.dir=...` (file ignorato da Git);
- Gradle wrapper 8.13 incluso nel repository.

**Comandi** (Windows PowerShell):

```powershell
$env:JAVA_HOME = 'C:\Program Files\Java\jdk-17'

.\gradlew.bat assembleDebug          # -> app/build/outputs/apk/debug/app-debug.apk
.\gradlew.bat assembleRelease        # R8 + shrinkResources -> app/build/outputs/apk/release/app-release.apk
.\gradlew.bat testDebugUnitTest      # 167 test JVM/Robolectric
.\gradlew.bat lintDebug              # lint Android
```

Su Linux/macOS sostituire `.\gradlew.bat` con `./gradlew`.

Con `signing/keystore.properties` presente, sia `debug` sia `release` vengono firmati con la
stessa chiave release (così il debug si aggiorna in place con la release); senza quel file si
ottengono debug con chiave standard e release non firmato.

Per rigenerare icona e banner (PowerShell 5.1+ con GDI+):

```powershell
powershell -NoProfile -ExecutionPolicy Bypass -File tools\generate-branding.ps1
```

---

## Firma della release

`app/build.gradle.kts` legge `signing/keystore.properties` (non versionato) e crea
`signingConfigs.release` con firma **v1 + v2 + v3**.

File sensibili **ignorati da Git** (non vanno mai committati):

- `signing/*.jks` / `signing/*.keystore`
- `signing/keystore.properties`
- `signing/legacy-backup/`
- `local.properties` (SDK, eventuali client ID/secret OAuth)
- `desktop/node_modules/`, `desktop/dist/`, `desktop/build/google-drive-client-secret.txt`

Esempio di `signing/keystore.properties`:

```properties
storeFile=signing/animestream-release.jks
storePassword=<password>
keyAlias=animestream
keyPassword=<password>
```

Per generare una nuova chiave (PowerShell):

```powershell
keytool -genkeypair -v -keystore signing\animestream-release.jks -storetype PKCS12 `
  -storepass "<PASSWORD>" -keypass "<PASSWORD>" -alias animestream `
  -keyalg RSA -keysize 2048 -validity 10000 `
  -dname "CN=AnimeStream, OU=Fire TV, O=AnimeStream, C=IT"
```

Verifica della firma dell'APK con `apksigner` (build-tools 35):

```powershell
apksigner verify --verbose --print-certs dist\AnimeStream-1.0.0-firetv.apk
```

La chiave va conservata con cura: è l'unica cosa che permette di aggiornare in place l'app
già installata. L'APK della v1.0.0 è firmato con il certificato release indicato nella
sezione [Release v1.0.0](#release-v100).

---

## Architettura

```
app/src/main/java/com/animestream/tv/
├── App.kt                     init TLS legacy, store, cache episodi, image loader, auth, sync
├── data/
│   ├── Models.kt              AnimeRecord, AnimeSeason, Episode, VideoTrack, Rendition, ResolvedStream (+ codec JSON)
│   ├── AnimeUnityParser.kt    parsing puro dei payload JSON (testabile su JVM)
│   ├── AnimeUnityApi.kt       client API: archive, episodePage, renditions, resolve; failover domini
│   ├── AniListApi.kt          trailer YouTube per anilist_id (GraphQL, best-effort)
│   ├── AniSkipApi.kt          intervalli OP/ED/recap da AniSkip
│   ├── Tls.kt                 TlsPolicy, CompositeTrustManager, LegacyTls (Conscrypt su API 22-23), root moderne bundled
│   ├── HttpClient.kt          OkHttp condiviso (connection pool, timeout, TLS legacy) per API, immagini, sync e player
│   ├── RateLimiter.kt         token bucket adattivo + RetryPolicy (Retry-After / backoff esponenziale)
│   ├── EpisodeCache.kt        cache episodi JSON su disco con LRU, EpisodeCachePolicy (SWR/paginazione) e singleton
│   ├── EpisodeRepository.kt   rivalidazione SWR, caricamento blocchi, episodio successivo (+ EpisodeSequence)
│   ├── ArchiveCache.kt        cache locale del catalogo (risposte archive)
│   ├── SearchCache.kt         cache della ricerca e delle pagine
│   ├── TrailerCache.kt        cache degli URL trailer AniList
│   ├── PagingPolicy.kt        regola di prefetch su scroll condivisa
│   ├── QualityPolicy.kt       scelta/ordine qualità + StreamExpiry (margine 120 s)
│   ├── WatchStore.kt          continua a guardare, visti, lista salvata, qualità, boost audio, autoplay, timestamp e dirty flag
│   ├── Sync.kt                SyncPayload GZIP+JSON, AuthTokenCodec, SyncMergePolicy, SyncEngine, CloudSyncBackend
│   ├── AuthRepository.kt      sessione account persistente, import/export token, device-code login
│   ├── SyncManager.kt         orchestrazione offline-first su scope applicativo (nessun Context/Activity trattenuto)
│   ├── GoogleDriveSyncBackend.kt  sync Drive con device-code OAuth
│   └── HttpCloudSyncBackend.kt    implementazione HTTP alternativa (SYNC_BASE_URL)
├── ui/
│   ├── MainActivity.kt        top bar (Home / Cerca / La mia lista / Impostazioni) + 4 schermate
│   ├── Screen.kt              interfaccia Screen + openDetail
│   ├── HomeScreen.kt          hero, trailer, righe orizzontali con frecce, continua a guardare
│   ├── SearchScreen.kt        ricerca con debounce, filtri avanzati, suggerimenti, griglia infinita
│   ├── SearchControls.kt      logica pura di filtro/ordinamento/stato ricerca (desktop search.js)
│   ├── ListScreen.kt          la mia lista con riepilogo, contatori, tab e stati vuoti
│   ├── ListControls.kt        testi/regole pure della lista (desktop list.js)
│   ├── SettingsScreen.kt      qualità, AniSkip, boost audio, autoplay, dati locali, account/sync
│   ├── DetailActivity.kt      scheda anime, edizioni, stagioni collegate, episodi filtrabili con cache SWR, dialog qualità
│   ├── DetailControls.kt      regole pure di scheda/edizioni/stagioni/episodi (desktop detail.js)
│   ├── PlayerActivity.kt      ExoPlayer, buffer adattivo, HLS/MP4, overlay D-pad, autoplay, skip intro, ripresa, volume boost
│   ├── StreamRefresher.kt     refresh automatico dell'URL firmato (senza toccare i segmenti HLS)
│   ├── PlayerRequest.kt       dati passati al player
│   ├── ResumeHelper.kt        riprende una voce di "Continua a guardare"
│   └── *Adapter.kt            AnimeCardAdapter, ContinueAdapter, EpisodeAdapter
└── util/
    ├── Format.kt              durata, dimensioni, etichette lingua
    ├── Ui.kt                  tvFocus (scala + elevazione), colore hex
    ├── MemoryPolicy.kt        ImageCachePolicy, BitmapSizePolicy, PlayerBufferPolicy
    ├── StreamFormat.kt        StreamFormat (HLS), StreamUriPolicy, PlaybackPolicy (skip intro)
    ├── PlayerKeyPolicy.kt     politica tasti D-pad del player (desktop player.js)
    ├── AvatarStore.kt         immagine profilo locale/sincronizzata
    └── ImageLoader.kt         LRU dinamica (1/8 heap, 16-64 MB), RGB_565, inSampleSize, cancel su recycle
```

Risorse Android principali:

- `app/src/main/res/layout/`: `main.xml`/`screen_home.xml`, `screen_search.xml`,
  `screen_list.xml`, `screen_settings.xml`, `activity_detail.xml`, `activity_player.xml`,
  `item_anime_card.xml`, `item_episode.xml`, `item_spinner.xml`, `view_home_row.xml`.
- `app/src/main/res/drawable/`: sfondi e badge delle card, frecce, pannelli ricerca, overlay
  player, icone volume.
- `app/src/main/res/raw/`: certificati root TLS aggiuntivi (ISRG X2, Sectigo R46, GTS R4).
- `app/src/main/res/mipmap-*` e `drawable-*/banner.png`: icona e banner Fire TV (generati da
  `tools/generate-branding.ps1`).
- `app/src/main/AndroidManifest.xml`: permessi `INTERNET`, `ACCESS_NETWORK_STATE`,
  `MODIFY_AUDIO_SETTINGS`; `MainActivity` con intent `LEANBACK_LAUNCHER` e `LAUNCHER`.

---

## Flusso AnimeUnity

| Passo | Chiamata | Note |
|---|---|---|
| Catalogo / ricerca | `GET /api/archive?page=&query=&sort_by=&language=&status=` | 30 record per pagina; `query` è la ricerca |
| Episodi | `GET /api/anime/{id}/episodes?start=N` | `start` è un filtro d'intervallo, `total` è il numero d'episodio più alto; si avanza di `tab_size` finché `start > total` |
| Rendition | `GET /api/episodes/{episodeId}/downloads` | si verifica che la voce con `id == videoId` esista (altrimenti il payload è di un altro anime) |
| File | `GET /episode-videos/{videoId}/download?quality=N` | 302 verso un MP4 firmato (`token`, `expires` = +24 h, `filename`); il `Location` si legge senza seguire il redirect |
| Trailer | `POST https://graphql.anilist.co` con `anilist_id` | `trailer.id` se `site == youtube` |
| AniSkip | API AniSkip v2 per `malId` + numero episodio | intervalli `op` / `ed` / `recap` |

Dettagli:

- Header `User-Agent` Firefox + `Accept-Language it-IT`; il CDN risponde anche senza
  `Referer`, ma il player li manda comunque.
- Limite portale: 60 richieste/minuto per IP → `AnimeUnityApi` usa un token bucket adattivo
  (burst di 8, poi una richiesta ogni ~1,05 s) e su `429` aspetta `Retry-After` o un backoff
  esponenziale (2–60 s).
- Tutto passa da un unico `OkHttpClient` con pool condiviso e stack TLS legacy: Conscrypt su
  API 22–23, root moderne bundled (ISRG Root X1/X2, Sectigo R46, GTS R4), TLS 1.2 forzato.
- Domini: `animeunity.cv` e, in caso di rete/5xx, i mirror `.co`, `.to`, `.it`.

---

## Cache, sincronizzazione e privacy

### Cache locale
- **Cache episodi su disco** (`filesDir/episode-cache/anime_<id>.json`, LRU max 40 serie):
  metadati, totale episodi noto, `tab_size` e blocchi già scaricati. Aprendo una scheda i dati
  in cache compaiono subito; in background si richiede solo la prima pagina. Se il totale non
  cambia non si scarica altro; se cresce si aggiorna solo il blocco di coda; scorrendo la
  griglia si caricano i blocchi mancanti su richiesta.
- **Cache catalogo/ricerca/trailer**: risposte archive e pagine di ricerca memorizzate in
  locale, URL trailer AniList in cache; le immagini passano dalla LRU in memoria.
- **Stato di visione** in `SharedPreferences`: continua a guardare, episodi visti, lista
  salvata, qualità predefinita, preferenze AniSkip, boost audio, autoplay.

### Sincronizzazione Google Drive (opzionale, offline-first)
- Login con codice dispositivo e scope `drive.file`; sessione salvata localmente.
- Sincronizza: "Continua a guardare" (+ tombstone di rimozione), episodi visti, anime salvati
  con stato, nickname, immagine profilo e indice della cache episodi.
- Payload JSON compresso **GZIP**; i conflitti vengono risolti in modo deterministico;
  la sync parte all'avvio e dopo le modifiche, con stato/dirty flag persistente.
- **Non** vengono sincronizzati né caricati video o immagini dei contenuti.
- Configurazione OAuth per build locali (in `local.properties` o `-P`, mai committata):
  `animestream.googleDriveClientId` e `animestream.googleDriveClientSecret`. In alternativa
  è disponibile il backend HTTP con `-Panimestream.syncBaseUrl=https://...`.

### Cosa viene salvato
- Su disco restano solo: preferenze locali, cache episodi JSON (piccola, LRU, cancellabile),
  cache catalogo/ricerca, sessione account opzionale, immagine profilo.
- **Nessun file video**: i video restano in streaming; non esistono download, `DownloadService`
  o permessi di storage.

---

## Player e memoria volatile

- ExoPlayer riproduce l'MP4/HLS in streaming con `DefaultLoadControl` adattivo: 15–30 s di
  buffer e tetto 24 MB sotto 2 GB di RAM; 45–60 s e 64 MB da 2 GB in su. Solo RAM.
- Le immagini passano da una `LruCache` in memoria dimensionata su
  `ActivityManager.getMemoryClass()` (1/8 della heap, min 16 MB, max 64 MB), bitmap RGB_565
  sottocampionate sulle dimensioni reali della view; le richieste in volo vengono cancellate
  quando la view viene riciclata.
- L'URL firmato dura 24 h: `ResolvingDataSource` + `StreamRefresher` lo rinnovano se una
  richiesta cade negli ultimi 120 s (per HLS riscrive solo la playlist, non i segmenti); su
  errore del player c'è un retry con rinnovo.
- Gli errori Media3 vengono mappati su codici HTML5 per messaggi leggibili; i retry sono
  gestiti con backoff.

---

## Sorgenti desktop (Electron 1.9.0)

In `desktop/` sono inclusi **solo i sorgenti** del client desktop Electron 1.9.0 (UI,
store, API, cache, sync, script di build). Non sono presenti né distribuiti eseguibili,
installer o ZIP; `desktop/dist/` e `desktop/node_modules/` sono ignorati da Git.

> **Nota**: gli asset grafici del desktop 1.9.0 (`desktop/renderer/assets/torii-icon.png`,
> `list-hero-hq.png` e `list-hero.png`) sono inclusi nel repository e negli asset di release;
> gli stessi PNG sono copiati in `app/src/main/res/drawable-nodpi/` e usati dall'app Android TV
> per la sidebar, la Libreria e la Ricerca.

Per eseguire o compilare il desktop localmente (serve il client OAuth Google Drive per la
sync, vedi [`desktop/README.md`](desktop/README.md)):

```powershell
cd desktop
npm install
npm start              # avvia Electron dal sorgente
npm test               # test unitari Node
npm run test:e2e       # controlli end-to-end con playback reale
npm run dist:dir       # build portabile Windows (locale, ignorata da Git)
```

Caratteristiche del client desktop: Home con caroselli a frecce e scroll verticale, ricerca
con filtri avanzati, scheda con selezione DUB/SUB e stagioni collegate, player HTML5 con
seek trascinabile, fullscreen, volume/muto e AniSkip, lista, impostazioni; i dati sono
condivisi con Android tramite la stessa sync Google Drive.

---

## Test

**Android** — `.\gradlew.bat testDebugUnitTest` → **167 test JVM/Robolectric verdi** in 38
suite:

- `AnimeUnityParserTest` (8): payload modellati sull'API vera (conteggio episodi, banner,
  colori, tracce ITA/JPN/CHN, rendition, trappola video id, `Location` con `expires`/`filename`).
- `AnimeUnityStreamResolutionTest` (3), `StreamMirrorPolicyTest` (3), `AniListApiTest` (1):
  risoluzione stream, failover mirror e parità API.
- `QualityPolicyTest` (4), `StreamExpiryTest` (2), `FormatTest` (3), `RecordCodecTest` (2):
  scelta qualità, scadenza URL, formattazione e codec JSON.
- `RateLimiterTest` (3), `RetryPolicyTest` (2): token bucket e backoff.
- `EpisodeCachePolicyTest` (10), `EpisodeCacheStoreTest` (7), `EpisodeSequenceTest` (7):
  rivalidazione SWR, blocchi lazy, LRU su disco, merge indice, episodio successivo.
- `ArchiveCacheStoreTest` (5), `SearchCacheTest` (5), `TrailerCacheTest` (6),
  `PagingPolicyTest` (3), `PrefetchPolicyTest` (3): cache e paginazione.
- `MemoryPolicyTest` (3), `ImageLoaderDedupeTest` (2): cache immagini, buffer, dedupe.
- `StreamFormatTest` (3), `TlsTest` (6), `LegacyTlsLazyTest` (1): HLS/URI, TLS e root moderne.
- `SyncCodecTest` (6), `SyncMergePolicyTest` (5), `SyncEngineTest` (4),
  `GoogleDriveSyncBackendTest` (6), `HttpCloudSyncBackendTest` (1), `AuthRepositoryTest` (2),
  `WatchStoreSyncTest` (14): payload GZIP, token, merge, sync offline-first.
- `PlayerKeyPolicyTest` (4), `PlayerActivityKeyTest` (5), `AniSkipAndFormatTest` (7):
  controlli D-pad, chiavi extra, countdown e AniSkip.
- `AdapterUpdateTest` (3): aggiornamento adapter e badge di stato.
- `UiSmokeTest` (5), `UiParitySmokeTest` (4), `UiControlsTest` (8): Activity e schermate
  Robolectric (MainActivity, DetailActivity, Lista, Impostazioni) e regole pure di
  ricerca/scheda/lista allineate al desktop.
- `LiveAnimeUnityTest` (1): end-to-end sul portale reale; si salta da solo se manca la rete.

Altri controlli eseguiti per la v1.0.0: `assembleDebug`, `assembleRelease` (R8 +
shrinkResources) e `lintDebug` completati senza errori; firma release verificata con
`apksigner` (v1/v2/v3) e versione verificata con `aapt2 dump badging`.

**Desktop**: i sorgenti mantengono i test Node/Electron descritti in
[`desktop/README.md`](desktop/README.md) (`npm test`, `npm run test:e2e`); non vengono
eseguiti dalla build Android.

---

## Limiti noti

- **Solo AnimeUnity**: non è inclusa la sezione Movies/altri provider.
- La sync Google Drive è facoltativa: senza account lo stato resta locale; la build locale
  richiede le credenziali OAuth (client ID/secret) in `local.properties`.
- Il backend HTTP (`HttpCloudSyncBackend`) resta un'alternativa per chi configura
  `-Panimestream.syncBaseUrl=https://...` con gli endpoint previsti.
- Stream HLS: riconosciuto dall'estensione `.m3u8` dell'URL risolto; il backend AnimeUnity
  attuale restituisce MP4 firmati, quindi il percorso HLS è pronto ma non esercitato dal vivo.
- Conscrypt aggiunge librerie native (~5 MB nell'APK debug, ridotte dalla release R8: APK
  firmato ~6,9 MB): è il prezzo per un TLS moderno su Fire OS 5 senza Google Play Services.
- Verificato su Fire TV Stick reale (AFTSS, Fire OS 9, 1080p) con APK release firmato; non
  testato specificamente su Fire OS 5 / Android 5.1 né su emulatori Android TV.
- `targetSdk 35`: su Android 15 il sistema forza l'edge-to-edge; i layout radice usano
  `fitsSystemWindows` per non finire sotto le barre.
- Gli asset grafici desktop (`torii-icon.png`, `list-hero-hq.png`, `list-hero.png`) sono
  inclusi nel repository e negli asset di release (vedi sopra).

---

## Crediti, licenze e avvertenze

- Flusso API AnimeUnity documentato dal downloader desktop
  [piciolo/AnimeSaturn-AnimeUnity-Downloader](https://github.com/piciolo/AnimeSaturn-AnimeUnity-Downloader)
  (usato solo come documentazione; l'implementazione Kotlin è originale).
- Palette e stile ispirati al sito/app [AnimeTV](https://animetv-fork.github.io); nessun file
  del sito è incluso nell'APK (icone e banner sono generati da `tools/generate-branding.ps1`).
- `desktop/` usa Electron (MIT) e electron-builder (MIT); nessuna dipendenza runtime oltre a
  Electron.
- `reference/` è in `.gitignore` e non fa parte del progetto.
- Il codice deriva dal progetto AnimeStream di Marcu08; questo repository è una copia
  pubblicata da Lapis-xy con release v1.0.0 e README aggiornato.

**Avvertenza**: AnimeUnity distribuisce contenuti senza autorizzazione. L'app non ospita né
salva video; usala solo per contenuti che hai il diritto di guardare e rispettando leggi sul
diritto d'autore e i termini del servizio. Il software è fornito così com'è, senza garanzie.
