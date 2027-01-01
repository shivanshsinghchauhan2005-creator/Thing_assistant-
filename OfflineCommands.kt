package com.thing.assistant

import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale

/**
 * Understands common phone commands with NO AI and NO internet (English, Hindi, Hinglish).
 * Returns null when it doesn't recognise a command, so the caller can fall back to the AI.
 */
class OfflineCommands(private val tools: DeviceTools) {

    private fun re(p: String) = Regex(p, RegexOption.IGNORE_CASE)

    private suspend fun callTool(name: String, build: JSONObject.() -> Unit): String =
        tools.execute(name, JSONObject().apply(build))

    private fun normalize(s: String): String {
        var r = s.trim().trimEnd('.', '!', '?', ' ', '।').replace(Regex("""\s+"""), " ")
        r = r.replace(re("""^(?:hey |ok |okay |hi )?thing[, ]+"""), "")
        var prev = ""
        while (r != prev) {
            prev = r
            r = r.replace(re("""[, ]+(please|plz|pls|yaar|na|ji|bhai|zara|jaldi)$"""), "")
                .replace(re("""^(please|plz|pls|zara|jaldi)[, ]+"""), "")
        }
        return r.trim()
    }

    /** Puts either "number" or "contact_name" depending on what was said. */
    private fun JSONObject.putTarget(raw: String) {
        val n = raw.trim().replace(re("""^(my|meri|mere|apne|apni)\s+"""), "")
        if (n.count { it.isDigit() } >= 7 && n.all { it.isDigit() || it in " +-" }) put("number", n)
        else put("contact_name", n)
    }

    suspend fun tryHandle(input: String): String? {
        val raw = normalize(input)
        if (raw.isEmpty()) return null
        val t = raw.lowercase(Locale.ROOT)

        // ---- small talk, time, date ----
        if (t in setOf("help", "what can you do", "kya kar sakte ho", "tum kya kar sakte ho")) return HELP
        if (re("""^(hi+|hello+|hey+|namaste|namaskar|good (morning|afternoon|evening|night))$""").matches(t))
            return "Hey! Bol do, kya karna hai?"
        if (re("""(what('s| is) the time|what time is it|time kya|kitne baje|current time|abhi time|samay kya)""").containsMatchIn(t))
            return "It's " + SimpleDateFormat("h:mm a", Locale.getDefault()).format(Date()) + "."
        if (re("""(what('s| is) (the )?date|today'?s date|aaj kya date|aaj ki date|what day is it|aaj kaun sa din)""").containsMatchIn(t))
            return "Today is " + SimpleDateFormat("EEEE, d MMMM yyyy", Locale.getDefault()).format(Date()) + "."

        // ---- busy mode ----
        if (re("""(busy mode (off|band|stop|disable)|i(?:'| a)?m free|free hoon|ab free|calls handle (mat|band))""").containsMatchIn(t))
            return callTool("set_busy_mode") { put("enabled", false) }
        if (re("""(busy mode (on|chalu|start|enable)|i(?:'| a)?m busy|busy hoon|meeting (mein|me) hoon|handle my calls|calls handle kar)""").containsMatchIn(t))
            return callTool("set_busy_mode") {
                put("enabled", true)
                if (t.contains("answer")) put("mode", "answer")
                if (t.contains("reject")) put("mode", "reject")
            }

        // ---- block a number ----
        if (re("""\bblock\b""").containsMatchIn(t)) {
            val num = re("""\+?\d[\d\s-]{5,}\d""").find(raw)?.value
            return if (num != null) callTool("block_number") { put("number", num) }
            else "Which number should I block? Say: block 98xxxxxxxx."
        }

        // ---- open app (before messages, so "whatsapp kholo" is not a message) ----
        val openApp = re("""^(?:open|launch|start)\s+(.+)$""").find(raw)?.groupValues?.get(1)
            ?: re("""^(.+?)\s+(?:kholo|khol do|khol de|kholna|open karo|open kar do|chalu karo|chalu kar do|launch karo|खोलो|खोल दो)$""")
                .find(raw)?.groupValues?.get(1)
        if (openApp != null && !openApp.contains(" ko ") && openApp.split(" ").size <= 3 &&
            !settingKeys.any { it.second.containsMatchIn(openApp) }) {
            val name = openApp.replace(re("""^the\s+"""), "").replace(re("""\s+app$"""), "")
            val res = callTool("open_app") { put("app_name", name) }
            return if (res.startsWith("App '")) null else res
        }

        // ---- send a message ----
        val notNames = setOf("open", "kholo", "khol", "launch", "start", "chalu", "band", "settings")
        var kind: String? = null; var who: String? = null; var msg: String? = null
        re("""^(?:send\s+)?(?:a\s+)?(whatsapp|sms|text|message)\s+(?:to\s+)?(\S+)\s+(?:saying\s+|that\s+|ki\s+)?(.+)$""")
            .find(raw)?.let { kind = it.groupValues[1]; who = it.groupValues[2]; msg = it.groupValues[3] }
        if (kind == null) re("""^(\S+)\s+ko\s+(whatsapp|sms|text|message)\s+(?:pe\s+|par\s+|kar\s+)?(?:bhejo|bhej do|karo|kar do)?\s*(.+)$""")
            .find(raw)?.let { who = it.groupValues[1]; kind = it.groupValues[2]; msg = it.groupValues[3] }
        if (kind != null && who != null && msg != null && who!!.lowercase() !in notNames) {
            val body = msg!!.replace(re("""\s+(bhejo|bhej do|send karo|send kar do|karo)$"""), "").trim()
            if (body.isNotEmpty()) {
                val tool = if (kind!!.lowercase() in setOf("sms", "text")) "send_sms" else "send_whatsapp"
                return callTool(tool) { putTarget(who!!); put("message", body) }
            }
        }

        // ---- call ----
        val callWho = re("""^(?:call|phone|fone|dial)\s+(?:lagao|laga do|karo)\s+(.+)$""").find(raw)?.groupValues?.get(1)
            ?: re("""^(?:call|phone|fone|dial)\s+(?:to\s+)?(.+)$""").find(raw)?.groupValues?.get(1)
            ?: re("""^(.+?)\s+ko\s+(?:call|phone|fone|dial)\s*(?:lagao|laga do|laga de|karo|kar do|kijiye|kar)?$""").find(raw)?.groupValues?.get(1)
            ?: re("""^(.+?)\s+को\s+(?:कॉल|फोन)\s*(?:करो|लगाओ|कर दो|लगा दो)?$""").find(raw)?.groupValues?.get(1)
        if (callWho != null) return callTool("make_call") { putTarget(callWho) }

        // ---- alarm ----
        if (re("""alarm|अलार्म|jagao|jaga do|wake me""").containsMatchIn(t)) {
            if (re("""\d+\s*(min|mins|minute|minutes|hour|hours|ghante|ghanta)""").containsMatchIn(t)) {
                val secs = parseDurationSeconds(t)
                if (secs > 0) return callTool("set_timer") { put("seconds", secs) }
            }
            val time = parseTime(t) ?: return "Kitne baje ka alarm? For example: alarm 7:30 am."
            return callTool("set_alarm") { put("hour", time.first); put("minute", time.second) }
        }

        // ---- timer ----
        if (t.contains("timer") || t.contains("टाइमर")) {
            val secs = parseDurationSeconds(t)
            return if (secs > 0) callTool("set_timer") { put("seconds", secs) }
            else "Kitni der ka timer? For example: timer 5 minutes."
        }

        // ---- navigate ----
        val dest = re("""^(?:navigate|directions?|route|map)\s+(?:to\s+|for\s+)?(.+)$""").find(raw)?.groupValues?.get(1)
            ?: re("""^(?:take me to|show me the way to|how to (?:go|get) to)\s+(.+)$""").find(raw)?.groupValues?.get(1)
            ?: re("""^(.+?)\s+(?:ka rasta|ka route|ka direction|tak navigate|ke liye navigate|navigate karo|le chalo|jana hai|tak ka rasta)$""")
                .find(raw)?.groupValues?.get(1)?.replace(re("""^(mujhe|mujhko|mereko|muje)\s+"""), "")
        if (dest != null) return callTool("navigate") { put("destination", dest) }

        // ---- quick settings screens ----
        if (actionWord.containsMatchIn(t)) {
            val hit = settingKeys.firstOrNull { it.second.containsMatchIn(t) }
            if (hit != null) {
                val res = callTool("open_settings") { put("setting", hit.first) }
                return if (res.startsWith("Opened")) "Opened ${hit.first} settings. Android lets only you flip the switch there." else res
            }
        }

        // ---- note ----
        val note = re("""^(?:note down|make a note|add note|note kar lo|note karo|note)\s*(?:that|:)?\s+(.+)$""").find(raw)?.groupValues?.get(1)
        if (note != null) return callTool("save_note") { put("text", note) }

        // ---- music ----
        val song = re("""^play\s+(.+)$""").find(raw)?.groupValues?.get(1)
            ?: re("""^(.+?)\s+(?:bajao|baja do|baja de|chalao|chala do|play karo|play kar do)$""").find(raw)?.groupValues?.get(1)
            ?: re("""^(.+?)\s+(?:gaana|gana|song)\s+(?:lagao|laga do)$""").find(raw)?.groupValues?.get(1)
        if (song != null) return callTool("play_music") { put("query", song) }

        // ---- contact lookup ----
        val contact = re("""^(.+?)\s+ka\s+(?:phone\s+)?number(?:\s+(?:batao|dikhao|kya hai|do|de do))?$""").find(raw)?.groupValues?.get(1)
            ?: re("""^(?:number of|phone number of|find contact|contact)\s+(.+)$""").find(raw)?.groupValues?.get(1)
            ?: re("""^(.+?)'s (?:phone )?number$""").find(raw)?.groupValues?.get(1)
        if (contact != null) return callTool("find_contact") { put("name", contact) }

        return null // not a command we know offline
    }

    // ---------- parsing helpers ----------

    private val settingKeys = listOf(
        "wifi" to re("""wi-?fi|वाईफाई"""),
        "bluetooth" to re("""bluetooth|ब्लूटूथ"""),
        "dnd" to re("""do not disturb|dnd|silent mode"""),
        "airplane" to re("""airplane|flight mode"""),
        "display" to re("""brightness|display"""),
        "sound" to re("""volume|sound"""),
        "battery" to re("""battery"""),
        "location" to re("""location|gps""")
    )
    private val actionWord = re("""\b(on|off|settings?|enable|disable|turn|chalu|band|kholo|khol do|karo|kar do|open)\b""")

    private fun parseDurationSeconds(t: String): Int {
        var total = 0.0
        re("""(\d+(?:\.\d+)?)\s*(seconds?|secs?|minutes?|mins?|ghanta|ghante|hours?|hrs?)""").findAll(t).forEach {
            val v = it.groupValues[1].toDouble()
            val u = it.groupValues[2].lowercase()
            total += v * when {
                u.startsWith("s") -> 1
                u.startsWith("m") -> 60
                else -> 3600
            }
        }
        return total.toInt()
    }

    private fun parseTime(t: String): Pair<Int, Int>? {
        val all = re("""(\d{1,2})(?:[:.](\d{2}))?\s*(am|pm|a\.m\.|p\.m\.|baje|bje)?""").findAll(t).toList()
        val m = all.firstOrNull { it.groupValues[2].isNotEmpty() || it.groupValues[3].isNotEmpty() }
            ?: all.firstOrNull() ?: return null
        val hour = m.groupValues[1].toInt()
        val minute = m.groupValues[2].ifEmpty { "0" }.toInt()
        if (hour > 23 || minute > 59) return null
        if (hour > 12 || hour == 0) return hour to minute

        val marker = m.groupValues[3].lowercase().replace(".", "")
        val am = marker == "am" || re("""subah|morning|savere|सुबह""").containsMatchIn(t)
        val night = re("""raat|night|रात""").containsMatchIn(t)
        val pm = marker == "pm" || night || re("""shaam|sham|evening|dopahar|afternoon|शाम|दोपहर""").containsMatchIn(t)
        return when {
            night && hour == 12 -> 0 to minute
            night && hour in 1..5 -> hour to minute
            am -> hour % 12 to minute
            pm -> (hour % 12 + 12) to minute
            else -> nextOccurrence(hour, minute)
        }
    }

    /** "7 baje" with no am/pm: pick whichever 7:00 comes next. */
    private fun nextOccurrence(hour: Int, minute: Int): Pair<Int, Int> {
        val now = Calendar.getInstance()
        val nowMin = now.get(Calendar.HOUR_OF_DAY) * 60 + now.get(Calendar.MINUTE)
        return listOf(hour % 12, hour % 12 + 12).map { it to minute }
            .minByOrNull { (it.first * 60 + it.second - nowMin + 1440) % 1440 }!!
    }

    companion object {
        const val HELP = "I can do these without internet:\n" +
            "- call Papa / Papa ko call lagao\n" +
            "- WhatsApp Pooja happy birthday\n" +
            "- sms Rohit running late\n" +
            "- open Instagram / Instagram kholo\n" +
            "- alarm 7 am / subah 7 baje ka alarm\n" +
            "- timer 5 minutes\n" +
            "- navigate to Kanpur station\n" +
            "- play Arijit Singh / Arijit Singh bajao\n" +
            "- wifi settings / bluetooth on\n" +
            "- busy mode on / off, I'm busy\n" +
            "- block 98xxxxxxxx\n" +
            "- note: buy milk\n" +
            "- Pooja ka number\n" +
            "- what time is it\n" +
            "Anything else needs a free Gemini key (API key button)."
    }
}
