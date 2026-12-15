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
        ActivityScenario.launch<GeckoLoginActivity>(intent).use { scenario ->
            scenario.onActivity { activity ->
                val labels = mutableSetOf<String>()
                fun scan(view: View) {
                    if (view is Button && view.visibility == View.VISIBLE && view.isShown) labels.add(view.text.toString())
                    if (view is ViewGroup) for (i in 0 until view.childCount) scan(view.getChildAt(i))
                }
                scan(activity.window.decorView)
                assertTrue("X Browser must expose the detector and sanitized log",
                    setOf("Rileva flusso video", "Apri log").all(labels::contains))
            }
        }
    }
}
