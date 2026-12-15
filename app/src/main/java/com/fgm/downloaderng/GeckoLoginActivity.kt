package com.fgm.downloaderng
import android.app.Activity
import android.app.AlertDialog
import android.content.ActivityNotFoundException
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
import android.content.Intent
import android.net.Uri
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
        const val EXTRA_AUTO_DIAGNOSTIC = "auto_browser_diagnostic"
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
        if (reel != null) {
            instagramLab = true
            layout.addView(Button(this).apply {
                text = "Torna al Reel"
                setOnClickListener { session?.loadUri(reel.url) }
            })
        }
        if (reel != null) addLabButtons(layout, true)
        if (!instagram) {
            if (post != null) layout.addView(Button(this).apply {
                text = "Torna al post"
                setOnClickListener { session?.loadUri(post.url) }
            })
            addLabButtons(layout, post != null)
            layout.addView(Button(this).apply {
                text = "Scarica contenuto"
                setOnClickListener {
                    val dialog = AlertDialog.Builder(this@GeckoLoginActivity)
                        .setTitle("Download X")
                        .setMessage(
                            "Accedi e completa eventuali verifiche direttamente su X. Torna al post e, " +
                                "se X mostra «Scarica video» nel menu del video, usa quel comando. " +
                                "Se non compare, poter guardare il video non abilita il download."
                        )
                        .setNegativeButton("Chiudi", null)
                    if (post != null) {
                        dialog.setNeutralButton("Apri app X") { _, _ ->
                            try {
                                startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(post.url)).setPackage("com.twitter.android"))
                            } catch (_: ActivityNotFoundException) {
                                Toast.makeText(this@GeckoLoginActivity, "App X non disponibile", Toast.LENGTH_SHORT).show()
                            }
                        }
                        // Preserve the existing public, anonymous path independently of the session.
                        dialog.setPositiveButton("Prova download pubblico") { _, _ ->
                            startForegroundService(Intent(this@GeckoLoginActivity, DownloadService::class.java).apply {
                                action = DownloadService.ACTION_VIDEO
                                putExtra(DownloadService.EXTRA_URL, requested)
                            })
                            closeBrowser()
                        }
                    }
                    dialog.show()
                }
            })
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
                    xPage = xPageSignal(url, post)
                    if (xPage != previous) {
                        sawPlaybackOnPost = false
                        lab?.takeIf { it.listening }?.add(if (xPage == XPageSignal.LOGIN)
                            "Il sito mostra la pagina di accesso; sessione non confermata. Non si può inferire se sia scaduta."
                            else "Navigazione: ${xPage.label}.")
                    }
                    if (displayedPost?.id != post?.id) xDownloadPrompt?.dismiss()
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
                    if (post == null || displayedPost?.id != post.id) return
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
                    val result = classifyXResponse(post, displayedPost, response.uri, response.statusCode, response.headers, browserDelivery = true)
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
                    if (result == XLabResponse.HLS && trace != null && post != null) {
                        analyzeHls(engine, stream, response.uri, trace, LabMediaOrigin.X) { displayedPost?.id == post.id }
                        return
                    }
                    val offer = XVideoOffer.fromResponse(post, displayedPost, response.uri, response.statusCode, response.headers, browserDelivery = true)
                    if (offer == null || xDownloadPrompt != null) {
                        closeOffMain(stream)
                        return
                    }
                    offerDownload(stream, offer, trace)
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
                        analyzeHls(engine, stream, response.uri, trace, LabMediaOrigin.INSTAGRAM) { displayed == reel }
                        return
                    }
                    val offer = DownloadPolicy.instagramReelAttachment(reel, displayed, response.uri, response.statusCode, response.headers, browserDelivery = true)
                    if (offer == null || xDownloadPrompt != null) closeOffMain(stream)
                    else offerDownload(stream, offer, trace, instagram = true)
                }
            }.also { browser.contentDelegate = it }
        }
        view.setSession(browser)
        val target = post?.url ?: reel?.url ?: DownloadPolicy.accountUrl(requested, instagram)
        if (target != null) browser.loadUri(target)
        else if (isNewSession) browser.loadUri(loginUrl)
        if (target != null && intent.getBooleanExtra(EXTRA_AUTO_DIAGNOSTIC, false)) {
            startLab()
            lab?.add("Fallback dal link normale. Le risposte esterne di questo tab non vengono ricreate da yt-dlp.")
        }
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
                        analyzeHls(engine, body, uri.toString(), trace, origin, stillOnPost)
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
        trace: Trace, origin: LabMediaOrigin, stillOnPost: () -> Boolean) {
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
                            if (stillOnPost() && xDownloadPrompt == null && !xHlsSaving) offerHls(engine, plan, trace)
                            else trace.add("Salvataggio HLS non avviato: post cambiato o altro salvataggio in corso.")
                        }
                        is XHlsPlanning.Rejected -> trace.add("Estrazione HLS fermata: ${planning.issue.label}.")
                        null -> Unit
                    }
                    labStatus?.text = "Manifest HLS analizzato · Apri log"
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
        labStatus?.text = "Rilevamento attivo: riproduci il video; se il sito offre il file, avvia il download."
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

    private fun offerDownload(stream: InputStream, offer: XVideoOffer, trace: Trace?, instagram: Boolean = false) {
        val app = applicationContext
        var accepted = false
        val prompt = AlertDialog.Builder(this)
            .setTitle(if (instagram) "Download offerto da Instagram" else "Download offerto da X")
            .setMessage("Salvare il file video ricevuto nella sessione corrente?")
            .setPositiveButton("Salva") { _, _ ->
                accepted = true
                trace?.add("Salvataggio confermato dall’utente.")
                downloadWorker.execute {
                    val outcome = runCatching { saveXOfficialVideo(app, stream, offer, instagram) }
                    val result = outcome.getOrNull()
                    val failure = (outcome.exceptionOrNull() as? XSaveException)?.reason ?:
                        if (outcome.isFailure) XSaveFailure.READ_WRITE else XSaveFailure.PUBLISH
                    ui.post {
                        if (lab === trace) trace?.add(if (result != null)
                            "File pubblicato in Download." else "Trasferimento non completato: ${failure.label}.")
                        Toast.makeText(app,
                            if (result != null) "Video salvato in Download/FGMDownloaderNG"
                            else "Il sito non ha consegnato un file video completo.",
                            Toast.LENGTH_LONG).show()
                    }
                }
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

    private fun offerHls(engine: GeckoRuntime, plan: XHlsPlan, trace: Trace) {
        val app = applicationContext
        val prompt = AlertDialog.Builder(this).setTitle("Salva il video HLS offerto dal sito")
            .setMessage("Salvare il video come .${plan.extension}? Le risorse del manifest saranno richieste allo stesso sito, senza usare o esportare la sessione.")
            .setNegativeButton("Annulla") { _, _ -> trace.add("Salvataggio HLS annullato.") }
            .setPositiveButton("Salva") { _, _ ->
                xHlsSaving = true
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
                        if (lab === trace) trace.add(if (result != null)
                            "File HLS pubblicato in Download (${requested} risorse)."
                            else "HLS fermato alla risorsa $requested: ${reason?.stage ?: "errore di lettura o scrittura"}" +
                                (reason?.http?.let { " (HTTP $it)" } ?: "") + ".")
                        Toast.makeText(app,
                            if (result != null) "Video HLS salvato in Download/FGMDownloaderNG"
                            else "Salvataggio HLS non riuscito; vedi il log.",
                            Toast.LENGTH_LONG).show()
                    }
                }
            }.create()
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
