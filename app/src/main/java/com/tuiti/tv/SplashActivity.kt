package com.tuiti.tv

import android.animation.ObjectAnimator
import android.content.Intent
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.KeyEvent
import android.view.View
import android.view.animation.DecelerateInterpolator
import android.view.animation.OvershootInterpolator
import androidx.appcompat.app.AppCompatActivity

/** Presentación al abrir la app. OK o un toque la saltean. */
class SplashActivity : AppCompatActivity() {
    private val handler = Handler(Looper.getMainLooper())
    private var opened = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_splash)
        (application as App).load() // los canales se leen mientras corre la animación
        val bird = findViewById<View>(R.id.bird)
        bird.setOnClickListener { open() }
        bird.isFocusable = false

        bird.alpha = 0f
        bird.scaleX = 0.2f
        bird.scaleY = 0.2f
        bird.animate().alpha(1f).scaleX(1f).scaleY(1f)
            .setStartDelay(150).setDuration(800).setInterpolator(OvershootInterpolator(2f))
            .withEndAction {
                ObjectAnimator.ofFloat(bird, View.ROTATION, 0f, -8f, 8f, -5f, 5f, 0f).setDuration(900).start()
            }
        rise(findViewById(R.id.title), 750)
        rise(findViewById(R.id.tagline), 1_150)
    }

    private fun rise(view: View, delay: Long) {
        view.alpha = 0f
        view.translationY = 40 * resources.displayMetrics.density
        view.animate().alpha(1f).translationY(0f)
            .setStartDelay(delay).setDuration(500).setInterpolator(DecelerateInterpolator())
    }

    override fun onStart() {
        super.onStart()
        handler.postDelayed(::open, DURATION_MS)
    }

    override fun onStop() {
        handler.removeCallbacksAndMessages(null)
        super.onStop()
    }

    // Al soltar, para que la misma pulsación no active algo en la pantalla siguiente.
    override fun onKeyUp(keyCode: Int, event: KeyEvent): Boolean {
        if (keyCode != KeyEvent.KEYCODE_DPAD_CENTER && keyCode != KeyEvent.KEYCODE_ENTER) return super.onKeyUp(keyCode, event)
        open()
        return true
    }

    private fun open() {
        if (opened) return
        opened = true
        startActivity(Intent(this, MainActivity::class.java))
        finish()
        @Suppress("DEPRECATION")
        overridePendingTransition(android.R.anim.fade_in, android.R.anim.fade_out)
    }

    private companion object {
        const val DURATION_MS = 3_200L
    }
}
