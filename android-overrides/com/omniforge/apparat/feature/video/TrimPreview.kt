package com.omniforge.apparat.feature.video

import androidx.compose.ui.res.stringResource
import com.omniforge.apparat.R
import android.media.MediaMetadataRetriever
import android.net.Uri
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

/**
 * Preview for the Trim screen: the frame under whichever handle moved, a strip of frames with the
 * cut-away parts dimmed, and a two-handle slider. Desktop has no video player, so unlike the
 * Android preview it shows frames (from FFmpeg) instead of playing the selection.
 */
@Composable
fun TrimPreview(
    uri: Uri,
    range: ClosedFloatingPointRange<Float>,
    totalSec: Float,
    accentColor: Color,
    onRangeChange: (ClosedFloatingPointRange<Float>) -> Unit
) {
    val context = LocalContext.current
    var positionSec by remember(uri) { mutableFloatStateOf(range.start) }
    var frame by remember(uri) { mutableStateOf<ImageBitmap?>(null) }

    // Show the frame under whichever handle moved.
    var lastRange by remember(uri) { mutableStateOf(range) }
    LaunchedEffect(uri, range) {
        val moved = if (range.start == lastRange.start && range.endInclusive != lastRange.endInclusive) {
            range.endInclusive
        } else range.start
        lastRange = range
        positionSec = moved
        // A drag sends a new range every few milliseconds; grab a frame once it settles.
        delay(150)
        val grabbed = withContext(Dispatchers.IO) {
            val retriever = MediaMetadataRetriever()
            try {
                retriever.setDataSource(context, uri)
                retriever.getScaledFrameAtTime((moved * 1_000_000).toLong(), MediaMetadataRetriever.OPTION_CLOSEST, 960, 540)
            } catch (_: Exception) {
                null
            } finally {
                retriever.release()
            }
        }
        if (grabbed != null) frame = grabbed.asImageBitmap()
    }

    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .aspectRatio(16f / 9f)
                .clip(RoundedCornerShape(8.dp))
                .background(Color.Black)
        ) {
            frame?.let {
                Image(bitmap = it, contentDescription = null, contentScale = ContentScale.Fit, modifier = Modifier.fillMaxSize())
            }
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = androidx.compose.ui.Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Text(
                text = trimClock(positionSec),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurface
            )
            Spacer(modifier = Modifier.weight(1f))
            Text(
                text = stringResource(R.string.trim_range_summary, trimClock(range.start), trimClock(range.endInclusive), trimFieldText(range.endInclusive - range.start)),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }

        ThumbnailStrip(
            uri = uri,
            range = range,
            totalSec = totalSec,
            positionSec = positionSec,
            accentColor = accentColor
        )

        val trimRangeDescription = stringResource(R.string.trim_range_desc)
        // The slider keeps its own unrounded position. Fed back the fields' tenth-of-a-second values
        // on every move, a quick drag stopped well short of the pointer.
        var sliderRange by remember(totalSec) { mutableStateOf(range) }
        LaunchedEffect(range) {
            if (kotlin.math.abs(sliderRange.start - range.start) > 0.051f ||
                kotlin.math.abs(sliderRange.endInclusive - range.endInclusive) > 0.051f
            ) sliderRange = range
        }
        RangeSlider(
            value = sliderRange,
            onValueChange = {
                sliderRange = it
                onRangeChange(it)
            },
            valueRange = 0f..totalSec,
            colors = SliderDefaults.colors(
                thumbColor = accentColor,
                activeTrackColor = accentColor,
                inactiveTrackColor = MaterialTheme.colorScheme.surfaceVariant
            ),
            modifier = Modifier.semantics { contentDescription = trimRangeDescription }
        )
    }
}

@Composable
private fun ThumbnailStrip(
    uri: Uri,
    range: ClosedFloatingPointRange<Float>,
    totalSec: Float,
    positionSec: Float,
    accentColor: Color
) {
    val context = LocalContext.current
    val frames = remember(uri, totalSec) { mutableStateListOf<ImageBitmap?>().apply { repeat(TRIM_THUMBNAIL_COUNT) { add(null) } } }
    LaunchedEffect(uri, totalSec) {
        val retriever = MediaMetadataRetriever()
        try {
            withContext(Dispatchers.IO) { retriever.setDataSource(context, uri) }
            trimThumbnailTimesUs(totalSec).forEachIndexed { i, timeUs ->
                val frame = withContext(Dispatchers.IO) {
                    retriever.getScaledFrameAtTime(timeUs, MediaMetadataRetriever.OPTION_CLOSEST, 160, 160)
                }
                frames[i] = frame?.asImageBitmap()
            }
        } catch (_: Exception) {
            // Unreadable video: the strip stays empty and the trim itself reports the problem.
        } finally {
            retriever.release()
        }
    }

    Box(
        modifier = Modifier
            .fillMaxWidth()
            // Line the strip up with the slider's track, which starts half a thumb (4 dp) in.
            .padding(horizontal = 2.dp)
            .height(48.dp)
            .clip(RoundedCornerShape(6.dp))
            .background(MaterialTheme.colorScheme.surfaceVariant)
    ) {
        Row(modifier = Modifier.fillMaxSize()) {
            frames.forEach { frame ->
                Box(modifier = Modifier.weight(1f).fillMaxHeight()) {
                    if (frame != null) {
                        Image(
                            bitmap = frame,
                            contentDescription = null,
                            contentScale = ContentScale.Crop,
                            modifier = Modifier.fillMaxSize()
                        )
                    }
                }
            }
        }
        Canvas(modifier = Modifier.fillMaxSize()) {
            if (totalSec <= 0f) return@Canvas
            val x0 = size.width * (range.start / totalSec)
            val x1 = size.width * (range.endInclusive / totalSec)
            val dim = Color.Black.copy(alpha = 0.6f)
            drawRect(dim, size = Size(x0, size.height))
            drawRect(dim, topLeft = Offset(x1, 0f), size = Size(size.width - x1, size.height))
            val stroke = 2.dp.toPx()
            drawRect(
                accentColor,
                topLeft = Offset(x0 + stroke / 2, stroke / 2),
                size = Size((x1 - x0 - stroke).coerceAtLeast(0f), size.height - stroke),
                style = Stroke(stroke)
            )
            val px = size.width * (positionSec / totalSec).coerceIn(0f, 1f)
            drawLine(Color.White, Offset(px, 0f), Offset(px, size.height), strokeWidth = stroke)
        }
    }
}
