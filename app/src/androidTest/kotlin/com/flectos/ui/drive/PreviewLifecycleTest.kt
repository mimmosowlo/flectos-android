package com.flectos.ui.drive

import android.content.Context
import android.graphics.Paint
import android.graphics.pdf.PdfDocument
import android.os.SystemClock
import android.view.accessibility.AccessibilityNodeInfo
import androidx.activity.compose.setContent
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.mutableStateOf
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.flectos.MainActivity
import com.flectos.R
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/** Offline UI smoke test with a synthetic 100-page document. This verifies the
 * actual dialog/renderer lifecycle; it is not a whole-process memory benchmark.
 */
@RunWith(AndroidJUnit4::class)
class PreviewLifecycleTest {
    private val instrumentation get() = InstrumentationRegistry.getInstrumentation()
    private fun findText(text: String, node: AccessibilityNodeInfo? = instrumentation.uiAutomation.rootInActiveWindow): AccessibilityNodeInfo? {
        if (node == null) return null
        if (node.text?.toString() == text || node.contentDescription?.toString() == text) return node
        for (index in 0 until node.childCount) findText(text, node.getChild(index))?.let { return it }
        return null
    }
    private fun hasText(text: String): Boolean = findText(text) != null

    private fun awaitText(text: String, present: Boolean = true) {
        val end = SystemClock.uptimeMillis() + 45_000
        while (SystemClock.uptimeMillis() < end) {
            instrumentation.waitForIdleSync()
            if (hasText(text) == present) return
            SystemClock.sleep(50)
        }
        val observed=mutableListOf<String>()
        fun collect(node: AccessibilityNodeInfo?) {
            if(node==null) return
            node.text?.let { observed.add(it.toString()) }
            node.contentDescription?.let { observed.add(it.toString()) }
            for(index in 0 until node.childCount) collect(node.getChild(index))
        }
        collect(instrumentation.uiAutomation.rootInActiveWindow)
        fail("Expected accessibility text presence=$present: $text; observed=$observed")
    }

    private fun click(text: String) {
        var node = checkNotNull(findText(text))
        while (!node.isClickable && node.parent != null) node = node.parent
        assertTrue(node.performAction(AccessibilityNodeInfo.ACTION_CLICK))
    }

    @Test fun hundred_pages_navigate_recreate_and_dismiss_without_renderer_crashes() {
        val context: Context = ApplicationProvider.getApplicationContext()
        val file = File(context.cacheDir, "preview-lifecycle-test.pdf")
        val document=PdfDocument()
        try {
            val paint = Paint().apply { textSize = 18f }
            for (index in 1..100) {
                val page = document.startPage(PdfDocument.PageInfo.Builder(200, 300, index).create())
                page.canvas.drawText("Synthetic page $index", 12f, 50f, paint)
                document.finishPage(page)
            }
            file.outputStream().use { document.writeTo(it) }
        } finally { document.close() }
        val show = mutableStateOf(true)
        fun bind(activity: MainActivity) = activity.setContent {
            MaterialTheme {
                if (show.value) DrivePreviewDialog(PreviewData(file, "pdf", "Synthetic PDF", "application/pdf")) { show.value = false }
            }
        }
        val first = context.getString(R.string.drive_page_number, 1, 100)
        try {
            ActivityScenario.launch(MainActivity::class.java).use { scenario ->
                scenario.onActivity(::bind)
                awaitText(first)
                for (page in 2..4) {
                    click(context.getString(R.string.drive_next_page))
                    awaitText(context.getString(R.string.drive_page_number, page, 100))
                }
                click(context.getString(R.string.drive_previous_page))
                awaitText(context.getString(R.string.drive_page_number, 3, 100))
                instrumentation.uiAutomation.takeScreenshot()?.let { bitmap ->
                    File(context.cacheDir, "preview-lifecycle-test.png").outputStream().use {
                        bitmap.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it)
                    }
                    bitmap.recycle()
                }
                scenario.recreate()
                scenario.onActivity(::bind)
                awaitText(first)
                click(context.getString(R.string.common_close))
                awaitText(first, present = false)
                // Repeated disposal can interrupt a page's off-main rendering.
                repeat(4) {
                    scenario.onActivity { show.value = true }
                    awaitText(first)
                    scenario.onActivity { show.value = false }
                    awaitText(first, present = false)
                }
            }
        } finally { file.delete() }
    }
}
