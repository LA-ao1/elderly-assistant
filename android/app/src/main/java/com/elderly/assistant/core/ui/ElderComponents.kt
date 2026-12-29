package com.elderly.assistant.core.ui

import android.os.SystemClock
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp

/**
 * Pure debounce controller so debounce timing can be unit-tested cleanly on JVM.
 */
class ClickDebouncer(
    private val debounceMillis: Long = ElderDimens.DEBOUNCE_MILLIS,
    private val clock: () -> Long = { SystemClock.elapsedRealtime() },
) {
    private var lastAcceptedAtMs: Long = Long.MIN_VALUE

    fun tryAcquire(): Boolean {
        val now = clock()
        if (lastAcceptedAtMs == Long.MIN_VALUE || now - lastAcceptedAtMs >= debounceMillis) {
            lastAcceptedAtMs = now
            return true
        }
        return false
    }
}

/**
 * Debounced click modifier defaulting to 600ms (spec §3.2.1) to prevent accidental double taps.
 */
fun Modifier.debouncedClickable(
    enabled: Boolean = true,
    debounceMillis: Long = ElderDimens.DEBOUNCE_MILLIS,
    role: Role? = null,
    onClick: () -> Unit,
): Modifier = composed {
    var lastClickTime by remember { mutableLongStateOf(0L) }
    this.clickable(enabled = enabled, role = role) {
        val now = SystemClock.elapsedRealtime()
        if (now - lastClickTime >= debounceMillis) {
            lastClickTime = now
            onClick()
        }
    }
}

/**
 * Elder-friendly primary action button with >= 64dp touch target, >= 26sp label, and 600ms debounce.
 */
@Composable
fun ElderPrimaryButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    containerColor: Color = ElderColors.Primary,
    contentColor: Color = ElderColors.OnPrimary,
    debounceMillis: Long = ElderDimens.DEBOUNCE_MILLIS,
) {
    var lastClickTime by remember { mutableLongStateOf(0L) }
    Button(
        onClick = {
            val now = SystemClock.elapsedRealtime()
            if (now - lastClickTime >= debounceMillis) {
                lastClickTime = now
                onClick()
            }
        },
        enabled = enabled,
        modifier = modifier
            .fillMaxWidth()
            .defaultMinSize(minWidth = ElderDimens.MinTouchTarget, minHeight = 72.dp),
        shape = RoundedCornerShape(ElderDimens.CardCornerRadius),
        colors = ButtonDefaults.buttonColors(
            containerColor = containerColor,
            contentColor = contentColor,
        ),
        contentPadding = PaddingValues(horizontal = 20.dp, vertical = 16.dp),
    ) {
        Text(
            text = text,
            style = MaterialTheme.typography.labelLarge,
            color = contentColor,
        )
    }
}

/**
 * High-contrast elder-friendly selectable card with >= 64dp touch height and 600ms debounce.
 */
@Composable
fun ElderActionCard(
    title: String,
    subtitle: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    containerColor: Color = ElderColors.Surface,
    borderColor: Color = ElderColors.Primary,
    titleColor: Color = ElderColors.TextPrimary,
    subtitleColor: Color = ElderColors.TextSecondary,
) {
    Card(
        modifier = modifier
            .fillMaxWidth()
            .defaultMinSize(minWidth = ElderDimens.MinTouchTarget, minHeight = 96.dp)
            .debouncedClickable(role = Role.Button, onClick = onClick),
        shape = RoundedCornerShape(ElderDimens.CardCornerRadius),
        colors = CardDefaults.cardColors(containerColor = containerColor),
        border = BorderStroke(2.dp, borderColor),
        elevation = CardDefaults.cardElevation(defaultElevation = 2.dp),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 20.dp, vertical = 20.dp),
            verticalArrangement = Arrangement.Center,
        ) {
            Text(
                text = title,
                style = MaterialTheme.typography.titleMedium,
                color = titleColor,
            )
            Spacer(modifier = Modifier.height(8.dp))
            Text(
                text = subtitle,
                style = MaterialTheme.typography.bodyMedium,
                color = subtitleColor,
            )
        }
    }
}

@Composable
fun ElderTopBar(
    title: String,
    modifier: Modifier = Modifier,
    onBack: (() -> Unit)? = null,
) {
    Surface(
        modifier = modifier.fillMaxWidth(),
        color = ElderColors.Primary,
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 14.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            if (onBack != null) {
                Surface(
                    modifier = Modifier
                        .defaultMinSize(minWidth = ElderDimens.MinTouchTarget, minHeight = ElderDimens.MinTouchTarget)
                        .debouncedClickable(role = Role.Button, onClick = onBack),
                    shape = RoundedCornerShape(14.dp),
                    color = Color.White.copy(alpha = 0.2f),
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.Center,
                    ) {
                        Text(
                            text = "返回",
                            style = MaterialTheme.typography.bodyLarge,
                            color = Color.White,
                        )
                    }
                }
            }
            Text(
                text = title,
                style = MaterialTheme.typography.headlineMedium,
                color = Color.White,
            )
        }
    }
}
