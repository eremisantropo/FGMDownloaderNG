# FGMDownloader NG

Nuova applicazione Android per analizzare link e scaricare contenuti pubblici o per i quali si dispone dell'autorizzazione.

## Prima versione
- Interfaccia Jetpack Compose, tema scuro
- Incolla o condividi un link
- Analisi di collegamenti video diretti, immagini e pagine tramite yt-dlp
- Download video tramite yt-dlp in background, con notifiche di avanzamento
- Rilevamento dei download video offerti dal sito tramite browser WebView separato
- Repository e package separati da FGMDownloader precedente

## Limiti noti
Le autenticazioni di Instagram, X, Threads e Facebook sono soggette alle restrizioni dei rispettivi siti. Non viene promesso il supporto ai contenuti privati, protetti o con DRM. La disponibilità dei caroselli dipende dai dati che Instagram pubblica per la pagina richiesta.

## Compilazione
GitHub Actions > Build Android APK > artifact `FGMDownloaderNG-debug`.
Il debug APK si installa insieme alla vecchia app: package `com.fgm.downloaderng`.

## APK di prova dot-dev

Il workflow su `dot-dev` compila il debug per ARM64 con package `com.fgm.downloaderng.dotdev` e nome **FGMDownloader NG · Dev**. Si installa a fianco delle copie esistenti senza sostituirle o importarne la sessione. L'emulatore CI usa un APK x86_64 separato.

- I caroselli esposti dalla pagina pubblica vengono salvati nella sequenza originale, con numeri nel nome del file. La modalità Immagini mantiene i numeri originali e salta i video, senza salvarne le miniature. Gli elementi mancanti vengono conteggiati. Se Instagram non espone i dati, il download non viene dichiarato riuscito.
- Accedi direttamente su Instagram o X. Il profilo Firefox resta sul dispositivo e non è copiato nel motore di download; solo il sito può confermare una sessione valida.
- Il browser elenca gli allegati video HTTPS MP4/WebM offerti dal server quando scegli il download sul sito. Scarica solo se il server continua a offrire quell'allegato senza sessione. Non cattura le richieste di riproduzione, non scarica playlist intercettate e non aggira DRM o restrizioni.
- Test automatici: formati dei caroselli, ordine foto/video, errori e link; verifica su emulatore di nomi, tipi e contenuti scritti in MediaStore con una fixture senza rete; avvio riapertura app/browser su emulatore, schermata account e percorso immagine senza fallback video. Verifiche manuali ancora necessarie: un carosello pubblico reale, riaccesso con account di prova e salvataggio di un allegato offerto su un sito reale.
