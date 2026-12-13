package com.fgm.downloaderng
import android.app.Activity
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
    }
    private var session: GeckoSession? = null
    private var geckoView: GeckoView? = null
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val layout = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        layout.addView(Button(this).apply {
            text = "Chiudi login X"
            setOnClickListener { finish() }
        })
        val view = GeckoView(this)
        geckoView = view
        layout.addView(view, LinearLayout.LayoutParams(-1, 0, 1f))
        setContentView(layout)
        val engine = runtime ?: GeckoRuntime.create(applicationContext).also { runtime = it }
        val browser = retainedSession ?: GeckoSession().also {
            it.open(engine)
            retainedSession = it
            it.loadUri("https://x.com/")
        }
        session = browser
        view.setSession(browser)
    }
    override fun onDestroy() {
        geckoView?.releaseSession()
        session = null
        super.onDestroy()
    }
}
