# FGMDownloader NG

Nuova applicazione Android per analizzare link e scaricare contenuti pubblici o per i quali si dispone dell'autorizzazione.

## Prima versione
- Interfaccia Jetpack Compose, tema scuro
- Incolla o condividi un link
- Analisi di collegamenti video diretti, immagini e pagine tramite yt-dlp
- Download video tramite yt-dlp in background, con notifiche di avanzamento
- Cattura .m3u8/.mp4 tramite browser WebView separato
- Repository e package separati da FGMDownloader precedente

## Limiti noti
Le autenticazioni di Instagram, X, Threads e Facebook sono soggette alle restrizioni dei rispettivi siti. Non viene promesso il supporto ai contenuti privati, protetti o con DRM. Caroselli e anteprime saranno implementati successivamente dopo verifica dei test.

## Compilazione
GitHub Actions > Build Android APK > artifact `FGMDownloaderNG-debug`.
Il debug APK si installa insieme alla vecchia app: package `com.fgm.downloaderng`.
