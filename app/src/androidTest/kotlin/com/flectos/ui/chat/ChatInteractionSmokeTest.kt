package com.flectos.ui.chat

import android.content.Context
import android.graphics.Rect
import android.os.Bundle
import android.os.SystemClock
import android.view.InputDevice
import android.view.MotionEvent
import android.view.accessibility.AccessibilityNodeInfo
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.flectos.MainActivity
import com.flectos.R
import com.flectos.ui.auth.LoginUiState
import com.flectos.ui.auth.RemoteSignerPanel
import com.flectos.ui.conversations.ConversationSwipeToDismiss
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

/** Native input/accessibility smoke over production components, with synthetic
 * callbacks only. This does not validate a physical IME or full-screen layout. */
@RunWith(AndroidJUnit4::class)
class ChatInteractionSmokeTest {
    private val instrumentation get() = InstrumentationRegistry.getInstrumentation()
    private val context get() = ApplicationProvider.getApplicationContext<Context>()
    private fun find(predicate: (AccessibilityNodeInfo) -> Boolean, node: AccessibilityNodeInfo? = instrumentation.uiAutomation.rootInActiveWindow): AccessibilityNodeInfo? {
        if (node == null) return null
        if (predicate(node)) return node
        for (i in 0 until node.childCount) find(predicate, node.getChild(i))?.let { return it }
        return null
    }
    private fun text(label: String) = find({ it.text?.toString() == label || it.contentDescription?.toString() == label })
    private fun await(label: String, present: Boolean = true) {
        val until = SystemClock.uptimeMillis() + 45_000
        while (SystemClock.uptimeMillis() < until) {
            instrumentation.waitForIdleSync()
            if ((text(label) != null) == present) return
            SystemClock.sleep(50)
        }
        fail("Accessibility presence=$present: $label")
    }
    private fun click(label: String) {
        var node = checkNotNull(text(label))
        while (!node.isClickable && node.parent != null) node = node.parent
        assertTrue(node.performAction(AccessibilityNodeInfo.ACTION_CLICK))
    }
    private fun setText(value: String) {
        val node = checkNotNull(find({ it.isEditable && it.isEnabled }))
        assertTrue(node.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, Bundle().apply {
            putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, value)
        }))
    }
    private fun swipe(label: String, right: Boolean) {
        val node = checkNotNull(text(label))
        val bounds = Rect().also(node::getBoundsInScreen)
        val width = context.resources.displayMetrics.widthPixels.toFloat()
        val from = width * if (right) .15f else .85f
        val to = width * if (right) .85f else .15f
        val y = bounds.exactCenterY()
        val start = SystemClock.uptimeMillis()
        for (step in 0..20) {
            val action = when (step) { 0 -> MotionEvent.ACTION_DOWN; 20 -> MotionEvent.ACTION_UP; else -> MotionEvent.ACTION_MOVE }
            val event = MotionEvent.obtain(start, SystemClock.uptimeMillis(), action, from + (to - from) * step / 20f, y, 0)
            event.source = InputDevice.SOURCE_TOUCHSCREEN
            try { assertTrue(instrumentation.uiAutomation.injectInputEvent(event, true)) }
            finally { event.recycle() }
            SystemClock.sleep(25)
        }
        SystemClock.sleep(350)
    }

    @Test fun dm_and_group_shared_gesture_composer_and_reply_callbacks() {
        for (own in listOf(false, true)) {
            ActivityScenario.launch(MainActivity::class.java).use { scenario ->
                scenario.onActivity { activity -> activity.setContent {
                    var replies by remember { mutableIntStateOf(0) }
                    var clicks by remember { mutableIntStateOf(0) }
                    var longs by remember { mutableIntStateOf(0) }
                    var showReply by remember { mutableStateOf(false) }
                    var draft by remember { mutableStateOf("") }
                    MaterialTheme { Column(Modifier.fillMaxSize().padding(top = 40.dp)) {
                        Text("replies:$replies clicks:$clicks longs:$longs")
                        ChatBubbleGestureRow(own, false, false, { clicks++ }, { longs++ }, { replies++; showReply = true }) {
                            Text("gesture target", Modifier.fillMaxWidth().height(80.dp))
                        }
                        if (showReply) ReplyPreviewBanner("Synthetic sender", "Synthetic quote") { showReply = false }
                        ChatComposerField(draft, { draft = it }, true, Modifier.fillMaxWidth())
                        Text("draft:$draft")
                    } }
                } }
                await("gesture target")
                swipe("gesture target", right = false)
                await("replies:0 clicks:0 longs:0")
                swipe("gesture target", right = true)
                await("replies:1 clicks:0 longs:0")
                await("Synthetic quote")
                click(context.getString(R.string.chat_cancel_reply))
                await("Synthetic quote", present = false)
                click("gesture target")
                await("replies:1 clicks:1 longs:0")
                var node = checkNotNull(text("gesture target"))
                while (!node.isLongClickable && node.parent != null) node = node.parent
                assertTrue(node.performAction(AccessibilityNodeInfo.ACTION_LONG_CLICK))
                await("replies:1 clicks:1 longs:1")
                setText("hello\nworld")
                await("draft:hello\nworld")
            }
        }
    }

    @Test fun swipe_reply_moves_cleanly_between_messages_and_resets() {
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            scenario.onActivity { activity -> activity.setContent {
                var target by remember { mutableStateOf("none") }
                var clicks by remember { mutableIntStateOf(0) }
                var longs by remember { mutableIntStateOf(0) }
                MaterialTheme { Column(Modifier.fillMaxSize().padding(top = 40.dp)) {
                    Text("target:$target clicks:$clicks longs:$longs")
                    ChatBubbleGestureRow(false, false, false, { clicks++ }, { longs++ }, { target = "A" }) {
                        Text("bubble A", Modifier.fillMaxWidth().height(80.dp))
                    }
                    ChatBubbleGestureRow(true, false, false, { clicks++ }, { longs++ }, { target = "B" }) {
                        Text("bubble B", Modifier.fillMaxWidth().height(80.dp))
                    }
                    if (target != "none") {
                        ReplyPreviewBanner("Sender", "Reply $target") { target = "none" }
                    }
                } }
            } }
            await("bubble A")
            swipe("bubble A", right = true)
            await("target:A clicks:0 longs:0")
            await("Reply A")
            swipe("bubble B", right = true)
            await("target:B clicks:0 longs:0")
            await("Reply B")
            click(context.getString(R.string.chat_cancel_reply))
            await("target:none clicks:0 longs:0")
            swipe("bubble A", right = true)
            await("target:A clicks:0 longs:0")
            click("bubble B")
            await("target:A clicks:1 longs:0")
            var node = checkNotNull(text("bubble B"))
            while (!node.isLongClickable && node.parent != null) node = node.parent
            assertTrue(node.performAction(AccessibilityNodeInfo.ACTION_LONG_CLICK))
            await("target:A clicks:1 longs:1")
        }
    }

    @Test fun conversation_swipe_only_dismisses_end_to_start() {
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            scenario.onActivity { activity -> activity.setContent {
                MaterialTheme { Column(Modifier.fillMaxSize().padding(top = 40.dp)) {
                    val state = rememberSwipeToDismissBoxState()
                    Text("dismiss:${state.currentValue}")
                    ConversationSwipeToDismiss(state, { Text("delete background") }) {
                        Text("conversation target", Modifier.fillMaxWidth().height(100.dp))
                    }
                } }
            } }
            await("dismiss:Settled")
            swipe("conversation target", right = true)
            await("dismiss:Settled")
            swipe("conversation target", right = false)
            await("dismiss:EndToStart")
        }
    }

    @Test fun remote_signer_tabs_switch_actual_panels_and_callbacks() {
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            scenario.onActivity { activity -> activity.setContent {
                var generated by remember { mutableIntStateOf(0) }
                var bunker by remember { mutableStateOf("") }
                MaterialTheme { Column(Modifier.fillMaxSize().padding(top = 40.dp)) {
                    RemoteSignerPanel(LoginUiState.Idle, { bunker = it }, { generated++ }, {})
                    Text("generated:$generated bunker:$bunker")
                } }
            } }
            await("bunker://...")
            click("nostrconnect://")
            await(context.getString(R.string.auth_nostrconnect_generate))
            click(context.getString(R.string.auth_nostrconnect_generate))
            await("generated:1 bunker:")
            click("bunker://")
            await("bunker://...")
            setText("bunker://synthetic?relay=wss://example.test")
            click(context.getString(R.string.auth_bunker_connect))
            await("generated:1 bunker:bunker://synthetic?relay=wss://example.test")
        }
    }
}
