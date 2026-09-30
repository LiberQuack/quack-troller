package com.example.btgamepad.ui

import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.btgamepad.PixelDuckIcon
import com.example.btgamepad.ble.state.BleState
import com.example.btgamepad.ble.state.BleUiEvent

/**
 * Custom Jetpack Compose Connection Button with an Xbox-style dynamic LED ring.
 *
 * LED Animations:
 * - DEACTIVATED: Ring dimmed / off
 * - RECONNECTING: 1.0 Hz slow pulse (Blue)
 * - PAIRING: 3.5 Hz fast blink / flash (Cyan)
 * - PAIRING_BONDING: 3.5 Hz fast blink / flash (Amber)
 * - CONNECTED: Solid bright neon green
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun DuckConnectionButton(
    state: BleState,
    onUiEvent: (BleUiEvent) -> Unit,
    modifier: Modifier = Modifier,
    size: Dp = 80.dp,
    usePixelDuck: Boolean = false
) {
    val infiniteTransition = rememberInfiniteTransition(label = "LedRingAnimation")

    // Slow pulse (1.0 Hz) for reconnecting
    val pulseAlpha by infiniteTransition.animateFloat(
        initialValue = 0.2f,
        targetValue = 1.0f,
        animationSpec = infiniteRepeatable(
            animation = tween(500, easing = LinearEasing),
            repeatMode = RepeatMode.Reverse
        ),
        label = "PulseAlpha"
    )

    // Fast blink (3.5 Hz) for pairing / bonding
    val flashAlpha by infiniteTransition.animateFloat(
        initialValue = 0.1f,
        targetValue = 1.0f,
        animationSpec = infiniteRepeatable(
            animation = tween(150, easing = LinearEasing),
            repeatMode = RepeatMode.Reverse
        ),
        label = "FlashAlpha"
    )

    val (ringColor, ringAlpha) = when (state) {
        is BleState.Deactivated -> Color(0xFF44444F) to 0.4f
        is BleState.Reconnecting -> Color(0xFF2979FF) to pulseAlpha // Blue pulse
        is BleState.Pairing -> Color(0xFF00E5FF) to flashAlpha      // Cyan fast flash
        is BleState.PairingBonding -> Color(0xFFFFB300) to flashAlpha // Amber rapid flash during bonding
        is BleState.Connected -> Color(0xFF00E676) to 1.0f         // Solid green
    }

    Box(
        modifier = modifier
            .size(size)
            .clip(CircleShape)
            .background(Color(0xFF1E1E24))
            .border(
                width = 3.5.dp,
                color = ringColor.copy(alpha = ringAlpha),
                shape = CircleShape
            )
            .combinedClickable(
                onClick = { onUiEvent(BleUiEvent.Click) },
                onLongClick = { onUiEvent(BleUiEvent.LongClick) }
            ),
        contentAlignment = Alignment.Center
    ) {
        if (usePixelDuck) {
            val duckSize = size * (36f / 80f)
            PixelDuckIcon(
                size = duckSize,
                modifier = Modifier.graphicsLayer(alpha = ringAlpha)
            )
        } else {
            Text(
                text = "🦆",
                fontSize = 36.sp
            )
        }
    }
}
