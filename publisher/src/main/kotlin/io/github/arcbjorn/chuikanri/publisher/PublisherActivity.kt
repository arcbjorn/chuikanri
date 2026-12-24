package io.github.arcbjorn.chuikanri.publisher

import android.Manifest
import android.app.Activity
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView

class PublisherActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val list = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        fun button(text: String, action: () -> Unit) = list.addView(Button(this).apply { this.text = text; setOnClickListener { action() } })
        list.addView(TextView(this).apply { setText(R.string.note) })
        button(getString(R.string.allow)) { requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 1) }
        Scenario.entries.forEach { s -> button(s.title) { Publisher.post(this, s) } }
        button(getString(R.string.clear)) { Publisher.clear(this) }
        setContentView(ScrollView(this).apply { addView(list, ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT); inset(this) })
    }
}

/** Where a tapped notification leads, so a test can check that the right one opened. */
class MessageActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(TextView(this).apply { text = getString(R.string.opened, intent.getStringExtra(TITLE)); inset(this) })
    }

    companion object {
        const val TITLE = "title"
    }
}

class ScenarioReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        when (val name = intent.getStringExtra("scenario")) {
            null -> Unit
            "CLEAR" -> Publisher.clear(context)
            else -> Scenario.entries.firstOrNull { it.name == name }?.let { Publisher.post(context, it) }
        }
    }
}

private fun inset(view: View) = view.setOnApplyWindowInsetsListener { v, insets ->
    val bars = insets.getInsets(android.view.WindowInsets.Type.systemBars())
    v.setPadding(bars.left + 32, bars.top + 32, bars.right + 32, bars.bottom + 32)
    insets
}
