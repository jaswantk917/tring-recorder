package io.github.jaswantk917.tring.recorder

import android.Manifest
import android.content.ContentUris
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.BitmapFactory
import android.provider.ContactsContract
import android.util.LruCache
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Person
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialShapes
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.toShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.setProgress
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.abs
import kotlin.math.sin

/** Lightweight in-memory cache of contact thumbnail photos, zero extra dependencies. */
internal object ContactPhotos {
    private val cache = LruCache<Long, ImageBitmap>(64)
    private val missing = ConcurrentHashMap.newKeySet<Long>()

    fun peek(contactId: Long): ImageBitmap? = cache.get(contactId)

    fun isKnownMissing(contactId: Long): Boolean = contactId in missing

    suspend fun load(context: Context, contactId: Long): ImageBitmap? {
        cache.get(contactId)?.let { return it }
        if (contactId in missing) return null
        if (context.checkSelfPermission(Manifest.permission.READ_CONTACTS) != PackageManager.PERMISSION_GRANTED) return null
        val bitmap = withContext(Dispatchers.IO) {
            runCatching {
                val uri = ContentUris.withAppendedId(ContactsContract.Contacts.CONTENT_URI, contactId)
                ContactsContract.Contacts.openContactPhotoInputStream(context.contentResolver, uri, false)?.use { stream ->
                    BitmapFactory.decodeStream(stream)?.asImageBitmap()
                }
            }.getOrNull()
        }
        if (bitmap != null) {
            cache.put(contactId, bitmap)
        } else {
            missing.add(contactId)
        }
        return bitmap
    }
}

/** The shape of a call: taller where someone was talking. Pure, so it can be tested. */
object Timeline {
    private const val REST = 0.1f

    fun bars(turns: List<Turn>?, lengthMs: Int, count: Int): FloatArray {
        if (turns.isNullOrEmpty() || lengthMs <= 0) return FloatArray(count) { REST }
        val each = lengthMs.toFloat() / count
        return FloatArray(count) { i ->
            val from = i * each
            val to = from + each
            val spoken = turns.sumOf { turn -> (minOf(to, turn.endMs.toFloat()) - maxOf(from, turn.startMs.toFloat())).coerceAtLeast(0f).toDouble() }.toFloat() / each
            // speech has a rhythm; the same call always draws the same shape
            val rhythm = 0.72f + 0.28f * abs(sin(i * 1.7f) * sin(i * 0.61f + 1f))
            (REST + (1f - REST) * spoken.coerceIn(0f, 1f) * rhythm).coerceIn(REST, 1f)
        }
    }
}

/** A person's mark: their contact photo in a circle if available, else a Cookie9Sided initial or figure. */
@Composable
internal fun Avatar(who: String, size: Dp, contactId: Long? = null, modifier: Modifier = Modifier) {
    val context = LocalContext.current
    val initialPhoto = remember(contactId) { contactId?.let(ContactPhotos::peek) }
    val photo by produceState(initialPhoto, contactId) {
        if (contactId == null) {
            value = null
        } else if (value == null && !ContactPhotos.isKnownMissing(contactId)) {
            value = ContactPhotos.load(context, contactId)
        }
    }
    if (photo != null) {
        Image(
            bitmap = photo!!,
            contentDescription = null,
            contentScale = ContentScale.Crop,
            modifier = modifier.size(size).clip(CircleShape),
        )
        return
    }
    val scheme = MaterialTheme.colorScheme
    val (fill, ink) = when (abs(who.hashCode() % 3)) {
        0 -> scheme.primaryContainer to scheme.onPrimaryContainer
        1 -> scheme.secondaryContainer to scheme.onSecondaryContainer
        else -> scheme.tertiaryContainer to scheme.onTertiaryContainer
    }
    val shape = MaterialShapes.Cookie9Sided.toShape()
    Box(modifier.size(size).clip(shape).background(fill), contentAlignment = Alignment.Center) {
        val initial = who.firstOrNull { it.isLetter() }
        if (initial != null) {
            Text(initial.uppercase(), color = ink, fontSize = (size.value * 0.4f).sp)
        } else {
            Icon(Icons.Rounded.Person, null, tint = ink, modifier = Modifier.size(size * 0.55f))
        }
    }
}

/** The call as a row of bars you can tap or drag through, with a one-time zero-text kinetic scrub wave. */
@Composable
internal fun VoiceTimeline(
    turns: List<Turn>?,
    lengthMs: Int,
    positionMs: Int,
    enabled: Boolean,
    onSeek: (Int) -> Unit,
    modifier: Modifier = Modifier,
    showScrubHint: Boolean = false,
    onUserScrub: () -> Unit = {},
) {
    val bars = remember(turns, lengthMs) { Timeline.bars(turns, lengthMs, BARS) }
    val played = MaterialTheme.colorScheme.primary
    val hintInk = MaterialTheme.colorScheme.primary.copy(alpha = 0.55f)
    val waiting = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.3f)
    val done = if (lengthMs > 0) (positionMs.toFloat() / lengthMs).coerceIn(0f, 1f) else 0f

    // One-time visual-only specular sweep across the waveform, teaching horizontal scrubbing with zero text.
    val currentPos = androidx.compose.runtime.rememberUpdatedState(positionMs)
    val hintSweep = remember { androidx.compose.animation.core.Animatable(0f) }
    val hintedThisSession = remember { androidx.compose.runtime.mutableStateOf(false) }
    val snapBack = MaterialTheme.motionScheme.fastSpatialSpec<Float>()
    androidx.compose.runtime.LaunchedEffect(showScrubHint, enabled) {
        if (showScrubHint && enabled && !hintedThisSession.value && currentPos.value == 0) {
            hintedThisSession.value = true
            kotlinx.coroutines.delay(550L)
            if (currentPos.value == 0) {
                hintSweep.animateTo(
                    0.32f,
                    androidx.compose.animation.core.spring(
                        dampingRatio = 0.72f,
                        stiffness = androidx.compose.animation.core.Spring.StiffnessMediumLow,
                    ),
                )
                hintSweep.animateTo(0f, snapBack)
            }
        }
    }

    Canvas(
        modifier.fillMaxWidth().height(56.dp)
            .semantics {
                progressBarRangeInfo = ProgressBarRangeInfo(done, 0f..1f)
                if (enabled) setProgress { to -> onUserScrub(); onSeek((to * lengthMs).toInt()); true }
            }
            .pointerInput(enabled, lengthMs) {
                if (enabled) detectTapGestures {
                    onUserScrub()
                    onSeek((it.x / size.width).coerceIn(0f, 1f).times(lengthMs).toInt())
                }
            }
            .pointerInput(enabled, lengthMs) {
                if (enabled) detectHorizontalDragGestures(
                    onDragStart = { onUserScrub() },
                ) { change, _ -> onSeek((change.position.x / size.width).coerceIn(0f, 1f).times(lengthMs).toInt()) }
            },
    ) {
        val step = size.width / BARS
        val width = step * 0.56f
        val peek = if (showScrubHint && done == 0f) hintSweep.value else 0f
        bars.forEachIndexed { i, bar ->
            val frac = (i + 0.5f) / BARS
            val height = size.height * bar
            val color = when {
                frac <= done -> played
                peek > 0.005f && frac <= peek -> hintInk
                else -> waiting
            }
            drawRoundRect(
                color = color,
                topLeft = Offset(i * step + (step - width) / 2, (size.height - height) / 2),
                size = Size(width, height),
                cornerRadius = CornerRadius(width / 2),
            )
        }
    }
}

private const val BARS = 44
