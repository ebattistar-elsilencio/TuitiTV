package com.tuiti.tv

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.KeyEvent
import android.view.View
import android.view.WindowManager
import android.widget.TextView
import androidx.annotation.OptIn
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.ui.PlayerView

@OptIn(UnstableApi::class)
class PlayerActivity : AppCompatActivity() {
    private val app get() = application as App
    private val queue get() = app.queue
    private val handler = Handler(Looper.getMainLooper())

    private var player: ExoPlayer? = null
    private var index = 0
    private var direction = 1       // hacia dónde saltar si el canal no anda
    private var failures = 0        // canales caídos seguidos
    private var triedAsHls = false
    private var wasPlaying = false  // este canal llegó a verse
    private var longPressed = false

    private lateinit var info: View
    private lateinit var title: TextView
    private lateinit var status: TextView

    private val hideInfo = Runnable { info.visibility = View.GONE }
    private val skip = Runnable { move(direction) }
    private val onTimeout = Runnable { channelFailed() }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        index = savedInstanceState?.getInt(INDEX) ?: intent.getIntExtra(INDEX, 0)
        if (index !in queue.indices) { // el sistema cerró la app y se perdió la cola
            finish()
            return
        }
        setContentView(R.layout.activity_player)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        WindowCompat.setDecorFitsSystemWindows(window, false)
        WindowInsetsControllerCompat(window, window.decorView).apply {
            systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            hide(WindowInsetsCompat.Type.systemBars())
        }
        info = findViewById(R.id.info)
        title = findViewById(R.id.title)
        status = findViewById(R.id.status)
        findViewById<View>(R.id.playerView).setOnClickListener { showInfo() }
    }

    override fun onStart() {
        super.onStart()
        if (!isFinishing) playCurrent()
    }

    override fun onStop() {
        handler.removeCallbacksAndMessages(null)
        releasePlayer()
        super.onStop()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putInt(INDEX, index)
    }

    // ---- Reproducción ----

    private fun playCurrent() {
        triedAsHls = false
        wasPlaying = false
        status.text = "Conectando…"
        showInfo()
        open(null)
    }

    private fun open(mimeType: String?) {
        handler.removeCallbacks(skip)
        releasePlayer()
        val channel = queue[index]

        // Un reproductor por canal, porque cada canal puede exigir sus propios headers.
        val http = DefaultHttpDataSource.Factory()
            .setAllowCrossProtocolRedirects(true)
            .setConnectTimeoutMs(10_000)
            .setReadTimeoutMs(10_000)
            .setUserAgent(channel.userAgent.ifEmpty { DEFAULT_AGENT })
        if (channel.referrer.isNotEmpty()) http.setDefaultRequestProperties(mapOf("Referer" to channel.referrer))

        val exo = ExoPlayer.Builder(this)
            .setMediaSourceFactory(DefaultMediaSourceFactory(DefaultDataSource.Factory(this, http)))
            .setAudioAttributes(
                AudioAttributes.Builder().setUsage(C.USAGE_MEDIA).setContentType(C.AUDIO_CONTENT_TYPE_MOVIE).build(),
                true,
            )
            .build()
        player = exo
        findViewById<PlayerView>(R.id.playerView).player = exo
        exo.addListener(object : Player.Listener {
            override fun onPlaybackStateChanged(state: Int) {
                handler.removeCallbacks(onTimeout)
                when (state) {
                    Player.STATE_BUFFERING -> handler.postDelayed(onTimeout, TIMEOUT_MS)
                    Player.STATE_READY -> channelWorks()
                    Player.STATE_ENDED -> channelFailed()
                }
            }

            override fun onPlayerError(error: PlaybackException) = handleError(error)
        })
        exo.setMediaItem(MediaItem.Builder().setUri(Uri.parse(channel.url)).setMimeType(mimeType).build())
        exo.playWhenReady = true
        exo.prepare()
    }

    private fun releasePlayer() {
        handler.removeCallbacks(onTimeout)
        player?.release()
        player = null
    }

    private fun channelWorks() {
        if (!wasPlaying) app.store.setLast(queue[index])
        wasPlaying = true
        failures = 0
        status.text = ""
    }

    private fun handleError(error: PlaybackException) {
        handler.removeCallbacks(onTimeout)
        when {
            error.errorCode == PlaybackException.ERROR_CODE_BEHIND_LIVE_WINDOW -> player?.run {
                seekToDefaultPosition()
                prepare()
            }
            // Muchas direcciones no terminan en .m3u8 aunque sean HLS: se prueba una vez así.
            error.errorCode == PlaybackException.ERROR_CODE_PARSING_CONTAINER_UNSUPPORTED && !triedAsHls -> {
                triedAsHls = true
                open(MimeTypes.APPLICATION_M3U8)
            }
            else -> channelFailed()
        }
    }

    private fun channelFailed() {
        if (wasPlaying) { // se cortó un canal que andaba: reconectar antes de abandonarlo
            wasPlaying = false
            status.text = "Se cortó la señal, reconectando…"
            showInfo()
            open(if (triedAsHls) MimeTypes.APPLICATION_M3U8 else null)
            return
        }
        releasePlayer()
        failures++
        if (failures >= MAX_FAILURES || queue.size == 1) {
            failures = 0
            status.text = if (queue.size == 1) "El canal no responde. Apretá OK para reintentar"
            else "Varios canales seguidos no responden. Revisá la conexión o elegí otro"
            showInfo(keep = true)
        } else {
            status.text = "No responde, pasando al siguiente…"
            showInfo(keep = true)
            handler.postDelayed(skip, 1_500)
        }
    }

    private fun move(step: Int) {
        direction = step
        index = (index + step).mod(queue.size)
        playCurrent()
    }

    // ---- Control remoto ----

    override fun onKeyDown(keyCode: Int, event: KeyEvent): Boolean {
        when (keyCode) {
            KeyEvent.KEYCODE_DPAD_UP, KeyEvent.KEYCODE_CHANNEL_UP, KeyEvent.KEYCODE_MEDIA_NEXT -> zap(1, event)
            KeyEvent.KEYCODE_DPAD_DOWN, KeyEvent.KEYCODE_CHANNEL_DOWN, KeyEvent.KEYCODE_MEDIA_PREVIOUS -> zap(-1, event)
            KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER -> {
                if (event.repeatCount == 0) longPressed = false
                event.startTracking()
            }
            KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE -> player?.run { playWhenReady = !playWhenReady }
            KeyEvent.KEYCODE_MEDIA_PLAY -> player?.play()
            KeyEvent.KEYCODE_MEDIA_PAUSE -> player?.pause()
            else -> return super.onKeyDown(keyCode, event)
        }
        return true
    }

    private fun zap(step: Int, event: KeyEvent) {
        if (event.repeatCount > 0) return
        failures = 0
        move(step)
    }

    override fun onKeyLongPress(keyCode: Int, event: KeyEvent): Boolean {
        if (keyCode != KeyEvent.KEYCODE_DPAD_CENTER && keyCode != KeyEvent.KEYCODE_ENTER) return super.onKeyLongPress(keyCode, event)
        longPressed = true
        app.store.toggleFavorite(queue[index])
        showInfo()
        return true
    }

    override fun onKeyUp(keyCode: Int, event: KeyEvent): Boolean {
        if (keyCode != KeyEvent.KEYCODE_DPAD_CENTER && keyCode != KeyEvent.KEYCODE_ENTER) return super.onKeyUp(keyCode, event)
        if (!longPressed) if (player == null) playCurrent() else showInfo()
        return true
    }

    private fun showInfo(keep: Boolean = false) {
        val channel = queue[index]
        title.text = (if (app.store.isFavorite(channel)) "★ " else "") + channel.name + "   ${index + 1}/${queue.size}"
        info.visibility = View.VISIBLE
        handler.removeCallbacks(hideInfo)
        if (!keep) handler.postDelayed(hideInfo, 5_000)
    }

    companion object {
        private const val INDEX = "index"
        private const val TIMEOUT_MS = 20_000L
        private const val MAX_FAILURES = 8
        private const val DEFAULT_AGENT = "Mozilla/5.0 (Linux; Android 12) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124.0 Safari/537.36"

        fun intent(context: Context, index: Int): Intent =
            Intent(context, PlayerActivity::class.java).putExtra(INDEX, index)
    }
}
