package com.thing.assistant

import android.widget.LinearLayout
import android.widget.RadioButton
import android.widget.RadioGroup
import android.widget.Switch
import androidx.activity.result.contract.ActivityResultContracts

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Bundle
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.speech.tts.TextToSpeech
import android.widget.Button
import android.widget.EditText
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.launch
import java.util.Locale

class MainActivity : AppCompatActivity(), TextToSpeech.OnInitListener {

    private lateinit var log: TextView
    private lateinit var status: TextView
    private lateinit var modeLabel: TextView
    private lateinit var scroll: ScrollView
    private lateinit var input: EditText
    private lateinit var agent: ThingAgent
    private lateinit var offline: OfflineCommands
    private var tts: TextToSpeech? = null
    private var recognizer: SpeechRecognizer? = null
    private var busy = false

    private val roleLauncher = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        Toast.makeText(
            this,
            if (BusyMode.hasScreeningRole(this)) "Call screening is on" else "Call screening was not granted",
            Toast.LENGTH_SHORT
        ).show()
    }

    private val prefs by lazy { getSharedPreferences("thing", Context.MODE_PRIVATE) }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)
        log = findViewById(R.id.log)
        status = findViewById(R.id.status)
        modeLabel = findViewById(R.id.modeLabel)
        scroll = findViewById(R.id.scroll)
        input = findViewById(R.id.input)

        val prompt = assets.open("system_prompt.txt").bufferedReader().use { it.readText() }
        val deviceTools = DeviceTools(this)
        agent = ThingAgent(deviceTools, prompt)
        offline = OfflineCommands(deviceTools)
        tts = TextToSpeech(this, this)

        findViewById<Button>(R.id.btnSend).setOnClickListener { submit(input.text.toString()) }
        findViewById<Button>(R.id.btnMic).setOnClickListener { listen() }
        findViewById<Button>(R.id.btnKey).setOnClickListener { askForKey() }
        findViewById<Button>(R.id.btnBusy).setOnClickListener { showBusyDialog() }

        ActivityCompat.requestPermissions(
            this,
            arrayOf(
                Manifest.permission.RECORD_AUDIO,
                Manifest.permission.READ_CONTACTS,
                Manifest.permission.CALL_PHONE,
                Manifest.permission.SEND_SMS,
                Manifest.permission.READ_PHONE_STATE,
                Manifest.permission.READ_CALL_LOG,
                Manifest.permission.ANSWER_PHONE_CALLS,
                Manifest.permission.POST_NOTIFICATIONS
            ),
            1
        )
        refreshMode()
        append("Thing", "Hey! Bol do ya type kar do. Main bina internet ya key ke bhi common commands samajhta hoon, say \"help\" to see them. AI is optional: tap \"AI (optional)\" to add a free Gemini key.")
    }

    override fun onInit(s: Int) {
        // Device TTS handles Hindi/English; falls back to default if missing
        tts?.let { VoiceHelper.apply(it) }
    }

    private fun refreshMode() {
        val aiOn = !prefs.getString("key", "").isNullOrBlank() && prefs.getBoolean("ai_enabled", true)
        modeLabel.text = if (aiOn) "Offline commands + Gemini AI" else "Offline commands only (AI is optional)"
    }

    private fun askForKey() {
        val pad = (16 * resources.displayMetrics.density).toInt()
        val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(pad, pad, pad, 0) }
        val note = TextView(this).apply {
            text = "Optional. Thing works without this. A free key from aistudio.google.com lets it handle open-ended requests too."
            textSize = 12f
        }
        val e = EditText(this).apply { hint = "Gemini API key (AIza...)"; setText(prefs.getString("key", "")) }
        val m = EditText(this).apply { hint = "Model"; setText(prefs.getString("model", ThingAgent.DEFAULT_MODEL)) }
        val sw = Switch(this).apply {
            text = "Use AI for things I can't do offline"
            isChecked = prefs.getBoolean("ai_enabled", true)
        }
        box.addView(note); box.addView(e); box.addView(m); box.addView(sw)
        AlertDialog.Builder(this)
            .setTitle("AI (optional)")
            .setView(ScrollView(this).apply { addView(box) })
            .setPositiveButton("Save") { _, _ ->
                prefs.edit()
                    .putString("key", e.text.toString().trim())
                    .putString("model", m.text.toString().trim().ifBlank { ThingAgent.DEFAULT_MODEL })
                    .putBoolean("ai_enabled", sw.isChecked)
                    .apply()
                refreshMode()
            }
            .setNeutralButton("Remove key") { _, _ ->
                prefs.edit().remove("key").apply()
                refreshMode()
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun showBusyDialog() {
        val pad = (16 * resources.displayMetrics.density).toInt()
        val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(pad, pad, pad, 0) }
        val sw = Switch(this).apply { text = "Busy mode on"; isChecked = BusyMode.enabled(this@MainActivity) }
        val name = EditText(this).apply { hint = "Your name (used in the greeting)"; setText(BusyMode.rawName(this@MainActivity)) }
        val rg = RadioGroup(this)
        rg.addView(RadioButton(this).apply { text = "Reject call + auto-reply SMS (reliable)"; id = 1001 })
        rg.addView(RadioButton(this).apply { text = "Answer + speak greeting on speaker (experimental)"; id = 1002 })
        rg.check(if (BusyMode.mode(this) == BusyMode.MODE_ANSWER_SPEAK) 1002 else 1001)
        val note = TextView(this).apply {
            text = "Starred contacts always ring through. Each number gets one auto-reply per 30 minutes."
            textSize = 12f
        }
        val spamSw = Switch(this).apply { text = "Block spam calls"; isChecked = BusyMode.spamEnabled(this@MainActivity) }
        val prefixes = EditText(this).apply { hint = "Spam number prefixes, comma separated"; setText(BusyMode.prefixesRaw(this@MainActivity)) }
        val stats = TextView(this).apply { text = "Spam calls blocked so far: ${BusyMode.spamCount(this@MainActivity)}"; textSize = 12f }
        box.addView(sw); box.addView(name); box.addView(rg); box.addView(note)
        box.addView(spamSw); box.addView(prefixes); box.addView(stats)
        AlertDialog.Builder(this)
            .setTitle("Busy mode")
            .setView(ScrollView(this).apply { addView(box) })
            .setPositiveButton("Save") { _, _ ->
                BusyMode.save(
                    this, sw.isChecked,
                    if (rg.checkedRadioButtonId == 1002) BusyMode.MODE_ANSWER_SPEAK else BusyMode.MODE_REJECT_SMS,
                    name.text.toString().trim()
                )
                BusyMode.saveSpam(this, spamSw.isChecked, prefixes.text.toString())
                if (BusyMode.activate(this) == "needs_role") roleLauncher.launch(BusyMode.roleIntent(this))
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun listen() {
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO)
            != PackageManager.PERMISSION_GRANTED) {
            Toast.makeText(this, "Mic permission needed", Toast.LENGTH_SHORT).show(); return
        }
        if (!SpeechRecognizer.isRecognitionAvailable(this)) {
            Toast.makeText(this, "Speech recognition not available", Toast.LENGTH_SHORT).show(); return
        }
        recognizer?.destroy()
        recognizer = SpeechRecognizer.createSpeechRecognizer(this).apply {
            setRecognitionListener(object : RecognitionListener {
                override fun onResults(r: Bundle?) {
                    val t = r?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull()
                    if (!t.isNullOrBlank()) submit(t) else status.text = ""
                }
                override fun onError(e: Int) { status.text = "Didn't catch that (error $e)" }
                override fun onReadyForSpeech(p: Bundle?) { status.text = "Listening..." }
                override fun onBeginningOfSpeech() {}
                override fun onRmsChanged(v: Float) {}
                override fun onBufferReceived(b: ByteArray?) {}
                override fun onEndOfSpeech() { status.text = "Processing..." }
                override fun onPartialResults(p: Bundle?) {}
                override fun onEvent(t: Int, p: Bundle?) {}
            })
            startListening(Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
                putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                putExtra(RecognizerIntent.EXTRA_LANGUAGE, "en-IN") // handles Hinglish reasonably
                putExtra(RecognizerIntent.EXTRA_PREFER_OFFLINE, true) // works without internet if the offline pack is installed
            })
        }
    }

    private fun submit(text: String) {
        val t = text.trim()
        if (t.isEmpty() || busy) return
        input.setText("")
        append("You", t)
        busy = true
        lifecycleScope.launch {
            val reply = try {
                offline.tryHandle(t) ?: askAi(t) // offline first: free, instant, unlimited
            } catch (e: Exception) {
                "Oops: ${e.message}"
            }
            busy = false
            status.text = ""
            append("Thing", reply)
            tts?.speak(reply, TextToSpeech.QUEUE_FLUSH, null, "thing")
        }
    }

    private suspend fun askAi(t: String): String {
        val key = prefs.getString("key", "").orEmpty()
        if (key.isBlank() || !prefs.getBoolean("ai_enabled", true))
            return "I didn't get that as a simple phone command. Say \"help\" to see what works. AI is optional: tap \"AI (optional)\" to add a free Gemini key for open-ended requests."
        agent.model = prefs.getString("model", ThingAgent.DEFAULT_MODEL) ?: ThingAgent.DEFAULT_MODEL
        return try {
            agent.chat(t, key) { s -> runOnUiThread { status.text = s } }
        } catch (e: ApiException) {
            when (e.code) {
                429 -> "Gemini's free limit is reached for now. Try again in a minute. Offline commands still work."
                400, 401, 403 -> "Gemini rejected the key or model name. Check them under AI (optional). Offline commands still work."
                else -> "Gemini had a problem (error ${e.code}). Offline commands still work."
            }
        } catch (e: java.io.IOException) {
            "No internet, so I can only do offline commands right now. Say \"help\" to see them."
        }
    }

    private fun append(who: String, msg: String) {
        log.append("$who: $msg\n\n")
        scroll.post { scroll.fullScroll(ScrollView.FOCUS_DOWN) }
    }

    override fun onDestroy() {
        recognizer?.destroy()
        tts?.shutdown()
        super.onDestroy()
    }
}
