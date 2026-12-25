package ly.count.android.sdk.sessionreplay

import android.content.Intent
import android.view.View
import android.view.ViewGroup
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.selection.selectable
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.Text
import androidx.compose.material3.TextField
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.platform.AbstractComposeView
import androidx.compose.ui.platform.ViewRootForTest
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.testTag
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import ly.count.android.sdk.sessionreplay.compose.CountlySessionReplayCompose
import org.junit.After
import org.junit.Assert
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/** Compose screens as Session Replay reads them with the Compose library added */
@RunWith(AndroidJUnit4::class)
class ComposeReplayTests {
    private lateinit var activity: ComposeTestActivity

    @Before
    fun setUp() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val intent = Intent(instrumentation.targetContext, ComposeTestActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        activity = instrumentation.startActivitySync(intent) as ComposeTestActivity
    }

    @After
    fun tearDown() {
        onMain { findComposeView(activity.window.decorView) }?.let {
            SessionReplayMarks.setMasked(it, false)
            SessionReplayMarks.setBlocked(it, false)
        }
        activity.finish()
    }

    /** A screen with one of each element the reader knows */
    @Composable
    private fun Screen() {
        Column(Modifier.fillMaxSize().padding(16.dp)) {
            Text("Hello from Compose")
            Text("Big title", fontSize = 22.sp)
            Button(onClick = {}) { Text("Pay now") }
            TextField(value = "jane@example.com", onValueChange = {}, label = { Text("Email") })
            TextField(value = "hunter2", onValueChange = {}, label = { Text("Password") }, visualTransformation = PasswordVisualTransformation())
            Text("Jane Smith", modifier = Modifier.then(CountlySessionReplayCompose.countlyMask()))
            Box(Modifier.size(120.dp, 40.dp).then(CountlySessionReplayCompose.countlyBlock())) { Text("4111 1111") }
            Checkbox(checked = true, onCheckedChange = {})
            Box(Modifier.size(80.dp, 64.dp).selectable(selected = true, role = Role.Tab, onClick = {})) { Text("Saved tab") }
            Box(Modifier.size(90.dp, 70.dp).clearAndSetSemantics { contentDescription = "Animated cover" }) { Box(Modifier.size(10.dp).semantics { testTag = "drawn" }) }
            Box(Modifier.graphicsLayer { alpha = 0.5f }) { Text("Half faded") }
            Layout(content = { Text("Left out") }) { measurables, constraints ->
                measurables.forEach { it.measure(constraints) }
                layout(100, 20) { }
            }
        }
    }

    private fun <T> onMain(block: () -> T): T {
        var result: Result<T>? = null
        InstrumentationRegistry.getInstrumentation().runOnMainSync { result = runCatching(block) }
        return result!!.getOrThrow()
    }

    /** Shows the screen and waits until Compose has laid it out */
    private fun show(content: @Composable () -> Unit = { Screen() }) {
        onMain { activity.setContent { content() } }
        val deadline = System.currentTimeMillis() + 5000
        while (System.currentTimeMillis() < deadline) {
            InstrumentationRegistry.getInstrumentation().waitForIdleSync()
            if (onMain { semanticsNodeWithText("Hello from Compose") } != null) {
                return
            }
            Thread.sleep(50)
        }
        Assert.fail("the Compose screen was not laid out")
    }

    private fun composeView(): View = findComposeView(activity.window.decorView)!!

    private fun findComposeView(view: View): View? {
        if (view is AbstractComposeView) {
            return view
        }
        if (view is ViewGroup) {
            for (index in 0 until view.childCount) {
                findComposeView(view.getChildAt(index))?.let { return it }
            }
        }
        return null
    }

    private fun semanticsNodeWithText(text: String): SemanticsNode? {
        val root = (composeView() as ViewGroup).getChildAt(0) as ViewRootForTest
        val waiting = mutableListOf(root.semanticsOwner.unmergedRootSemanticsNode)
        while (waiting.isNotEmpty()) {
            val node = waiting.removeAt(waiting.size - 1)
            if (node.config.getOrNull(SemanticsProperties.Text)?.any { it.text == text } == true) {
                return node
            }
            waiting.addAll(node.children)
        }
        return null
    }

    @Suppress("UNCHECKED_CAST")
    private fun read(recorder: SessionReplayRecorder = SessionReplayRecorder()): List<List<Any?>> {
        // what the screen shows is read at once, without the wait for the color behind it
        recorder.backdropWaitMs = 0
        val frame = onMain { recorder.captureFrame(listOf(activity.window.decorView), true, 1000L) }!!
        return frame[4] as List<List<Any?>>
    }

    private fun texts(nodes: List<List<Any?>>): List<String> = nodes.mapNotNull { it[8] as String? }

    private fun nodeWithText(nodes: List<List<Any?>>, text: String): List<Any?> = nodes.single { it[8] == text }

    private fun parentOf(nodes: List<List<Any?>>, node: List<Any?>): List<Any?> = nodes.single { it[0] == node[1] }

    /** Where a node is on the screen in density independent pixels: its place in each node above it added up */
    private fun screenPosition(nodes: List<List<Any?>>, node: List<Any?>): Pair<Int, Int> {
        var x = 0
        var y = 0
        var current: List<Any?>? = node
        while (current != null) {
            x += current[3] as Int
            y += current[4] as Int
            current = nodes.firstOrNull { it[0] == current!![1] }
        }
        return Pair(x, y)
    }

    @Test
    fun composeText_isRecordedWhereComposeDrawsIt() {
        show()
        val nodes = read()
        val text = nodeWithText(nodes, "Hello from Compose")
        Assert.assertEquals(SessionReplayRecorder.KIND_TEXT, text[2])

        val expected = onMain {
            val bounds = semanticsNodeWithText("Hello from Compose")!!.boundsInWindow
            val windowOnScreen = IntArray(2).also { activity.window.decorView.getLocationOnScreen(it) }
            val density = activity.resources.displayMetrics.density
            Pair(Math.round((bounds.left + windowOnScreen[0]) / density), Math.round((bounds.top + windowOnScreen[1]) / density))
        }
        val actual = screenPosition(nodes, text)
        Assert.assertTrue("x $actual against $expected", Math.abs(actual.first - expected.first) <= 1)
        Assert.assertTrue("y $actual against $expected", Math.abs(actual.second - expected.second) <= 1)
        Assert.assertTrue((text[7] as List<*>)[4].toString().endsWith("px"))
    }

    @Test
    fun composeButton_holdsItsText() {
        show()
        val nodes = read()
        val label = nodeWithText(nodes, "Pay now")
        Assert.assertEquals(SessionReplayRecorder.KIND_BUTTON, parentOf(nodes, label)[2])
    }

    @Test
    fun typedText_isNeverRecorded() {
        show()
        val nodes = read()
        val shown = texts(nodes).joinToString("|")
        Assert.assertFalse(shown, shown.contains("jane") || shown.contains("example") || shown.contains("hunter2"))

        val fields = nodes.filter { it[2] == SessionReplayRecorder.KIND_FIELD && it[8] != null }
        Assert.assertEquals(listOf("*".repeat("jane@example.com".length), "*".repeat(SessionReplayRecorder.SECRET_MASK_LENGTH)), fields.map { it[8] })
        for (field in fields) {
            Assert.assertEquals(SessionReplayRecorder.FLAG_MASKED, (field[9] as Int) and SessionReplayRecorder.FLAG_MASKED)
        }
        Assert.assertEquals(SessionReplayRecorder.KIND_FIELD, parentOf(nodes, nodeWithText(nodes, "Email"))[2])
    }

    @Test
    fun countlyMask_masksTheText() {
        show()
        val nodes = read()
        val masked = nodeWithText(nodes, "**** *****")
        Assert.assertEquals(SessionReplayRecorder.FLAG_MASKED, (masked[9] as Int) and SessionReplayRecorder.FLAG_MASKED)
        Assert.assertFalse(texts(nodes).any { it.contains("Jane") })
    }

    @Test
    fun countlyBlock_isOneEmptyBoxOfItsSize() {
        show()
        val nodes = read()
        val blocked = nodes.filter { it[2] == SessionReplayRecorder.KIND_BLOCKED }
        Assert.assertEquals(1, blocked.size)
        Assert.assertEquals(listOf(120, 40), listOf(blocked[0][5], blocked[0][6]))
        Assert.assertFalse(texts(nodes).any { it.contains("4111") })
    }

    /** Whether a touch in the middle of what shows the text is kept out of recordings */
    private fun isHiddenAt(text: String): Boolean = onMain {
        val bounds = semanticsNodeWithText(text)!!.boundsInWindow
        val decor = activity.window.decorView
        val onScreen = IntArray(2).also { decor.getLocationOnScreen(it) }
        val inWindow = IntArray(2).also { decor.getLocationInWindow(it) }
        SessionReplayHiddenPlaces.isHidden(decor, bounds.center.x + onScreen[0] - inWindow[0], bounds.center.y + onScreen[1] - inWindow[1])
    }

    @Test
    fun touchesOnMarkedComposables_areHidden() {
        show()
        Assert.assertTrue("masked", isHiddenAt("Jane Smith"))
        Assert.assertTrue("inside a blocked one", isHiddenAt("4111 1111"))
        Assert.assertFalse("not marked", isHiddenAt("Pay now"))
    }

    @Test
    fun checkedCheckbox_isACheckedToggle() {
        show()
        val nodes = read()
        Assert.assertTrue(nodes.any { it[2] == SessionReplayRecorder.KIND_FIELD && it[8] == null && ((it[9] as Int) and SessionReplayRecorder.FLAG_CHECKED) != 0 })
    }

    @Test
    fun textMasking_masksComposeTexts() {
        show()
        val recorder = SessionReplayRecorder()
        recorder.hidesEverywhere = SessionReplayHiddenScreens.TEXT
        val shown = texts(read(recorder))
        Assert.assertTrue(shown.toString(), shown.contains("***** **** *******"))
        Assert.assertFalse(shown.toString(), shown.any { it.contains("Hello") || it.contains("Pay") || it.contains("Email") })
    }

    @Test
    fun countlyShow_showsTextsWhereEveryTextIsMasked_butNotOnAMaskedView_norByARule() {
        show {
            Column {
                Column(Modifier.then(CountlySessionReplayCompose.countlyShow())) {
                    Text("Our prices")
                    Text("Write to jane@example.com")
                    Text("Secret", modifier = Modifier.then(CountlySessionReplayCompose.countlyMask()))
                }
                Text("Hello from Compose")
            }
        }
        val recorder = SessionReplayRecorder()
        recorder.hidesEverywhere = SessionReplayHiddenScreens.TEXT
        val shown = texts(read(recorder))
        Assert.assertTrue(shown.toString(), shown.containsAll(listOf("Our prices", "Write to [email]", "******", "***** **** *******")))
        recorder.hides = SessionReplayHiddenScreens.TEXT
        Assert.assertFalse(texts(read(recorder)).any { it.contains("prices") })
        recorder.hides = SessionReplayHiddenScreens.NOTHING
        Assert.assertTrue(texts(read(recorder)).any { it.contains("prices") })
        SessionReplayMarks.setMasked(composeView(), true)
        Assert.assertFalse(texts(read(recorder)).any { it.contains("prices") })
    }

    @Test
    fun aPartOfTheTexts_showsTheSameAtEveryRead_andWhatIsMarkedToBeShownInWhole() {
        show {
            Column {
                Text("Hello from Compose")
                Text("Write to jane@example.com now")
                Text("Our prices", modifier = Modifier.then(CountlySessionReplayCompose.countlyShow()))
                Text("Secret words", modifier = Modifier.then(CountlySessionReplayCompose.countlyMask()))
            }
        }
        val recorder = SessionReplayRecorder()
        recorder.hidesEverywhere = SessionReplayHiddenScreens.PART
        val expected = listOf("Hello **** *******", "Write to [email] ***", "Our prices", "****** *****")
        repeat(2) { Assert.assertEquals(expected, texts(read(recorder))) }
        recorder.showsEnd = true
        Assert.assertEquals("***** **** **mpose", texts(read(recorder))[0])
    }

    @Test
    fun maskView_masksTheTextsOfAComposeView() {
        show()
        SessionReplayMarks.setMasked(composeView(), true)
        val shown = texts(read())
        Assert.assertTrue(shown.toString(), shown.contains("***** **** *******"))
        Assert.assertFalse(shown.toString(), shown.any { it.contains("Hello") })
    }

    @Test
    fun blockView_recordsAComposeViewAsOneEmptyBox() {
        show()
        SessionReplayMarks.setBlocked(composeView(), true)
        val nodes = read()
        Assert.assertTrue(texts(nodes).isEmpty())
        Assert.assertEquals(1, nodes.count { it[2] == SessionReplayRecorder.KIND_BLOCKED })
    }

    @Test
    fun unchangedScreen_sendsNothingNew() {
        show()
        val recorder = SessionReplayRecorder()
        val roots = listOf<View>(activity.window.decorView)
        readUntilColored(recorder)
        Assert.assertFalse(onMain { recorder.captureFrame(roots, true, 1000L) }.isEmpty())
        Assert.assertTrue(onMain { recorder.captureFrame(roots, false, 1250L) }.isEmpty())
    }

    @Test
    fun composeTab_isNotOutlinedAsAButton() {
        show()
        val nodes = read()
        val holder = parentOf(nodes, nodeWithText(nodes, "Saved tab"))
        Assert.assertNotEquals(SessionReplayRecorder.KIND_BUTTON, holder[2])
        Assert.assertEquals(SessionReplayRecorder.KIND_BUTTON, parentOf(nodes, nodeWithText(nodes, "Pay now"))[2])
    }

    @Test
    fun describedComposable_isAPictureWhenNothingInsideItIsRead() {
        show()
        val pictures = read().filter { it[2] == SessionReplayRecorder.KIND_IMAGE && it[5] == 90 && it[6] == 70 }
        Assert.assertEquals(1, pictures.size)
    }

    @Test
    fun textSize_isTheSizeTheStyleStates() {
        show()
        val title = nodeWithText(read(), "Big title")
        Assert.assertEquals("22px", (title[7] as List<*>)[4])
    }

    @Test
    fun unplacedComposable_isNotRecorded() {
        show()
        val shown = texts(read())
        Assert.assertFalse(shown.toString(), shown.contains("Left out"))
        Assert.assertTrue(shown.toString(), shown.contains("Half faded"))
    }

    /** Reads the screen until the Compose view has the color behind its content, and returns that read */
    @Suppress("UNCHECKED_CAST")
    private fun readUntilColored(recorder: SessionReplayRecorder): List<List<Any?>> {
        val roots = listOf<View>(activity.window.decorView)
        val deadline = System.currentTimeMillis() + 3000
        while (System.currentTimeMillis() < deadline) {
            val nodes = onMain { recorder.captureFrame(roots, true, 1000L) }[4] as List<List<Any?>>
            val text = nodes.firstOrNull { it[8] == "Hello from Compose" }
            if (text != null && (parentOf(nodes, text)[7] as List<*>)[0] != "") {
                return nodes
            }
            Thread.sleep(50)
        }
        Assert.fail("the color behind the Compose screen was not read")
        return emptyList()
    }

    private fun channels(color: String): List<Int> = Regex("\\d+").findAll(color).map { it.value.toInt() }.toList()

    @Test
    fun composeScreen_hasTheColorItPaintsBehindItsContent() {
        show { Box(Modifier.fillMaxSize().background(Color(0xFF0B1E3C))) { Text("Hello from Compose") } }
        val nodes = readUntilColored(SessionReplayRecorder())
        val text = nodeWithText(nodes, "Hello from Compose")
        val painted = channels((parentOf(nodes, text)[7] as List<*>)[0] as String)
        listOf(0x0B, 0x1E, 0x3C).forEachIndexed { index, expected ->
            Assert.assertTrue(painted.toString(), Math.abs(painted[index] - expected) <= 8)
        }
        // a text on a dark color is light
        Assert.assertEquals(SessionReplayRecorder.READER_TEXT_COLOR_ON_DARK, (text[7] as List<*>)[1])
    }

    @Test
    fun composeScreen_isHeldBackUntilTheColorBehindItIsRead() {
        show()
        val recorder = SessionReplayRecorder()
        recorder.backdropWaitMs = 60_000
        val nodes = readUntilColored(recorder)
        Assert.assertEquals(SessionReplayRecorder.READER_TEXT_COLOR, (nodeWithText(nodes, "Hello from Compose")[7] as List<*>)[1])
    }
}
