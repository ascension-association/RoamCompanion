package org.ascensionassociation.roamcompanion

import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.os.Bundle
import android.text.InputType
import android.view.WindowManager
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import com.google.zxing.integration.android.IntentIntegrator
import java.io.IOException
import kotlin.concurrent.thread

/** The trial's one screen: what is locked, and buttons to change it. */
class MainActivity : Activity() {
    private val lock by lazy { Lock(this) }
    private lateinit var status: TextView
    private lateinit var link: TextView

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setTitle(R.string.app_name) // the label is the short one, for the icon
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
        link = TextView(this)
        column.addView(link)
        button("Link to FLTR") { withCode { scan() } }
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
        if (savedInstanceState == null) opened(intent)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        opened(intent)
    }

    override fun onResume() {
        super.onResume()
        Sync.of(this).kick()
        show(emptyList())
        showLinkSoon()
    }

    override fun onPause() {
        link.removeCallbacks(tick)
        super.onPause()
    }

    /** The link's part changes by itself while the app is open. */
    private fun showLinkSoon() {
        link.removeCallbacks(tick)
        link.postDelayed(tick, 1_000)
    }

    private val tick: Runnable = Runnable {
        showLink()
        showLinkSoon()
    }

    private fun showLink() {
        link.text = Sync.of(this).status()
    }

    /** Opened with a link code, by a camera app that read one. */
    private fun opened(intent: Intent) {
        // Reopened from the recent apps: that code was dealt with then.
        if (intent.flags and Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY != 0) return
        val code = intent.takeIf { it.action == Intent.ACTION_VIEW }?.dataString ?: return
        withCode { offer(code) }
    }

    private fun scan() {
        IntentIntegrator(this)
            .setDesiredBarcodeFormats(IntentIntegrator.QR_CODE)
            .setPrompt("Scan the code in the FLTR app, on the person’s page")
            .setBeepEnabled(false)
            .setOrientationLocked(false)
            .initiateScan()
    }

    @Deprecated("The replacement needs AndroidX's activities")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        IntentIntegrator.parseActivityResult(requestCode, resultCode, data)?.contents?.let(::offer)
    }

    private fun offer(scanned: String) {
        val code = try {
            LinkCode.parse(scanned)
        } catch (e: Refused) {
            return say(e.message.orEmpty())
        }
        AlertDialog.Builder(this)
            .setTitle("Link this phone?")
            .setMessage("It follows the rules a parent sets on the FLTR appliance at ${code.host}. Only continue with a code from your own family’s FLTR app.")
            .setPositiveButton("Link") { _, _ -> linkTo(code) }
            .setNegativeButton("Cancel", null)
            .show()
    }

    /** The code to link with once Android's question about the home network is answered. */
    private var waiting: LinkCode? = null

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        val code = waiting ?: return
        waiting = null
        if (lock.mayUseHomeNetwork) {
            linkTo(code)
        } else {
            say("Roam Companion needs Android’s Nearby devices permission to reach your FLTR appliance. Allow it in the phone’s Settings, under Apps, Roam Companion, Permissions.")
        }
    }

    private fun linkTo(code: LinkCode) {
        // A device owner grants it to itself, in Sync.link.
        if (!lock.isOwner && !lock.mayUseHomeNetwork) {
            waiting = code
            return requestPermissions(arrayOf(Lock.HOME_NETWORK), 0)
        }
        link.text = "Linking…"
        thread {
            val said = try {
                "This phone is linked for ${Sync.of(this).link(code).person}."
            } catch (e: Refused) {
                e.message.orEmpty()
            } catch (e: AnswerException) {
                if (e.code == 401) "That code has been used or has expired. Make a new one in the FLTR app." else e.message.orEmpty()
            } catch (_: IOException) {
                "Can’t reach your FLTR appliance. Is this phone on the home Wi-Fi?"
            }
            runOnUiThread {
                if (isDestroyed) return@runOnUiThread
                showLink()
                say(said)
            }
        }
    }

    /** Shows the recovery code before anything locks, so the phone is never locked without it. */
    private fun lockPhone() {
        // Without this, it would show a code that opens nothing.
        if (!lock.isOwner) return say(getString(R.string.cannot_lock))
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
        lock.waitMessage()?.let { return say(it) }
        val typed = EditText(this).apply {
            hint = "Recovery code"
            inputType = InputType.TYPE_CLASS_NUMBER
        }
        secure(
            AlertDialog.Builder(this)
                .setTitle("Enter the recovery code")
                .setView(typed)
                .setPositiveButton("Continue") { _, _ ->
                    lock.refusal(typed.text.toString())?.let(::say) ?: then()
                }
                .setNegativeButton("Cancel", null),
        )
    }

    private fun say(message: String) {
        AlertDialog.Builder(this).setMessage(message).setPositiveButton("OK", null).show()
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
            .setMessage("Roam Companion removes every restriction and stops managing this phone. To lock it again later, Roam Companion has to be set up on it again; linking it isn’t enough.")
            .setPositiveButton("Release") { _, _ ->
                val failed = lock.release()
                if (failed.isEmpty()) Sync.of(this).releasedHere()
                show(failed)
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun show(failed: List<String>) {
        showLink()
        status.text = (failed.map { "Failed: $it" } + lock.status()).joinToString("\n")
    }
}
