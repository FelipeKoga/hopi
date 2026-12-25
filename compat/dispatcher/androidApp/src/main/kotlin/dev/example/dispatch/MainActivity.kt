package dev.example.dispatch

import android.app.Activity
import android.os.Bundle
import android.widget.TextView
import dev.example.flow.Checkout

class MainActivity : Activity() {
    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        setContentView(TextView(this).apply {
            text = "Checkout · Android\n" + Checkout().exercise()
            textSize = 22f
            gravity = android.view.Gravity.CENTER
        })
    }
}
