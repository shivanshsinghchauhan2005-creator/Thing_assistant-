
package com.thing.assistant

import android.animation.ObjectAnimator
import android.animation.ValueAnimator
import android.content.Intent
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.view.View
import android.widget.ImageView
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity

class WelcomeActivity : AppCompatActivity(), TextToSpeech.OnInitListener {

    private var tts: TextToSpeech? = null
    private var done = false
    private val handler = Handler(Looper.getMainLooper())

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_welcome)

        val hand = findViewById<ImageView>(R.id.welcomeHand)
        val title = findViewById<TextView>(R.id.welcomeTitle)
        val sub = findViewById<TextView>(R.id.welcomeSub)

        hand.alpha = 0f
        hand.translationX = -700f

        hand.animate()
            .alpha(1f)
            .translationX(0f)
            .setDuration(1100)
            .withEndAction { shuffle(hand) }
            .start()

        ObjectAnimator.ofFloat(hand, View.ROTATION, -10f, 10f).apply {
            duration = 280
            repeatMode = ValueAnimator.REVERSE
            repeatCount = 3
            start()
        }

        title.alpha = 0f
        sub.alpha = 0f

        title.animate().alpha(1f).setStartDelay(900).setDuration(600).start()
        sub.animate().alpha(1f).setStartDelay(1400).setDuration(600).start()

        findViewById<View>(R.id.welcomeRoot).setOnClickListener {
            goNext()
        }

        tts = TextToSpeech(this, this)

        handler.postDelayed({
            goNext()
        }, 7000)
    }

    private fun shuffle(v: View) {
        ObjectAnimator.ofFloat(v, View.ROTATION, -4f, 4f).apply {
            duration = 500
            repeatMode = ValueAnimator.REVERSE
            repeatCount = ValueAnimator.INFINITE
            start()
        }
    }

    override fun onInit(status: Int) {
        val t = tts ?: return

        if (status != TextToSpeech.SUCCESS) {
            handler.postDelayed({ goNext() }, 2500)
            return
        }

        VoiceHelper.apply(t)

        t.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
            override fun onStart(id: String?) {}

            override fun onError(id: String?) {
                handler.post { goNext() }
            }

            override fun onDone(id: String?) {
                handler.postDelayed({ goNext() }, 500)
            }
        })

        handler.postDelayed({
            t.speak(
                "Welcome. I am Thing, your personal assistant. Bol do, kya karna hai?",
                TextToSpeech.QUEUE_FLUSH,
                null,
                "welcome"
            )
        }, 900)
    }

    private fun goNext() {
        if (done) return
        done = true

        handler.removeCallbacksAndMessages(null)
        tts?.stop()
        tts?.shutdown()

        startActivity(Intent(this, MainActivity::class.java))
        finish()

        @Suppress("DEPRECATION")
        overridePendingTransition(
            android.R.anim.fade_in,
            android.R.anim.fade_out
        )
    }

    override fun onDestroy() {
        handler.removeCallbacksAndMessages(null)
        tts?.shutdown()
        super.onDestroy()
    }
}

