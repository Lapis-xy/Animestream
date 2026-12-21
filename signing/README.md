# Firme di release

La build `release` (e anche `debug`, per poter aggiornare senza perdere i dati) viene
firmata con la chiave indicata in `signing/keystore.properties`, che **non** è versionato.
Senza quel file la build resta possibile: `assembleDebug` usa la chiave di debug standard
e `assembleRelease` produce un APK non firmato.

## Creare una chiave (una sola volta, poi conservala)

```powershell
keytool -genkeypair -v -keystore signing/animestream-release.jks -storetype PKCS12 `
  -alias animestream -keyalg RSA -keysize 2048 -validity 10000 `
  -dname "CN=AnimeStream, OU=Fire TV, O=AnimeStream, C=IT"
```

Poi copia `keystore.example.properties` in `keystore.properties` e inserisci la password
scelta. `storeFile` è relativo alla radice del repository.

> La chiave privata è l'unica cosa che permette di aggiornare l'app già installata sul
> Fire TV: se la perdi dovrai disinstallare e reinstallare (perdendo i progressi locali).
