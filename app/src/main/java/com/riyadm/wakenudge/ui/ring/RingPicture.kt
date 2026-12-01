package com.riyadm.wakenudge.ui.ring

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import com.riyadm.wakenudge.domain.extras.RingScrim

private const val PICTURE_FADE_MS = 700

/**
 * The alarm's own picture behind the ring screen, cropped to fill it, under a dark scrim. The scrim is there in full from
 * the first frame the picture is ready (the screen switches to its dark colours at the same moment), and only the picture
 * fades in under it: whatever is below the scrim, the text keeps WCAG AA contrast (see [RingScrim]). Decorative, so
 * TalkBack does not announce it.
 */
@Composable
internal fun RingPictureBackdrop(picture: ImageBitmap?, intensified: Boolean, reduceMotion: Boolean, modifier: Modifier = Modifier) {
    // A picture that goes (the ring ended) goes at once, together with the dark colours.
    val bitmap = picture ?: return
    val alpha = remember(bitmap) { Animatable(0f) }
    LaunchedEffect(bitmap, reduceMotion) {
        if (reduceMotion) alpha.snapTo(1f) else alpha.animateTo(1f, tween(PICTURE_FADE_MS))
    }
    val scrim by animateColorAsState(Color(if (intensified) RingScrim.INTENSIFIED else RingScrim.PLAIN), tween(1200), label = "ringScrim")
    Box(modifier.fillMaxSize()) {
        Image(
            bitmap, contentDescription = null, contentScale = ContentScale.Crop,
            modifier = Modifier.fillMaxSize().graphicsLayer { this.alpha = alpha.value },
        )
        Box(Modifier.fillMaxSize().background(scrim.copy(alpha = RingScrim.ALPHA)))
    }
}
