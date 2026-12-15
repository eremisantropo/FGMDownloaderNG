package com.fgm.downloaderng
import android.app.Activity
import android.app.AlertDialog
import android.content.ActivityNotFoundException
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
        private var runtime: GeckoRuntime? = null
        private var retainedSession: GeckoSession? = null
        private var instagramSession: GeckoSession? = null
        private val downloadWorker = Executors.newFixedThreadPool(2)
        private val ui = Handler(Looper.getMainLooper())
    }
    private var session: GeckoSession? = null
    private var geckoView: GeckoView? = null
    private var xDownloadPrompt: AlertDialog? = null
    private var xNavigation: GeckoSession.NavigationDelegate? = null
    private var xContent: GeckoSession.ContentDelegate? = null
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
        if (!instagram) {
            if (post != null) layout.addView(Button(this).apply {
                text = "Torna al post"
                setOnClickListener { session?.loadUri(post.url) }
            })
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
        if (!instagram) {
            var displayedPost: XPost? = null
            xNavigation = object : GeckoSession.NavigationDelegate {
                override fun onLocationChange(
                    session: GeckoSession, url: String?,
                    perms: List<GeckoSession.PermissionDelegate.ContentPermission>, hasUserGesture: Boolean
                ) {
                    displayedPost = url?.let(::xPost)
                    if (displayedPost?.id != post?.id) xDownloadPrompt?.dismiss()
                }
            }.also { browser.navigationDelegate = it }
            xContent = object : GeckoSession.ContentDelegate {
                override fun onExternalResponse(session: GeckoSession, response: WebResponse) {
                    val stream = response.body ?: return
                    val offer = XVideoOffer.fromResponse(post, displayedPost, response.uri, response.statusCode, response.headers)
                    if (offer == null || isFinishing || isDestroyed || xDownloadPrompt != null) {
                        closeOffMain(stream)
                        return
                    }
                    offerDownload(stream, offer)
                }
            }.also { browser.contentDelegate = it }
        }
        view.setSession(browser)
        val target = post?.url ?: DownloadPolicy.accountUrl(requested, instagram)
        if (target != null) browser.loadUri(target)
        else if (isNewSession) browser.loadUri(loginUrl)
    }
    private fun closeOffMain(stream: InputStream) {
        downloadWorker.execute { runCatching { stream.close() } }
    }

    private fun offerDownload(stream: InputStream, offer: XVideoOffer) {
        val app = applicationContext
        var accepted = false
        val prompt = AlertDialog.Builder(this)
            .setTitle("Download offerto da X")
            .setMessage("Salvare il file video ricevuto nella sessione corrente?")
            .setPositiveButton("Salva") { _, _ ->
                accepted = true
                downloadWorker.execute {
                    val result = runCatching { saveXOfficialVideo(app, stream, offer) }.getOrNull()
                    ui.post {
                        Toast.makeText(app,
                            if (result != null) "Video salvato in Download/FGMDownloaderNG"
                            else "X non ha consegnato un file video completo.",
                            Toast.LENGTH_LONG).show()
                    }
                }
            }
            .setNegativeButton("Annulla", null)
            .create()
        xDownloadPrompt = prompt
        prompt.setOnDismissListener {
            if (xDownloadPrompt === prompt) xDownloadPrompt = null
            if (!accepted) closeOffMain(stream)
        }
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
        xDownloadPrompt?.dismiss()
        session?.let { active ->
            if (xContent != null && active.contentDelegate === xContent) active.contentDelegate = null
            if (xNavigation != null && active.navigationDelegate === xNavigation) active.navigationDelegate = null
        }
        geckoView?.releaseSession()
        session = null
        super.onDestroy()
    }
}
