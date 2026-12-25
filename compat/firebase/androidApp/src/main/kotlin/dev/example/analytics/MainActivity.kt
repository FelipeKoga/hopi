package dev.example.analytics

import android.app.Activity
import android.os.Bundle
import android.widget.TextView
import com.google.firebase.analytics.FirebaseAnalytics

class MainActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val analytics = FirebaseAnalytics.getInstance(this)
        val item = Bundle().apply { putString("item_id", "item_1") }
        val params = Bundle().apply {
            putString("currency", "BRL")
            putLong("value", 42)
            putString("token", "synthetic_secret")
            putParcelableArray("items", arrayOf(item))
        }
        analytics.logEvent("checkout_started", params)
        analytics.logEvent("checkout_finished", null)
        check(params.getString("token") == "synthetic_secret")
        setContentView(TextView(this).apply { text = "Two calls to Firebase Analytics" })
    }
}
