package com.example.ui.screens

import android.Manifest
import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.media.projection.MediaProjectionManager
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.CallEnd
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.FlipCameraAndroid
import androidx.compose.material.icons.rounded.GraphicEq
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.material.icons.rounded.Mic
import androidx.compose.material.icons.rounded.MicOff
import androidx.compose.material.icons.rounded.OpenInFull
import androidx.compose.material.icons.rounded.ScreenShare
import androidx.compose.material.icons.rounded.StopScreenShare
import androidx.compose.material.icons.rounded.Videocam
import androidx.compose.material.icons.rounded.VideocamOff
import androidx.compose.material.icons.rounded.VolumeOff
import androidx.compose.material.icons.rounded.VolumeUp
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import com.example.live.LiveCameraPreview
import com.example.live.LiveConnectionStatus
import com.example.live.LiveUiState
import com.example.ui.theme.JetBrainsMonoFontFamily
import kotlin.math.cos
import kotlin.math.sin

@Composable
fun LiveCallMiniBar(
    liveState: LiveUiState,
    onExpand: () -> Unit,
    onToggleMicMute: () -> Unit,
    onHangUp: () -> Unit,
    modifier: Modifier = Modifier
) {
    val activeLevel = maxOf(liveState.inputLevel, liveState.outputLevel)
    val pulseScale by animateFloatAsState(
        targetValue = 1f + activeLevel.coerceIn(0f, 1f) * 0.45f,
        animationSpec = spring(),
        label = "mini_live_pulse"
    )
    val statusText = when {
        liveState.connectionStatus == LiveConnectionStatus.CONNECTING -> "Connecting..."
        liveState.screenShareEnabled -> "Screen share live"
        liveState.cameraEnabled -> "Camera live"
        liveState.isModelSpeaking -> "Speaking..."
        liveState.micMuted -> "Muted"
        else -> "Listening"
    }

    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
        modifier = modifier
            .widthIn(max = 720.dp)
            .fillMaxWidth()
            .padding(horizontal = 12.dp, vertical = 4.dp)
            .clip(RoundedCornerShape(20.dp))
            .background(MaterialTheme.colorScheme.surfaceContainerHigh)
            .border(1.dp, MaterialTheme.colorScheme.outlineVariant, RoundedCornerShape(20.dp))
            .clickable(onClick = onExpand)
            .padding(horizontal = 12.dp, vertical = 6.dp)
            .testTag("live_mini_bar")
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.weight(1f)
        ) {
            Box(
                contentAlignment = Alignment.Center,
                modifier = Modifier.size((10f * pulseScale).dp)
            ) {
                Box(
                    modifier = Modifier
                        .size(8.dp)
                        .clip(CircleShape)
                        .background(
                            if (liveState.connectionStatus == LiveConnectionStatus.CONNECTED) {
                                MaterialTheme.colorScheme.primary
                            } else {
                                MaterialTheme.colorScheme.onSurfaceVariant
                            }
                        )
                )
            }
            Spacer(Modifier.width(10.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = "Live · ${liveState.activeLiveModel.ifBlank { "Gemini Live" }}",
                    style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.SemiBold),
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    text = liveState.modelCaption.takeIf { it.isNotBlank() }
                        ?: liveState.userCaption.takeIf { it.isNotBlank() }
                        ?: statusText,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }

        Row(verticalAlignment = Alignment.CenterVertically) {
            IconButton(
                onClick = onToggleMicMute,
                modifier = Modifier
                    .minimumInteractiveComponentSize()
                    .testTag("live_mini_mute_button")
            ) {
                Icon(
                    imageVector = if (liveState.micMuted) Icons.Rounded.MicOff else Icons.Rounded.Mic,
                    contentDescription = if (liveState.micMuted) "Unmute microphone" else "Mute microphone",
                    tint = if (liveState.micMuted) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.primary
                )
            }
            IconButton(
                onClick = onExpand,
                modifier = Modifier
                    .minimumInteractiveComponentSize()
                    .testTag("live_mini_expand_button")
            ) {
                Icon(
                    imageVector = Icons.Rounded.OpenInFull,
                    contentDescription = "Expand Live call",
                    tint = MaterialTheme.colorScheme.onSurface
                )
            }
            IconButton(
                onClick = onHangUp,
                modifier = Modifier
                    .minimumInteractiveComponentSize()
                    .testTag("live_mini_hangup_button")
            ) {
                Icon(
                    imageVector = Icons.Rounded.CallEnd,
                    contentDescription = "End Live call",
                    tint = MaterialTheme.colorScheme.primary
                )
            }
        }
    }
}

@Composable
fun LiveCallPanel(
    liveState: LiveUiState,
    onMinimize: () -> Unit,
    onHangUp: () -> Unit,
    onDisconnectWs: () -> Unit,
    onToggleMicMute: () -> Unit,
    onToggleSpeaker: () -> Unit,
    onToggleCamera: () -> Unit,
    onSwitchCameraLens: () -> Unit,
    onCameraFrame: (ByteArray) -> Unit,
    onStartScreenShare: (Int, Intent) -> Unit,
    onStopScreenShare: () -> Unit
) {
    BackHandler {
        onMinimize()
    }

    val context = LocalContext.current
    var mediaErrorNote by remember { mutableStateOf<String?>(null) }

    val cameraPermissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        if (granted) {
            mediaErrorNote = null
            onToggleCamera()
        } else {
            mediaErrorNote = "Camera permission is required for Live video vision."
        }
    }

    val screenShareLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        val data = result.data
        if (result.resultCode == Activity.RESULT_OK && data != null) {
            mediaErrorNote = null
            onStartScreenShare(result.resultCode, data)
        } else {
            mediaErrorNote = "Screen sharing permission was cancelled."
        }
    }

    fun requestCameraToggle() {
        if (liveState.cameraEnabled) {
            onToggleCamera()
            return
        }
        val granted = ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.CAMERA
        ) == PackageManager.PERMISSION_GRANTED
        if (granted) {
            mediaErrorNote = null
            onToggleCamera()
        } else {
            cameraPermissionLauncher.launch(Manifest.permission.CAMERA)
        }
    }

    fun requestScreenShareToggle() {
        if (liveState.screenShareEnabled) {
            onStopScreenShare()
            return
        }
        val mgr = context.getSystemService(Context.MEDIA_PROJECTION_SERVICE) as? MediaProjectionManager
        if (mgr == null) {
            mediaErrorNote = "Screen sharing is unavailable on this device."
            return
        }
        screenShareLauncher.launch(mgr.createScreenCaptureIntent())
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(
                Brush.verticalGradient(
                    colors = listOf(
                        MaterialTheme.colorScheme.background,
                        MaterialTheme.colorScheme.surfaceContainerLow,
                        MaterialTheme.colorScheme.background
                    )
                )
            )
            .statusBarsPadding()
            .navigationBarsPadding()
            .testTag("live_call_panel")
    ) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            modifier = Modifier
                .widthIn(max = 680.dp)
                .fillMaxSize()
                .align(Alignment.Center)
                .padding(horizontal = 18.dp, vertical = 12.dp)
        ) {
            // Top bar: Minimize · Model/Status pill · Disconnect WS
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
                modifier = Modifier.fillMaxWidth()
            ) {
                IconButton(
                    onClick = onMinimize,
                    modifier = Modifier
                        .minimumInteractiveComponentSize()
                        .testTag("live_minimize_button")
                ) {
                    Icon(
                        imageVector = Icons.Rounded.KeyboardArrowDown,
                        contentDescription = "Minimize Live call",
                        tint = MaterialTheme.colorScheme.onSurface
                    )
                }

                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier
                        .weight(1f, fill = false)
                        .clip(RoundedCornerShape(20.dp))
                        .background(MaterialTheme.colorScheme.surfaceContainerHigh)
                        .border(1.dp, MaterialTheme.colorScheme.outlineVariant, RoundedCornerShape(20.dp))
                        .padding(horizontal = 14.dp, vertical = 7.dp)
                ) {
                    val dotColor = when (liveState.connectionStatus) {
                        LiveConnectionStatus.CONNECTED -> MaterialTheme.colorScheme.primary
                        LiveConnectionStatus.CONNECTING -> MaterialTheme.colorScheme.onSurfaceVariant
                        LiveConnectionStatus.ERROR -> MaterialTheme.colorScheme.error
                        LiveConnectionStatus.DISCONNECTED -> MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.5f)
                    }
                    Box(
                        modifier = Modifier
                            .size(8.dp)
                            .clip(CircleShape)
                            .background(dotColor)
                    )
                    Text(
                        text = liveState.activeLiveModel.ifBlank { "Gemini Live" },
                        style = MaterialTheme.typography.labelLarge.copy(
                            fontFamily = JetBrainsMonoFontFamily,
                            fontWeight = FontWeight.SemiBold
                        ),
                        color = MaterialTheme.colorScheme.onSurface,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    if (liveState.activeVoiceName.isNotBlank()) {
                        CleanStatusBadge(text = liveState.activeVoiceName)
                    }
                }

                IconButton(
                    onClick = onDisconnectWs,
                    modifier = Modifier
                        .minimumInteractiveComponentSize()
                        .testTag("live_disconnect_ws_button")
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Close,
                        contentDescription = "Close Live WebSocket session",
                        tint = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }

            Spacer(Modifier.height(14.dp))

            // Main Interactive Stage: Camera / Screen Share / Audio Orb
            Box(
                contentAlignment = Alignment.Center,
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth()
            ) {
                when {
                    liveState.cameraEnabled -> {
                        Box(
                            modifier = Modifier
                                .fillMaxSize()
                                .clip(RoundedCornerShape(24.dp))
                                .background(MaterialTheme.colorScheme.surface)
                                .border(1.dp, MaterialTheme.colorScheme.outlineVariant, RoundedCornerShape(24.dp))
                                .testTag("live_camera_stage")
                        ) {
                            LiveCameraPreview(
                                useFrontCamera = liveState.useFrontCamera,
                                onFrameJpeg = onCameraFrame,
                                onCameraError = { err -> mediaErrorNote = err },
                                modifier = Modifier.fillMaxSize()
                            )

                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .align(Alignment.TopCenter)
                                    .padding(12.dp)
                            ) {
                                CleanStatusBadge(
                                    text = "LIVE VISION · ~1 FPS",
                                    inverted = true
                                )
                                IconButton(
                                    onClick = onSwitchCameraLens,
                                    modifier = Modifier
                                        .minimumInteractiveComponentSize()
                                        .clip(CircleShape)
                                        .background(MaterialTheme.colorScheme.surface.copy(alpha = 0.85f))
                                        .border(1.dp, MaterialTheme.colorScheme.outlineVariant, CircleShape)
                                        .testTag("live_flip_camera_button")
                                ) {
                                    Icon(
                                        imageVector = Icons.Rounded.FlipCameraAndroid,
                                        contentDescription = "Flip camera lens",
                                        tint = MaterialTheme.colorScheme.onSurface
                                    )
                                }
                            }
                        }
                    }

                    liveState.screenShareEnabled -> {
                        HairlineCard(
                            highlighted = true,
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("live_screen_share_stage")
                        ) {
                            Column(
                                horizontalAlignment = Alignment.CenterHorizontally,
                                verticalArrangement = Arrangement.spacedBy(14.dp),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(vertical = 24.dp)
                            ) {
                                Box(
                                    contentAlignment = Alignment.Center,
                                    modifier = Modifier
                                        .size(68.dp)
                                        .clip(CircleShape)
                                        .background(MaterialTheme.colorScheme.primary.copy(alpha = 0.14f))
                                        .border(1.dp, MaterialTheme.colorScheme.primary, CircleShape)
                                ) {
                                    Icon(
                                        imageVector = Icons.Rounded.ScreenShare,
                                        contentDescription = "Screen sharing active",
                                        tint = MaterialTheme.colorScheme.primary,
                                        modifier = Modifier.size(32.dp)
                                    )
                                }
                                Text(
                                    text = "Sharing screen with Gemini Live",
                                    style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold),
                                    color = MaterialTheme.colorScheme.onSurface,
                                    textAlign = TextAlign.Center
                                )
                                Text(
                                    text = "Minimize to navigate to any app while Gemini watches and guides you in real time.",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    textAlign = TextAlign.Center,
                                    modifier = Modifier.widthIn(max = 320.dp)
                                )
                                CleanOutlinedButton(
                                    onClick = onStopScreenShare,
                                    contentPadding = PaddingValues(horizontal = 16.dp, vertical = 10.dp),
                                    modifier = Modifier.testTag("live_stage_stop_share_button")
                                ) {
                                    Icon(
                                        imageVector = Icons.Rounded.StopScreenShare,
                                        contentDescription = null,
                                        modifier = Modifier.size(18.dp)
                                    )
                                    Spacer(Modifier.width(8.dp))
                                    Text("Stop sharing")
                                }
                            }
                        }
                    }

                    else -> {
                        LiveAudioOrbStage(
                            liveState = liveState,
                            modifier = Modifier
                                .fillMaxSize()
                                .testTag("live_audio_orb_stage")
                        )
                    }
                }
            }

            Spacer(Modifier.height(12.dp))

            // Live Captions & Status Note
            AnimatedVisibility(
                visible = !mediaErrorNote.isNullOrBlank() ||
                    liveState.userCaption.isNotBlank() ||
                    liveState.modelCaption.isNotBlank() ||
                    !liveState.statusNote.isNullOrBlank(),
                enter = expandVertically() + fadeIn(),
                exit = shrinkVertically() + fadeOut()
            ) {
                Column(
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(max = 172.dp)
                        .clip(RoundedCornerShape(18.dp))
                        .background(MaterialTheme.colorScheme.surface)
                        .border(1.dp, MaterialTheme.colorScheme.outline, RoundedCornerShape(18.dp))
                        .verticalScroll(rememberScrollState())
                        .padding(horizontal = 14.dp, vertical = 12.dp)
                ) {
                    val err = mediaErrorNote
                    if (!err.isNullOrBlank()) {
                        Text(
                            text = err,
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onSurface
                        )
                    }
                    if (liveState.userCaption.isNotBlank()) {
                        Text(
                            text = "You: ${liveState.userCaption}",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    if (liveState.modelCaption.isNotBlank()) {
                        Text(
                            text = liveState.modelCaption,
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurface
                        )
                    }
                    if (liveState.userCaption.isBlank() && liveState.modelCaption.isBlank() && !liveState.statusNote.isNullOrBlank()) {
                        Text(
                            text = liveState.statusNote.orEmpty(),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            textAlign = TextAlign.Center,
                            modifier = Modifier.fillMaxWidth()
                        )
                    }
                }
            }

            Spacer(Modifier.height(16.dp))

            // Bottom Control Dock
            Row(
                horizontalArrangement = Arrangement.SpaceEvenly,
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(28.dp))
                    .background(MaterialTheme.colorScheme.surfaceContainerHigh)
                    .border(1.dp, MaterialTheme.colorScheme.outlineVariant, RoundedCornerShape(28.dp))
                    .padding(horizontal = 10.dp, vertical = 10.dp)
            ) {
                LiveControlCircleButton(
                    icon = if (liveState.micMuted) Icons.Rounded.MicOff else Icons.Rounded.Mic,
                    contentDescription = if (liveState.micMuted) "Unmute microphone" else "Mute microphone",
                    active = !liveState.micMuted,
                    onClick = onToggleMicMute,
                    testTag = "live_mic_button"
                )
                LiveControlCircleButton(
                    icon = if (liveState.speakerEnabled) Icons.Rounded.VolumeUp else Icons.Rounded.VolumeOff,
                    contentDescription = if (liveState.speakerEnabled) "Mute output audio" else "Enable output audio",
                    active = liveState.speakerEnabled,
                    onClick = onToggleSpeaker,
                    testTag = "live_speaker_button"
                )
                LiveControlCircleButton(
                    icon = if (liveState.cameraEnabled) Icons.Rounded.Videocam else Icons.Rounded.VideocamOff,
                    contentDescription = if (liveState.cameraEnabled) "Turn camera off" else "Turn camera on",
                    active = liveState.cameraEnabled,
                    onClick = ::requestCameraToggle,
                    testTag = "live_camera_button"
                )
                LiveControlCircleButton(
                    icon = if (liveState.screenShareEnabled) Icons.Rounded.ScreenShare else Icons.Rounded.StopScreenShare,
                    contentDescription = if (liveState.screenShareEnabled) "Stop screen sharing" else "Start screen sharing",
                    active = liveState.screenShareEnabled,
                    onClick = ::requestScreenShareToggle,
                    testTag = "live_screen_share_button"
                )
                Box(
                    contentAlignment = Alignment.Center,
                    modifier = Modifier
                        .size(54.dp)
                        .minimumInteractiveComponentSize()
                        .clip(CircleShape)
                        .background(MaterialTheme.colorScheme.primary)
                        .clickable(onClick = onHangUp)
                        .testTag("live_hangup_button")
                ) {
                    Icon(
                        imageVector = Icons.Rounded.CallEnd,
                        contentDescription = "End Live call",
                        tint = MaterialTheme.colorScheme.onPrimary,
                        modifier = Modifier.size(24.dp)
                    )
                }
            }
        }
    }
}

@Composable
private fun LiveControlCircleButton(
    icon: ImageVector,
    contentDescription: String,
    active: Boolean,
    onClick: () -> Unit,
    testTag: String
) {
    val bg by animateColorAsState(
        targetValue = if (active) MaterialTheme.colorScheme.surfaceContainerHighest else MaterialTheme.colorScheme.surface,
        animationSpec = tween(150),
        label = "live_btn_bg"
    )
    val border by animateColorAsState(
        targetValue = if (active) MaterialTheme.colorScheme.outlineVariant else MaterialTheme.colorScheme.outline,
        animationSpec = tween(150),
        label = "live_btn_border"
    )
    val tint by animateColorAsState(
        targetValue = if (active) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant,
        animationSpec = tween(150),
        label = "live_btn_tint"
    )

    Box(
        contentAlignment = Alignment.Center,
        modifier = Modifier
            .size(50.dp)
            .minimumInteractiveComponentSize()
            .clip(CircleShape)
            .background(bg)
            .border(1.dp, border, CircleShape)
            .clickable(onClick = onClick)
            .testTag(testTag)
    ) {
        Icon(
            imageVector = icon,
            contentDescription = contentDescription,
            tint = tint,
            modifier = Modifier.size(22.dp)
        )
    }
}

@Composable
private fun LiveAudioOrbStage(
    liveState: LiveUiState,
    modifier: Modifier = Modifier
) {
    val infinite = rememberInfiniteTransition(label = "live_orb_idle")
    val phase by infinite.animateFloat(
        initialValue = 0f,
        targetValue = (Math.PI * 2.0).toFloat(),
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 3600, easing = FastOutSlowInEasing),
            repeatMode = RepeatMode.Restart
        ),
        label = "orb_phase"
    )
    val energy = maxOf(
        liveState.outputLevel * 1.15f,
        liveState.inputLevel
    ).coerceIn(0f, 1f)
    val smoothEnergy by animateFloatAsState(
        targetValue = energy,
        animationSpec = spring(dampingRatio = 0.7f, stiffness = 260f),
        label = "smooth_energy"
    )

    val ringPrimary = MaterialTheme.colorScheme.primary
    val ringMuted = MaterialTheme.colorScheme.outlineVariant
    val coreBg = MaterialTheme.colorScheme.surfaceContainerHigh

    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
        modifier = modifier
    ) {
        Box(
            contentAlignment = Alignment.Center,
            modifier = Modifier.size(230.dp)
        ) {
            Canvas(modifier = Modifier.fillMaxSize()) {
                val center = Offset(size.width / 2f, size.height / 2f)
                val baseR = size.minDimension * 0.27f
                val outerR = baseR * (1.28f + 0.34f * smoothEnergy + 0.04f * sin(phase))
                val midR = baseR * (1.12f + 0.22f * smoothEnergy + 0.03f * cos(phase))

                drawCircle(
                    color = ringPrimary.copy(alpha = 0.08f + 0.14f * smoothEnergy),
                    radius = outerR,
                    center = center
                )
                drawCircle(
                    color = ringMuted.copy(alpha = 0.45f),
                    radius = midR,
                    center = center,
                    style = Stroke(width = 2.dp.toPx())
                )
                drawCircle(
                    color = coreBg,
                    radius = baseR,
                    center = center
                )
                drawCircle(
                    color = ringPrimary.copy(alpha = if (liveState.isModelSpeaking || smoothEnergy > 0.08f) 0.9f else 0.45f),
                    radius = baseR,
                    center = center,
                    style = Stroke(width = (1.5f + 2f * smoothEnergy).dp.toPx())
                )
            }

            Icon(
                imageVector = Icons.Rounded.GraphicEq,
                contentDescription = "Gemini Live voice status",
                tint = MaterialTheme.colorScheme.onSurface,
                modifier = Modifier.size((34f + 8f * smoothEnergy).dp)
            )
        }

        Spacer(Modifier.height(12.dp))
        val headline = when {
            liveState.connectionStatus == LiveConnectionStatus.CONNECTING -> "Connecting to Gemini Live..."
            liveState.connectionStatus == LiveConnectionStatus.ERROR -> "Connection interrupted"
            liveState.isModelSpeaking -> "Speaking..."
            liveState.micMuted -> "Microphone muted"
            else -> "Listening..."
        }
        Text(
            text = headline,
            style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Medium),
            color = MaterialTheme.colorScheme.onSurface,
            textAlign = TextAlign.Center
        )
    }
}
