package dev.bunnyloader.ui

import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.res.imageResource
import androidx.compose.ui.unit.dp
import dev.bunnyloader.R
import kotlinx.coroutines.delay

const val DISCORD_URL = "https://discord.gg/uPFkuJXMJz"

@Composable
fun DiscordCard(modifier: Modifier = Modifier) {
    val uriHandler = LocalUriHandler.current
    val isPaused = LocalAnimationsPaused.current
    val paused by remember(isPaused) { derivedStateOf { isPaused() } }
    // Steps 0,1,2,1 every 450ms: same bob, no infinite transition ticking
    // at vsync while hidden or scrolling.
    var lift by remember { mutableIntStateOf(0) }
    LaunchedEffect(paused) {
        if (paused) {
            lift = 0
        } else {
            val steps = intArrayOf(0, 1, 2, 1)
            var i = 0
            while (true) {
                delay(450)
                i = (i + 1) % steps.size
                lift = steps[i]
            }
        }
    }
    val step = with(LocalDensity.current) { 1.dp.toPx() }
    PixelCard(modifier.fillMaxWidth(), fill = Bl.Discord, onClick = {
        runCatching { uriHandler.openUri(DISCORD_URL) }
    }) {
        Row(Modifier.fillMaxWidth().padding(10.dp), verticalAlignment = Alignment.CenterVertically) {
            Box(
                Modifier.size(68.dp, 52.dp).pixelPanel(fill = Bl.DiscordDeep, raised = false),
                contentAlignment = Alignment.Center,
            ) {
                Image(
                    bitmap = pixelImage(R.drawable.ic_discord),
                    contentDescription = "Discord",
                    filterQuality = FilterQuality.None,
                    modifier = Modifier.size(52.dp, 36.dp).graphicsLayer {
                        translationY = -lift * step
                    },
                )
            }
            Column(Modifier.weight(1f).padding(horizontal = 12.dp)) {
                PixelText(tr("JoinOurDiscord"), size = Ts.Item, color = Bl.Text)
                PixelText(tr("DiscordDescription"),
                    size = Ts.Small, color = Bl.DiscordText)
            }
            Row(
                Modifier.pixelPanel(fill = Bl.DiscordDeep)
                    .padding(start = 10.dp, end = 6.dp, top = 6.dp, bottom = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                PixelText(tr("Join"), size = Ts.Small, color = Bl.PressedText)
                PixelIcon(R.drawable.ic_seta_esq, 14.dp, Modifier.padding(start = 4.dp).rotate(180f))
            }
        }
    }
}
