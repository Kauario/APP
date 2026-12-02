package app.p2pstream.catalog

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/** Modelo genérico de add-on (JSON), sem regras de domínio acopladas ao núcleo. */
@Serializable
data class Addon(
    val id: String,
    val name: String,
    val version: Int = 1,
    val description: String? = null,
    val baseUrl: String? = null,
    val types: List<String> = emptyList(),
    val items: List<Item> = emptyList(),
    val metadata: Map<String, String> = emptyMap(),
)

@Serializable
data class Item(
    val id: String,
    val title: String,
    val type: String = "movie",
    val year: Int? = null,
    val poster: String? = null,
    val streams: List<StreamSource> = emptyList(),
    val metadata: Map<String, String> = emptyMap(),
)

@Serializable
sealed interface StreamSource {
    val label: String?
    val mimeType: String?
    val headers: Map<String, String>

    @Serializable
    @SerialName("magnet")
    data class Magnet(
        val uri: String,
        val fileHint: String? = null,
        override val label: String? = null,
        override val mimeType: String? = null,
        override val headers: Map<String, String> = emptyMap(),
    ) : StreamSource

    @Serializable
    @SerialName("torrent")
    data class TorrentHash(
        val infoHash: String,
        val trackers: List<String> = emptyList(),
        val fileIndex: Int? = null,
        val fileHint: String? = null,
        override val label: String? = null,
        override val mimeType: String? = null,
        override val headers: Map<String, String> = emptyMap(),
    ) : StreamSource

    @Serializable
    @SerialName("url")
    data class DirectUrl(
        val url: String,
        override val label: String? = null,
        override val mimeType: String? = null,
        override val headers: Map<String, String> = emptyMap(),
    ) : StreamSource
}

fun interface CatalogProcessor {
    fun process(addon: Addon): Addon
}

class CatalogParser(
    private val processors: List<CatalogProcessor> = emptyList(),
) {
    private val json = Json {
        ignoreUnknownKeys = true
        classDiscriminator = "kind"
    }

    fun parse(text: String): Addon {
        val decoded = json.decodeFromString(Addon.serializer(), text)
        return processors.fold(decoded) { current, processor -> processor.process(current) }
    }

    fun encodeSource(source: StreamSource): String =
        json.encodeToString(StreamSource.serializer(), source)

    fun decodeSource(raw: String): StreamSource =
        json.decodeFromString(StreamSource.serializer(), raw)
}
