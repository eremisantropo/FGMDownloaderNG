# Punti di ripristino: dot-dev

## 2026-12-15 — versione verificata sul telefono

- Commit applicativo: [47dce57594cfc51325a7415d99a529d871845219](https://github.com/eremisantropo/FGMDownloaderNG/commit/47dce57594cfc51325a7415d99a529d871845219).
- Test manuali confermati: download Instagram, caroselli Instagram e video pubblici ordinari di X.
- [Build Android](https://github.com/eremisantropo/FGMDownloaderNG/actions/runs/49439311887) e [APK di prova originale](https://github.com/eremisantropo/FGMDownloaderNG/actions/runs/49439311887/artifacts/16833091853) (conservato da Actions fino al 15 marzo 2027); [collaudo emulatore](https://github.com/eremisantropo/FGMDownloaderNG/actions/runs/49439311906).
- Il commit è il riferimento di ripristino anche dopo la scadenza dell'artefatto. Per ricostruire il debug ARM64 con package separato: JDK 17, SDK 35, Gradle 8.11.1; dal commit indicato, `gradle :app:testDebugUnitTest :app:assembleDebug -PdotDevBuild=true --no-daemon`.
- Punto di ripristino documentato su `dot-dev` prima delle modifiche alla gestione dei download autorizzati di X. Non modifica `main`.
