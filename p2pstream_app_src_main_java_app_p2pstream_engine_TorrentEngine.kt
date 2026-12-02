package app.p2pstream.engine

import android.content.Context
import com.frostwire.jlibtorrent.Priority
import com.frostwire.jlibtorrent.SessionManager
import com.frostwire.jlibtorrent.SessionParams
import com.frostwire.jlibtorrent.SettingsPack
import com.frostwire.jlibtorrent.TorrentHandle
import com.frostwire.jlibtorrent.TorrentInfo
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.Closeable
import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
import java.net.URLEncoder
import java.nio.ByteBuffer
import java.nio.channels.FileChannel

/**
 * Sessão P2P genérica. Suporta magnet links, infoHash + trackers e seleção flexível de arquivo.
 */
class TorrentEngine(context: Context) {
    private val session = SessionManager()
    private val cacheDir = File(context.cacheDir, "torrent-cache")

    @Synchronized
    fun start() {
        if (session.isRunning) return
        val pack = SettingsPack().apply {
            connectionsLimit(60)
            uploadRateLimit(256 * 1024)
        }
        session.start(SessionParams(pack))
    }

    suspend fun openMagnet(
        magnet: String,
        fileHint: String? = null,
        fileIndex: Int? = null,
        minFreeBytes: Long = 2L shl 30,
    ): TorrentStream = openInternal(
        magnet = magnet,
        fileIndex = fileIndex,
        fileHint = fileHint,
        minFreeBytes = minFreeBytes,
    )

    suspend fun openInfoHash(
        infoHash: String,
        trackers: List<String> = emptyList(),
        fileIndex: Int? = null,
        fileHint: String? = null,
        minFreeBytes: Long = 2L shl 30,
    ): TorrentStream {
        val trackerParams = trackers.joinToString("") { tr ->
            "&tr=${URLEncoder.encode(tr, "UTF-8")}"
        }
        val magnet = "magnet:?xt=urn:btih:${infoHash.trim()}$trackerParams"
        return openInternal(
            magnet = magnet,
            fileIndex = fileIndex,
            fileHint = fileHint,
            minFreeBytes = minFreeBytes,
        )
    }

    private suspend fun openInternal(
        magnet: String,
        fileIndex: Int?,
        fileHint: String?,
        minFreeBytes: Long,
    ): TorrentStream = withContext(Dispatchers.IO) {
        start()
        cacheDir.mkdirs()
        if (cacheDir.usableSpace < minFreeBytes) throw IOException("Espaço em disco insuficiente")

        val meta = session.fetchMagnet(magnet, 90, cacheDir)
            ?: throw IOException("Não foi possível obter os metadados (sem peers?)")
        val info = TorrentInfo.bdecode(meta)
        session.download(info, cacheDir)
        val handle = session.find(info.infoHash()) ?: throw IOException("Torrent não encontrado")

        val fs = info.files()
        val videoIndices = (0 until fs.numFiles())
            .filter { fs.filePath(it).substringAfterLast('.').lowercase() in VIDEO_EXT }

        val idx = when {
            fileIndex != null && fileIndex in 0 until fs.numFiles() -> fileIndex
            !fileHint.isNullOrBlank() -> videoIndices.firstOrNull {
                fs.filePath(it).contains(fileHint, ignoreCase = true)
            } ?: videoIndices.maxByOrNull { fs.fileSize(it) }
            else -> videoIndices.maxByOrNull { fs.fileSize(it) }
        } ?: throw IOException("Nenhum arquivo de vídeo no torrent")

        handle.prioritizeFiles(Array(fs.numFiles()) { if (it == idx) Priority.NORMAL else Priority.IGNORE })

        TorrentStream(handle, info, idx, File(cacheDir, fs.filePath(idx))).also { it.prepareHeadAndTail() }
    }

    fun stop() {
        if (session.isRunning) session.stop()
        cacheDir.deleteRecursively()
    }

    private companion object {
        val VIDEO_EXT = setOf("mp4", "mkv", "webm", "avi", "mov", "m4v")
    }
}

/** Visão "arquivo com acesso aleatório" de um vídeo dentro do torrent. */
class TorrentStream(
    private val handle: TorrentHandle,
    info: TorrentInfo,
    fileIndex: Int,
    private val file: File,
) : Closeable {

    private val fs = info.files()
    private val pieceLen = info.pieceLength()
    private val numPieces = info.numPieces()
    private val fileOffset = fs.fileOffset(fileIndex)
    val size: Long = fs.fileSize(fileIndex)
    val mime: String = when (file.extension.lowercase()) {
        "mkv" -> "video/x-matroska"
        "webm" -> "video/webm"
        "avi" -> "video/x-msvideo"
        else -> "video/mp4"
    }

    @Volatile private var closed = false
    @Volatile private var lastFocus = -1L
    private var channel: FileChannel? = null

    private fun pieceOf(pos: Long) = ((fileOffset + pos) / pieceLen).toInt()

    fun prepareHeadAndTail(headBytes: Long = 8L shl 20, tailBytes: Long = 4L shl 20) {
        val head = pieceOf(0)..pieceOf(minOf(headBytes, size) - 1)
        val tail = pieceOf(maxOf(0, size - tailBytes))..pieceOf(size - 1)
        for (p in head + tail) {
            handle.piecePriority(p, Priority.SEVEN)
            handle.setPieceDeadline(p, 200)
        }
    }

    private fun focus(pos: Long, windowPieces: Int = 40) {
        val jumped = lastFocus < 0 || pos < lastFocus || pos - lastFocus > 8L * pieceLen
        if (jumped) handle.clearPieceDeadlines()
        lastFocus = pos
        val first = pieceOf(pos)
        for (i in 0 until windowPieces) {
            val p = first + i
            if (p >= numPieces) break
            if (!handle.havePiece(p)) handle.setPieceDeadline(p, 300 + i * 250)
        }
    }

    fun read(pos: Long, buf: ByteArray, off: Int, len: Int, cancelled: () -> Boolean): Int {
        if (pos >= size) return -1
        focus(pos)
        val piece = pieceOf(pos)
        val giveUp = System.currentTimeMillis() + 90_000
        while (!handle.havePiece(piece)) {
            if (closed || cancelled()) throw IOException("cancelado")
            if (System.currentTimeMillis() > giveUp) throw IOException("timeout aguardando peça $piece")
            Thread.sleep(100)
        }
        val pieceEndInFile = (piece + 1).toLong() * pieceLen - fileOffset
        val n = minOf(len.toLong(), size - pos, pieceEndInFile - pos).toInt()
        val ch = channel ?: synchronized(this) {
            channel ?: RandomAccessFile(file, "r").channel.also { channel = it }
        }
        val read = ch.read(ByteBuffer.wrap(buf, off, n), pos)
        if (read < 0) throw IOException("EOF inesperado")
        return read
    }

    override fun close() {
        closed = true
        runCatching { channel?.close() }
    }
}
