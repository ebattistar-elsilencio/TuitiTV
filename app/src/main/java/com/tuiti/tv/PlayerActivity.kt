package com.tuiti.tv

import android.content.Context
import android.content.Intent
import android.content.res.ColorStateList
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.KeyEvent
import android.view.View
import android.view.WindowManager
import android.widget.ImageButton
import android.widget.TextView
import android.widget.Toast
import androidx.annotation.OptIn
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.Timeline
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.exoplayer.DefaultLoadControl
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
    private var touch = false       // se está usando con el dedo
    private val timeShift = TimeShift(KEPT_MS)

    private lateinit var info: View
    private lateinit var title: TextView
    private lateinit var status: TextView

    private val hideInfo = Runnable { info.visibility = View.GONE }
    private val refreshInfo = object : Runnable {
        override fun run() { // en pausa el vivo se sigue alejando
            if (info.visibility != View.VISIBLE) return
            if (wasPlaying) showStatus()
            handler.postDelayed(this, 1_000)
        }
    }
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
        findViewById<View>(R.id.playerView).apply {
            setOnClickListener { onTap() }
            isFocusable = false // con foco se queda con el OK del control y no llega a onKeyDown
        }
        touch = app.isPhone
        onTouch(R.id.previous) { changeChannel(-1) }
        onTouch(R.id.rewind) { seekBy(-SEEK_MS) }
        onTouch(R.id.playPause) { playOrPause() }
        onTouch(R.id.forward) { seekBy(SEEK_MS) }
        onTouch(R.id.next) { changeChannel(1) }
        onTouch(R.id.favorite) { toggleFavorite() }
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

        // En pausa se sigue descargando hasta llenar la memoria: así el vivo se retoma donde quedó.
        val buffer = DefaultLoadControl.Builder()
            .setBufferDurationsMs(15_000, MAX_AHEAD_MS, 2_500, 5_000)
            .setTargetBufferBytes(minOf(Runtime.getRuntime().maxMemory() / 3, MAX_BUFFER_BYTES).toInt())
            .setPrioritizeTimeOverSizeThresholds(true)
            .setBackBuffer(KEPT_MS.toInt(), true)
            .build()

        val exo = ExoPlayer.Builder(this)
            .setLoadControl(buffer)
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
        val item = MediaItem.Builder().setUri(Uri.parse(channel.url)).setMimeType(mimeType)
            // Que no acelere para alcanzar el vivo después de una pausa.
            .setLiveConfiguration(MediaItem.LiveConfiguration.Builder().setMinPlaybackSpeed(1f).setMaxPlaybackSpeed(1f).build())
            .build()
        exo.setMediaItem(item, app.store.position(channel) ?: C.TIME_UNSET)
        exo.playWhenReady = true
        exo.prepare()
        updateTouchControls()
    }

    private fun releasePlayer() {
        handler.removeCallbacks(onTimeout)
        savePosition()
        player?.release()
        player = null
    }

    /** Los videos grabados siguen donde se dejaron; los canales en vivo vuelven al vivo. */
    private fun savePosition() {
        val p = player ?: return
        if (!wasPlaying || p.isCurrentMediaItemLive || !p.isCurrentMediaItemSeekable || p.duration == C.TIME_UNSET) return
        val worthKeeping = p.currentPosition > 15_000 && p.duration - p.currentPosition > 15_000
        app.store.setPosition(queue[index], if (worthKeeping) p.currentPosition else null)
    }

    private fun channelWorks() {
        if (!wasPlaying) {
            app.store.setLast(queue[index])
            timeShift.reset(absolutePosition())
        }
        wasPlaying = true
        failures = 0
        showStatus()
    }

    private fun handleError(error: PlaybackException) {
        handler.removeCallbacks(onTimeout)
        when {
            error.errorCode == PlaybackException.ERROR_CODE_BEHIND_LIVE_WINDOW -> player?.run {
                goLive()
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
            savePosition()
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
            status.text = if (queue.size == 1) "El canal no responde. " + (if (touch) "Tocá ▶ para reintentar" else "Apretá OK para reintentar")
            else "Varios canales seguidos no responden. Revisá la conexión o elegí otro"
            showInfo(keep = true)
        } else {
            status.text = "No responde, pasando al siguiente…"
            showInfo(keep = true)
            handler.postDelayed(skip, 1_500)
        }
    }

    private fun move(step: Int) {
        savePosition() // antes de cambiar index
        direction = step
        index = (index + step).mod(queue.size)
        playCurrent()
    }

    // ---- Pausa y retroceso ----

    private fun window(): Timeline.Window? = player?.run {
        if (currentTimeline.isEmpty) null else currentTimeline.getWindow(currentMediaItemIndex, Timeline.Window())
    }

    private fun absolutePosition(): Long = (player?.currentPosition ?: 0) + (window()?.positionInFirstPeriodMs ?: 0)

    private fun goLive() {
        player?.seekToDefaultPosition()
        timeShift.reset(absolutePosition())
    }

    private fun setPaused(paused: Boolean) {
        val p = player ?: return
        if (!wasPlaying) return
        p.playWhenReady = !paused
        showStatus()
        showInfo(keep = paused)
    }

    private fun seekBy(step: Long) {
        val p = player ?: return
        val window = window()
        if (!wasPlaying || window == null) return
        if (!window.isSeekable) {
            Toast.makeText(this, "Este canal no permite retroceder ni adelantar", Toast.LENGTH_SHORT).show()
            return
        }
        if (window.isLive) {
            val start = window.positionInFirstPeriodMs
            val target = timeShift.target(absolutePosition(), step, start, start + window.defaultPositionMs)
            if (target == null) goLive() else p.seekTo(target - start)
        } else {
            val end = if (p.duration == C.TIME_UNSET) Long.MAX_VALUE else maxOf(p.duration - 1_000, 0)
            p.seekTo((p.currentPosition + step).coerceIn(0, end))
        }
        showStatus()
        showInfo(keep = !p.playWhenReady)
    }

    private fun showStatus() {
        val p = player ?: return
        val window = window() ?: return
        val place = when {
            window.isLive -> {
                val behind = window.defaultPositionMs - p.currentPosition
                if (behind < 5_000) "En vivo" else "${clock(behind)} detrás del vivo"
            }
            p.duration != C.TIME_UNSET -> "${clock(p.currentPosition)} / ${clock(p.duration)}"
            else -> ""
        }
        status.text = listOf(if (p.playWhenReady) "" else "❚❚ En pausa", place).filter { it.isNotEmpty() }.joinToString("   ·   ")
    }

    private fun clock(ms: Long): String {
        val s = ms / 1000
        return if (s >= 3600) "%d:%02d:%02d".format(s / 3600, s / 60 % 60, s % 60) else "%d:%02d".format(s / 60, s % 60)
    }

    private fun playOrPause() {
        if (player == null) playCurrent() else setPaused(player?.playWhenReady == true)
    }

    private fun changeChannel(step: Int) {
        failures = 0
        move(step)
    }

    private fun toggleFavorite() {
        val added = app.store.toggleFavorite(queue[index])
        Toast.makeText(this, if (added) "Agregado a favoritos" else "Quitado de favoritos", Toast.LENGTH_SHORT).show()
        showInfo(keep = player?.playWhenReady == false)
    }

    // ---- Pantalla táctil ----

    private fun onTouch(id: Int, action: () -> Unit) = findViewById<View>(id).setOnClickListener { action() }

    /** Un toque en el video muestra los controles y otro los oculta. */
    private fun onTap() {
        val shown = touch && info.visibility == View.VISIBLE
        touch = true
        if (shown) info.visibility = View.GONE else showInfo(keep = player?.playWhenReady == false)
    }

    private fun updateTouchControls() {
        findViewById<View>(R.id.touchControls).visibility = if (touch) View.VISIBLE else View.GONE
        findViewById<View>(R.id.remoteHint).visibility = if (touch) View.GONE else View.VISIBLE
        val playing = player?.playWhenReady == true
        findViewById<ImageButton>(R.id.playPause).setImageResource(if (playing) R.drawable.ic_pause else R.drawable.ic_play)
        val star = if (app.store.isFavorite(queue[index])) R.color.accent else R.color.text_dim
        findViewById<ImageButton>(R.id.favorite).imageTintList = ColorStateList.valueOf(ContextCompat.getColor(this, star))
    }

    // ---- Control remoto ----

    override fun onKeyDown(keyCode: Int, event: KeyEvent): Boolean {
        if (keyCode in KeyEvent.KEYCODE_DPAD_UP..KeyEvent.KEYCODE_DPAD_CENTER) touch = false
        when (keyCode) {
            KeyEvent.KEYCODE_DPAD_UP, KeyEvent.KEYCODE_CHANNEL_UP, KeyEvent.KEYCODE_MEDIA_NEXT -> zap(1, event)
            KeyEvent.KEYCODE_DPAD_DOWN, KeyEvent.KEYCODE_CHANNEL_DOWN, KeyEvent.KEYCODE_MEDIA_PREVIOUS -> zap(-1, event)
            KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER -> {
                if (event.repeatCount == 0) longPressed = false
                event.startTracking()
            }
            KeyEvent.KEYCODE_DPAD_LEFT, KeyEvent.KEYCODE_MEDIA_REWIND -> seekKey(-SEEK_MS, event)
            KeyEvent.KEYCODE_DPAD_RIGHT, KeyEvent.KEYCODE_MEDIA_FAST_FORWARD -> seekKey(SEEK_MS, event)
            KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE -> if (event.repeatCount == 0) playOrPause()
            KeyEvent.KEYCODE_MEDIA_PLAY -> setPaused(false)
            KeyEvent.KEYCODE_MEDIA_PAUSE -> setPaused(true)
            else -> return super.onKeyDown(keyCode, event)
        }
        return true
    }

    /** Con la flecha apretada salta varias veces por segundo, sin saturar al reproductor. */
    private fun seekKey(step: Long, event: KeyEvent) {
        if (event.repeatCount % 5 == 0) seekBy(step)
    }

    private fun zap(step: Int, event: KeyEvent) {
        if (event.repeatCount == 0) changeChannel(step)
    }

    override fun onKeyLongPress(keyCode: Int, event: KeyEvent): Boolean {
        if (keyCode != KeyEvent.KEYCODE_DPAD_CENTER && keyCode != KeyEvent.KEYCODE_ENTER) return super.onKeyLongPress(keyCode, event)
        longPressed = true
        toggleFavorite()
        return true
    }

    override fun onKeyUp(keyCode: Int, event: KeyEvent): Boolean {
        if (keyCode != KeyEvent.KEYCODE_DPAD_CENTER && keyCode != KeyEvent.KEYCODE_ENTER) return super.onKeyUp(keyCode, event)
        if (!longPressed) playOrPause()
        return true
    }

    private fun showInfo(keep: Boolean = false) {
        val channel = queue[index]
        title.text = (if (app.store.isFavorite(channel)) "★ " else "") + channel.name + "   ${index + 1}/${queue.size}"
        updateTouchControls()
        info.visibility = View.VISIBLE
        handler.removeCallbacks(hideInfo)
        if (!keep) handler.postDelayed(hideInfo, 5_000)
        handler.removeCallbacks(refreshInfo)
        handler.postDelayed(refreshInfo, 1_000)
    }

    companion object {
        private const val INDEX = "index"
        private const val TIMEOUT_MS = 20_000L
        private const val MAX_FAILURES = 8
        private const val SEEK_MS = 10_000L
        private const val KEPT_MS = 60_000L                      // lo ya visto que queda en memoria
        private const val MAX_AHEAD_MS = 10 * 60_000             // lo que se junta en pausa…
        private const val MAX_BUFFER_BYTES = 128L * 1024 * 1024  // …si no se llena esto antes
        private const val DEFAULT_AGENT = "Mozilla/5.0 (Linux; Android 12) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124.0 Safari/537.36"

        fun intent(context: Context, index: Int): Intent =
            Intent(context, PlayerActivity::class.java).putExtra(INDEX, index)
    }
}
