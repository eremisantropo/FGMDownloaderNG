package com.fgm.downloaderng
import android.app.Activity
import android.app.AlertDialog
import android.content.ClipData
import android.content.ClipboardManager
import android.os.SystemClock
import android.widget.TextView
import android.widget.EditText
import android.text.InputType
import org.mozilla.geckoview.GeckoResult
import org.mozilla.geckoview.GeckoWebExecutor
import org.mozilla.geckoview.MediaSession
import org.mozilla.geckoview.WebRequestError
import android.os.Handler
import android.os.Looper
import java.io.InputStream
import java.util.concurrent.Executors
import android.widget.Toast
import org.mozilla.geckoview.WebResponse
import android.os.Bundle
import android.widget.LinearLayout
import android.widget.Button
import org.mozilla.geckoview.GeckoRuntime
import org.mozilla.geckoview.GeckoSession
import org.mozilla.geckoview.GeckoView

class GeckoLoginActivity : Activity() {
    companion object {
        const val EXTRA_SAVE_FROM_TAB = "save_from_tab"
        private var runtime: GeckoRuntime? = null
        private var retainedSession: GeckoSession? = null
        private var instagramSession: GeckoSession? = null
        private val downloadWorker = Executors.newFixedThreadPool(2)
        private val ui = Handler(Looper.getMainLooper())
    }
    private var session: GeckoSession? = null
    private var geckoView: GeckoView? = null
    private var xDownloadPrompt: AlertDialog? = null
    private var xHlsSaving = false
    private var directBusy = false
    private var tabSaveInProgress = false
    private val tabSave = TabSaveGate()
    private var xTarget: XPost? = null
    private var visibleXPost: XPost? = null
    private var reelTarget: DownloadPolicy.InstagramPost? = null
    private var visibleReel: DownloadPolicy.InstagramPost? = null
    private var directProbe: (() -> Unit)? = null
    private var xNavigation: GeckoSession.NavigationDelegate? = null
    private var xContent: GeckoSession.ContentDelegate? = null
    private var xMedia: MediaSession.Delegate? = null
    private var labPermission: GeckoSession.PermissionDelegate? = null
    private var labStatus: TextView? = null
    private var instagramLab = false
    private var lab: Trace? = null
    private var xPage = XPageSignal.OTHER
    private var sawPlaybackOnPost = false

    private class Trace(val start: Long) {
        var listening = true
        var offerSeen = false
        var playbackSeen = false
        val messages = mutableListOf<String>()

        fun add(line: String) {
            val elapsed = (SystemClock.elapsedRealtime() - start) / 1000
            if (messages.size >= 45) messages.removeAt(0)
            messages.add("+${elapsed}s · $line")
        }
    }

    private val labTimeout = Runnable {
        lab?.takeIf { it.listening }?.let { trace ->
            trace.listening = false
            if (!trace.offerSeen) trace.add(if (trace.playbackSeen)
                "Riproduzione segnalata; nessun file consegnato al browser."
                else "Nessun file consegnato; riproduzione non confermata da GeckoView.")
            labStatus?.text = "Rilevamento terminato · Apri log"
        }
    }
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val instagram = intent.getBooleanExtra("instagram", false)
        val layout = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setOnApplyWindowInsetsListener { v, insets ->
                if (android.os.Build.VERSION.SDK_INT >= 30) {
                    val safe = insets.getInsets(android.view.WindowInsets.Type.systemBars() or android.view.WindowInsets.Type.displayCutout())
                    v.setPadding(safe.left, safe.top, safe.right, safe.bottom)
                } else {
                    @Suppress("DEPRECATION")
                    v.setPadding(insets.systemWindowInsetLeft, insets.systemWindowInsetTop, insets.systemWindowInsetRight, insets.systemWindowInsetBottom)
                }
                insets
            }
        }
        layout.addView(Button(this).apply {
            text = if (instagram) "Chiudi Instagram" else "Chiudi browser X"
            setOnClickListener { closeBrowser() }
        })
        val loginUrl = if (instagram) "https://www.instagram.com/accounts/login/" else "https://x.com/i/flow/login"
        layout.addView(android.widget.TextView(this).apply {
            text = "Il profilo Firefox resta sul dispositivo. Verifica l’accesso direttamente sul sito."
            setPadding(16, 8, 16, 8)
        })
        layout.addView(Button(this).apply {
            text = "Apri pagina di accesso"
            setOnClickListener { session?.loadUri(loginUrl) }
        })
        val requested = intent.getStringExtra("url").orEmpty()
        val post = if (instagram) null else xPost(requested)
        val reel = if (instagram) DownloadPolicy.instagramPost(requested)?.takeIf { it.kind == "reel" } else null
        xTarget = post
        reelTarget = reel
        instagramLab = instagram
        if (!instagram || reel != null) {
            layout.addView(Button(this).apply {
                text = "Salva dal tab"
                isAllCaps = false
                contentDescription = "Salva dal tab"
                setOnClickListener {
                    val currentReel = reelTarget ?: visibleReel
                    val currentX = if (instagram) null else visibleXPost ?: xTarget
                    if (currentReel != null) {
                        reelTarget = currentReel
                        beginTabSave(currentReel.url, reelSaveKey(currentReel)!!)
                    } else if (currentX != null) {
                        xTarget = currentX
                        beginTabSave(currentX.url, xSaveKey(currentX)!!)
                    } else {
                        labStatus?.text = "Apri un post nel tab prima di salvare."
                    }
                }
            })
            if (post != null || reel != null) layout.addView(Button(this).apply {
                text = if (instagram) "Torna al Reel" else "Torna al post"
                setOnClickListener { session?.loadUri((reelTarget?.url ?: xTarget?.url) ?: return@setOnClickListener) }
            })
            addLabButtons(layout, post != null || reel != null)
        }
        val view = GeckoView(this)
        geckoView = view
        layout.addView(view, LinearLayout.LayoutParams(-1, 0, 1f))
        setContentView(layout)
        layout.requestApplyInsets()
        val engine = runtime ?: GeckoRuntime.create(
            applicationContext,
            org.mozilla.geckoview.GeckoRuntimeSettings.Builder()
                .arguments(arrayOf("-profile", java.io.File(filesDir, "gecko-profile").apply { mkdirs() }.absolutePath))
                .build()
        ).also { runtime = it }
        if (!instagram) {
            // Replace the former built-in cookie monitor with a permission-free revision.
            engine.webExtensionController.ensureBuiltIn("resource://android/assets/xsession/", "xsession@fgm.local")
        }
        val existing = if (instagram) instagramSession else retainedSession
        val isNewSession = existing == null
        val browser = existing ?: GeckoSession(org.mozilla.geckoview.GeckoSessionSettings.Builder().usePrivateMode(false).build()).also {
            it.open(engine)
            if (instagram) instagramSession = it else retainedSession = it

        }
        session = browser
        if (browser.permissionDelegate == null && (reel != null || post != null)) {
            labPermission = object : GeckoSession.PermissionDelegate {
                override fun onContentPermissionRequest(
                    session: GeckoSession, perm: GeckoSession.PermissionDelegate.ContentPermission
                ): GeckoResult<Int>? {
                    if (session === this@GeckoLoginActivity.session &&
                        perm.permission == GeckoSession.PermissionDelegate.PERMISSION_MEDIA_KEY_SYSTEM_ACCESS) {
                        lab?.takeIf { it.listening }?.add("DRM: una risorsa del tab ha richiesto il sistema di chiavi. Non prova quale video lo usi.")
                    }
                    return super.onContentPermissionRequest(session, perm)
                }
            }.also { browser.permissionDelegate = it }
        }
        if (!instagram) {
            var displayedPost: XPost? = null
            xNavigation = object : GeckoSession.NavigationDelegate {
                override fun onLocationChange(
                    session: GeckoSession, url: String?,
                    perms: List<GeckoSession.PermissionDelegate.ContentPermission>, hasUserGesture: Boolean
                ) {
                    val previous = xPage
                    displayedPost = url?.let(::xPost)
                    visibleXPost = displayedPost
                    xPage = xPageSignal(url, xTarget)
                    if (xPage != previous) {
                        sawPlaybackOnPost = false
                        lab?.takeIf { it.listening }?.add(if (xPage == XPageSignal.LOGIN)
                            "Il sito mostra la pagina di accesso; sessione non confermata. Non si può inferire se sia scaduta."
                            else "Navigazione: ${xPage.label}.")
                    }
                    if (displayedPost?.id != xTarget?.id) xDownloadPrompt?.dismiss()
                }

                override fun onLoadError(
                    session: GeckoSession, uri: String?, error: WebRequestError
                ): GeckoResult<String>? {
                    lab?.takeIf { it.listening }?.add("Caricamento non riuscito: Gecko categoria ${error.category}, codice ${error.code}.")
                    return null
                }
            }.also { browser.navigationDelegate = it }
            xMedia = object : MediaSession.Delegate {
                override fun onPlay(session: GeckoSession, mediaSession: MediaSession) {
                    val target = xTarget ?: return
                    if (displayedPost?.id != target.id) return
                    sawPlaybackOnPost = true
                    lab?.takeIf { it.listening && !it.playbackSeen }?.let {
                        it.playbackSeen = true
                        it.add("GeckoView segnala riproduzione sul post. Non indica il formato o un permesso di download.")
                    }
                }
            }.also { browser.mediaSessionDelegate = it }
            if (post != null) directProbe = {
                explicitMediaDialog(engine, LabMediaOrigin.X) { displayedPost?.id == post.id }
            }
            xContent = object : GeckoSession.ContentDelegate {
                override fun onExternalResponse(session: GeckoSession, response: WebResponse) {
                    if (session !== this@GeckoLoginActivity.session) {
                        response.body?.let(::closeOffMain)
                        return
                    }
                    val trace = lab?.takeIf { it.listening }
                    val target = xTarget
                    val postKey = xSaveKey(target)
                    val result = classifyXResponse(target, displayedPost, response.uri, response.statusCode, response.headers, browserDelivery = true)
                    recordResponse(trace, result, response.statusCode)
                    val stream = response.body
                    if (stream == null) {
                        trace?.add("Nessun corpo disponibile per trasferire il file.")
                        return
                    }
                    if (isFinishing || isDestroyed) {
                        closeOffMain(stream)
                        return
                    }
                    if (result == XLabResponse.HLS && trace != null && target != null) {
                        analyzeHls(engine, stream, response.uri, trace, LabMediaOrigin.X, postKey) { displayedPost?.id == target.id }
                        return
                    }
                    val offer = XVideoOffer.fromResponse(target, displayedPost, response.uri, response.statusCode, response.headers, browserDelivery = true)
                    acceptTabVideo(stream, offer, trace, postKey, instagram = false)
                }
            }.also { browser.contentDelegate = it }
        }
        if (reel != null) {
            var displayed: DownloadPolicy.InstagramPost? = null
            xNavigation = object : GeckoSession.NavigationDelegate {
                override fun onLocationChange(
                    session: GeckoSession, url: String?,
                    perms: List<GeckoSession.PermissionDelegate.ContentPermission>, hasUserGesture: Boolean
                ) {
                    displayed = url?.let(DownloadPolicy::instagramPost)
                    visibleReel = displayed
                    val previous = xPage
                    xPage = instagramLabPage(url, reel)
                    if (xPage != previous) {
                        sawPlaybackOnPost = false
                        lab?.takeIf { it.listening }?.add(if (xPage == XPageSignal.LOGIN)
                            "Il sito mostra la pagina di accesso; sessione non confermata. Non si può inferire se sia scaduta."
                            else "Navigazione: ${xPage.label}.")
                    }
                    if (displayed != reel) xDownloadPrompt?.dismiss()
                }

                override fun onLoadError(
                    session: GeckoSession, uri: String?, error: WebRequestError
                ): GeckoResult<String>? {
                    lab?.takeIf { it.listening }?.add("Caricamento non riuscito: Gecko categoria ${error.category}, codice ${error.code}.")
                    return null
                }
            }.also { browser.navigationDelegate = it }
            xMedia = object : MediaSession.Delegate {
                override fun onPlay(session: GeckoSession, mediaSession: MediaSession) {
                    if (displayed != reel) return
                    sawPlaybackOnPost = true
                    lab?.takeIf { it.listening && !it.playbackSeen }?.let {
                        it.playbackSeen = true
                        it.add("GeckoView segnala riproduzione del Reel. Non indica il formato o un permesso di download.")
                    }
                }
            }.also { browser.mediaSessionDelegate = it }
            directProbe = { explicitMediaDialog(engine, LabMediaOrigin.INSTAGRAM) { displayed == reel } }
            xContent = object : GeckoSession.ContentDelegate {
                override fun onExternalResponse(session: GeckoSession, response: WebResponse) {
                    if (session !== this@GeckoLoginActivity.session) {
                        response.body?.let(::closeOffMain)
                        return
                    }
                    val trace = lab?.takeIf { it.listening }
                    val result = classifyInstagramReelResponse(reel, displayed, response.uri, response.statusCode, response.headers, browserDelivery = true)
                    recordResponse(trace, result, response.statusCode)
                    val stream = response.body
                    if (stream == null) {
                        trace?.add("Nessun corpo disponibile per trasferire il file.")
                        return
                    }
                    if (isDestroyed || isFinishing) {
                        closeOffMain(stream)
                        return
                    }
                    if (result == XLabResponse.HLS && trace != null) {
                        analyzeHls(engine, stream, response.uri, trace, LabMediaOrigin.INSTAGRAM, reelSaveKey(reel)) { displayed == reel }
                        return
                    }
                    val offer = DownloadPolicy.instagramReelAttachment(reel, displayed, response.uri, response.statusCode, response.headers, browserDelivery = true)
                    acceptTabVideo(stream, offer, trace, reelSaveKey(reel), instagram = true)
                }
            }.also { browser.contentDelegate = it }
        }
        view.setSession(browser)
        val target = post?.url ?: reel?.url ?: DownloadPolicy.accountUrl(requested, instagram)
        val key = xSaveKey(post) ?: reelSaveKey(reel)
        if (target != null && key != null && intent.getBooleanExtra(EXTRA_SAVE_FROM_TAB, false)) {
            beginTabSave(target, key)
            lab?.add("Fallback dal link normale. Il corpo ricevuto dal tab non viene richiesto di nuovo da yt-dlp.")
        } else if (target != null) browser.loadUri(target)
        else if (isNewSession) browser.loadUri(loginUrl)
    }
    private fun beginTabSave(postUrl: String, key: String) {
        if (tabSaveInProgress || xHlsSaving || isFinishing || isDestroyed) return
        val current = session ?: return
        xDownloadPrompt?.dismiss()
        startLab()
        tabSave.arm(key)
        labStatus?.text = "Salvataggio nel tab attivo"
        lab?.add("In attesa di una risposta multimediale dello stesso post, senza cambiare sessione.")
        current.loadUri(postUrl)
    }

    private fun acceptTabVideo(stream: InputStream, offer: XVideoOffer?, trace: Trace?, key: String?, instagram: Boolean) {
        if (offer == null || xDownloadPrompt != null || tabSaveInProgress || xHlsSaving) {
            closeOffMain(stream)
            return
        }
        if (tabSave.consume(key)) saveDeliveredVideo(stream, offer, trace, instagram)
        else offerDownload(stream, offer, trace, instagram)
    }

    private fun addLabButtons(layout: LinearLayout, hasPost: Boolean) {
        val buttons = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        buttons.addView(Button(this).apply {
            text = "Rileva flusso video"
            isAllCaps = false
            setOnClickListener {
                if (hasPost) startLab()
                else Toast.makeText(this@GeckoLoginActivity, "Apri prima il link di un post dall’app.", Toast.LENGTH_SHORT).show()
            }
        }, LinearLayout.LayoutParams(0, -2, 1f))
        buttons.addView(Button(this).apply {
            text = "Apri log"
            isAllCaps = false
            setOnClickListener { showLabLog() }
        })
        layout.addView(buttons)
        if (hasPost) layout.addView(Button(this).apply {
            text = "Salva da URL diretto"
            isAllCaps = false
            setOnClickListener { directProbe?.invoke() }
        })
        labStatus = TextView(this).apply { setPadding(16, 0, 16, 4) }.also(layout::addView)
    }

    private fun explicitMediaDialog(engine: GeckoRuntime, origin: LabMediaOrigin, stillOnPost: () -> Boolean) {
        if (!stillOnPost() || directBusy || xHlsSaving || xDownloadPrompt != null) {
            Toast.makeText(this, "Torna al post o attendi il trasferimento in corso.", Toast.LENGTH_SHORT).show()
            return
        }
        val urlField = EditText(this).apply {
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
            isSaveEnabled = false
            hint = "URL HTTPS del file o del manifest"
            isSingleLine = true
            importantForAutofill = android.view.View.IMPORTANT_FOR_AUTOFILL_NO
        }
        AlertDialog.Builder(this).setTitle("Salva da URL diretto")
            .setMessage("Inserisci un link diretto MP4, WebM o HLS che puoi scaricare. Non inserire recapiti, password o cookie.")
            .setView(urlField)
            .setNegativeButton("Annulla", null)
            .setPositiveButton("Verifica e salva") { _, _ ->
                val uri = directLabMediaUrl(urlField.text.toString().trim(), origin)
                urlField.text?.clear()
                if (uri == null || !stillOnPost()) {
                    Toast.makeText(this, "Serve un link a un file video sullo stesso servizio.", Toast.LENGTH_SHORT).show()
                } else openExplicitMedia(engine, origin, uri, stillOnPost)
            }.show()
    }

    private fun openExplicitMedia(
        engine: GeckoRuntime, origin: LabMediaOrigin, uri: java.net.URI, stillOnPost: () -> Boolean
    ) {
        val trace = lab ?: Trace(SystemClock.elapsedRealtime()).also { lab = it }
        trace.add("URL diretto: runtime Gecko nello stesso profilo, ma la richiesta non è legata al tab. Autenticazione non confermata.")
        directBusy = true
        val executor = GeckoWebExecutor(engine)
        downloadWorker.execute {
            val result = runCatching { openLabGeckoResponse(executor, ui, ::closeOffMain, uri) }
            ui.post {
                directBusy = false
                val response = result.getOrNull()
                val body = response?.body
                if (isFinishing || isDestroyed || !stillOnPost() || xDownloadPrompt != null) {
                    body?.let(::closeOffMain)
                    return@post
                }
                if (response == null || body == null) {
                    val error = result.exceptionOrNull() as? XHlsSaveError
                    trace.add("URL diretto: ${error?.stage ?: "nessuna risposta utilizzabile"}" +
                        (error?.http?.let { " (HTTP $it)" } ?: "") + ".")
                    labStatus?.text = "URL diretto non disponibile · Apri log"
                    return@post
                }
                val offer = directLabVideo(uri, origin, response.headers)
                when {
                    offer != null -> {
                        trace.add("URL diretto: ricevuto un corpo ${offer.extension.uppercase(java.util.Locale.ROOT)}.")
                        offerDownload(body, offer, trace, origin == LabMediaOrigin.INSTAGRAM)
                    }
                    uri.rawPath.endsWith(".m3u8", ignoreCase = true) && isHlsMime(response.headers) -> {
                        trace.add("URL diretto: ricevuto il manifest HLS.")
                        analyzeHls(engine, body, uri.toString(), trace, origin, stillOnPost = stillOnPost)
                    }
                    else -> {
                        closeOffMain(body)
                        trace.add("URL diretto: ricevuto un tipo non compatibile, non un file video.")
                        labStatus?.text = "Formato non riconosciuto · Apri log"
                    }
                }
            }
        }
    }

    private fun recordResponse(trace: Trace?, result: XLabResponse, status: Int) {
        if (trace == null) return
        val code = status.takeIf { it in 100..599 }?.let { "HTTP $it" } ?: "stato HTTP non disponibile"
        trace.add("Risposta dal tab Gecko del post: ${result.label} ($code).")
        if (result in setOf(XLabResponse.MP4, XLabResponse.WEBM, XLabResponse.HLS)) trace.offerSeen = true
    }

    private fun analyzeHls(engine: GeckoRuntime, stream: InputStream, manifestUri: String,
        trace: Trace, origin: LabMediaOrigin, postKey: String? = null, stillOnPost: () -> Boolean) {
        downloadWorker.execute {
            val inspection = runCatching { readXHls(stream) }.getOrElse { XHlsInspection(XHlsReport.READ_FAILED) }
            val planning = if (inspection.report == XHlsReport.VOD) planXHls(inspection, manifestUri, origin) else null
            ui.post {
                if (lab === trace && !isDestroyed && !isFinishing) {
                    trace.add(inspection.report.label)
                    when (planning) {
                        is XHlsPlanning.Accepted -> {
                            val plan = planning.plan
                            trace.add("Manifest VOD utilizzabile: ${plan.segments.size} risorse video sullo stesso host.")
                            if (stillOnPost() && xDownloadPrompt == null && !xHlsSaving && !tabSaveInProgress) {
                                if (tabSave.consume(postKey)) saveDeliveredHls(engine, plan, trace)
                                else offerHls(engine, plan, trace)
                            } else trace.add("Salvataggio HLS non avviato: post cambiato o altro salvataggio in corso.")
                        }
                        is XHlsPlanning.Rejected -> trace.add("Estrazione HLS fermata: ${planning.issue.label}.")
                        null -> Unit
                    }
                    if (!xHlsSaving) labStatus?.text = "Manifest HLS analizzato · Apri log"
                }
            }
        }
    }

    private fun startLab() {
        ui.removeCallbacks(labTimeout)
        lab = Trace(SystemClock.elapsedRealtime()).apply {
            add("Rilevamento attivo per 90 secondi. Nessun URL, token o dato di sessione nel log.")
            add("Pagina iniziale: ${xPage.label}.")
            if (sawPlaybackOnPost) {
                playbackSeen = true
                add("Riproduzione già segnalata da GeckoView sul post.")
            }
        }
        labStatus?.text = "Rilevamento attivo · Apri log"
        ui.postDelayed(labTimeout, 90_000)
    }

    private fun showLabLog() {
        val report = lab?.messages?.joinToString("\n") ?: "Premi prima «Rileva flusso video»."
        AlertDialog.Builder(this).setTitle(if (instagramLab) "Log Instagram Reel" else "Log X Stream Lab")
            .setMessage(report)
            .setNegativeButton("Chiudi", null)
            .setPositiveButton("Copia log") { _, _ ->
                getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText("X Stream Lab", report))
            }
            .show()
    }

    private fun closeOffMain(stream: InputStream) {
        downloadWorker.execute { runCatching { stream.close() } }
    }

    private fun saveDeliveredVideo(stream: InputStream, offer: XVideoOffer, trace: Trace?, instagram: Boolean) {
        val app = applicationContext
        tabSaveInProgress = true
        labStatus?.text = "Salvataggio del file ricevuto dal tab…"
        trace?.add("Avviato il salvataggio del corpo già ricevuto, senza una seconda richiesta.")
        downloadWorker.execute {
            val outcome = runCatching { saveXOfficialVideo(app, stream, offer, instagram) }
            val result = outcome.getOrNull()
            val failure = (outcome.exceptionOrNull() as? XSaveException)?.reason ?:
                if (outcome.isFailure) XSaveFailure.READ_WRITE else XSaveFailure.PUBLISH
            ui.post {
                tabSaveInProgress = false
                if (!isDestroyed && !isFinishing) {
                    labStatus?.text = if (result != null) "File salvato in Download" else "File non salvato · Apri log"
                    if (lab === trace) trace?.add(if (result != null) "File pubblicato in Download."
                        else "Trasferimento non completato: ${failure.label}.")
                }
                Toast.makeText(app, if (result != null) "Video salvato in Download/FGMDownloaderNG"
                    else "Il sito non ha consegnato un file video completo.", Toast.LENGTH_LONG).show()
            }
        }
    }

    private fun offerDownload(stream: InputStream, offer: XVideoOffer, trace: Trace?, instagram: Boolean = false) {
        var accepted = false
        val prompt = AlertDialog.Builder(this)
            .setTitle("File video ricevuto")
            .setMessage("Salvare il file ricevuto dal sito?")
            .setPositiveButton("Salva") { _, _ ->
                accepted = true
                saveDeliveredVideo(stream, offer, trace, instagram)
            }
            .setNegativeButton("Annulla", null)
            .create()
        xDownloadPrompt = prompt
        prompt.setOnDismissListener {
            if (xDownloadPrompt === prompt) xDownloadPrompt = null
            if (!accepted) {
                trace?.add("Salvataggio annullato; risposta chiusa.")
                closeOffMain(stream)
            }
        }
        prompt.show()
    }

    private fun saveDeliveredHls(engine: GeckoRuntime, plan: XHlsPlan, trace: Trace) {
        val app = applicationContext
        xHlsSaving = true
        labStatus?.text = "Salvataggio HLS…"
        trace.add("Avviato HLS: il manifest è disponibile, ma i segmenti vengono richiesti senza autenticazione. Nessun recupero delle chiavi.")
        val executor = GeckoWebExecutor(engine)
        downloadWorker.execute {
            var requested = 0
            val outcome = runCatching {
                saveXHls(app, plan) { uri ->
                    requested++
                    geckoHlsResource(executor, ui, ::closeOffMain, uri)
                }
            }
            val result = outcome.getOrNull()
            val reason = outcome.exceptionOrNull() as? XHlsSaveError
            ui.post {
                xHlsSaving = false
                if (!isDestroyed && !isFinishing) {
                    labStatus?.text = if (result != null) "File salvato in Download" else "HLS non salvato · Apri log"
                    if (lab === trace) trace.add(if (result != null)
                        "File HLS pubblicato in Download (${requested} risorse)."
                        else "HLS fermato alla risorsa $requested: ${reason?.stage ?: "errore di lettura o scrittura"}" +
                            (reason?.http?.let { " (HTTP $it)" } ?: "") + ".")
                }
                Toast.makeText(app, if (result != null) "Video HLS salvato in Download/FGMDownloaderNG"
                    else "Salvataggio HLS non riuscito; vedi il log.", Toast.LENGTH_LONG).show()
            }
        }
    }

    private fun offerHls(engine: GeckoRuntime, plan: XHlsPlan, trace: Trace) {
        val prompt = AlertDialog.Builder(this).setTitle("Manifest HLS ricevuto")
            .setMessage("Salvare il video come .${plan.extension}? Le risorse del manifest saranno richieste allo stesso sito, senza usare o esportare la sessione.")
            .setNegativeButton("Annulla") { _, _ -> trace.add("Salvataggio HLS annullato.") }
            .setPositiveButton("Salva") { _, _ -> saveDeliveredHls(engine, plan, trace) }.create()
        xDownloadPrompt = prompt
        prompt.setOnDismissListener { if (xDownloadPrompt === prompt) xDownloadPrompt = null }
        prompt.show()
    }

    override fun onResume() {
        super.onResume()
        session?.setActive(true)
    }
    override fun onPause() {
        session?.setActive(false)
        super.onPause()
    }
    private fun closeBrowser() {
        if (isFinishing) return
        finish()
    }
    @Suppress("DEPRECATION")
    override fun onBackPressed() {
        closeBrowser()
    }
    override fun onDestroy() {
        ui.removeCallbacks(labTimeout)
        xDownloadPrompt?.dismiss()
        lab = null
        tabSave.clear()
        directProbe = null
        session?.let { active ->
            if (xContent != null && active.contentDelegate === xContent) active.contentDelegate = null
            if (xNavigation != null && active.navigationDelegate === xNavigation) active.navigationDelegate = null
            if (xMedia != null && active.mediaSessionDelegate === xMedia) active.mediaSessionDelegate = null
            if (labPermission != null && active.permissionDelegate === labPermission) active.permissionDelegate = null
        }
        geckoView?.releaseSession()
        session = null
        super.onDestroy()
    }
}
