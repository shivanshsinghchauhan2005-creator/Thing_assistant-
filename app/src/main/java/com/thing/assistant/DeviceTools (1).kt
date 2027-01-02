package com.thing.assistant

import android.Manifest
import android.app.SearchManager
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.provider.AlarmClock
import android.provider.ContactsContract
import android.provider.MediaStore
import android.provider.Settings
import android.telephony.SmsManager
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import org.json.JSONObject
import kotlin.coroutines.resume

/** Everything Thing can actually do on the phone. Risky actions ask the user first. */
class DeviceTools(private val activity: AppCompatActivity) {

    // Used when a contact number has no country code (10 digits)
    private val defaultCountryCode = "91"

    suspend fun execute(name: String, input: JSONObject): String = try {
        when (name) {
            "find_contact" -> findContactTool(input.getString("name"))
            "open_app" -> openApp(input.getString("app_name"))
            "make_call" -> makeCall(input)
            "send_sms" -> sendSms(input)
            "send_whatsapp" -> sendWhatsApp(input)
            "set_alarm" -> setAlarm(input)
            "set_timer" -> setTimer(input)
            "navigate" -> navigate(input.getString("destination"))
            "play_music" -> playMusic(input.getString("query"))
            "open_settings" -> openSettings(input.getString("setting"))
            "save_note" -> saveNote(input.getString("text"))
            "set_busy_mode" -> setBusyMode(input)
            "block_number" -> blockNumber(input)
            else -> "Error: unknown tool $name"
        }
    } catch (e: Exception) {
        "Error: ${e.message ?: e.javaClass.simpleName}"
    }

    // ---------- helpers ----------

    private suspend fun <T> ui(block: () -> T): T = withContext(Dispatchers.Main) { block() }

    private suspend fun confirm(message: String): Boolean = withContext(Dispatchers.Main) {
        suspendCancellableCoroutine<Boolean> { cont ->
            AlertDialog.Builder(activity)
                .setTitle("Thing wants to")
                .setMessage(message)
                .setPositiveButton("Allow") { _, _ -> if (cont.isActive) cont.resume(true) }
                .setNegativeButton("Deny") { _, _ -> if (cont.isActive) cont.resume(false) }
                .setOnCancelListener { if (cont.isActive) cont.resume(false) }
                .show()
        }
    }

    private fun granted(p: String) =
        ContextCompat.checkSelfPermission(activity, p) == PackageManager.PERMISSION_GRANTED

    private fun lookup(query: String): List<Pair<String, String>> {
        if (!granted(Manifest.permission.READ_CONTACTS)) return emptyList()
        val out = mutableListOf<Pair<String, String>>()
        activity.contentResolver.query(
            ContactsContract.CommonDataKinds.Phone.CONTENT_URI,
            arrayOf(
                ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME,
                ContactsContract.CommonDataKinds.Phone.NUMBER
            ),
            "${ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME} LIKE ?",
            arrayOf("%$query%"), null
        )?.use { c ->
            while (c.moveToNext()) out.add(c.getString(0) to c.getString(1))
        }
        return out.distinctBy { it.second.filter(Char::isDigit).takeLast(10) }
    }

    /** Returns (label, number) or an error string. */
    private fun resolve(input: JSONObject): Pair<Pair<String, String>?, String?> {
        val number = input.optString("number", "")
        if (number.isNotBlank()) return (number to number) to null
        val name = input.optString("contact_name", "")
        if (name.isBlank()) return null to "Error: need a contact_name or a number."
        val matches = lookup(name)
        return when {
            !granted(Manifest.permission.READ_CONTACTS) -> null to "Error: contacts permission not granted."
            matches.isEmpty() -> null to "No contact found matching '$name'."
            matches.size > 1 -> null to "Several contacts match '$name': " +
                matches.joinToString("; ") { "${it.first} (${it.second})" } + ". Ask the user which one."
            else -> matches[0] to null
        }
    }

    private fun waNumber(raw: String): String {
        val d = raw.filter(Char::isDigit)
        return if (d.length == 10) defaultCountryCode + d else d
    }

    private fun launch(intent: Intent) {
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        activity.startActivity(intent)
    }

    // ---------- tools ----------

    private fun findContactTool(name: String): String {
        if (!granted(Manifest.permission.READ_CONTACTS)) return "Error: contacts permission not granted."
        val m = lookup(name)
        return if (m.isEmpty()) "No contacts found for '$name'."
        else m.joinToString("; ") { "${it.first}: ${it.second}" }
    }

    private suspend fun openApp(appName: String): String = ui {
        val pm = activity.packageManager
        val main = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        val match = pm.queryIntentActivities(main, 0)
            .map { it to it.loadLabel(pm).toString() }
            .filter { it.second.contains(appName, ignoreCase = true) }
            .minByOrNull { it.second.length }
        if (match == null) "App '$appName' is not installed."
        else {
            val i = pm.getLaunchIntentForPackage(match.first.activityInfo.packageName)
            if (i == null) "Could not open ${match.second}."
            else { launch(i); "Opened ${match.second}." }
        }
    }

    private suspend fun makeCall(input: JSONObject): String {
        val (target, err) = resolve(input)
        if (target == null) return err!!
        if (!confirm("Call ${target.first} (${target.second})?")) return "User denied the call."
        return ui {
            if (granted(Manifest.permission.CALL_PHONE)) {
                launch(Intent(Intent.ACTION_CALL, Uri.parse("tel:" + Uri.encode(target.second))))
                "Calling ${target.first}."
            } else {
                launch(Intent(Intent.ACTION_DIAL, Uri.parse("tel:" + Uri.encode(target.second))))
                "Call permission missing, opened the dialer for ${target.first} instead."
            }
        }
    }

    private suspend fun sendSms(input: JSONObject): String {
        val msg = input.getString("message")
        val (target, err) = resolve(input)
        if (target == null) return err!!
        if (!granted(Manifest.permission.SEND_SMS)) return "Error: SMS permission not granted."
        if (!confirm("Send SMS to ${target.first} (${target.second}):\n\n$msg")) return "User denied the SMS."
        val sms = activity.getSystemService(SmsManager::class.java)
        sms.sendMultipartTextMessage(target.second, null, sms.divideMessage(msg), null, null)
        return "SMS sent to ${target.first}."
    }

    private suspend fun sendWhatsApp(input: JSONObject): String {
        val msg = input.getString("message")
        val (target, err) = resolve(input)
        if (target == null) return err!!
        if (!confirm("Send WhatsApp to ${target.first}:\n\n$msg")) return "User denied the WhatsApp message."
        val uri = Uri.parse("https://wa.me/${waNumber(target.second)}?text=${Uri.encode(msg)}")
        return ui {
            launch(Intent(Intent.ACTION_VIEW, uri))
            "WhatsApp opened for ${target.first} with the message ready. The user taps Send in WhatsApp."
        }
    }

    private suspend fun setAlarm(input: JSONObject): String = ui {
        val h = input.getInt("hour"); val m = input.getInt("minute")
        launch(Intent(AlarmClock.ACTION_SET_ALARM).apply {
            putExtra(AlarmClock.EXTRA_HOUR, h)
            putExtra(AlarmClock.EXTRA_MINUTES, m)
            putExtra(AlarmClock.EXTRA_MESSAGE, input.optString("label", "Thing alarm"))
            putExtra(AlarmClock.EXTRA_SKIP_UI, true)
        })
        "Alarm set for %02d:%02d.".format(h, m)
    }

    private suspend fun setTimer(input: JSONObject): String = ui {
        val s = input.getInt("seconds")
        launch(Intent(AlarmClock.ACTION_SET_TIMER).apply {
            putExtra(AlarmClock.EXTRA_LENGTH, s)
            putExtra(AlarmClock.EXTRA_MESSAGE, input.optString("label", "Thing timer"))
            putExtra(AlarmClock.EXTRA_SKIP_UI, true)
        })
        "Timer started for $s seconds."
    }

    private suspend fun navigate(dest: String): String = ui {
        launch(Intent(Intent.ACTION_VIEW, Uri.parse("google.navigation:q=" + Uri.encode(dest))))
        "Navigation started to $dest."
    }

    private suspend fun playMusic(query: String): String = ui {
        launch(Intent(MediaStore.INTENT_ACTION_MEDIA_PLAY_FROM_SEARCH).apply {
            putExtra(MediaStore.EXTRA_MEDIA_FOCUS, "vnd.android.cursor.item/*")
            putExtra(SearchManager.QUERY, query)
        })
        "Asked the music app to play '$query'."
    }

    private suspend fun openSettings(setting: String): String = ui {
        val action = when (setting.lowercase()) {
            "wifi" -> Settings.ACTION_WIFI_SETTINGS
            "bluetooth" -> Settings.ACTION_BLUETOOTH_SETTINGS
            "dnd" -> "android.settings.ZEN_MODE_SETTINGS"
            "airplane" -> Settings.ACTION_AIRPLANE_MODE_SETTINGS
            "display" -> Settings.ACTION_DISPLAY_SETTINGS
            "sound" -> Settings.ACTION_SOUND_SETTINGS
            "battery" -> Intent.ACTION_POWER_USAGE_SUMMARY
            "location" -> Settings.ACTION_LOCATION_SOURCE_SETTINGS
            else -> null
        }
        if (action == null) "Unknown setting '$setting'."
        else { launch(Intent(action)); "Opened $setting settings. Android needs the user to flip the toggle themselves." }
    }

    private suspend fun blockNumber(input: JSONObject): String = ui {
        val n = input.getString("number")
        if (!BusyMode.addBlocked(activity, n)) "That doesn't look like a valid number."
        else if (BusyMode.activate(activity) == "needs_role")
            "Number saved to the block list, but call-screening access is needed once. Ask the user to tap Busy mode, then Save."
        else "Blocked $n. Calls from it will be declined silently."
    }

    private suspend fun setBusyMode(input: JSONObject): String = ui {
        val on = input.getBoolean("enabled")
        BusyMode.setEnabled(activity, on)
        if (input.has("mode")) {
            BusyMode.setMode(
                activity,
                if (input.getString("mode") == "answer") BusyMode.MODE_ANSWER_SPEAK else BusyMode.MODE_REJECT_SMS
            )
        }
        if (BusyMode.activate(activity) == "needs_role")
            "Busy mode saved, but call-screening access is needed once. Ask the user to tap Busy mode, then Save, to grant it."
        else if (on) "Busy mode is ON (${BusyMode.mode(activity)})."
        else "Busy mode is OFF."
    }

    private suspend fun saveNote(text: String): String = ui {
        val send = Intent(Intent.ACTION_SEND).apply {
            type = "text/plain"
            putExtra(Intent.EXTRA_TEXT, text)
        }
        launch(Intent.createChooser(send, "Save note to"))
        "Opened the share sheet so the user can pick a notes app."
    }
}
