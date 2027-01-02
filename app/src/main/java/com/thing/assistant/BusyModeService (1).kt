package com.thing.assistant

import android.Manifest
import android.app.Notification
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.media.AudioAttributes
import android.media.AudioManager
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.telecom.TelecomManager
import android.telephony.PhoneStateListener
import android.telephony.TelephonyManager
import java.util.Locale

/**
 * Mode 2 (experimental): answer the call, play the greeting on loudspeaker, hang up.
 * Android gives apps no way to inject audio into a call or hear the caller, so the caller
 * hears the greeting acoustically through the phone's mic.
 */
@Suppress("DEPRECATION")
class BusyModeService : Service() {

    private lateinit var tm: TelephonyManager
    private lateinit var telecom: TelecomManager
    private lateinit var audio: AudioManager
    private var tts: TextToSpeech? = null
    private var ttsReady = false
    private val handler = Handler(Looper.getMainLooper())
    private var scheduled = false
    private var lastNumber: String? = null

    private val listener = object : PhoneStateListener() {
        override fun onCallStateChanged(state: Int, phoneNumber: String?) {
            if (!phoneNumber.isNullOrBlank()) lastNumber = phoneNumber
            when (state) {
                TelephonyManager.CALL_STATE_RINGING -> if (!scheduled) {
                    scheduled = true
                    handler.postDelayed({ answerAndGreet() }, 3000) // let it ring a few seconds first
                }
                TelephonyManager.CALL_STATE_IDLE -> reset()
            }
        }
    }

    override fun onCreate() {
        super.onCreate()
        tm = getSystemService(TelephonyManager::class.java)
        telecom = getSystemService(TelecomManager::class.java)
        audio = getSystemService(AudioManager::class.java)
        tts = TextToSpeech(this) {
            ttsReady = it == TextToSpeech.SUCCESS
            tts?.let { t -> VoiceHelper.apply(t) }
        }
        tm.listen(listener, PhoneStateListener.LISTEN_CALL_STATE)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        BusyMode.ensureChannel(this)
        val n = Notification.Builder(this, BusyMode.CHANNEL)
            .setSmallIcon(android.R.drawable.ic_dialog_info)
            .setContentTitle("Thing is handling your calls")
            .setContentText("Busy mode is on")
            .setOngoing(true)
            .build()
        if (Build.VERSION.SDK_INT >= 34) startForeground(1, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
        else startForeground(1, n)
        return START_STICKY
    }

    private fun answerAndGreet() {
        if (!BusyMode.enabled(this) || BusyMode.mode(this) != BusyMode.MODE_ANSWER_SPEAK) { scheduled = false; return }
        if (tm.callState != TelephonyManager.CALL_STATE_RINGING) return // user already picked up or caller hung up
        val n = lastNumber
        if (n != null && BusyMode.isVip(this, n)) return // starred contacts ring normally
        if (checkSelfPermission(Manifest.permission.ANSWER_PHONE_CALLS) != PackageManager.PERMISSION_GRANTED) return

        if (n != null && BusyMode.isSpam(this, n)) { // spam: hang up instead of answering
            telecom.endCall()
            BusyMode.countSpam(this)
            return
        }
        telecom.acceptRingingCall()
        if (n != null) BusyMode.handleCaller(this, n) // also text them, so they have it in writing
        handler.postDelayed({ greet() }, 1500)
    }

    private fun greet() {
        val t = tts
        if (t == null || !ttsReady || tm.callState != TelephonyManager.CALL_STATE_OFFHOOK) return
        try {
            audio.isSpeakerphoneOn = true
            audio.setStreamVolume(AudioManager.STREAM_VOICE_CALL, audio.getStreamMaxVolume(AudioManager.STREAM_VOICE_CALL), 0)
        } catch (_: Exception) {}
        t.setAudioAttributes(
            AudioAttributes.Builder()
                .setUsage(AudioAttributes.USAGE_VOICE_COMMUNICATION)
                .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                .build()
        )
        t.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
            override fun onStart(id: String?) {}
            override fun onError(id: String?) { handler.post { hangUp() } }
            override fun onDone(id: String?) { handler.postDelayed({ hangUp() }, 3000) }
        })
        t.speak(BusyMode.spokenText(this), TextToSpeech.QUEUE_FLUSH, null, "greet")
    }

    private fun hangUp() {
        if (checkSelfPermission(Manifest.permission.ANSWER_PHONE_CALLS) == PackageManager.PERMISSION_GRANTED &&
            tm.callState == TelephonyManager.CALL_STATE_OFFHOOK) {
            telecom.endCall()
        }
    }

    private fun reset() {
        scheduled = false
        lastNumber = null
        handler.removeCallbacksAndMessages(null)
        tts?.stop()
        try { audio.isSpeakerphoneOn = false } catch (_: Exception) {}
    }

    override fun onDestroy() {
        tm.listen(listener, PhoneStateListener.LISTEN_NONE)
        handler.removeCallbacksAndMessages(null)
        tts?.shutdown()
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null
}
