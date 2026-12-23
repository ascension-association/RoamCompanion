package org.ascensionassociation.roamcompanion

import android.app.Activity
import android.app.AlertDialog
import android.os.Bundle
import android.text.InputType
import android.view.WindowManager
import android.widget.Button
import android.widget.EditText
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
        fun button(label: String, run: () -> Unit) = column.addView(
            Button(this).apply {
                text = label
                setOnClickListener { run() }
            },
        )
        column.addView(TextView(this).apply { text = "Trial build. Not for a phone anyone depends on." })
        button("Lock this phone") { lockPhone() }
        button("Unlock") { withCode { show(lock.unlock()) } }
        button("Stop all internet") { blocking(true) }
        button("Allow internet") { withCode { blocking(false) } }
        button("Release this phone") { withCode { confirmRelease() } }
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

    /** Shows the recovery code before anything locks, so the phone is never locked without it. */
    private fun lockPhone() {
        if (lock.isLocked) return show(lock.lock(""))
        val code = RecoveryCode.make()
        secure(
            AlertDialog.Builder(this)
                .setTitle("Write down this code")
                .setMessage("$code\n\nIt unlocks this phone, even with no connection. It won't be shown again.")
                .setPositiveButton("I saved it, lock") { _, _ -> show(lock.lock(code)) }
                .setNegativeButton("Cancel", null)
                .setCancelable(false),
        )
    }

    /** Runs [then] at once on a phone that isn't locked, else after the recovery code. */
    private fun withCode(then: () -> Unit) {
        if (!lock.isLocked) return then()
        val typed = EditText(this).apply {
            hint = "Recovery code"
            // Visible as it's typed, but not learned by the keyboard.
            inputType = InputType.TYPE_CLASS_TEXT or
                InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD or
                InputType.TYPE_TEXT_FLAG_CAP_CHARACTERS
        }
        secure(
            AlertDialog.Builder(this)
                .setTitle("Enter the recovery code")
                .setView(typed)
                .setPositiveButton("Continue") { _, _ ->
                    if (lock.allows(typed.text.toString())) then() else show(listOf("that isn't the recovery code"))
                }
                .setNegativeButton("Cancel", null),
        )
    }

    /** Shows a dialog that can't be captured in a screenshot or recording. */
    private fun secure(dialog: AlertDialog.Builder) {
        dialog.create().apply { window?.addFlags(WindowManager.LayoutParams.FLAG_SECURE) }.show()
    }

    private fun blocking(on: Boolean) {
        FilterVpnService.setBlocking(this, on)
        show(emptyList())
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
