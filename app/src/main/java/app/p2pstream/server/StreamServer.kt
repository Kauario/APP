package app.p2pstream.server

import app.p2pstream.engine.TorrentStream
import fi.iki.elonen.NanoHTTPD
import java.io.InputStream

/**
 * Ponte HTTP local. Só escuta em 127.0.0.1, porta aleatória e URL com token,
 * para que outros apps do aparelho não consigam ler o stream.
 */
class StreamServer(
    private val stream: TorrentStream,
    private val token: String,
) : NanoHTTPD("127.0.0.1", 0) {

    val url: String get() = "http://127.0.0.1:$listeningPort/$token/video"

    override fun serve(session: IHTTPSession): Response {
        if (session.uri != "/$token/video") {
            return newFixedLengthResponse(Response.Status.FORBIDDEN, MIME_PLAINTEXT, "")
        }
        val size = stream.size
        var start = 0L
        var end = size - 1
        val range = session.headers["range"]?.let { Regex("""bytes=(\d*)-(\d*)""").matchEntire(it.trim()) }

        if (range != null) {
            val (s, e) = range.destructured
            when {
                s.isNotEmpty() -> {
                    start = s.toLong()
                    if (e.isNotEmpty()) end = minOf(e.toLong(), size - 1)
                }
                e.isNotEmpty() -> start = maxOf(0, size - e.toLong())
            }
        }
        if (start < 0 || start >= size || start > end) {
            return newFixedLengthResponse(Response.Status.RANGE_NOT_SATISFIABLE, MIME_PLAINTEXT, "").apply {
                addHeader("Content-Range", "bytes */$size")
            }
        }

        val length = end - start + 1
        val status = if (range != null) Response.Status.PARTIAL_CONTENT else Response.Status.OK
        return newFixedLengthResponse(status, stream.mime, TorrentInputStream(stream, start, length), length).apply {
            addHeader("Accept-Ranges", "bytes")
            if (range != null) addHeader("Content-Range", "bytes $start-$end/$size")
        }
    }
}

private class TorrentInputStream(
    private val stream: TorrentStream,
    private var pos: Long,
    private var remaining: Long,
) : InputStream() {
    @Volatile private var closed = false

    override fun read(): Int {
        val one = ByteArray(1)
        return if (read(one, 0, 1) <= 0) -1 else one[0].toInt() and 0xFF
    }

    override fun read(b: ByteArray, off: Int, len: Int): Int {
        if (remaining <= 0) return -1
        val n = stream.read(pos, b, off, minOf(len.toLong(), remaining).toInt()) { closed }
        if (n > 0) {
            pos += n
            remaining -= n
        }
        return n
    }

    override fun close() {
        closed = true
    }
}
