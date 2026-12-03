package app.p2pstream.playback

import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import app.p2pstream.catalog.StreamSource
import app.p2pstream.engine.TorrentEngine
import app.p2pstream.server.StreamServer
import java.util.UUID

sealed interface PreparedPlayback {
    val mediaItem: MediaItem
    fun release()
}

class LocalTorrentPlayback(
    private val server: StreamServer,
    private val onClose: () -> Unit,
    override val mediaItem: MediaItem,
) : PreparedPlayback {
    override fun release() {
        runCatching { server.stop() }
        runCatching { onClose() }
    }
}

class DirectUrlPlayback(
    override val mediaItem: MediaItem,
) : PreparedPlayback {
    override fun release() = Unit
}

class StreamPreparer(
    private val torrentEngine: TorrentEngine,
) {
    suspend fun prepare(source: StreamSource, title: String?): PreparedPlayback = when (source) {
        is StreamSource.Magnet -> {
            val stream = torrentEngine.openMagnet(
                magnet = source.uri,
                fileHint = source.fileHint,
            )
            val server = StreamServer(stream, UUID.randomUUID().toString()).apply { start() }
            val item = MediaItem.Builder()
                .setUri(server.url)
                .apply { source.mimeType?.let(::setMimeType) }
                .setMediaMetadata(MediaMetadata.Builder().setTitle(title).build())
                .build()
            LocalTorrentPlayback(server, { stream.close() }, item)
        }

        is StreamSource.TorrentHash -> {
            val stream = torrentEngine.openInfoHash(
                infoHash = source.infoHash,
                trackers = source.trackers,
                fileIndex = source.fileIndex,
                fileHint = source.fileHint,
            )
            val server = StreamServer(stream, UUID.randomUUID().toString()).apply { start() }
            val item = MediaItem.Builder()
                .setUri(server.url)
                .apply { source.mimeType?.let(::setMimeType) }
                .setMediaMetadata(MediaMetadata.Builder().setTitle(title).build())
                .build()
            LocalTorrentPlayback(server, { stream.close() }, item)
        }

        is StreamSource.DirectUrl -> {
            val item = MediaItem.Builder()
                .setUri(source.url)
                .apply { source.mimeType?.let(::setMimeType) }
                .setMediaMetadata(MediaMetadata.Builder().setTitle(title).build())
                .build()
            DirectUrlPlayback(item)
        }
    }
}
