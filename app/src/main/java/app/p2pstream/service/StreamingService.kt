package app.p2pstream.service

import android.content.Intent
import androidx.media3.common.C
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.session.MediaSession
import androidx.media3.session.MediaSessionService
import app.p2pstream.catalog.CatalogParser
import app.p2pstream.catalog.StreamSource
import app.p2pstream.engine.TorrentEngine
import app.p2pstream.playback.PreparedPlayback
import app.p2pstream.playback.StreamPreparer
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

/**
 * Serviço em foreground (mediaPlayback) genérico que suporta fontes P2P e URLs diretas.
 * A UI pode enviar EXTRA_SOURCE_JSON (StreamSource serializado) ou EXTRA_MAGNET (compatibilidade).
 */
class StreamingService : MediaSessionService() {

    private var mediaSession: MediaSession? = null
    private lateinit var engine: TorrentEngine
    private lateinit var preparer: StreamPreparer
    private var currentPlayback: PreparedPlayback? = null
    private val parser = CatalogParser()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)

    override fun onCreate() {
        super.onCreate()
        engine = TorrentEngine(applicationContext)
        preparer = StreamPreparer(engine)
        val loadControl = DefaultLoadControl.Builder()
            .setBufferDurationsMs(15_000, 60_000, 5_000, 10_000)
            .build()
        val player = ExoPlayer.Builder(this)
            .setLoadControl(loadControl)
            .setWakeMode(C.WAKE_MODE_NETWORK)
            .setHandleAudioBecomingNoisy(true)
            .build()
        mediaSession = MediaSession.Builder(this, player).build()
    }

    override fun onGetSession(controllerInfo: MediaSession.ControllerInfo) = mediaSession

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_PLAY) {
            val title = intent.getStringExtra(EXTRA_TITLE)
            val source = resolveSource(intent)
            if (source != null) {
                scope.launch { play(source, title) }
            }
        }
        return super.onStartCommand(intent, flags, startId)
    }

    private fun resolveSource(intent: Intent): StreamSource? {
        intent.getStringExtra(EXTRA_SOURCE_JSON)?.let { raw ->
            return runCatching { parser.decodeSource(raw) }.getOrNull()
        }
        intent.getStringExtra(EXTRA_MAGNET)?.let { magnet ->
            return StreamSource.Magnet(uri = magnet)
        }
        return null
    }

    private suspend fun play(source: StreamSource, title: String?) {
        releasePlayback()
        try {
            val prepared = preparer.prepare(source, title)
            currentPlayback = prepared
            mediaSession?.player?.apply {
                setMediaItem(prepared.mediaItem)
                prepare()
                play()
            }
        } catch (e: Exception) {
            stopSelf()
        }
    }

    private fun releasePlayback() {
        currentPlayback?.release()
        currentPlayback = null
    }

    override fun onTaskRemoved(rootIntent: Intent?) {
        val player = mediaSession?.player
        if (player == null || !player.playWhenReady) stopSelf()
    }

    override fun onDestroy() {
        scope.cancel()
        mediaSession?.run { player.release(); release() }
        mediaSession = null
        releasePlayback()
        engine.stop()
        super.onDestroy()
    }

    companion object {
        const val ACTION_PLAY = "app.p2pstream.PLAY"
        const val EXTRA_SOURCE_JSON = "source_json"
        const val EXTRA_MAGNET = "magnet"
        const val EXTRA_TITLE = "title"
    }
}
