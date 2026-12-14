package com.fgm.downloaderng
import android.app.Activity
import android.app.AlertDialog
import android.content.ContentValues
import android.provider.MediaStore
import android.os.Environment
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
        private var lastAuthenticated: Boolean? = null
    }
    private var session: GeckoSession? = null
    private var geckoView: GeckoView? = null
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
        val status = android.widget.TextView(this).apply {
            text = if (instagram) "Instagram · Firefox" else when (lastAuthenticated) {
                true -> "Sessione X: ultimo controllo positivo"
                false -> "Sessione X: login non rilevato"
                null -> "Sessione X: verifica in corso"
            }
            setPadding(16, 8, 16, 8)
        }
        layout.addView(status)
        val requested = intent.getStringExtra("url").orEmpty()
        if (!instagram) layout.addView(Button(this).apply {
            text = "Scarica contenuto"
            setOnClickListener {
                val target = runCatching { android.net.Uri.parse(requested) }.getOrNull()
                val publicPost = target?.scheme == "https" &&
                    target.host in setOf("x.com", "www.x.com", "twitter.com", "www.twitter.com") &&
                    target.path.orEmpty().contains("/status/")
                val dialog = AlertDialog.Builder(this@GeckoLoginActivity)
                    .setTitle("Download X")
                    .setMessage("La riproduzione nel browser non implica che il sito offra un file scaricabile. Se X offre un download diretto, usa il comando del sito: apparirà la conferma di salvataggio. Per i post pubblici puoi provare il motore video dell'app, che non usa la sessione Firefox.")
                    .setNegativeButton("Chiudi", null)
                if (publicPost) dialog.setPositiveButton("Prova download pubblico") { _, _ ->
                    startForegroundService(android.content.Intent(this@GeckoLoginActivity, DownloadService::class.java).apply {
                        action = DownloadService.ACTION_VIDEO
                        putExtra(DownloadService.EXTRA_URL, requested)
                    })
                    closeBrowser()
                }
                dialog.show()
            }
        })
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
        if (!instagram) engine.webExtensionController.ensureBuiltIn(
            "resource://android/assets/xsession/",
            "xsession@fgm.local"
        ).accept({ extension ->
            runOnUiThread { status.text = "Sessione X: estensione caricata, attesa risposta" }
            extension?.setMessageDelegate(object : org.mozilla.geckoview.WebExtension.MessageDelegate {
                override fun onMessage(nativeApp: String, message: Any, sender: org.mozilla.geckoview.WebExtension.MessageSender): org.mozilla.geckoview.GeckoResult<Any>? {
                    val data = message as? org.json.JSONObject ?: return null
                    if (data.optString("type") == "session-status") {
                        runOnUiThread {
                            lastAuthenticated = data.optBoolean("authenticated")
                            status.text = if (data.optBoolean("authenticated")) "Sessione X: cookie di login presente" else "Sessione X: login non rilevato"
                        }
                    }
                    return null
                }
            }, "fgm_x_session")
            android.util.Log.i("FGMX", "X session extension installed")
        }, { error ->
            runOnUiThread { status.text = "Sessione X: errore estensione: ${error?.message ?: "errore sconosciuto"}" }
            android.util.Log.e("FGMX", "X session extension unavailable", error)
        })
        val existing = if (instagram) instagramSession else retainedSession
        val isNewSession = existing == null
        val browser = existing ?: GeckoSession(org.mozilla.geckoview.GeckoSessionSettings.Builder().usePrivateMode(false).build()).also {
            it.open(engine)
            if (instagram) instagramSession = it else retainedSession = it

        }
        session = browser
        if (!instagram) browser.contentDelegate = object : GeckoSession.ContentDelegate {
            override fun onExternalResponse(session: GeckoSession, response: WebResponse) {
                val stream = response.body ?: return
                val mime = response.headers["content-type"]?.substringBefore(";")?.trim()?.lowercase()
                if (mime != "video/mp4") {
                    Thread { stream.close() }.start()
                    Toast.makeText(this@GeckoLoginActivity, "Download non MP4 non gestito", Toast.LENGTH_SHORT).show()
                    return
                }
                AlertDialog.Builder(this@GeckoLoginActivity)
                    .setMessage("Salvare il video offerto dal sito in Download?")
                    .setPositiveButton("Salva") { _, _ ->
                        val resolver = applicationContext.contentResolver
                        Thread {
                            var destination: android.net.Uri? = null
                            try {
                                stream.use { input ->
                                    val values = ContentValues().apply {
                                        put(MediaStore.Downloads.DISPLAY_NAME, "X_${System.currentTimeMillis()}.mp4")
                                        put(MediaStore.Downloads.MIME_TYPE, "video/mp4")
                                        put(MediaStore.Downloads.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS + "/FGMDownloaderNG")
                                        put(MediaStore.Downloads.IS_PENDING, 1)
                                    }
                                    val uri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
                                        ?: error("Destinazione non disponibile")
                                    destination = uri
                                    val output = resolver.openOutputStream(uri) ?: error("File non scrivibile")
                                    output.use { input.copyTo(it) }
                                    resolver.update(uri, ContentValues().apply {
                                        put(MediaStore.Downloads.IS_PENDING, 0)
                                    }, null, null)
                                }
                                runOnUiThread { Toast.makeText(applicationContext, "Video salvato in Download/FGMDownloaderNG", Toast.LENGTH_LONG).show() }
                            } catch (e: Exception) {
                                destination?.let { resolver.delete(it, null, null) }
                                runOnUiThread { Toast.makeText(applicationContext, "Download non riuscito", Toast.LENGTH_LONG).show() }
                            }
                        }.start()
                    }
                    .setNegativeButton("Annulla") { _, _ -> Thread { stream.close() }.start() }
                    .setOnCancelListener { Thread { stream.close() }.start() }
                    .show()
            }
        }
        view.setSession(browser)
        val target = runCatching { android.net.Uri.parse(requested) }.getOrNull()
        val hosts = if (instagram) setOf("instagram.com", "www.instagram.com") else setOf("x.com", "www.x.com", "twitter.com", "www.twitter.com")
        if (target?.scheme == "https" && target.host in hosts) {
            browser.loadUri(requested)
        } else if (isNewSession) {
            browser.loadUri(if (instagram) "https://www.instagram.com/accounts/login/" else "https://x.com/")
        }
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
        session?.contentDelegate = null
        geckoView?.releaseSession()
        session = null
        super.onDestroy()
    }
}
