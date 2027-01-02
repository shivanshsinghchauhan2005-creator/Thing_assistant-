package com.thing.assistant

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.role.RoleManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.provider.ContactsContract
import android.telephony.SmsManager

/** Settings + shared logic for "I'm busy, Thing handles my calls". */
object BusyMode {
    const val MODE_REJECT_SMS = "reject_sms"
    const val MODE_ANSWER_SPEAK = "answer_speak"
    const val CHANNEL = "thing_calls"
    private const val COOLDOWN_MS = 30 * 60 * 1000L // one auto-reply per number per 30 min

    private fun p(c: Context) = c.getSharedPreferences("thing", Context.MODE_PRIVATE)

    fun enabled(c: Context) = p(c).getBoolean("busy", false)
    fun mode(c: Context): String = p(c).getString("busy_mode", MODE_REJECT_SMS) ?: MODE_REJECT_SMS
    fun rawName(c: Context): String = p(c).getString("user_name", "") ?: ""
    private fun name(c: Context) = rawName(c).ifBlank { "the owner" }

    fun setEnabled(c: Context, on: Boolean) = p(c).edit().putBoolean("busy", on).apply()
    fun setMode(c: Context, mode: String) = p(c).edit().putString("busy_mode", mode).apply()
    fun save(c: Context, on: Boolean, mode: String, userName: String) =
        p(c).edit().putBoolean("busy", on).putString("busy_mode", mode)
            .putString("user_name", userName).apply()

    fun smsText(c: Context): String {
        val n = name(c)
        return "Hi, I'm Thing, AI assistant of $n. Right now $n is busy at work and will call you back later. " +
            "If it's important, please reply here with what it's about, or leave a message on WhatsApp.\n\n" +
            "Namaste, main Thing hoon, $n ka AI assistant. Abhi $n kaam mein busy hain, baad mein call karenge. " +
            "Zaroori ho to yahin apna kaam bata dijiye ya WhatsApp pe message chhod dijiye."
    }

    fun spokenText(c: Context): String {
        val n = name(c)
        return "Hi, I'm Thing, AI assistant of $n. Right now $n is busy at work and will call you back later. " +
            "If it's important, please leave your message on WhatsApp. Thank you. ... " +
            "Namaste, main Thing hoon, $n ka AI assistant. Abhi $n kaam mein busy hain, baad mein call karenge. " +
            "Zaroori ho to WhatsApp pe message chhod dijiye. Dhanyavaad."
    }

    // ---- setup helpers ----

    fun hasScreeningRole(c: Context): Boolean =
        c.getSystemService(RoleManager::class.java).isRoleHeld(RoleManager.ROLE_CALL_SCREENING)

    fun roleIntent(c: Context): Intent =
        c.getSystemService(RoleManager::class.java).createRequestRoleIntent(RoleManager.ROLE_CALL_SCREENING)

    /** Starts/stops what the current settings need. Returns "needs_role" if the user must grant call screening. */
    fun activate(c: Context): String? {
        val svc = Intent(c, BusyModeService::class.java)
        if (enabled(c) && mode(c) == MODE_ANSWER_SPEAK) c.startForegroundService(svc) else c.stopService(svc)
        val needScreening = spamEnabled(c) || (enabled(c) && mode(c) == MODE_REJECT_SMS)
        return if (needScreening && !hasScreeningRole(c)) "needs_role" else null
    }

    // ---- spam blocking ----

    fun spamEnabled(c: Context) = p(c).getBoolean("spam", true)
    fun prefixesRaw(c: Context): String = p(c).getString("spam_prefixes", "140") ?: "140"
    fun spamCount(c: Context) = p(c).getInt("spam_count", 0)
    fun countSpam(c: Context) = p(c).edit().putInt("spam_count", spamCount(c) + 1).apply()

    fun saveSpam(c: Context, on: Boolean, prefixes: String) =
        p(c).edit().putBoolean("spam", on).putString("spam_prefixes", prefixes).apply()

    fun addBlocked(c: Context, number: String): Boolean {
        val d = number.filter(Char::isDigit).takeLast(10)
        if (d.length < 7) return false
        val set = (p(c).getStringSet("blocklist", emptySet()) ?: emptySet()).toMutableSet()
        set.add(d)
        p(c).edit().putStringSet("blocklist", set).apply()
        return true
    }

    private fun normalize(number: String): String {
        var d = number.filter(Char::isDigit)
        if (d.startsWith("91") && d.length > 10) d = d.removePrefix("91")
        return d.trimStart('0')
    }

    /**
     * Spam if: on the user's blocklist, starts with a spam prefix (default 140 = Indian
     * promotional/telemarketer series), or the network says caller verification failed (spoofed).
     */
    fun isSpam(c: Context, number: String, verificationFailed: Boolean = false): Boolean {
        if (!spamEnabled(c)) return false
        val d = normalize(number)
        if (d.length < 3) return false
        val blocked = p(c).getStringSet("blocklist", emptySet()) ?: emptySet()
        if (blocked.any { d.takeLast(10) == it }) return true
        val prefixes = prefixesRaw(c).split(",").map { it.filter(Char::isDigit) }.filter { it.isNotEmpty() }
        if (prefixes.any { d.startsWith(it) }) return true
        return verificationFailed
    }

    // ---- contacts ----

    /** Returns (contact name or null, isStarred). Starred contacts are VIPs and always get through. */
    private fun lookup(c: Context, number: String): Pair<String?, Boolean> {
        if (c.checkSelfPermission(Manifest.permission.READ_CONTACTS) != PackageManager.PERMISSION_GRANTED)
            return null to false
        val uri = Uri.withAppendedPath(ContactsContract.PhoneLookup.CONTENT_FILTER_URI, Uri.encode(number))
        c.contentResolver.query(
            uri,
            arrayOf(ContactsContract.PhoneLookup.DISPLAY_NAME, ContactsContract.PhoneLookup.STARRED),
            null, null, null
        )?.use {
            if (it.moveToFirst()) return it.getString(0) to (it.getInt(1) == 1)
        }
        return null to false
    }

    fun isVip(c: Context, number: String) = lookup(c, number).second

    // ---- the actual work ----

    /** Auto-reply by SMS (once per cooldown) and tell the user who called. */
    fun handleCaller(c: Context, number: String) {
        val digits = number.filter(Char::isDigit)
        if (digits.length < 7) return // private / unknown number, nothing to text
        val key = "last_$digits"
        val now = System.currentTimeMillis()
        if (now - p(c).getLong(key, 0L) < COOLDOWN_MS) return
        p(c).edit().putLong(key, now).apply()

        var sent = false
        if (c.checkSelfPermission(Manifest.permission.SEND_SMS) == PackageManager.PERMISSION_GRANTED) {
            try {
                val sms = c.getSystemService(SmsManager::class.java)
                sms.sendMultipartTextMessage(number, null, sms.divideMessage(smsText(c)), null, null)
                sent = true
            } catch (_: Exception) {}
        }
        val who = lookup(c, number).first ?: number
        notify(c, "Thing handled a call", "Call from $who. " + if (sent) "Auto-reply sent." else "Could not send the auto-reply.")
    }

    fun ensureChannel(c: Context) {
        c.getSystemService(NotificationManager::class.java)
            .createNotificationChannel(NotificationChannel(CHANNEL, "Thing calls", NotificationManager.IMPORTANCE_DEFAULT))
    }

    fun notify(c: Context, title: String, text: String) {
        ensureChannel(c)
        val n = Notification.Builder(c, CHANNEL)
            .setSmallIcon(android.R.drawable.ic_dialog_info)
            .setContentTitle(title)
            .setContentText(text)
            .setAutoCancel(true)
            .build()
        c.getSystemService(NotificationManager::class.java)
            .notify((System.currentTimeMillis() % 100000).toInt() + 100, n)
    }
}
