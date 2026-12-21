# AnimeStream per PC (Windows / macOS / Linux)

Client desktop per AnimeUnity, versione PC dell'app Android: **Electron 45** (finestra nativa,
Chromium per il player `<video>`), interfaccia identica per palette e flussi a quella TV ma
pensata per **tastiera + mouse**.

- **Nessun download, nessun file video**: il player riproduce l'MP4 firmato in streaming; la
  sessione Electron non è persistente (`partition: 'animestream-memory'`), quindi anche la cache
  HTTP di immagini e video vive solo in RAM e sparisce alla chiusura.
- **Unico file su disco**: `%APPDATA%\AnimeStream\animestream-state.json` con "Continua a
  guardare", episodi visti e qualità predefinita (come le SharedPreferences di Android).
  **Gli account non esistono e non c'è sincronizzazione tra PC e Android**: i due stati sono
  indipendenti e locali.
- **Trailer**: si apre nel browser predefinito (YouTube), tramite `shell.openExternal`.

## Avvio e build

```powershell
cd desktop
npm install              # scarica Electron (una volta)
npm start                # avvia l'app dal sorgente

npm run dist:dir         # -> dist/win-unpacked/AnimeStream.exe (cartella portabile)
npm run dist:zip         # -> dist/AnimeStream-1.0.0-win-x64.zip (circa 150 MB)
```

`AS_EXE=<percorso di AnimeStream.exe> npm run test:e2e` esegue gli stessi test end-to-end sul
pacchetto già compilato.

## Comandi da tastiera

| Dove | Tasti |
|---|---|
| Generale | frecce per spostare il focus (navigazione spaziale), Invio per attivare, Esc/Backspace per tornare indietro (dalla scheda anime alla tab, dalle altre tab alla Home) |
| Cerca | digita nel campo e premi Invio; freccia giù passa ai filtri e poi alla griglia |
| Scheda anime | Invio su "Guarda ora" → dialog qualità (frecce su/giù, Invio per scegliere, Esc per annullare) |
| Player | Spazio/Invio play-pausa · ← → ±10 s · ↑ ↓ volume · M muto · F schermo intero · Esc esci (salva il punto) |
| La mia lista | Invio riprende, Canc rimuove la voce |
| Mouse | tutto cliccabile; nel player clic sul video = play/pausa, il movimento mostra i controlli |

## Architettura

```
desktop/
├── package.json            electron 45.8.2, electron-builder 26.18.0
├── build/icon.png|ico      icona generata (stesso disegno dell'app Android)
├── scripts/
│   ├── zip-dist.js         comprime dist/win-unpacked in uno zip portabile
│   └── e2e.mjs             test end-to-end via CDP (26 controlli, incluso il playback reale)
├── src/
│   ├── main.js             processo principale: finestra, sessione in memoria, IPC
│   ├── preload.js          contextBridge -> window.anime (nessun Node nel renderer)
│   ├── api.js              client AnimeUnity + AniList (stesse regole del client Android:
│   │                       pacing 1,05 s, retry 429, failover domini, verifica video id)
│   ├── store.js            stato locale JSON (continua a guardare, visti, qualità)
│   ├── api.test.js         9 test unitari (parser, politica qualità, scadenza URL)
│   ├── store.test.js       1 test (salva/aggiorna/completa/rimuove/persistenza)
│   └── live.test.js        test dal vivo: archive → episodi → rendition → URL firmato → CDN
└── renderer/
    ├── index.html          CSP rigida, viste e player
    ├── styles.css          palette GitHub-dark (bg #0B0F14, primary #58A6FF, verde #238636)
    └── app.js              UI senza framework: focus spaziale, Home, Cerca, scheda, player,
                            "La mia lista", Impostazioni
```

### Flusso di rete

Tutto il traffico API passa dal processo principale (niente CORS, niente richieste dal
renderer): `GET /api/archive`, `GET /api/anime/{id}/episodes?start=N`,
`GET /api/episodes/{id}/downloads`, `GET /episode-videos/{video}/download?quality=N`
(302 letto senza seguire il redirect). Il renderer riceve solo dati già interpretati via IPC
e carica direttamente solo le immagini (`img.animeunity.cv`) e il `<video>` dal CDN firmato.
Il CDN risponde anche senza `Referer` (verificato: `206 video/mp4` con il solo User-Agent).

### Robustezza del player

- Watchdog a 12 s: se il CDN non consegna i primi byte, l'URL firmato viene risolto di nuovo e
  il video ricaricato (una volta sola, poi si esce con un avviso).
- Evento `error` del `<video>`: stesso rinnovo, riprendendo dal secondo corrente.
- Il punto di ripresa viene salvato ogni 5 s e **prima** di uscire (Esc, fine episodio, chiusura
  finestra); a fine episodio la voce sparisce da "Continua a guardare" e l'episodio diventa ✓.

## Test

```powershell
cd desktop
npm test           # 10 test unitari (parser, store, politica qualità)
npm run test:live  # 1 test end-to-end sull'API vera (si salta senza rete)
npm run test:e2e   # 26 controlli sull'app Electron avviata, con screenshot in %TEMP%\animestream-e2e
```

Risultato dell'ultima esecuzione: **10/10 unitari**, **1/1 live** (`Jujutsu Kaisen · ep 1 (ita)
→ 1080p · JujutsuKaisen_Ep_01_ITA.mp4`), **26/26 E2E** sia dal sorgente sia dal pacchetto
`dist/win-unpacked/AnimeStream.exe`.

## Limiti noti

- Pacchetto non firmato (SmartScreen può chiedere "Ulteriori informazioni → Esegui comunque").
- Ricerca: prima pagina (30 risultati); "Sottotitolati" filtrato lato client; niente autoplay
  dell'episodio successivo (come su Android).
- Solo AnimeUnity; niente AnimeSaturn.
- Gli stati "Continua a guardare" di PC e Android non si sincronizzano (nessun account).
