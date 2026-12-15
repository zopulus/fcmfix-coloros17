package io.github.zopulus.ffc.ui

import androidx.annotation.StringRes
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.TextAutoSize
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon as Md3Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text as Md3Text
import androidx.compose.material3.TextButton as Md3TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.addPathNodes
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.suqi8.coui.kmp.basic.Icon as CouiIcon
import io.github.suqi8.coui.kmp.basic.Text as CouiText
import io.github.suqi8.coui.kmp.layout.DialogButtonBar
import io.github.suqi8.coui.kmp.layout.DialogButtonBarAction
import io.github.suqi8.coui.kmp.layout.DialogDefaults
import io.github.suqi8.coui.kmp.overlay.OverlayDialog
import io.github.suqi8.coui.kmp.theme.COUITheme
import io.github.zopulus.ffc.R

internal enum class InfoTopic(
    @StringRes val titleRes: Int,
    @StringRes val messageRes: Int,
    val singleLine: Boolean = false,
) {
    CONNECTION_HISTORY(
        R.string.stats_connection_history,
        R.string.stats_connection_history_info,
        singleLine = true,
    ),
    WIFI_HEARTBEAT(
        R.string.settings_wifi_heartbeat,
        R.string.settings_wifi_heartbeat_info,
    ),
}

private var cachedCouiInfoCircleIcon: ImageVector? = null

internal val CouiInfoCircleIcon: ImageVector
    get() {
        cachedCouiInfoCircleIcon?.let { return it }
        return ImageVector.Builder(
            name = "CouiInfoCircle",
            defaultWidth = 24.dp,
            defaultHeight = 24.dp,
            viewportWidth = 24f,
            viewportHeight = 24f,
        ).apply {
            addPath(
                pathData = addPathNodes(
                    "M12.0,3.2C16.86,3.2 20.8,7.14 20.8,12.0C20.8,16.86 16.86,20.8 12.0,20.8C7.14,20.8 3.2,16.86 3.2,12.0C3.2,7.14 7.14,3.2 12.0,3.2Z",
                ),
                stroke = SolidColor(Color.Black),
                strokeLineWidth = 1.55f,
                strokeLineCap = StrokeCap.Round,
                strokeLineJoin = StrokeJoin.Round,
            )
            addPath(
                pathData = addPathNodes("M12.0,11.2V16.2"),
                stroke = SolidColor(Color.Black),
                strokeLineWidth = 1.65f,
                strokeLineCap = StrokeCap.Round,
                strokeLineJoin = StrokeJoin.Round,
            )
            addPath(
                pathData = addPathNodes("M12.0,7.9H12.02"),
                stroke = SolidColor(Color.Black),
                strokeLineWidth = 2.0f,
                strokeLineCap = StrokeCap.Round,
                strokeLineJoin = StrokeJoin.Round,
            )
        }.build().also { cachedCouiInfoCircleIcon = it }
    }

@Composable
internal fun InfoIconButton(
    style: InterfaceStyle,
    contentDescription: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val haptics = LocalHapticFeedback.current
    Box(
        modifier = modifier
            .size(24.dp)
            .clip(CircleShape)
            .clickable(role = Role.Button) {
                haptics.performHapticFeedback(HapticFeedbackType.VirtualKey)
                onClick()
            },
        contentAlignment = Alignment.Center,
    ) {
        if (style == InterfaceStyle.COUI) {
            CouiIcon(
                imageVector = CouiInfoCircleIcon,
                contentDescription = contentDescription,
                tint = COUITheme.colorScheme.labelSecondary,
                modifier = Modifier.size(15.5.dp),
            )
        } else {
            Md3Icon(
                imageVector = Icons.Outlined.Info,
                contentDescription = contentDescription,
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(16.5.dp),
            )
        }
    }
}

@Composable
internal fun FeatureInfoDialog(
    topic: InfoTopic?,
    style: InterfaceStyle,
    onDismiss: () -> Unit,
) {
    if (style == InterfaceStyle.COUI) {
        var displayed by remember { mutableStateOf(topic) }
        if (topic != null && displayed != topic) {
            displayed = topic
        }
        val active = displayed ?: return
        val message = stringResource(active.messageRes)
        val backdrop = dialogBackdrop()
        OverlayDialog(
            show = topic != null,
            title = stringResource(active.titleRes),
            summary = if (active.singleLine) null else message,
            onDismissRequest = onDismiss,
            onDismissFinished = {
                if (topic == null) displayed = null
            },
            backgroundModifier = backdrop ?: Modifier,
            backgroundColor = if (backdrop == null) DialogDefaults.backgroundColor() else Color.Transparent,
            materialStroke = backdrop != null,
        ) {
            if (active.singleLine) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 20.dp, vertical = 6.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    CouiText(
                        text = message,
                        autoSize = TextAutoSize.StepBased(
                            minFontSize = 10.5.sp,
                            maxFontSize = 14.sp,
                            stepSize = 0.25.sp,
                        ),
                        fontSize = 14.sp,
                        color = COUITheme.colorScheme.labelSecondary,
                        textAlign = TextAlign.Center,
                        maxLines = 1,
                        softWrap = false,
                    )
                }
            }
            DialogButtonBar(
                negative = null,
                positive = DialogButtonBarAction(
                    text = stringResource(R.string.action_got_it),
                    onClick = onDismiss,
                ),
            )
        }
    } else {
        val active = topic ?: return
        val message = stringResource(active.messageRes)
        AlertDialog(
            onDismissRequest = onDismiss,
            title = { Md3Text(stringResource(active.titleRes)) },
            text = {
                if (active.singleLine) {
                    Md3Text(
                        text = message,
                        modifier = Modifier.fillMaxWidth(),
                        style = MaterialTheme.typography.bodyMedium,
                        autoSize = TextAutoSize.StepBased(
                            minFontSize = 10.sp,
                            maxFontSize = 14.sp,
                            stepSize = 0.25.sp,
                        ),
                        maxLines = 1,
                        softWrap = false,
                    )
                } else {
                    Md3Text(
                        text = message,
                        style = MaterialTheme.typography.bodyMedium,
                    )
                }
            },
            confirmButton = {
                Md3TextButton(onClick = onDismiss) {
                    Md3Text(stringResource(R.string.action_got_it))
                }
            },
        )
    }
}
