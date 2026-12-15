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

Il workflow su `dot-dev` compila il debug ARM64 **FGMDownloader NG · X Test** con package `com.fgm.downloaderng.dotdev.xlab`. Si installa a fianco delle copie esistenti, compresa FGMDownloader NG · Dev, senza toccarle né importarne la sessione. Occorre accedere nel profilo di X Test per verificarne il comportamento. L'emulatore CI usa un APK x86_64 separato. Per la versione già verificata su un telefono, vedi i [punti di ripristino](docs/restore-points.md).

- I caroselli esposti dalla pagina pubblica vengono salvati nella sequenza originale, con numeri nel nome del file. La modalità Immagini mantiene i numeri originali e salta i video, senza salvarne le miniature. Gli elementi mancanti vengono conteggiati. Se Instagram non espone i dati, il download non viene dichiarato riuscito.
- Accedi direttamente su Instagram o X. Il profilo Firefox resta sul dispositivo e non è copiato nel motore di download; solo il sito può confermare una sessione valida.
- Il browser elenca gli allegati video HTTPS MP4/WebM offerti dal server quando scegli il download sul sito. Scarica solo se il server continua a offrire quell'allegato senza sessione. Non cattura le richieste di riproduzione, non scarica playlist intercettate e non aggira DRM o restrizioni.
- Test automatici: formati dei caroselli, ordine foto/video, errori e link; verifica su emulatore di nomi, tipi e contenuti scritti in MediaStore con una fixture senza rete; avvio riapertura app/browser su emulatore, schermata account e percorso immagine senza fallback video. Verifiche manuali ancora necessarie: un carosello pubblico reale, riaccesso con account di prova e salvataggio di un allegato offerto su un sito reale.


### Video offerti da X dopo l'accesso

1. Incolla il post e scegli **Apri su X · Firefox**. Se serve, accedi o completa la verifica sul sito, poi scegli **Torna al post**.
2. Usa **Scarica video** nel menu del video, se X lo mostra. Il browser integrato può salvare, previa conferma, il file consegnato direttamente da X nel contesto di quel post. Non esporta la sessione, non ripete la richiesta e non cattura la riproduzione.
3. **Scarica contenuto → Apri app X** apre il post nell'app ufficiale installata, se la funzione è disponibile lì ma non nel browser. La riproduzione non implica che X consenta il download. Il motore pubblico rimane separato e non usa l'accesso di Firefox.

I test verificano metadata dell'allegato, rifiuto di errori/risposte parziali, scrittura mediante MediaStore e regressione Instagram. Non certificano che X offra un file per un determinato account o post reale.

## APK x-stream-lab

**FGMDownloader NG · Tab Lab**, package `com.fgm.downloaderng.xstreamlab.tab`, si installa accanto a Dev e X Test. Il profilo Firefox è persistente all'interno di questa app ma isolato dalle altre copie: accedere a X una volta in Lab. L'APK ARM64 è negli artefatti della build su questo branch.

1. Incolla il link al post e scegli **Apri su X · Firefox**. Completa eventuali verifiche sul sito e usa **Torna al post**.
2. Premi **Rileva flusso video**, prova la riproduzione, poi avvia un eventuale download offerto da X. Il rilevamento è attivo per 90 secondi.
3. **Apri log → Copia log** mostra soltanto categorie e codici diagnostici; non contiene URL, nomi, query, cookie, intestazioni o token. La riproduzione eventualmente segnalata da Gecko non è prova di autorizzazione al download; l'assenza del segnale non prova un blocco.

### Decisione tecnica

- [GeckoView](https://mozilla.github.io/geckoview/javadoc/mozilla-central/org/mozilla/geckoview/GeckoSession.ContentDelegate.html): gli eventi MediaSession indicano riproduzione, non forniscono un flusso esportabile. Quando GeckoView consegna il corpo di un allegato MP4/WebM esplicito, l'app lo salva con conferma senza una seconda richiesta e senza esportare la sessione. Il log distingue accesso/navigazione, stato HTTP, allegato, formato e risultato di scrittura.
- [Media3](https://developer.android.com/media/media3/exoplayer/downloading-media): scarica HLS per la riproduzione offline in cache; non esporta un MP4. Richiede un manifest autorizzato e ulteriori richieste per varianti e segmenti. Non eredita automaticamente il profilo Gecko. L’APK riconosce VOD, live, varianti e dichiarazioni di cifratura solo da un manifest già consegnato come allegato. Dopo ulteriore conferma, il percorso HLS limitato usa [GeckoWebExecutor](https://mozilla.github.io/geckoview/javadoc/mozilla-central/org/mozilla/geckoview/GeckoWebExecutor.html) nello stesso runtime per richiedere soltanto l’inizializzazione e i segmenti HTTPS dello stesso host. Produce MP4 frammentato o MPEG-TS, senza transcodifica. Si ferma con risposte 401/403, redirect, cifratura, live, varianti, tracce separate, segmenti parziali o discontinuità. Il normale invio delle credenziali resta a Gecko; una richiesta nativa non è garantita identica al contesto di rete della scheda e non si forza la condivisione di cookie tra partizioni.
- [yt-dlp](https://github.com/yt-dlp/yt-dlp#readme): il motore corrente può scaricare un HLS a cui ha accesso autonomamente, ma è un processo distinto; non riceve la sessione Gecko. Non lo colleghiamo alla riproduzione autenticata. Il flusso pubblico esistente resta invariato. Il profilo del browser fornito a yt-dlp sul Mac spiega una possibile differenza di autenticazione; il codice del Mac non è stato ispezionato. [FFmpeg](https://ffmpeg.org/ffmpeg-formats.html) può rimontare risorse già ottenute o convertire il formato, ma non attribuisce permessi né condivide da solo la sessione Gecko; qui non è necessario per una singola traccia multiplexata, e non viene usato come secondo client in un flusso autenticato.

Le prove automatiche verificano le classificazioni e il salvataggio; una fixture fMP4 generata con FFmpeg verifica che il file risulti leggibile con MediaExtractor sul dispositivo virtuale. Rimane necessario il collaudo con un post reale di X. Una pagina visibile non dimostra che X abbia consegnato un file, e un HTTP 200 da solo non dimostra che il contenuto sia stato autorizzato.

### Diagnostica dei siti pubblici

Da **Attività**, per YouTube e Facebook si vede la versione effettivamente avviata di yt-dlp e se QuickJS/FFmpeg sono presenti nella build. La presenza dei file non dimostra l'avvio di QuickJS. L'adattatore [youtubedl-android 0.18.1](https://github.com/yausername/youtubedl-android/tree/0.18.1) passa già QuickJS e FFmpeg; se l'aggiornamento notturno fallisce si usa l'eseguibile installato. L'eseguibile incluso in origine nel tag risale a [2025.11.12](https://github.com/yausername/youtubedl-android/commit/0611bd9bdb55093ebbeeedc03bc7325e3fb1f94f).

Il log distingue requisito di accesso, verifica del sito, estrazione, formati, risposte HTTP, FFmpeg e salvataggio locale. Non mostra stderr grezzo, URL o intestazioni. Il selettore pubblico `bv*+ba/b` e la gestione delle playlist sono invariati: i test verificano le rotte Instagram, X, YouTube e Facebook e scaricano sull’emulatore un MP4 di prova generato nel progetto, senza account. Il controllo locale del motore non certifica l’accesso a un sito reale. Un secondo test sull’emulatore prova l’estrazione di metadati e la scelta del formato su esempi pubblici di YouTube, Facebook e X, senza scaricarli e senza login. Il rapporto distingue risposte dei siti ed errori del motore; non certifica il trasferimento sul telefono.

### Reel Instagram senza dati pubblici

I link diretti ai Reel usano l'URL canonico senza parametri. Nei link `/share/` si eliminano soltanto le chiavi di tracciamento note e si mantengono i parametri opachi. Il percorso dei caroselli non cambia.

Il Reel segnalato `Dgql_50REad` non contiene parametri nella forma fornita. Nella verifica anonima la pagina ha restituito HTTP 200 senza metadati video; l'estrattore nightly ha segnalato risposta multimediale vuota, quello incluso ha indicato accesso, limite o indisponibilità senza distinguerli. Questi risultati non dimostrano che l'accesso autenticato risolva il caso. Il log li distingue dagli errori di formato o salvataggio.

**Apri Reel su Instagram · Firefox** è un percorso opzionale. L’eventuale accesso resta nel profilo Gecko. **Rileva flusso video → Apri log** distingue l’evento di riproduzione, la risposta esterna MP4/HLS e l’esito di salvataggio. L’app può salvare un MP4 consegnato come allegato sul Reel o un HLS VOD compatibile e offerto esplicitamente, dopo conferma e con le stesse verifiche del percorso X. L’assenza di un evento Gecko non esclude che il video sia riproducibile, e la prova con un account reale non è sostituita dal test emulato. Il percorso anonimo e i download dei caroselli restano indipendenti. La riproduzione non attiva la cattura.


### URL diretto con autorizzazione al download

Il percorso pubblico standard non richiede un menu di download né filtra i video in base al tema. Il Lab conserva il percorso automatico per gli allegati, ma **Salva da URL diretto** accetta separatamente un URL HTTPS di file MP4/WebM o manifest HLS inserito dall'utente, anche senza intestazione `Content-Disposition`. Questa funzione usa solo l'origine del servizio pertinente nel runtime Gecko, rifiuta redirect, risposte incomplete o negate e applica i limiti tecnici del formato. Non cerca URL nascosti nelle richieste della pagina, non copia la sessione e non altera verifiche di autenticazione, età o DRM. Il log indica cosa ha restituito il server, senza registrare l’URL. Un normale link al post continua a usare il motore pubblico o ad aprire il post in Firefox.

### Fallback dal link del post e contesto Gecko

Quando l'utente avvia il download di un normale post X o Reel Instagram, la via anonima resta la prima scelta. Se il motore segnala accesso necessario, rifiuto HTTP rilevante o dati del Reel mancanti, l'app passa una volta al normale post nel tab Gecko conservato, senza ripresentare la richiesta video rifiutata. Una risposta esterna consegnata da quello stesso tab si salva in loco, previa conferma; la riproduzione inline non implica che Gecko abbia consegnato un file all'app.

[GeckoWebExecutor non è legato al tab](https://github.com/mozilla-firefox/firefox/blob/FIREFOX_140_0_4_RELEASE/widget/android/WebExecutorSupport.cpp#L447-L512). L'URL diretto usa un tentativo diagnostico nel runtime, perciò l'autenticazione in quello specifico contesto non è garantita. Per non fingere che lo sia, le risorse HLS successive sono richieste senza sessione: se richiedono l'autenticazione della scheda, il Lab si ferma senza replay. Il log separa sessione richiesta, scadenza esplicita, rifiuto senza causa certa, contesto di richiesta, DRM e formato. Un semplice 403 non viene trattato come prova di un divieto, né di una sessione scaduta.


La consegna tramite `onExternalResponse` del tab Gecko attivo è separata dai normali GET di risorse della pagina: per MIME video/HLS noto non serve anche `Content-Disposition`, ma restano necessari origine ammessa, post corrente, risposta 200 completa e conferma prima di salvare. I semplici eventi di riproduzione non vengono intercettati.


### Percorso operativo dal link normale

Premere **Scarica** sulla Home prova prima il motore pubblico. Se il post X o il Reel Instagram richiede un seguito nel browser, l'app apre quel post nel tab Gecko conservato e attiva **Salva dal tab**, senza la vecchia finestra «Download X». Anche il pulsante nel browser esegue la stessa azione. L'azione consente un solo salvataggio, entro 90 secondi, per il post richiesto: quando il tab consegna un file valido, si salva il corpo già ricevuto, senza una seconda richiesta. Gli eventi di riproduzione senza file consegnato non sono trasferimenti.

I test end-to-end usano la Home e il servizio reali, una risposta anonima controllata, il tab Gecko dell'app reale e un MP4 di prova consegnato al suo delegate. Verificano la scrittura in Download e i byte risultanti sia per X sia per Instagram. Le risposte controllate non verificano il login o la consegna di un file da X/Instagram su un telefono reale.
