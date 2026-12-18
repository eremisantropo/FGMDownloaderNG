package com.fgm.downloaderng

import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.os.Bundle
import android.media.projection.MediaProjectionManager
import android.view.View
import android.view.WindowInsets
import android.view.WindowInsetsController
import org.mozilla.geckoview.GeckoResult
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import org.mozilla.geckoview.GeckoRuntime
import org.mozilla.geckoview.GeckoRuntimeSettings
import org.mozilla.geckoview.GeckoSession
import org.mozilla.geckoview.GeckoSessionSettings
import org.mozilla.geckoview.GeckoView
import org.mozilla.geckoview.WebResponse
import org.mozilla.geckoview.MediaSession
import java.io.File
import java.io.InputStream
import java.net.URI

class GeckoLoginActivity : Activity() {
    companion object {
        private const val REC_CONSENT = 701
        private const val REC_AUDIO_PERMISSION = 702
        private const val REC_NOTIFICATIONS_PERMISSION = 703
        private var runtime: GeckoRuntime? = null
        private val sessions = mutableMapOf<AccountProvider, GeckoSession>()
        // In-process debug instrumentation only. No Intent, preference or production URL enables it.
        @Volatile internal var fixturePageForTest: String? = null
        @Volatile internal var fixtureTraceForTest: String = ""
    }

    private var session: GeckoSession? = null
    private var geckoView: GeckoView? = null
    private var pending: AlertDialog? = null
    private var probe: SitePlayerProbe? = null
    private var recEligible: () -> Boolean = { false }
    private var manualRec: Button? = null
    private var recConsentPending = false
    private var recWithAudio = false
    private var recRequested = false
    private var recPrompt: AlertDialog? = null
    private var transferOutcome = BrowserTransferOutcome.NO_OFFER

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val provider = if (intent.getBooleanExtra("instagram", false)) AccountProvider.INSTAGRAM else AccountProvider.X
        val login = if (provider == AccountProvider.INSTAGRAM) "https://www.instagram.com/accounts/login/" else "https://x.com/i/flow/login"
        val requested = canonicalAccountPost(intent.getStringExtra("url").orEmpty(), provider)
        val fixture = if (applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE != 0)
            fixturePageForTest?.let(::loopbackFixture) else null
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
            text = if (provider == AccountProvider.INSTAGRAM) "Chiudi Instagram" else "Chiudi browser X"
            setOnClickListener { finish() }
        })
        layout.addView(TextView(this).apply {
            text = "Accedi e completa le verifiche sul sito. La sessione resta nel browser: se il sito consegna un file video, l’app può salvarlo da qui."
            setPadding(16, 8, 16, 8)
        })
        layout.addView(Button(this).apply {
            text = "Apri pagina di accesso"
            setOnClickListener { session?.loadUri(login) }
        })
        if (requested != null) layout.addView(Button(this).apply {
            text = "Torna al post"
            setOnClickListener {
                probe?.record("Torna al post richiesto")
                session?.loadUri(requested)
            }
        })
        val recLab = packageName.endsWith(".reclab") && android.os.Build.VERSION.SDK_INT >= 34
        if (recLab && (requested != null || fixture?.path == "/rec")) {
            manualRec = Button(this).apply {
                id = R.id.browser_rec
                text = "REC"
                contentDescription = "REC · Registra il post"
                isEnabled = false
                setOnClickListener {
                    if (recRequested && RecCaptureService.isReserved()) {
                        stopRec(discard = false)
                    } else if (recEligible() && lifecycleIsResumed && !recConsentPending) {
                        showRecPrompt()
                    }
                }
            }.also { layout.addView(it) }
        }
        val view = GeckoView(this)
        geckoView = view
        layout.addView(view, LinearLayout.LayoutParams(-1, 0, 1f))
        setContentView(layout)
        layout.requestApplyInsets()

        val engine = runtime ?: GeckoRuntime.create(applicationContext,
            GeckoRuntimeSettings.Builder().arguments(arrayOf(
                "-profile", File(filesDir, "gecko-profile").apply { mkdirs() }.absolutePath
            )).build()
        ).also { runtime = it }

        val existing = sessions[provider]
        val browser = existing ?: GeckoSession(GeckoSessionSettings.Builder().usePrivateMode(false).build()).also {
            it.open(engine); sessions[provider] = it
        }
        session = browser
        var displayed: String? = null
        var postDocument: String? = null
        val recEnabled = manualRec != null
        var fixtureDisplayed = false
        var recDrm = false
        var externalResponseSeen = false
        recEligible = {
            val samePost = displayed?.let { requested != null && sameAccountPost(it, requested, provider) } == true
            recEnabled && (samePost || fixtureDisplayed) && !recDrm && !externalResponseSeen &&
                transferOutcome == BrowserTransferOutcome.NO_OFFER && !isFinishing && !isDestroyed && pending == null
        }
        fun refreshRec() { manualRec?.isEnabled = recEligible() }
        if (recEnabled) browser.permissionDelegate = object : GeckoSession.PermissionDelegate {
            override fun onContentPermissionRequest(session: GeckoSession,
                perm: GeckoSession.PermissionDelegate.ContentPermission): GeckoResult<Int>? {
                if (perm.permission == GeckoSession.PermissionDelegate.PERMISSION_MEDIA_KEY_SYSTEM_ACCESS) {
                    recDrm = true
                    recPrompt?.dismiss()
                    stopRec(discard = true)
                    refreshRec()
                }
                // Do not change Gecko's normal playback/permission decisions.
                return null
            }
        }
        if (fixture == null && applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE != 0) {
            val entry = when (intent.getStringExtra("browserEntry")) {
                "account" -> "menu Account"
                "globe" -> "mappamondo"
                "retry" -> "Scarica dopo l’apertura del post"
                else -> "apertura del post"
            }
            probe = SitePlayerProbe(provider).also {
                it.record("Diagnostica sessione v2 · GeckoView da $entry")
                it.record(if (requested != null) "Post richiesto nel browser" else "Accesso aperto senza un post associato")
            }
        }
        browser.navigationDelegate = object : GeckoSession.NavigationDelegate {
            override fun onLocationChange(session: GeckoSession, url: String?,
                perms: List<GeckoSession.PermissionDelegate.ContentPermission>, hasUserGesture: Boolean) {
                if (session !== browser) return
                val nextPost = url?.let { canonicalAccountPost(it, provider) }
                if (displayed != nextPost) {
                    recPrompt?.dismiss()
                    if (recRequested) stopRec(discard = true)
                }
                displayed = nextPost
                if (perms.any { it.permission == GeckoSession.PermissionDelegate.PERMISSION_MEDIA_KEY_SYSTEM_ACCESS }) {
                    recDrm = true
                    recPrompt?.dismiss()
                    stopRec(discard = true)
                }
                fixtureDisplayed = fixture?.path == "/rec" && url?.let(::loopbackFixture) == fixture
                refreshRec()
                postDocument = url?.takeIf { displayed != null }
                if (requested != null && displayed?.let { sameAccountPost(it, requested, provider) } == true) {
                    probe?.record("Post richiesto raggiunto")
                } else {
                    val location = url?.let(DownloadPolicy::https)
                    val path = location?.rawPath.orEmpty()
                    if (location != null && (path.startsWith("/accounts/login") || path.startsWith("/i/flow/login"))) {
                        probe?.record("Navigazione alla pagina di accesso")
                    }
                }
            }
        }
        if (fixture != null) fixtureTraceForTest = "loading"
        browser.progressDelegate = object : GeckoSession.ProgressDelegate {
            private var expectedFixtureStarted = false

            override fun onPageStart(session: GeckoSession, url: String) {
                displayed = null
                postDocument = null
                fixtureDisplayed = false
                recPrompt?.dismiss()
                if (recRequested) stopRec(discard = true)
                refreshRec()
                if (fixture != null) expectedFixtureStarted = loopbackFixture(url) == fixture
            }

            override fun onPageStop(session: GeckoSession, success: Boolean) {
                if (fixture != null && expectedFixtureStarted && fixtureTraceForTest == "loading") {
                    fixtureTraceForTest = if (success) "page loaded" else "page failed"
                } else if (session === browser && requested != null &&
                    displayed?.let { sameAccountPost(it, requested, provider) } == true) {
                    if (!success) {
                        displayed = null
                        recPrompt?.dismiss()
                        stopRec(discard = true)
                        refreshRec()
                    }
                    probe?.record(if (success) "Caricamento del post riuscito" else "Caricamento del post non riuscito")
                }
            }
        }
        if (probe != null || recEnabled) browser.mediaSessionDelegate = object : MediaSession.Delegate {
            override fun onPlay(session: GeckoSession, mediaSession: MediaSession) {
                if (session === browser && displayed?.let {
                    requested == null || sameAccountPost(it, requested, provider)
                } == true) {
                    probe?.record("Player della scheda in riproduzione")
                }
            }
        }
        browser.contentDelegate = object : GeckoSession.ContentDelegate {
            override fun onFullScreen(session: GeckoSession, fullScreen: Boolean) {
                if (!recEnabled || this@GeckoLoginActivity.session !== session) return
                for (i in 0 until (layout.childCount - 1)) {
                    val child = layout.getChildAt(i)
                    child.visibility = if (fullScreen && child !== manualRec) View.GONE else View.VISIBLE
                }
                window.insetsController?.let {
                    if (fullScreen) {
                        it.systemBarsBehavior = WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
                        it.hide(WindowInsets.Type.systemBars())
                    } else it.show(WindowInsets.Type.systemBars())
                }
            }

            override fun onExternalResponse(session: GeckoSession, response: WebResponse) {
                externalResponseSeen = true
                refreshRec()
                recPrompt?.dismiss()
                if (recRequested) stopRec(discard = true)
                if (fixture != null) fixtureTraceForTest = "native response HTTP ${response.statusCode}, body=${response.body != null}"
                if (this@GeckoLoginActivity.session === session && !isFinishing && !isDestroyed) {
                    val http = response.statusCode.takeIf { it in 100..599 }
                    val statusLabel = http?.let { "HTTP $it" } ?: "risposta non HTTP"
                    probe?.record("Risposta di download ricevuta: $statusLabel")
                }
                val stream = response.body ?: run {
                    if (transferOutcome == BrowserTransferOutcome.NO_OFFER) transferOutcome = BrowserTransferOutcome.UNSUPPORTED
                    probe?.record("Risposta di download priva di dati")
                    return
                }
                if (this@GeckoLoginActivity.session !== session || isFinishing || isDestroyed ||
                    !lifecycleIsResumed || pending != null) {
                    probe?.record("Risposta di download non gestita in questa schermata")
                    closeOffMain(stream); return
                }
                val fixtureBlob = fixture != null && fixture.path in setOf("/inline", "/cdn", "/cdn-hls") && Regex(
                    "blob:http://127[.]0[.]0[.]1:${fixture.port}/[0-9a-fA-F-]{36}"
                ).matches(response.uri)
                val fromFixture = fixture != null && (loopbackFixture(response.uri)?.port == fixture.port || fixtureBlob)
                // A local blob is not HTTP. Gecko reports 0 for this in-memory response.
                // This interpretation exists only for the owned, debug-only inline fixture.
                val status = if (fixtureBlob && response.statusCode == 0) 200 else response.statusCode
                val file = sessionVideo(provider, displayed, requested, response.uri, status, response.headers,
                    fromFixture, postDocument)
                if (file == null) {
                    if (transferOutcome == BrowserTransferOutcome.NO_OFFER) transferOutcome = BrowserTransferOutcome.UNSUPPORTED
                    if (fixture != null) fixtureTraceForTest = "native response rejected (HTTP ${response.statusCode})"
                    probe?.record("Risposta di download scartata dai controlli esistenti")
                    closeOffMain(stream)
                    Toast.makeText(this@GeckoLoginActivity, "Il browser non ha consegnato un file video completo compatibile.", Toast.LENGTH_SHORT).show()
                    return
                }
                if (fixture != null) fixtureTraceForTest = "native video accepted"
                transferOutcome = BrowserTransferOutcome.OFFERED
                probe?.record("Percorso di salvataggio attivato")
                promptSave(stream, file, provider)
            }
        }
        view.setSession(browser)
        when {
            fixture != null -> browser.loadUri(fixture.toString())
            requested != null -> browser.loadUri(requested)
            existing == null -> browser.loadUri(login)
        }
    }

    private fun showRecPrompt() {
        if (recPrompt?.isShowing == true) return
        recPrompt = AlertDialog.Builder(this)
            .setTitle("Registrare questo video?")
            .setMessage("Continua solo se hai il permesso di registrare. Nel pannello Android scegli Una sola app e seleziona REC Lab, non l’intero schermo. L’audio interno è opzionale e non usa il microfono.")
            .setNegativeButton("Annulla", null)
            .setNeutralButton("Solo video") { _, _ -> beginRec(false) }
            .setPositiveButton("Con audio") { _, _ -> beginRec(true) }.create().also { it.show() }
    }

    /** In-process owned browser fixture only; exercises the actual native dialog button. */
    internal fun tapFixtureRecVideoOnly(): Boolean {
        check(applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE != 0)
        check(fixturePageForTest?.let(::loopbackFixture)?.path == "/rec")
        val dialog = recPrompt?.takeIf { it.isShowing } ?: return false
        return dialog.getButton(AlertDialog.BUTTON_NEUTRAL)?.performClick() == true
    }

    private fun beginRec(withAudio: Boolean) {
        if (!recEligible() || !lifecycleIsResumed || recConsentPending || RecCaptureService.isReserved()) return
        recWithAudio = withAudio
        if (android.os.Build.VERSION.SDK_INT >= 33 && checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS) !=
            android.content.pm.PackageManager.PERMISSION_GRANTED) {
            requestPermissions(arrayOf(android.Manifest.permission.POST_NOTIFICATIONS), REC_NOTIFICATIONS_PERMISSION)
            return
        }
        if (withAudio && checkSelfPermission(android.Manifest.permission.RECORD_AUDIO) !=
            android.content.pm.PackageManager.PERMISSION_GRANTED) {
            requestPermissions(arrayOf(android.Manifest.permission.RECORD_AUDIO), REC_AUDIO_PERMISSION)
            return
        }
        requestProjection(withAudio)
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, results: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, results)
        if (requestCode == REC_NOTIFICATIONS_PERMISSION && recEligible()) {
            val granted = results.firstOrNull() == android.content.pm.PackageManager.PERMISSION_GRANTED
            if (granted) window.decorView.post { beginRec(recWithAudio) }
            else Toast.makeText(this, "Consenti le notifiche per poter arrestare REC.", Toast.LENGTH_SHORT).show()
        } else if (requestCode == REC_AUDIO_PERMISSION && recEligible()) {
            val granted = results.firstOrNull() == android.content.pm.PackageManager.PERMISSION_GRANTED
            if (granted) requestProjection(true)
            else Toast.makeText(this, "Audio non autorizzato. Registrazione non avviata.", Toast.LENGTH_SHORT).show()
        }
    }

    private fun requestProjection(withAudio: Boolean) {
        if (!recEligible()) return
        recWithAudio = withAudio
        val mgr = getSystemService(MediaProjectionManager::class.java)
        recConsentPending = true
        @Suppress("DEPRECATION")
        startActivityForResult(mgr.createScreenCaptureIntent(), REC_CONSENT)
    }

    @Deprecated("MediaProjection result")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode != REC_CONSENT) return
        recConsentPending = false
        if (resultCode != RESULT_OK || data == null || !recEligible()) return
        val bounds = windowManager.currentWindowMetrics.bounds
        if (!RecCaptureService.reserve()) return
        runCatching {
            startForegroundService(Intent(this, RecCaptureService::class.java).apply {
                action = RecCaptureService.START
                putExtra(RecCaptureService.TOKEN, data)
                putExtra(RecCaptureService.WIDTH, bounds.width())
                putExtra(RecCaptureService.HEIGHT, bounds.height())
                putExtra(RecCaptureService.AUDIO, recWithAudio)
                putExtra(RecCaptureService.PREFIX, if (intent.getBooleanExtra("instagram", false)) "Instagram" else "X")
            })
        }.onSuccess { recRequested = true }
          .onFailure {
              RecCaptureService.releaseReservation()
              Toast.makeText(this, "Registrazione non avviata.", Toast.LENGTH_SHORT).show()
          }
    }

    private fun stopRec(discard: Boolean) {
        if (!recRequested) return
        recRequested = false
        RecCaptureService.requestStop(discard)
    }

    override fun onStop() {
        if (!recConsentPending) stopRec(discard = false)
        super.onStop()
    }

    private fun promptSave(stream: InputStream, video: SessionVideo, provider: AccountProvider) {
        var saving = false
        val dialog = AlertDialog.Builder(this)
            .setMessage("Salvare il file video consegnato dal sito nella cartella Download?")
            .setPositiveButton("Salva") { _, _ ->
                saving = true
                transferOutcome = BrowserTransferOutcome.SAVING
                val app = applicationContext
                Thread {
                    var stage: File? = null
                    try {
                        stream.use { input ->
                            val file = File.createTempFile("fgm_browser_", ".part", app.cacheDir).also { stage = it }
                            val prefix = ByteArray(12)
                            java.io.DataInputStream(input).readFully(prefix)
                            check(video.validSignature(prefix))
                            var total = prefix.size.toLong()
                            file.outputStream().use { out ->
                                out.write(prefix)
                                val buffer = ByteArray(64 * 1024)
                                while (true) {
                                    val n = input.read(buffer)
                                    if (n < 0) break
                                    total += n
                                    check(total <= SESSION_VIDEO_LIMIT && (video.length == null || total <= video.length))
                                    out.write(buffer, 0, n)
                                }
                            }
                            check(video.length == null || total == video.length)
                            val extractor = android.media.MediaExtractor()
                            try {
                                extractor.setDataSource(file.absolutePath)
                                check((0 until extractor.trackCount).any {
                                    extractor.getTrackFormat(it).getString(android.media.MediaFormat.KEY_MIME)?.startsWith("video/") == true
                                })
                            } finally { extractor.release() }
                            checkNotNull(publishDownload(app, file, "${provider.label}_${System.currentTimeMillis()}.${video.extension}", video.mime))
                        }
                        runOnUiThread {
                            transferOutcome = BrowserTransferOutcome.SAVED
                            probe?.record("File video scritto in Download")
                            Toast.makeText(app, "Video salvato in Download/FGMDownloaderNG", Toast.LENGTH_LONG).show()
                        }
                    } catch (_: Exception) {
                        runOnUiThread {
                            transferOutcome = BrowserTransferOutcome.FAILED
                            probe?.record("Trasferimento o verifica del file non riusciti")
                            Toast.makeText(app, "Nessun file video salvato.", Toast.LENGTH_LONG).show()
                        }
                    } finally { stage?.delete() }
                }.start()
            }
            .setNegativeButton("Annulla", null)
            .create()
        pending = dialog
        dialog.setOnDismissListener {
            if (!saving) closeOffMain(stream)
            if (pending === dialog) pending = null
        }
        dialog.show()
        if (fixturePageForTest != null) fixtureTraceForTest = "save dialog shown"
    }

    private fun closeOffMain(stream: InputStream) {
        Thread { runCatching { stream.close() } }.start()
    }

    private fun loopbackFixture(raw: String): URI? = runCatching { URI(raw) }.getOrNull()?.takeIf {
        it.scheme == "http" && it.host == "127.0.0.1" && it.port in 1..65535 && it.rawUserInfo == null &&
            it.rawPath in setOf("/signin", "/account", "/download", "/inline", "/cdn", "/cdn-hls", "/rec")
    }

    /** Instrumentation advances only its loopback page through the real, already attached Gecko session. */
    internal fun requestFixtureFileForTest() {
        check(applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE != 0)
        val current = checkNotNull(fixturePageForTest?.let(::loopbackFixture))
        check(current.path == "/account")
        checkNotNull(session).loadUri("http://127.0.0.1:${current.port}/download")
    }

    internal fun confirmFixtureFileForTest(): Boolean {
        check(applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE != 0)
        check(fixturePageForTest?.let(::loopbackFixture)?.path in setOf("/account", "/inline", "/cdn", "/cdn-hls"))
        val dialog = pending?.takeIf { it.isShowing } ?: return false
        val button = dialog.getButton(AlertDialog.BUTTON_POSITIVE) ?: return false
        return button.performClick()
    }

    private var lifecycleIsResumed = false
    override fun onResume() {
        super.onResume()
        lifecycleIsResumed = true
        session?.setActive(true)
    }
    override fun onPause() {
        lifecycleIsResumed = false
        session?.setActive(false)
        super.onPause()
    }
    override fun finish() {
        stopRec(discard = false)
        setResult(RESULT_OK, Intent().putExtra(BROWSER_TRANSFER_OUTCOME, transferOutcome.name))
        super.finish()
    }

    @Suppress("DEPRECATION")
    override fun onBackPressed() { finish() }
    override fun onDestroy() {
        recPrompt?.dismiss()
        stopRec(discard = false)
        probe?.finish()
        session?.permissionDelegate = null
        pending?.dismiss()
        session?.mediaSessionDelegate = null
        session?.contentDelegate = null
        session?.navigationDelegate = null
        session?.progressDelegate = null
        geckoView?.releaseSession()
        session = null
        super.onDestroy()
    }
}

/** Passive lab telemetry only: no URL, player metadata, headers, request or credentials. */
private class SitePlayerProbe(private val provider: AccountProvider) {
    private val seen = mutableSetOf<String>()
    private var externalResponseSeen = false

    fun record(event: String) {
        if (event.startsWith("Risposta di download ricevuta:")) externalResponseSeen = true
        if (!seen.add(event)) return
        val line = "${provider.label} · browser: $event"
        android.util.Log.i("FGMPlayerProbe", line)
        val state = DownloadService.state
        while (true) {
            val previous = state.value
            if (state.compareAndSet(previous, previous.copy(logs = (previous.logs + line).takeLast(120)))) break
        }
    }

    fun finish() {
        if (!externalResponseSeen) record("Nessuna risposta di download consegnata da GeckoView")
    }
}
