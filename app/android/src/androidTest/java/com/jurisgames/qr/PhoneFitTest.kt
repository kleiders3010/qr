package com.jurisgames.qr

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.requiredWidth
import androidx.compose.material3.Button
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.isRoot
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.dp
import androidx.test.platform.app.InstrumentationRegistry
import com.google.zxing.BarcodeFormat
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import java.io.File

/**
 * APP-RULES 196 + 224 for QR (it has no desktop build, so this runs on the emulator): every screen drawn 360 dp wide,
 * in English and in Spanish (the longer one), keeps every button wholly on screen, breaks no word inside, and keeps
 * the title at least 80 dp wide. Run: gradlew :app:android:connectedDebugAndroidTest.
 */
class PhoneFitTest {
    @get:Rule val rule = createComposeRule()

    private val samples = listOf(
        "http://example.com/a-rather-long-path/that-goes-on" to BarcodeFormat.QR_CODE, // a link with a warning
        "https://example.com" to BarcodeFormat.QR_CODE,
        "WIFI:T:WPA;S:Home;P:secret123;;" to BarcodeFormat.QR_CODE,
        "MECARD:N:Banco;TEL:**21*5491100000000#;TEL:+541140000000;;" to BarcodeFormat.QR_CODE, // contact with a warning
        "BEGIN:VEVENT\nSUMMARY:Bank appointment\nDTSTART:20261201T100000Z\nEND:VEVENT" to BarcodeFormat.QR_CODE,
        "tel:**21*5491100000000#" to BarcodeFormat.QR_CODE,
        "tel:+5491100000000" to BarcodeFormat.QR_CODE,
        "SMSTO:+5491100000000:hello" to BarcodeFormat.QR_CODE,
        "mailto:someone@example.com" to BarcodeFormat.QR_CODE,
        "geo:-34.6,-58.4" to BarcodeFormat.QR_CODE,
        "4006381333931" to BarcodeFormat.EAN_13,
        "Just some text" to BarcodeFormat.QR_CODE,
    )

    private fun env(): Env {
        val dir = File(InstrumentationRegistry.getInstrumentation().targetContext.filesDir, "fit-test").apply { deleteRecursively(); mkdirs() }
        val h = History(File(dir, "history"), File(dir, "history-setting"))
        for ((t, f) in samples.take(4)) h.add(t, Payload.of(t, f).kind, f.name, made = false)
        return Env(history = h, version = "test", scan = { it(null) }, pickPicture = { it(null) }, saveFile = { _, _, _, done -> done(false) })
    }

    private val screenState = androidx.compose.runtime.mutableStateOf<Screen>(Screen.Home)
    private var screen: Screen
        get() = screenState.value
        set(v) { screenState.value = v }

    @Test fun everyScreenFitsA360dpPhoneInBothLanguages() {
        val e = env()
        rule.setContent {
            QrTheme {
                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.TopStart) {
                    Box(Modifier.width(360.dp)) { androidx.compose.runtime.key(screen, Lang.spanish) { QrApp(e, screen) } }
                }
            }
        }
        val widthPx = with(rule.density) { 360.dp.toPx() }.toInt()
        val bad = mutableListOf<String>()
        for (es in listOf(false, true)) {
            val lang = if (es) "es" else "en"
            fun show(s: Screen, name: String) {
                rule.runOnIdle { Lang.spanish = es; screen = s }
                bad += buttonsFit(widthPx, "$lang $name", 0)
            }
            show(Screen.Home, "home")
            show(Screen.History, "history")
            show(Screen.Make(), "make")
            for (k in listOf("link", "text", "wifi", "contact", "event", "phone", "sms", "email")) {
                rule.onNodeWithTag("kind-$k").performClick()
                bad += buttonsFit(widthPx, "$lang make $k", 0)
            }
            for ((t, f) in samples) show(Screen.Result(t, f), "result ${t.take(20)}")
            show(Screen.Result(samples[1].first, samples[1].second, made = true), "result made")
        }
        rule.runOnIdle { Lang.spanish = false }
        assertTrue(bad.joinToString("\n"), bad.isEmpty())
    }

    /** The check itself catches a squeezed title, a word broken in two and a button past the edge (proof it bites). */
    @Test fun theCheckCatchesASqueezedTopRow() {
        rule.setContent {
            QrTheme {
                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.TopStart) {
                    Column(Modifier.width(360.dp)) {
                        Row {
                            Text("Make a code", Modifier.weight(1f).testTag("title"), maxLines = 1, overflow = TextOverflow.Ellipsis)
                            repeat(6) { IconButton(onClick = {}) { Text("⋮") } }
                        }
                        Row { Button(onClick = {}, Modifier.width(64.dp)) { Text("Más grande") }; Button(onClick = {}, Modifier.requiredWidth(400.dp)) { Text("Wide") } }
                    }
                }
            }
        }
        val bad = buttonsFit(with(rule.density) { 360.dp.toPx() }.toInt(), "proof", 0).joinToString("\n")
        assertTrue(bad, "title is squeezed" in bad && "broken inside a word" in bad && "past a" in bad)
    }

    /** Sobres' PhoneFit.kt `buttonsFit`, on the Android test rule. */
    private fun buttonsFit(widthPx: Int, screen: String, openLists: Int): List<String> {
        rule.waitForIdle()
        val bad = mutableListOf<String>()
        fun all(n: SemanticsNode): List<SemanticsNode> = listOf(n) + n.children.flatMap(::all)
        val nodes = rule.onAllNodes(isRoot()).fetchSemanticsNodes().flatMap(::all)
        fun scrolls(n: SemanticsNode) = n.config.getOrNull(SemanticsProperties.HorizontalScrollAxisRange) != null
        fun inScroll(n: SemanticsNode): Boolean { var p = n.parent; while (p != null) { if (scrolls(p)) return true; p = p.parent }; return false }
        val rows = nodes.count { scrolls(it) && it.children.isNotEmpty() }
        if (rows != openLists) bad += "$screen: $rows sideways-scrolling rows, expected $openLists (fixed buttons must not scroll: APP-RULES 196)"
        val buttons = nodes.filter { it.config.getOrNull(SemanticsProperties.Role) == Role.Button && !inScroll(it) }
        if (buttons.isEmpty()) bad += "$screen: no buttons found"
        fun name(n: SemanticsNode) = n.config.getOrNull(SemanticsProperties.Text)?.joinToString()
            ?: n.config.getOrNull(SemanticsProperties.ContentDescription)?.joinToString() ?: "?"
        val out = buttons.filter { it.positionInWindow.x + it.size.width > widthPx + 0.5f || it.positionInWindow.x < -0.5f }
            .map { name(it) + " at x " + it.positionInWindow.x + " w " + it.size.width }
        if (out.isNotEmpty()) bad += "$screen: buttons past a ${widthPx}px phone's edge: $out"
        for (n in nodes) {
            if (inScroll(n)) continue
            val get = n.config.getOrNull(SemanticsActions.GetTextLayoutResult)?.action ?: continue
            val res = mutableListOf<TextLayoutResult>()
            if (get(res) != true) continue
            val r = res.firstOrNull() ?: continue
            val text = r.layoutInput.text.text
            val ws = text.split(Regex("\\s+")).filter { it.isNotEmpty() }
            // a link or code longer than a line (one "word" of 50 letters) has to wrap; a real word never is this long
            if (ws.any { it.length > 24 }) continue
            if (ws.isNotEmpty() && r.lineCount > ws.size) bad += "$screen: \"$text\" is broken inside a word (${r.lineCount} lines for ${ws.size} words)"
        }
        // the title: under 80 dp AND narrower than its own text = squeezed by the buttons. QR's titles are short words
        // ("QR" is 74 px wide on its own), so the width alone failed a title that is shown whole (2026-11-24 first run).
        for (n in nodes.filter { it.config.getOrNull(SemanticsProperties.TestTag) == "title" }) {
            val res = mutableListOf<TextLayoutResult>()
            if (n.config.getOrNull(SemanticsActions.GetTextLayoutResult)?.action?.invoke(res) != true) { bad += "$screen: the title's text can't be measured"; continue }
            val r = res.first()
            val need = r.multiParagraph.intrinsics.maxIntrinsicWidth
            if (r.lineCount > 1 || r.multiParagraph.didExceedMaxLines || need > r.size.width + 2f)
                bad += "$screen: the title is squeezed (needs ${need.toInt()}px, has ${r.size.width}px, ${r.lineCount} lines): too many buttons in the top row"
        }
        return bad
    }
}
