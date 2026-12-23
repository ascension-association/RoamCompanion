package org.ascensionassociation.roamcompanion

import android.app.Activity
import android.app.AlertDialog
import android.os.Bundle
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView

/** The trial's one screen: what is locked, and buttons to change it. */
class MainActivity : Activity() {
    private val lock by lazy { Lock(this) }
    private lateinit var status: TextView

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val pad = (16 * resources.displayMetrics.density).toInt()
        val column = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(pad, pad, pad, pad)
        }
        fun button(label: String, run: () -> List<String>) = column.addView(
            Button(this).apply {
                text = label
                setOnClickListener { show(run()) }
            },
        )
        column.addView(TextView(this).apply { text = "Trial build. Not for a phone anyone depends on." })
        button("Lock this phone") { lock.lock() }
        button("Unlock") { lock.unlock() }
        button("Stop all internet") { blocking(true) }
        button("Allow internet") { blocking(false) }
        column.addView(
            Button(this).apply {
                text = "Release this phone"
                setOnClickListener { confirmRelease() }
            },
        )
        status = TextView(this).apply { setTextIsSelectable(true) }
        column.addView(status)
        setContentView(ScrollView(this).apply {
            fitsSystemWindows = true
            addView(column)
        })
    }

    override fun onResume() {
        super.onResume()
        show(emptyList())
    }

    private fun blocking(on: Boolean): List<String> {
        BlockVpnService.setBlocking(this, on)
        return emptyList()
    }

    private fun confirmRelease() {
        AlertDialog.Builder(this)
            .setTitle("Release this phone?")
            .setMessage("RoamCompanion removes every restriction and stops managing this phone.")
            .setPositiveButton("Release") { _, _ -> show(lock.release()) }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun show(failed: List<String>) {
        status.text = (failed.map { "Failed: $it" } + lock.status()).joinToString("\n")
    }
}
