@file:OptIn(androidx.compose.animation.ExperimentalSharedTransitionApi::class)

package com.lyricssync.app.ui

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedContentScope
import androidx.compose.animation.SharedTransitionLayout
import androidx.compose.animation.SharedTransitionScope
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.blur
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp

/** Reusable mini-player/full-player container transform. Host playback state remains the source of truth. */
@Composable
fun ContainerTransformPlayer(
    artwork: Painter,
    title: String,
    artist: String,
    lyrics: String,
    isPlaying: Boolean,
    onPlayPause: () -> Unit,
    modifier: Modifier = Modifier,
    onNext: () -> Unit = {},
    onPrevious: () -> Unit = {},
    onSeek: (Float) -> Unit = {},
    progress: Float = 0f,
) {
    var expanded by remember { mutableStateOf(false) }
    SharedTransitionLayout(modifier = modifier.fillMaxSize()) {
        AnimatedContent(
            targetState = expanded,
            label = "mini-full-player",
            transitionSpec = {
                fadeIn(animationSpec = spring(dampingRatio = 0.9f, stiffness = Spring.StiffnessMediumLow)) togetherWith
                    fadeOut(animationSpec = spring(dampingRatio = 0.9f, stiffness = Spring.StiffnessMediumLow))
            }
        ) { full ->
            if (full) {
                FullScreenPlayer(
                    artwork, title, artist, lyrics, isPlaying, progress,
                    onPlayPause, onPrevious, onNext, onSeek,
                    onCollapse = { expanded = false },
                    sharedScope = this@SharedTransitionLayout,
                    animatedScope = this,
                )
            } else {
                MiniPlayer(
                    artwork, title, artist, isPlaying,
                    onPlayPause = onPlayPause,
                    onExpand = { expanded = true },
                    sharedScope = this@SharedTransitionLayout,
                    animatedScope = this,
                )
            }
        }
    }
}

@Composable
private fun MiniPlayer(
    artwork: Painter, title: String, artist: String, playing: Boolean,
    onPlayPause: () -> Unit, onExpand: () -> Unit,
    sharedScope: SharedTransitionScope,
    animatedScope: AnimatedContentScope,
) {
    Surface(
        modifier = Modifier.fillMaxWidth().height(76.dp),
        color = MaterialTheme.colorScheme.surface,
        tonalElevation = 6.dp,
        onClick = onExpand,
    ) {
        Row(Modifier.padding(horizontal = 12.dp), verticalAlignment = Alignment.CenterVertically) {
            with(sharedScope) {
                Image(
                    painter = artwork, contentDescription = null, contentScale = ContentScale.Crop,
                    modifier = Modifier.sharedElement(
                        rememberSharedContentState(key = "player-art"), animatedScope,
                        boundsTransform = { _, _ -> spring(dampingRatio = 0.8f, stiffness = Spring.StiffnessMediumLow) },
                    ).size(52.dp).clip(RoundedCornerShape(8.dp)),
                )
            }
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.Center) {
                SharedText(title, "player-title", sharedScope, animatedScope, true)
                SharedText(artist, "player-artist", sharedScope, animatedScope, false)
            }
            IconButton(onClick = onPlayPause) {
                Text(if (playing) "Ⅱ" else "▶", style = MaterialTheme.typography.titleLarge)
            }
        }
    }
}

@Composable
private fun FullScreenPlayer(
    artwork: Painter, title: String, artist: String, lyrics: String, playing: Boolean, progress: Float,
    onPlayPause: () -> Unit, onPrevious: () -> Unit, onNext: () -> Unit, onSeek: (Float) -> Unit,
    onCollapse: () -> Unit,
    sharedScope: SharedTransitionScope,
    animatedScope: AnimatedContentScope,
) {
    val layerAlpha by animateFloatAsState(1f, animationSpec = spring(dampingRatio = 0.8f, stiffness = Spring.StiffnessMediumLow), label = "backdrop-alpha")
    Column(
        Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background)
            .windowInsetsPadding(WindowInsets.navigationBars),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        // Blurred artwork duplicate, clipped as a full-bleed backdrop, with a strong readability scrim.
        Box(Modifier.fillMaxWidth().weight(0.45f)) {
            Image(artwork, null, contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize().blur(36.dp).alpha(0.58f * layerAlpha))
            Box(Modifier.fillMaxSize().background(Color.Black.copy(alpha = 0.62f)))
            Row(
                Modifier.fillMaxWidth().padding(18.dp).pointerInput(Unit) {
                    var dragDistance = 0f
                    detectVerticalDragGestures(
                        onVerticalDrag = { _, amount -> dragDistance += amount },
                        onDragEnd = { if (dragDistance > 72.dp.toPx()) onCollapse(); dragDistance = 0f },
                        onDragCancel = { dragDistance = 0f },
                    )
                },
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text("⌄", color = Color.White, style = MaterialTheme.typography.headlineMedium)
                Spacer(Modifier.width(12.dp))
                Text("Now playing", color = Color.White, style = MaterialTheme.typography.titleMedium)
            }
        }
        with(sharedScope) {
            Image(
                artwork, null, contentScale = ContentScale.Crop,
                modifier = Modifier.sharedElement(
                    rememberSharedContentState(key = "player-art"), animatedScope,
                    boundsTransform = { _, _ -> spring(dampingRatio = 0.8f, stiffness = Spring.StiffnessMediumLow) },
                ).padding(horizontal = 28.dp).fillMaxWidth().weight(0.62f)
                    .clip(RoundedCornerShape(20.dp)),
            )
        }
        Spacer(Modifier.height(20.dp))
        Column(Modifier.fillMaxWidth().padding(horizontal = 28.dp)) {
            SharedText(title, "player-title", sharedScope, animatedScope, true)
            SharedText(artist, "player-artist", sharedScope, animatedScope, false)
            Spacer(Modifier.height(12.dp))
            Slider(value = progress.coerceIn(0f, 1f), onValueChange = onSeek)
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.Center, verticalAlignment = Alignment.CenterVertically) {
                IconButton(onClick = onPrevious) { Text("|◀") }
                IconButton(onClick = onPlayPause) { Text(if (playing) "Ⅱ" else "▶", style = MaterialTheme.typography.headlineMedium) }
                IconButton(onClick = onNext) { Text("▶|") }
            }
            // Controls and lyrics trail behind the shared artwork's spring expansion.
            Spacer(Modifier.height(8.dp))
            Text(lyrics.ifBlank { "Lyrics will appear here" },
                Modifier.fillMaxWidth().weight(1f).padding(top = 12.dp).alpha(layerAlpha),
                style = MaterialTheme.typography.bodyLarge,
                maxLines = 8, overflow = TextOverflow.Ellipsis)
        }
    }
}

@Composable
private fun SharedText(
    text: String, key: String, sharedScope: SharedTransitionScope,
    animatedScope: AnimatedContentScope, primary: Boolean,
) {
    with(sharedScope) {
        Text(
            text = text,
            modifier = Modifier.sharedBounds(
                rememberSharedContentState(key = key), animatedScope,
                boundsTransform = { _, _ -> spring(dampingRatio = 0.8f, stiffness = Spring.StiffnessMediumLow) },
                resizeMode = SharedTransitionScope.ResizeMode.ScaleToBounds(),
            ),
            style = if (primary) MaterialTheme.typography.titleLarge else MaterialTheme.typography.bodyMedium,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

