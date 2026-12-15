package com.fgm.downloaderng

import android.content.Intent
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class XLabControlsTest {
    @Test fun nativeLabControlsAreVisibleInTheXBrowser() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val intent = Intent(context, GeckoLoginActivity::class.java)
            .putExtra("url", "https://x.com/fgm_fixture/status/123456789")
        ActivityScenario.launch<GeckoLoginActivity>(intent).use { scenario ->
            scenario.onActivity { activity ->
                fun scan(view: View): Sequence<View> = sequence {
                    yield(view)
                    if (view is ViewGroup) for (i in 0 until view.childCount) yieldAll(scan(view.getChildAt(i)))
                }
                val views = scan(activity.window.decorView).toList()
                val labels = views.filterIsInstance<Button>().filter { it.visibility == View.VISIBLE && it.isShown }.map { it.text.toString() }
                assertTrue(setOf("Rileva flusso video", "Apri log", "Salva dal tab").all(labels::contains))
                org.junit.Assert.assertFalse(labels.any { it.equals("Scarica contenuto", true) })
                val save = views.filterIsInstance<Button>().single { it.text.toString() == "Salva dal tab" }
                assertTrue(save.performClick())
                assertTrue(scan(activity.window.decorView).filterIsInstance<android.widget.TextView>()
                    .any { it.text.toString() == "Salvataggio nel tab attivo" })
            }
        }
    }
}
