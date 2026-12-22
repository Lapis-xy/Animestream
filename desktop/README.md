# AnimeStream per PC (Electron)

Client desktop per AnimeUnity, realizzato con **Electron 45**. Riutilizza i flussi principali
dell'app Android, con interfaccia e controlli pensati per **tastiera + mouse**. Il pacchetto
Windows viene generato con electron-builder.

## Funzionalità

- **Home**: banner hero, continua a guardare e righe di anime; le righe scorrono con frecce
  laterali e la rotella del mouse scorre la pagina verticalmente.
- **Ricerca e scheda**: risultati aggiornati mentre digiti, filtri per doppiati/sottotitolati,
  generi, anno e studio, stagioni collegate scorrevoli, episodi filtrabili e scelta della qualità.
- **Player**: streaming MP4 senza salvare i video, ripresa automatica, controlli tastiera e
  mouse, volume regolabile e muto, seek trascinabile, schermo intero e pulsante AniSkip attivo
  solo durante l'intervallo da saltare. Gli episodi vengono segnati come visti all'inizio
  dell'ending (quando AniSkip lo rileva); i film, negli ultimi 10 minuti. Il riquadro arancione
  del prossimo episodio appare all'inizio dell'ending, scompare se si torna indietro e non
  precarica il video. L'avvio automatico ha 5 secondi di preavviso e può partire all'inizio
  oppure alla fine dell'ending.
- **La mia lista e impostazioni**: riepilogo della raccolta, ripresa in evidenza, anime salvati,
  qualità predefinita, stato di visione,
  preferenze AniSkip e profilo con immagine personalizzabile. Gli anime in riproduzione passano
  in «In visione»; l'ultimo episodio di una serie conclusa la sposta in «Completati».
- **Sync facoltativa con Google Drive**: login con codice, nickname, immagine profilo e
  sincronizzazione di cronologia, lista e progresso. La sync parte all'avvio dell'app. Le funzioni
  locali restano disponibili offline; il video non
  viene mai sincronizzato né scaricato.
- I trailer si aprono nel browser predefinito.

Lo stato di visione viene salvato in `%APPDATA%\AnimeStream\animestream-state.json`; la cache
episodi è locale e contiene solo metadati. I dati dei due client (Android e desktop) si
sincronizzano se si collega lo stesso account Google Drive.

## Avvio e build

```powershell
cd desktop
npm install              # scarica Electron (una volta)
npm start                # avvia l'app dal sorgente

npm run dist:dir         # -> dist/win-unpacked/AnimeStream.exe (cartella portabile)
npm run dist:zip         # -> dist/AnimeStream-1.9.0-win-x64.zip
npm run dist:installer   # -> dist/AnimeStream Setup 1.9.0.exe (installer Windows)
```

L'installer permette di scegliere la cartella (predefinita sotto `%LOCALAPPDATA%\Programs`),
installa lì l'app completa di DLL e risorse, crea le scorciatoie sul desktop e nel menu Start e
aggiunge la voce di disinstallazione di Windows. I dati utente in `%APPDATA%\AnimeStream` restano
separati dall'app installata. I pacchetti sono generati localmente e non vanno aggiunti al repository:
l'eseguibile contiene Electron e supera i limiti pratici per una normale modifica sorgente. Per
condividere una build portabile, usa lo ZIP. Le build Windows leggono il client secret da
`ANIMESTREAM_GOOGLE_DRIVE_CLIENT_SECRET` oppure da `animestream.googleDriveClientSecret` in
`local.properties` e lo includono nel pacchetto; in sviluppo (`npm start`) va invece impostato
nell'ambiente del processo. Un segreto incluso in un'app desktop è estraibile da chiunque riceva
l'installer: non inserirlo nel codice sorgente o nel repository e distribuisci il pacchetto solo
considerando il client OAuth come pubblico.

## Comandi da tastiera

| Dove | Tasti |
|---|---|
| Navigazione | frecce per spostare il focus, Invio per attivare, Esc/Backspace per tornare indietro |
| Cerca | digita per aggiornare i risultati; Invio avvia subito la ricerca |
| Scheda anime | Invio su un episodio apre la scelta qualità; Esc annulla |
| Player | Spazio/Invio play-pausa · ← → ±10 s · ↑ ↓ volume · M muto · F fullscreen · Esc esci |
| La mia lista | Invio riprende; Canc apre le azioni di rimozione |
| Mouse | clic per navigare; trascina la barra per cercare; rotella sul player per regolare il volume |

## Architettura

```
desktop/
├── package.json            electron 45.8.2, electron-builder 26.18.0
├── build/icon.png|ico      icona condivisa con l'app Android
├── scripts/
│   ├── zip-dist.js         crea lo ZIP portabile
│   └── e2e.mjs             test end-to-end via CDP
├── src/
│   ├── main.js / preload.js finestra Electron, IPC sicuro e bridge senza Node nel renderer
│   ├── api.js              client AnimeUnity e AniList
│   ├── store.js            cronologia, lista, qualità e preferenze
│   ├── episodeCache.js     cache episodi e paginazione
│   ├── aniskip.js          gestione degli intervalli AniSkip
│   ├── sync.js             login e sincronizzazione Google Drive
│   ├── avatar.js           immagine profilo locale e applicazione avatar sincronizzati
│   └── *.test.js           test unitari dei moduli desktop
└── renderer/
    ├── index.html / styles.css
    └── js/                 moduli UI per Home, ricerca, scheda, player, lista e impostazioni
```

## Flusso di rete e dati

- Le richieste al catalogo, agli episodi e alle qualità passano dal processo principale via IPC;
  il renderer non accede a Node.js. Sono gestiti pacing, retry 429, domini alternativi e verifica
  dell'ID video prima di usare i dati.
- Il player usa l'URL firmato del CDN. La sessione Electron è volatile e i video non vengono
  salvati; la cache HTTP sparisce alla chiusura.
- La persistenza locale contiene soltanto stato di visione, preferenze, profilo e metadati cache.
- Google Drive usa un payload compresso; login e sync sono facoltativi. Il client secret va
  fornito tramite variabile d'ambiente e non va committato.

## Test

```powershell
cd desktop
npm test           # test unitari
npm run test:live  # test sul servizio live (richiede rete)
npm run test:e2e   # controlli end-to-end, include streaming video
```

Per testare il pacchetto compilato in PowerShell:

```powershell
$env:AS_EXE = (Resolve-Path .\dist\win-unpacked\AnimeStream.exe).Path
npm run test:e2e
```

## Note

- Il pacchetto Windows non è firmato; SmartScreen può mostrare un avviso.
- I dati di sincronizzazione si condividono soltanto dopo aver collegato lo stesso account Drive.
- Solo AnimeUnity; il client dipende dalla disponibilità e dalle API del servizio.
