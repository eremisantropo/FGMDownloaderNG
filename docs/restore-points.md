# Punti di ripristino: dot-dev

## 2026-12-15 — versione verificata sul telefono

- Commit applicativo: [47dce57594cfc51325a7415d99a529d871845219](https://github.com/eremisantropo/FGMDownloaderNG/commit/47dce57594cfc51325a7415d99a529d871845219).
- Test manuali confermati: download Instagram, caroselli Instagram e video pubblici ordinari di X.
- [Build Android](https://github.com/eremisantropo/FGMDownloaderNG/actions/runs/49439311887) e [APK di prova originale](https://github.com/eremisantropo/FGMDownloaderNG/actions/runs/49439311887/artifacts/16833091853) (conservato da Actions fino al 15 marzo 2027); [collaudo emulatore](https://github.com/eremisantropo/FGMDownloaderNG/actions/runs/49439311906).
- Il commit è il riferimento di ripristino anche dopo la scadenza dell'artefatto. Per ricostruire il debug ARM64 con package separato: JDK 17, SDK 35, Gradle 8.11.1; dal commit indicato, `gradle :app:testDebugUnitTest :app:assembleDebug -PdotDevBuild=true --no-daemon`.
- Punto di ripristino documentato su `dot-dev` prima delle modifiche alla gestione dei download autorizzati di X. Non modifica `main`.

## 15 dicembre 2026: Motori Lab, collaudato sul telefono
- Ramo di ripristino: `restore/motori-lab-2026-12-15`, commit `ca0e6f30ca558f2c7d3999323eeeb7384fd15def`.
- APK esatto: [Motori Lab, run 49606848478 / artifact 16909894667](https://github.com/eremisantropo/FGMDownloaderNG/actions/runs/49606848478/artifacts/16909894667).
- Confermato da Giuliano: video Instagram ordinari, caroselli (9 su 9), video ordinari X e YouTube. Facebook non collaudato su questo APK. Errore esplicito di verifica dell'età su un caso YouTube; cause non confermate per gli errori non riconosciuti su Instagram/X.
- Si lavora sul ramo separato `signed-session-lab`. Il ramo di ripristino non va aggiornato. Rimane distinto dal precedente Dev `47dce575`.
