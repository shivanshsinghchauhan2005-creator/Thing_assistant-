
package com.thing.assistant

import android.speech.tts.TextToSpeech
import java.util.Locale

object VoiceHelper {

    fun apply(tts: TextToSpeech) {

        tts.language = Locale("en", "IN")

        val voices = try {
            tts.voices?.toList().orEmpty()
        } catch (e: Exception) {
            emptyList()
        }

        val male = voices
            .filter { it.locale.language == "en" }
            .sortedBy { it.isNetworkConnectionRequired }
            .firstOrNull {
                val n = it.name.lowercase(Locale.ROOT)

                (it.locale.country == "IN" &&
                    Regex("-(enb|end)-").containsMatchIn(n)) ||
                    (n.contains("male") && !n.contains("female"))
            }

        if (male != null) {
            tts.voice = male
            tts.setPitch(0.9f)
        } else {
            tts.setPitch(0.72f)
        }

        tts.setSpeechRate(0.95f)
    }
}

