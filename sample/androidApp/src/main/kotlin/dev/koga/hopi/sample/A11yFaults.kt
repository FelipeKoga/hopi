package dev.koga.hopi.sample

import android.graphics.Color
import android.graphics.Rect
import android.view.Gravity
import android.view.TouchDelegate
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.Button
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageButton
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color as ComposeColor
import androidx.compose.ui.unit.dp
import kotlin.math.roundToInt

/** More rows than the audit reads in one walk (2,000 nodes). */
private const val LARGE_ROWS = 2_500

/**
 * `--es a11y native|compose|large` replaces the sample's screen with one for `hopi a11y`
 * (docs/design/accessibility-audit.md, "Verification"): `native` and `compose` hold one fault per
 * check next to controls that must not be flagged, `large` holds more nodes than a walk reads.
 */
internal fun ComponentActivity.showA11yFaults(screen: String) {
    when (screen) {
        "compose" -> setContent { ComposeFaults() }
        "large" -> setContentView(largeScreen())
        else -> setContentView(nativeFaults())
    }
}

private fun ComponentActivity.dp(value: Int): Int = (value * resources.displayMetrics.density).roundToInt()

private fun ComponentActivity.column() = LinearLayout(this).apply {
    orientation = LinearLayout.VERTICAL
    setPadding(dp(16), dp(64), dp(16), dp(16))
    setBackgroundColor(Color.WHITE)
}

private fun ComponentActivity.caption(value: String) = TextView(this).apply {
    text = value
    setTextColor(Color.BLACK)
}

private fun LinearLayout.add(view: View, width: Int = WRAP_CONTENT, height: Int = WRAP_CONTENT) {
    addView(view, LinearLayout.LayoutParams(width, height))
}

private fun ComponentActivity.nativeFaults(): View = column().also { root ->
    // Fault: an image button with no label.
    root.add(
        ImageButton(this).apply { setImageResource(android.R.drawable.ic_menu_send); setOnClickListener {} },
        dp(56), dp(56),
    )
    // Not a fault: the same with a description.
    root.add(
        ImageButton(this).apply {
            setImageResource(android.R.drawable.ic_menu_delete)
            contentDescription = "Delete"
            setOnClickListener {}
        },
        dp(56), dp(56),
    )
    // Fault: a 24 dp target.
    root.add(caption("?").apply { gravity = Gravity.CENTER; setOnClickListener {} }, dp(24), dp(24))
    // Not a fault: 24 dp, with a TouchDelegate that makes the whole row its target.
    val small = caption("i").apply { gravity = Gravity.CENTER; setOnClickListener {} }
    val row = FrameLayout(this).apply { addView(small, FrameLayout.LayoutParams(dp(24), dp(24), Gravity.CENTER)) }
    root.add(row, MATCH_PARENT, dp(64))
    row.addOnLayoutChangeListener { view, left, top, right, bottom, _, _, _, _ ->
        view.touchDelegate = TouchDelegate(Rect(0, 0, right - left, bottom - top), small)
    }
    // Fault: an input with no label.
    root.add(EditText(this).apply { setTextColor(Color.BLACK) }, MATCH_PARENT, dp(56))
    // Not faults: an input with a hint, and one labelled by a TextView.
    root.add(EditText(this).apply { hint = "Search"; setTextColor(Color.BLACK) }, MATCH_PARENT, dp(56))
    val nameLabel = caption("Name").apply { id = View.generateViewId() }
    val name = EditText(this).apply { id = View.generateViewId(); setTextColor(Color.BLACK) }
    nameLabel.labelFor = name.id
    root.add(nameLabel)
    root.add(name, MATCH_PARENT, dp(56))
    // Fault: focus order. A screen reader is told to read the lower button before the upper one.
    val upper = Button(this).apply { id = View.generateViewId(); text = "Upper" }
    val lower = Button(this).apply { text = "Lower"; accessibilityTraversalBefore = upper.id }
    root.add(upper, height = dp(56))
    root.add(lower, height = dp(56))
}

private fun ComponentActivity.largeScreen(): View = ScrollView(this).apply {
    addView(
        column().also { column ->
            repeat(LARGE_ROWS) { column.add(caption("Row $it")) }
        },
    )
}

/** The same faults in Compose. Compose widens a small clickable's accessibility bounds to 48 dp. */
@androidx.compose.runtime.Composable
private fun ComposeFaults() {
    Column(
        Modifier.fillMaxSize().background(ComposeColor.White).safeDrawingPadding().padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        // Fault: something to tap with no label.
        Box(Modifier.size(56.dp).background(ComposeColor.Gray).clickable {})
        // A 24 dp target.
        Box(Modifier.size(24.dp).background(ComposeColor.LightGray).clickable {}, contentAlignment = Alignment.Center) {
            BasicText("?")
        }
        // Fault: an input with no label.
        var value by remember { mutableStateOf("") }
        BasicTextField(value, { value = it }, Modifier.fillMaxWidth().height(56.dp).border(1.dp, ComposeColor.Gray))
        // Focus order: the first child is drawn below the second.
        Box(Modifier.fillMaxWidth().height(120.dp)) {
            Box(Modifier.offset(y = 64.dp).size(160.dp, 56.dp).background(ComposeColor.LightGray).clickable {}) {
                BasicText("Second on screen")
            }
            Box(Modifier.size(160.dp, 56.dp).background(ComposeColor.LightGray).clickable {}) {
                BasicText("First on screen")
            }
        }
    }
}
