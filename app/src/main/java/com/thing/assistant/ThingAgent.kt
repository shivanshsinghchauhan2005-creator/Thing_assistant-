package com.thing.assistant

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.TimeUnit

/** Talks to the Gemini API (free tier works) and runs the function-calling loop. */
class ThingAgent(
    private val tools: DeviceTools,
    private val systemPrompt: String
) {
    /** Editable in the app (API key dialog). "-latest" aliases follow Google's current Flash model. */
    var model: String = DEFAULT_MODEL

    private val client = OkHttpClient.Builder()
        .readTimeout(90, TimeUnit.SECONDS)
        .build()
    private val history = JSONArray()
    private val toolDefs = JSONArray().put(
        JSONObject().put("functionDeclarations", JSONArray(TOOLS_JSON))
    )

    suspend fun chat(userText: String, apiKey: String, onStatus: (String) -> Unit): String {
        val start = history.length()
        try {
            return chatInner(userText, apiKey, onStatus)
        } catch (e: Exception) {
            // a failed request must not leave half a conversation behind
            while (history.length() > start) history.remove(history.length() - 1)
            throw e
        }
    }

    private suspend fun chatInner(userText: String, apiKey: String, onStatus: (String) -> Unit): String =
        withContext(Dispatchers.IO) {
            history.put(
                JSONObject().put("role", "user")
                    .put("parts", JSONArray().put(JSONObject().put("text", userText)))
            )
            repeat(8) {
                onStatus("Thinking...")
                val resp = call(apiKey)
                val cand = resp.optJSONArray("candidates")?.optJSONObject(0)
                    ?: throw RuntimeException("No answer from the model: ${resp.optJSONObject("promptFeedback")}")
                val content = cand.optJSONObject("content")
                val parts = content?.optJSONArray("parts") ?: JSONArray()
                if (content != null) {
                    if (!content.has("role")) content.put("role", "model")
                    history.put(content) // keep the model turn exactly as sent (needed for tool-call signatures)
                }

                val text = StringBuilder()
                val responses = JSONArray()
                for (i in 0 until parts.length()) {
                    val part = parts.getJSONObject(i)
                    if (part.has("text") && !part.optBoolean("thought", false)) text.append(part.getString("text"))
                    val fc = part.optJSONObject("functionCall")
                    if (fc != null) {
                        val name = fc.getString("name")
                        onStatus("Running $name...")
                        val out = tools.execute(name, fc.optJSONObject("args") ?: JSONObject())
                        responses.put(
                            JSONObject().put(
                                "functionResponse",
                                JSONObject().put("name", name)
                                    .put("response", JSONObject().put("result", out))
                            )
                        )
                    }
                }
                if (responses.length() == 0) {
                    return@withContext text.toString().trim().ifBlank { "Done." }
                }
                history.put(JSONObject().put("role", "user").put("parts", responses))
            }
            "That took too many steps, so I stopped."
        }

    private fun call(apiKey: String): JSONObject {
        val body = JSONObject()
            .put("system_instruction", JSONObject().put("parts", JSONArray().put(JSONObject().put("text", systemPrompt))))
            .put("contents", history)
            .put("tools", toolDefs)
        val req = Request.Builder()
            .url("https://generativelanguage.googleapis.com/v1beta/models/$model:generateContent")
            .header("x-goog-api-key", apiKey)
            .header("content-type", "application/json")
            .post(body.toString().toRequestBody("application/json".toMediaType()))
            .build()
        client.newCall(req).execute().use { r ->
            val s = r.body?.string().orEmpty()
            if (!r.isSuccessful) {
                val hint = if (r.code == 429) " (free-tier limit reached, wait a minute and try again)" else ""
                throw ApiException(r.code, "API ${r.code}$hint: ${s.take(300)}")
            }
            return JSONObject(s)
        }
    }

    companion object {
        const val DEFAULT_MODEL = "gemini-flash-latest"

        private fun t(name: String, desc: String, props: String, required: String): String {
            val req = if (required.isBlank()) "" else ""","required":[$required]"""
            return """{"name":"$name","description":"$desc","parameters":{"type":"object","properties":{$props}$req}}"""
        }

        private const val S = """"type":"string""""
        private const val N = """"type":"integer""""
        private const val B = """"type":"boolean""""

        val TOOLS_JSON = "[" + listOf(
            t("find_contact", "Search the phone's contacts by name. Returns names and numbers.",
                """"name":{$S}""", """"name""""),
            t("open_app", "Open an installed app by its name, e.g. WhatsApp, Instagram, Spotify.",
                """"app_name":{$S}""", """"app_name""""),
            t("make_call", "Place a phone call. Give contact_name or number. The user confirms on screen.",
                """"contact_name":{$S},"number":{$S}""", ""),
            t("send_sms", "Send an SMS. Give contact_name or number, plus the message. The user confirms on screen.",
                """"contact_name":{$S},"number":{$S},"message":{$S}""", """"message""""),
            t("send_whatsapp", "Send a WhatsApp message. Give contact_name or number, plus the message. The user confirms, then WhatsApp opens with the text ready.",
                """"contact_name":{$S},"number":{$S},"message":{$S}""", """"message""""),
            t("set_alarm", "Set an alarm for a time of day (24-hour).",
                """"hour":{$N},"minute":{$N},"label":{$S}""", """"hour","minute""""),
            t("set_timer", "Start a countdown timer.",
                """"seconds":{$N},"label":{$S}""", """"seconds""""),
            t("navigate", "Start navigation or map search to a destination.",
                """"destination":{$S}""", """"destination""""),
            t("play_music", "Search and play music in the default music app.",
                """"query":{$S}""", """"query""""),
            t("open_settings", "Open a settings screen. setting is one of: wifi, bluetooth, dnd, airplane, display, sound, battery, location.",
                """"setting":{$S}""", """"setting""""),
            t("save_note", "Save a note by sharing text to a notes app the user picks.",
                """"text":{$S}""", """"text""""),
            t("set_busy_mode", "Turn busy mode on or off. When on, incoming calls from non-starred contacts are handled: callers are told the owner is busy at work and will call back, and to WhatsApp or reply with the work. mode is reject (decline and send an SMS) or answer (pick up and speak a greeting). Omit mode to keep the current one.",
                """"enabled":{$B},"mode":{$S}""", """"enabled""""),
            t("block_number", "Add a phone number to the spam block list. Calls from it are declined silently from now on.",
                """"number":{$S}""", """"number"""")
        ).joinToString(",") + "]"
    }
}

/** HTTP error from the AI service, so the UI can explain it in plain words. */
class ApiException(val code: Int, message: String) : RuntimeException(message)
