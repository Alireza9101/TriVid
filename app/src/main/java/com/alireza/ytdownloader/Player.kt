package com.alireza.ytdownloader

import android.app.Activity
import android.content.pm.ActivityInfo
import android.graphics.Bitmap
import android.media.MediaPlayer
import android.net.Uri
import android.view.SurfaceHolder
import android.view.SurfaceView
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import java.net.URL

private val SPEEDS = listOf(0.5f, 0.75f, 1f, 1.25f, 1.5f, 2f)

/**
 * Full in-app player for library items, built on the platform MediaPlayer
 * (no extra dependency): play/pause, seek bar, elapsed/remaining time,
 * ±10s, playback speed, repeat, mute, fullscreen with rotation, and cover
 * art for audio. The file itself stays in Downloads.
 */
@Composable
fun PlayerScreen(item: LibraryItem, onClose: () -> Unit) {
    val t = LocalStrings.current
    val context = LocalContext.current
    val view = LocalView.current
    val palette = paletteOf(item.platform)

    val player = remember(item.key) { MediaPlayer() }
    var prepared by remember(item.key) { mutableStateOf(false) }
    var playing by remember(item.key) { mutableStateOf(false) }
    var error by remember(item.key) { mutableStateOf(false) }
    var positionMs by remember(item.key) { mutableLongStateOf(0L) }
    var durationMs by remember(item.key) { mutableLongStateOf(item.durationMs) }
    var speedIndex by remember(item.key) { mutableIntStateOf(2) }
    var repeat by remember(item.key) { mutableStateOf(false) }
    var muted by remember(item.key) { mutableStateOf(false) }
    var fullscreen by remember(item.key) { mutableStateOf(false) }
    var controlsVisible by remember(item.key) { mutableStateOf(true) }
    var videoAspect by remember(item.key) { mutableFloatStateOf(16f / 9f) }
    var scrubbing by remember(item.key) { mutableStateOf<Float?>(null) }
    var cover by remember(item.key) { mutableStateOf<Bitmap?>(null) }

    fun applyFullscreen(on: Boolean) {
        fullscreen = on
        val activity = context as? Activity ?: return
        activity.requestedOrientation = if (on) {
            ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
        } else {
            ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
        }
        runCatching {
            val controller = WindowCompat.getInsetsController(activity.window, view)
            if (on) controller.hide(WindowInsetsCompat.Type.systemBars())
            else controller.show(WindowInsetsCompat.Type.systemBars())
        }
    }

    BackHandler {
        if (fullscreen) applyFullscreen(false) else onClose()
    }

    DisposableEffect(item.key) {
        view.keepScreenOn = true
        runCatching {
            player.setDataSource(context, Uri.parse(item.uri))
            player.setOnPreparedListener { mp ->
                durationMs = mp.duration.toLong().coerceAtLeast(0)
                prepared = true
                mp.start()
                playing = true
            }
            player.setOnCompletionListener {
                if (!repeat) {
                    playing = false
                    positionMs = durationMs
                    controlsVisible = true
                }
            }
            player.setOnErrorListener { _, _, _ ->
                error = true
                playing = false
                true
            }
            player.setOnVideoSizeChangedListener { _, width, height ->
                if (width > 0 && height > 0) videoAspect = width.toFloat() / height
            }
            player.prepareAsync()
        }.onFailure { error = true }
        onDispose {
            view.keepScreenOn = false
            runCatching { player.stop() }
            runCatching { player.release() }
            val activity = context as? Activity
            if (activity != null) {
                activity.requestedOrientation =
                    ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
                runCatching {
                    WindowCompat.getInsetsController(activity.window, view)
                        .show(WindowInsetsCompat.Type.systemBars())
                }
            }
        }
    }

    // Cover art: MediaStore thumbnail first, then the stored remote thumb.
    LaunchedEffect(item.key) {
        cover = withContext(Dispatchers.IO) {
            runCatching {
                context.contentResolver.loadThumbnail(
                    Uri.parse(item.uri), android.util.Size(640, 640), null
                )
            }.getOrNull() ?: item.thumbnailUrl.takeIf { it.isNotBlank() }?.let { url ->
                runCatching {
                    URL(url).openStream().use {
                        android.graphics.BitmapFactory.decodeStream(it)
                    }
                }.getOrNull()
            }
        }
    }

    LaunchedEffect(prepared, playing) {
        while (prepared) {
            if (scrubbing == null) {
                positionMs = runCatching { player.currentPosition.toLong() }
                    .getOrDefault(positionMs)
            }
            delay(250)
        }
    }

    // Auto-hide video controls while playing; tap brings them back.
    LaunchedEffect(controlsVisible, playing, item.audioOnly) {
        if (controlsVisible && playing && !item.audioOnly) {
            delay(3500)
            controlsVisible = false
        }
    }

    fun togglePlay() {
        if (!prepared || error) return
        runCatching {
            if (player.isPlaying) {
                player.pause(); playing = false
            } else {
                if (durationMs > 0 && positionMs >= durationMs - 300) {
                    player.seekTo(0); positionMs = 0
                }
                player.start(); playing = true
            }
        }
    }

    fun seekBy(deltaMs: Long) {
        if (!prepared) return
        val target = (positionMs + deltaMs).coerceIn(0, durationMs.coerceAtLeast(0))
        runCatching { player.seekTo(target.toInt()) }
        positionMs = target
    }

    Box(
        Modifier.fillMaxSize().background(Color.Black)
            .clickable { controlsVisible = !controlsVisible }
    ) {
        if (!item.audioOnly) {
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                AndroidView(
                    factory = { ctx ->
                        SurfaceView(ctx).apply {
                            holder.addCallback(object : SurfaceHolder.Callback {
                                override fun surfaceCreated(holder: SurfaceHolder) {
                                    runCatching { player.setSurface(holder.surface) }
                                }
                                override fun surfaceChanged(
                                    holder: SurfaceHolder, format: Int,
                                    width: Int, height: Int
                                ) = Unit
                                override fun surfaceDestroyed(holder: SurfaceHolder) {
                                    runCatching { player.setSurface(null) }
                                }
                            })
                        }
                    },
                    modifier = if (fullscreen) {
                        Modifier.fillMaxSize()
                    } else {
                        Modifier.fillMaxWidth().aspectRatio(videoAspect)
                    }
                )
            }
        } else {
            Column(
                Modifier.fillMaxSize().statusBarsPadding().navigationBarsPadding()
                    .padding(horizontal = 28.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.Center
            ) {
                Box(
                    Modifier.size(240.dp).clip(RoundedCornerShape(28.dp))
                        .background(
                            Brush.linearGradient(
                                listOf(
                                    palette.accent.copy(alpha = 0.35f),
                                    Color.White.copy(alpha = 0.06f)
                                )
                            )
                        )
                        .border(1.dp, Color.White.copy(alpha = 0.16f), RoundedCornerShape(28.dp)),
                    contentAlignment = Alignment.Center
                ) {
                    val art = cover
                    if (art != null) {
                        Image(
                            art.asImageBitmap(), contentDescription = null,
                            modifier = Modifier.fillMaxSize(),
                            contentScale = ContentScale.Crop
                        )
                    } else {
                        GlyphIcon(Glyph.MUSIC, palette.accentSoft, Modifier.size(84.dp))
                    }
                }
                Spacer(Modifier.height(22.dp))
                Text(
                    item.title, fontSize = 18.sp, fontWeight = FontWeight.ExtraBold,
                    color = InkPrimary, maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
                Spacer(Modifier.height(6.dp))
                Text(
                    item.platform.label(t.lang), fontSize = 13.sp, color = InkMuted
                )
            }
        }

        if (!prepared && !error) {
            CircularProgressIndicator(
                Modifier.align(Alignment.Center).size(46.dp),
                color = palette.accent, strokeWidth = 4.dp
            )
        }

        if (error) {
            Box(
                Modifier.align(Alignment.Center).padding(horizontal = 28.dp)
                    .clip(RoundedCornerShape(20.dp))
                    .background(Color.White.copy(alpha = 0.08f))
                    .border(1.dp, Color(0xFFFF5C6C).copy(alpha = 0.45f), RoundedCornerShape(20.dp))
                    .padding(18.dp)
            ) {
                Text(t.playerError, fontSize = 14.sp, color = InkPrimary, lineHeight = 22.sp)
            }
        }

        AnimatedVisibility(
            visible = controlsVisible,
            enter = fadeIn(), exit = fadeOut(),
            modifier = Modifier.fillMaxSize()
        ) {
            Box(Modifier.fillMaxSize()) {
                // Top bar: title + close
                Row(
                    Modifier.fillMaxWidth().statusBarsPadding()
                        .background(
                            Brush.verticalGradient(
                                listOf(Color.Black.copy(alpha = 0.65f), Color.Transparent)
                            )
                        )
                        .padding(horizontal = 16.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    Column(Modifier.weight(1f)) {
                        Text(
                            item.title, fontSize = 15.sp,
                            fontWeight = FontWeight.ExtraBold, color = Color.White,
                            maxLines = 1, overflow = TextOverflow.Ellipsis
                        )
                        Text(
                            listOf(
                                item.platform.label(t.lang),
                                if (item.audioOnly) t.audioWord else t.videoWord,
                                formatBytes(item.sizeBytes)
                            ).filter { it.isNotBlank() }.joinToString(" • "),
                            fontSize = 12.sp, color = Color.White.copy(alpha = 0.75f)
                        )
                    }
                    PlayerIconButton(
                        glyph = Glyph.CLEAR, description = t.playerClose
                    ) { onClose() }
                }

                // Centre play/pause
                if (prepared && !error) {
                    Box(
                        Modifier.align(Alignment.Center).size(76.dp)
                            .clip(CircleShape)
                            .background(Color.Black.copy(alpha = 0.45f))
                            .border(1.dp, Color.White.copy(alpha = 0.35f), CircleShape)
                            .semantics {
                                contentDescription =
                                    if (playing) t.playerPause else t.playerPlay
                                role = Role.Button
                            }
                            .clickable { togglePlay() },
                        contentAlignment = Alignment.Center
                    ) {
                        GlyphIcon(
                            if (playing) Glyph.PAUSE else Glyph.PLAY,
                            Color.White, Modifier.size(34.dp)
                        )
                    }
                }

                // Bottom controls
                Column(
                    Modifier.align(Alignment.BottomCenter).fillMaxWidth()
                        .background(
                            Brush.verticalGradient(
                                listOf(Color.Transparent, Color.Black.copy(alpha = 0.72f))
                            )
                        )
                        .navigationBarsPadding()
                        .padding(horizontal = 16.dp, vertical = 10.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    val shownMs = scrubbing?.let { (it * durationMs).toLong() } ?: positionMs
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Text(
                            formatClock(shownMs, t.lang),
                            fontSize = 12.5.sp, color = Color.White,
                            modifier = Modifier.widthIn(min = 44.dp)
                        )
                        Slider(
                            value = if (durationMs > 0) {
                                (shownMs.toFloat() / durationMs).coerceIn(0f, 1f)
                            } else 0f,
                            onValueChange = { scrubbing = it },
                            onValueChangeFinished = {
                                val target = ((scrubbing ?: 0f) * durationMs).toLong()
                                runCatching { player.seekTo(target.toInt()) }
                                positionMs = target
                                scrubbing = null
                            },
                            enabled = prepared && durationMs > 0,
                            colors = SliderDefaults.colors(
                                thumbColor = palette.accent,
                                activeTrackColor = palette.accent,
                                inactiveTrackColor = Color.White.copy(alpha = 0.30f)
                            ),
                            modifier = Modifier.weight(1f)
                        )
                        Text(
                            "-" + formatClock(
                                (durationMs - shownMs).coerceAtLeast(0), t.lang
                            ),
                            fontSize = 12.5.sp, color = Color.White.copy(alpha = 0.85f),
                            modifier = Modifier.widthIn(min = 48.dp)
                        )
                    }
                    Row(
                        Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        PlayerIconButton(
                            glyph = Glyph.REPEAT, description = t.playerRepeat,
                            active = repeat
                        ) {
                            repeat = !repeat
                            runCatching { player.isLooping = repeat }
                        }
                        PlayerTextButton("-10", t.playerBack10) { seekBy(-10_000) }
                        PlayerIconButton(
                            glyph = if (playing) Glyph.PAUSE else Glyph.PLAY,
                            description = if (playing) t.playerPause else t.playerPlay,
                            big = true
                        ) { togglePlay() }
                        PlayerTextButton("+10", t.playerForward10) { seekBy(10_000) }
                        PlayerTextButton(
                            speedLabel(SPEEDS[speedIndex], t.lang), t.playerSpeed
                        ) {
                            speedIndex = (speedIndex + 1) % SPEEDS.size
                            runCatching {
                                player.playbackParams =
                                    player.playbackParams.setSpeed(SPEEDS[speedIndex])
                            }
                        }
                        PlayerIconButton(
                            glyph = if (muted) Glyph.MUTE else Glyph.VOLUME,
                            description = if (muted) t.playerUnmute else t.playerMute,
                            active = muted
                        ) {
                            muted = !muted
                            runCatching {
                                if (muted) player.setVolume(0f, 0f)
                                else player.setVolume(1f, 1f)
                            }
                        }
                        if (!item.audioOnly) {
                            PlayerIconButton(
                                glyph = Glyph.EXPAND,
                                description = if (fullscreen) {
                                    t.playerExitFullscreen
                                } else t.playerFullscreen,
                                active = fullscreen
                            ) { applyFullscreen(!fullscreen) }
                        }
                    }
                }
            }
        }
    }
}

private fun speedLabel(speed: Float, lang: AppLanguage): String {
    val text = if (speed == 1f) "1x" else "${speed}x".replace(".0x", "x")
    return localDigits(text, lang)
}

@Composable
private fun PlayerIconButton(
    glyph: Glyph, description: String,
    active: Boolean = false, big: Boolean = false,
    onClick: () -> Unit
) {
    Box(
        Modifier.size(if (big) 58.dp else 48.dp)
            .clip(CircleShape)
            .background(
                if (active) Color.White.copy(alpha = 0.22f)
                else Color.Black.copy(alpha = 0.35f)
            )
            .semantics {
                contentDescription = description
                role = Role.Button
                selected = active
            }
            .clickable { onClick() },
        contentAlignment = Alignment.Center
    ) {
        GlyphIcon(glyph, Color.White, Modifier.size(if (big) 26.dp else 21.dp))
    }
}

@Composable
private fun PlayerTextButton(label: String, description: String, onClick: () -> Unit) {
    Box(
        Modifier.heightIn(min = 48.dp).widthIn(min = 52.dp)
            .clip(RoundedCornerShape(50))
            .background(Color.Black.copy(alpha = 0.35f))
            .semantics { contentDescription = description; role = Role.Button }
            .clickable { onClick() }
            .padding(horizontal = 10.dp, vertical = 8.dp),
        contentAlignment = Alignment.Center
    ) {
        Text(label, fontSize = 13.sp, fontWeight = FontWeight.ExtraBold, color = Color.White)
    }
}
