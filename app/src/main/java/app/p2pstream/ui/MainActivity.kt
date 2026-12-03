package app.p2pstream.ui

import android.content.ComponentName
import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.media3.common.Player
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import androidx.media3.ui.PlayerView
import app.p2pstream.catalog.Addon
import app.p2pstream.catalog.CatalogParser
import app.p2pstream.catalog.Item
import app.p2pstream.extensions.openlicense.OpenLicensePolicy
import app.p2pstream.service.StreamingService
import com.google.common.util.concurrent.MoreExecutors

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            MaterialTheme(colorScheme = darkColorScheme()) {
                Surface(modifier = Modifier.fillMaxSize()) {
                    CatalogScreen()
                }
            }
        }
    }
}

@Composable
fun CatalogScreen() {
    val context = LocalContext.current
    var enforceOpenLicense by remember { mutableStateOf(false) }
    var playerController by remember { mutableStateOf<Player?>(null) }
    var nowPlaying by remember { mutableStateOf<String?>(null) }

    val parser = remember(enforceOpenLicense) {
        if (enforceOpenLicense) {
            CatalogParser(processors = listOf(OpenLicensePolicy()))
        } else {
            CatalogParser()
        }
    }

    val addon: Addon? = remember(parser) {
        runCatching {
            val raw = context.assets.open("catalog.json").bufferedReader().use { it.readText() }
            parser.parse(raw)
        }.getOrNull()
    }

    DisposableEffect(context) {
        val token = SessionToken(context, ComponentName(context, StreamingService::class.java))
        val future = MediaController.Builder(context, token).buildAsync()
        future.addListener(
            { runCatching { playerController = future.get() } },
            MoreExecutors.directExecutor()
        )
        onDispose {
            MediaController.releaseFuture(future)
            playerController = null
        }
    }

    Column(modifier = Modifier.fillMaxSize().padding(16.dp)) {
        Text(
            text = addon?.name ?: "P2PStream",
            style = MaterialTheme.typography.headlineSmall
        )

        Spacer(modifier = Modifier.height(8.dp))

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Text(
                text = "Extensão: filtrar apenas licenças abertas",
                style = MaterialTheme.typography.bodyMedium,
                modifier = Modifier.weight(1f)
            )
            Switch(
                checked = enforceOpenLicense,
                onCheckedChange = { enforceOpenLicense = it }
            )
        }

        if (nowPlaying != null) {
            Spacer(modifier = Modifier.height(12.dp))
            Text(text = "Reproduzindo: $nowPlaying", style = MaterialTheme.typography.labelLarge)
            Spacer(modifier = Modifier.height(8.dp))
            AndroidView(
                factory = { ctx ->
                    PlayerView(ctx).apply {
                        useController = true
                        player = playerController
                    }
                },
                update = { view -> view.player = playerController },
                modifier = Modifier
                    .fillMaxWidth()
                    .height(210.dp)
            )
        }

        Spacer(modifier = Modifier.height(12.dp))

        val items = addon?.items.orEmpty()
        LazyColumn(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            items(items, key = { it.id }) { item ->
                CatalogItemCard(item = item) {
                    val source = item.streams.firstOrNull() ?: return@CatalogItemCard
                    val encoded = parser.encodeSource(source)
                    nowPlaying = item.title
                    val intent = Intent(context, StreamingService::class.java).apply {
                        action = StreamingService.ACTION_PLAY
                        putExtra(StreamingService.EXTRA_SOURCE_JSON, encoded)
                        putExtra(StreamingService.EXTRA_TITLE, item.title)
                    }
                    context.startService(intent)
                }
            }
        }
    }
}

@Composable
private fun CatalogItemCard(item: Item, onClick: () -> Unit) {
    Card(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
    ) {
        Column(modifier = Modifier.padding(14.dp)) {
            Text(text = item.title, style = MaterialTheme.typography.titleMedium)
            val subtitle = listOfNotNull(
                item.year?.toString(),
                item.metadata["license"]
            ).joinToString(" • ")
            if (subtitle.isNotBlank()) {
                Spacer(modifier = Modifier.height(4.dp))
                Text(text = subtitle, style = MaterialTheme.typography.bodySmall)
            }
        }
    }
}
