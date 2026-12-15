package io.github.zopulus.ffc.ui

import android.content.Context
import android.content.Intent
import android.view.RoundedCorner
import androidx.activity.compose.PredictiveBackHandler
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.Easing
import androidx.compose.animation.core.SpringSpec
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.ArrowForward
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider as Md3HorizontalDivider
import androidx.compose.material3.Icon as Md3Icon
import androidx.compose.material3.IconButton as Md3IconButton
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold as Md3Scaffold
import androidx.compose.material3.SegmentedListItem
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text as Md3Text
import androidx.compose.material3.TextButton as Md3TextButton
import androidx.compose.material3.TopAppBarDefaults as Md3TopAppBarDefaults
import androidx.compose.material3.TwoRowsTopAppBar
import androidx.compose.material3.rememberTopAppBarState
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.geometry.toRect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.Outline
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.hideFromAccessibility
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.suqi8.coui.kmp.basic.ButtonDefaults as CouiButtonDefaults
import io.github.suqi8.coui.kmp.basic.COUIScrollBehavior
import io.github.suqi8.coui.kmp.basic.Card as CouiCard
import io.github.suqi8.coui.kmp.basic.CardListGroup
import io.github.suqi8.coui.kmp.basic.HorizontalDivider as CouiHorizontalDivider
import io.github.suqi8.coui.kmp.basic.Scaffold as CouiScaffold
import io.github.suqi8.coui.kmp.basic.Text as CouiText
import io.github.suqi8.coui.kmp.basic.TextButton as CouiTextButton
import io.github.suqi8.coui.kmp.layout.DialogButtonBar
import io.github.suqi8.coui.kmp.layout.DialogButtonBarAction
import io.github.suqi8.coui.kmp.layout.DialogDefaults
import io.github.suqi8.coui.kmp.overlay.OverlayDialog
import io.github.suqi8.coui.kmp.preference.ArrowPreference
import io.github.suqi8.coui.kmp.preference.PreferenceCategory
import io.github.suqi8.coui.kmp.preference.SwitchPreference
import io.github.suqi8.coui.kmp.squircle.SquircleShape
import io.github.suqi8.coui.kmp.theme.COUITheme
import androidx.core.net.toUri
import io.github.zopulus.ffc.BuildConfig
import io.github.zopulus.ffc.InstalledApp
import io.github.zopulus.ffc.R
import io.github.zopulus.ffc.notifyInteractiveMotionForRefreshRate
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt

// ============================================================================
// NeriPlayer 1:1 ColorOS 17 In-App Page Transition & Predictive Back Spec
// ============================================================================

private const val COLOROS_BACK_UNDERLAY_PARALLAX_FRACTION = 0.25f
internal const val COLOROS_UNDERLAY_DIM_MAX_ALPHA = 0.5f
private const val COLOROS_BACK_MAX_DRAG_PROGRESS = 0.999f
private const val COLOROS_SUBPAGE_TRANSITION_MS = 500
private val COLOROS_FALLBACK_SCREEN_CORNER_RADIUS = 36.dp

private const val COLOROS_SPRING_DAMPING_RATIO = 1.0f
private const val COLOROS_SPRING_STIFFNESS = 146.0f
private const val COLOROS_SPRING_VISIBILITY_THRESHOLD = 0.0025f
private val COLOROS_SPRING_OMEGA = sqrt(COLOROS_SPRING_STIFFNESS)
private const val VELOCITY_STALE_TIMEOUT_MS = 80L

private const val CONTINUOUS_CORNER_EXTENSION = 1.1f
private const val CONTINUOUS_CORNER_CONTROL = 0.643f
private const val MAX_GENERIC_CLIP_AXIS_PX = 8192f

private class ColorOSSettleEasing(
    response: Float = 0.8f,
    damping: Float = 0.95f,
) : Easing {
    private val r: Double
    private val w: Double
    private val c2: Double

    init {
        val omega = (2.0 * PI) / response.toDouble()
        val dampTerm = damping.toDouble() * 4.0 * PI / response.toDouble()
        w = sqrt((4.0 * omega * omega - dampTerm * dampTerm).coerceAtLeast(1e-6)) / 2.0
        r = -dampTerm / 2.0
        c2 = r / w
    }

    override fun transform(fraction: Float): Float {
        if (fraction <= 0f) return 0f
        if (fraction >= 1f) return 1f
        val t = fraction.toDouble()
        val value = 1.0 + exp(r * t) * (-cos(w * t) + c2 * sin(w * t))
        return value.toFloat().coerceIn(0f, 1f)
    }
}

private val ColorOSSubPageEasing: Easing = ColorOSSettleEasing(response = 0.8f, damping = 0.95f)

private val ColorOSBackSettleSpring: SpringSpec<Float> = spring(
    dampingRatio = COLOROS_SPRING_DAMPING_RATIO,
    stiffness = COLOROS_SPRING_STIFFNESS,
    visibilityThreshold = COLOROS_SPRING_VISIBILITY_THRESHOLD,
)

private fun clampColorOSCommitVelocity(rawVelocity: Float, remainingDistance: Float): Float {
    if (remainingDistance <= 0f || !rawVelocity.isFinite()) return 0f
    return rawVelocity.coerceIn(0f, COLOROS_SPRING_OMEGA * remainingDistance)
}

private fun clampColorOSCancelVelocity(rawVelocity: Float, currentProgress: Float): Float {
    if (currentProgress <= 0f || !rawVelocity.isFinite()) return 0f
    return rawVelocity.coerceIn(-COLOROS_SPRING_OMEGA * currentProgress, 0f)
}

private fun colorOSAnchoredProgress(anchor: Float, gestureProgress: Float): Float {
    val safeAnchor = anchor.coerceIn(0f, COLOROS_BACK_MAX_DRAG_PROGRESS)
    val clampedGesture = gestureProgress.coerceIn(0f, COLOROS_BACK_MAX_DRAG_PROGRESS)
    return (safeAnchor + clampedGesture).coerceIn(0f, COLOROS_BACK_MAX_DRAG_PROGRESS)
}

private class ColorOSGestureVelocityTracker {
    private var lastProgress = Float.NaN
    private var lastTimestampMs = 0L
    private var smoothedVelocity = 0f

    fun reset() {
        lastProgress = Float.NaN
        lastTimestampMs = 0L
        smoothedVelocity = 0f
    }

    fun record(progress: Float) {
        val nowMs = System.nanoTime() / 1_000_000L
        val clamped = progress.coerceIn(0f, COLOROS_BACK_MAX_DRAG_PROGRESS)
        if (!lastProgress.isNaN() && lastTimestampMs > 0L && nowMs > lastTimestampMs) {
            val dtMs = nowMs - lastTimestampMs
            if (dtMs <= VELOCITY_STALE_TIMEOUT_MS) {
                val instant = (clamped - lastProgress) * 1000f / dtMs.toFloat()
                smoothedVelocity = if (smoothedVelocity == 0f) instant else instant * 0.65f + smoothedVelocity * 0.35f
            } else {
                smoothedVelocity = 0f
            }
        }
        lastProgress = clamped
        lastTimestampMs = nowMs
    }

    fun consumeReleaseVelocity(): Float {
        val nowMs = System.nanoTime() / 1_000_000L
        val velocity = if (lastTimestampMs > 0L && nowMs - lastTimestampMs > VELOCITY_STALE_TIMEOUT_MS) {
            0f
        } else {
            smoothedVelocity
        }
        reset()
        return velocity
    }
}

private fun supportsContinuousCornerOutline(width: Float, height: Float): Boolean =
    width < MAX_GENERIC_CLIP_AXIS_PX && height < MAX_GENERIC_CLIP_AXIS_PX

private fun Path.addContinuousRoundRect(
    width: Float,
    height: Float,
    topLeft: Float,
    topRight: Float,
    bottomRight: Float,
    bottomLeft: Float,
) {
    if (width <= 0f || height <= 0f) return
    val halfMin = min(width, height) * 0.5f
    fun tile(radius: Float) = max(0f, radius * CONTINUOUS_CORNER_EXTENSION).coerceAtMost(halfMin)
    val tl = tile(topLeft)
    val tr = tile(topRight)
    val br = tile(bottomRight)
    val bl = tile(bottomLeft)
    val handle = 1f - CONTINUOUS_CORNER_CONTROL
    moveTo(tl, 0f)
    lineTo(width - tr, 0f)
    cubicTo(width - tr * handle, 0f, width, tr * handle, width, tr)
    lineTo(width, height - br)
    cubicTo(width, height - br * handle, width - br * handle, height, width - br, height)
    lineTo(bl, height)
    cubicTo(bl * handle, height, 0f, height - bl * handle, 0f, height - bl)
    lineTo(0f, tl)
    cubicTo(0f, tl * handle, tl * handle, 0f, tl, 0f)
    close()
}

private fun shouldClipColorOSLeadingTranslation(translationX: Float, widthPx: Float, isRtl: Boolean): Boolean {
    if (widthPx <= 1f) return false
    val forwardShift = if (isRtl) -translationX else translationX
    return forwardShift >= 0.5f && forwardShift < widthPx - 0.5f
}

@Immutable
private class ColorOSLeadingCornerShape(
    private val topLeftPx: Float,
    private val topRightPx: Float,
    private val bottomRightPx: Float,
    private val bottomLeftPx: Float,
) : Shape {
    private var cachedWidth = Float.NaN
    private var cachedHeight = Float.NaN
    private var cachedDirection: LayoutDirection? = null
    private var cachedOutline: Outline? = null

    override fun createOutline(size: Size, layoutDirection: LayoutDirection, density: Density): Outline {
        val existing = cachedOutline
        if (existing != null &&
            size.width == cachedWidth &&
            size.height == cachedHeight &&
            layoutDirection == cachedDirection
        ) {
            return existing
        }
        val ltr = layoutDirection == LayoutDirection.Ltr
        val tl = if (ltr) topLeftPx else 0f
        val bl = if (ltr) bottomLeftPx else 0f
        val tr = if (ltr) 0f else topRightPx
        val br = if (ltr) 0f else bottomRightPx
        val built = when {
            tl + tr + br + bl <= 0.5f -> Outline.Rectangle(size.toRect())
            !supportsContinuousCornerOutline(size.width, size.height) -> Outline.Rounded(
                RoundRect(
                    rect = size.toRect(),
                    topLeft = CornerRadius(tl),
                    topRight = CornerRadius(tr),
                    bottomRight = CornerRadius(br),
                    bottomLeft = CornerRadius(bl),
                ),
            )
            else -> Outline.Generic(
                Path().apply { addContinuousRoundRect(size.width, size.height, tl, tr, br, bl) }
            )
        }
        cachedWidth = size.width
        cachedHeight = size.height
        cachedDirection = layoutDirection
        cachedOutline = built
        return built
    }

    override fun equals(other: Any?): Boolean =
        this === other || (other is ColorOSLeadingCornerShape &&
            topLeftPx == other.topLeftPx &&
            topRightPx == other.topRightPx &&
            bottomRightPx == other.bottomRightPx &&
            bottomLeftPx == other.bottomLeftPx)

    override fun hashCode(): Int {
        var result = topLeftPx.hashCode()
        result = 31 * result + topRightPx.hashCode()
        result = 31 * result + bottomRightPx.hashCode()
        result = 31 * result + bottomLeftPx.hashCode()
        return result
    }
}

private data class FrameworkCornerRadiiPx(val topPx: Int?, val bottomPx: Int?)

@Volatile
private var cachedFrameworkCornerRadii: FrameworkCornerRadiiPx? = null

private fun queryFrameworkCornerRadiusPx(context: Context, resName: String): Int {
    val id = context.resources.getIdentifier(resName, "dimen", "android")
    return if (id > 0) context.resources.getDimensionPixelSize(id) else 0
}

private fun resolveFrameworkCornerRadiiPx(context: Context): FrameworkCornerRadiiPx {
    cachedFrameworkCornerRadii?.let { return it }
    val genericPx = queryFrameworkCornerRadiusPx(context, "rounded_corner_radius")
    val topPx = queryFrameworkCornerRadiusPx(context, "rounded_corner_radius_top")
        .takeIf { it > 0 } ?: genericPx.takeIf { it > 0 }
    val bottomPx = queryFrameworkCornerRadiusPx(context, "rounded_corner_radius_bottom")
        .takeIf { it > 0 } ?: genericPx.takeIf { it > 0 }
    return FrameworkCornerRadiiPx(topPx, bottomPx).also { cachedFrameworkCornerRadii = it }
}

@Composable
private fun rememberColorOSLeadingCornerShape(): Shape {
    val context = LocalContext.current
    val density = LocalDensity.current
    val rootWindowInsets = LocalView.current.rootWindowInsets
    return remember(density, rootWindowInsets) {
        val fallbackPx = with(density) { COLOROS_FALLBACK_SCREEN_CORNER_RADIUS.toPx() }
        val frameworkRadii = resolveFrameworkCornerRadiiPx(context)

        var tl = frameworkRadii.topPx?.toFloat() ?: fallbackPx
        var tr = frameworkRadii.topPx?.toFloat() ?: fallbackPx
        var br = frameworkRadii.bottomPx?.toFloat() ?: fallbackPx
        var bl = frameworkRadii.bottomPx?.toFloat() ?: fallbackPx

        if (rootWindowInsets != null) {
            rootWindowInsets.getRoundedCorner(RoundedCorner.POSITION_TOP_LEFT)
                ?.radius?.takeIf { it > 0 }?.let { tl = it.toFloat() }
            rootWindowInsets.getRoundedCorner(RoundedCorner.POSITION_TOP_RIGHT)
                ?.radius?.takeIf { it > 0 }?.let { tr = it.toFloat() }
            rootWindowInsets.getRoundedCorner(RoundedCorner.POSITION_BOTTOM_RIGHT)
                ?.radius?.takeIf { it > 0 }?.let { br = it.toFloat() }
            rootWindowInsets.getRoundedCorner(RoundedCorner.POSITION_BOTTOM_LEFT)
                ?.radius?.takeIf { it > 0 }?.let { bl = it.toFloat() }
        }

        ColorOSLeadingCornerShape(tl, tr, br, bl)
    }
}

private fun Modifier.blockInactivePage(blocked: Boolean): Modifier = if (blocked) {
    clearAndSetSemantics { hideFromAccessibility() }.pointerInput(Unit) {
        awaitPointerEventScope {
            while (true) {
                awaitPointerEvent(PointerEventPass.Initial).changes.forEach { it.consume() }
            }
        }
    }
} else {
    this
}

@Stable
private class NeriPageLayerState(initiallyVisible: Boolean) {
    /** `0f` = fully presented on screen, `1f` = exited off-screen right. Read ONLY in layer/draw phases. */
    var slideFraction by mutableFloatStateOf(if (initiallyVisible) 0f else 1f)
    var settledHidden by mutableStateOf(!initiallyVisible)
    var settledOpen by mutableStateOf(initiallyVisible)
    var isDragging by mutableStateOf(false)
    var isCancelling by mutableStateOf(false)
    var gestureCommitting = false
    var commitReleaseVelocity = 0f
    var openJob: Job? = null
    var cancelJob: Job? = null
    val velocityTracker = ColorOSGestureVelocityTracker()
}

/**
 * 1:1 NeriPlayer ColorOS 17 continuous-depth predictive-back scene layer:
 * - Zero recompositions during gesture drag, spring settle, or 500ms push/pop (`slideFraction` read only in draw/layer).
 * - Leading screen-bezel continuous-corner clipping (`ColorOSLeadingCornerShape`) strictly while mid-slide.
 * - Critically-damped `1.0f / 146.0f` settle spring with smoothed finger velocity, analytical overshoot clamping,
 *   and mid-spring re-grab.
 */
@Composable
internal fun SubPageOverlayLayer(
    visible: Boolean,
    backEnabled: Boolean,
    maxDimAlpha: Float = COLOROS_UNDERLAY_DIM_MAX_ALPHA,
    onDismissed: () -> Unit,
    underlay: @Composable () -> Unit,
    overlay: @Composable (requestClose: () -> Unit) -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val state = remember { NeriPageLayerState(initiallyVisible = visible) }
    val currentOnDismissed by rememberUpdatedState(onDismissed)
    val isRtl = LocalLayoutDirection.current == LayoutDirection.Rtl
    val dir = if (isRtl) -1f else 1f
    val leadingCornerShape = rememberColorOSLeadingCornerShape()

    DisposableEffect(state) {
        onDispose {
            state.openJob?.cancel()
            state.cancelJob?.cancel()
        }
    }

    LaunchedEffect(visible) {
        state.openJob?.cancel()
        state.openJob = null
        state.cancelJob?.cancel()
        state.cancelJob = null
        state.isCancelling = false
        if (visible) {
            state.settledHidden = false
            state.gestureCommitting = false
            val startSlide = state.slideFraction.coerceIn(0f, 1f)
            if (startSlide > 0.001f) {
                state.settledOpen = false
                val job = launch {
                    context.notifyInteractiveMotionForRefreshRate()
                    val anim = Animatable(startSlide)
                    anim.updateBounds(0f, 1f)
                    anim.animateTo(
                        targetValue = 0f,
                        animationSpec = tween(
                            durationMillis = COLOROS_SUBPAGE_TRANSITION_MS,
                            easing = ColorOSSubPageEasing,
                        ),
                    ) {
                        state.slideFraction = value.coerceIn(0f, 1f)
                    }
                    state.slideFraction = 0f
                    state.settledOpen = true
                }
                state.openJob = job
            } else {
                state.slideFraction = 0f
                state.settledOpen = true
            }
        } else {
            state.settledOpen = false
            val fromGesture = state.gestureCommitting
            val rawVelocity = state.commitReleaseVelocity
            state.gestureCommitting = false
            state.commitReleaseVelocity = 0f
            val startSlide = state.slideFraction.coerceIn(0f, 1f)
            val remaining = (1f - startSlide).coerceAtLeast(0f)
            try {
                if (remaining > COLOROS_SPRING_VISIBILITY_THRESHOLD) {
                    context.notifyInteractiveMotionForRefreshRate()
                    val anim = Animatable(startSlide)
                    anim.updateBounds(0f, 1f)
                    if (fromGesture) {
                        val initialVel = clampColorOSCommitVelocity(rawVelocity, remaining)
                        anim.animateTo(
                            targetValue = 1f,
                            animationSpec = ColorOSBackSettleSpring,
                            initialVelocity = initialVel,
                        ) {
                            state.slideFraction = value.coerceIn(0f, 1f)
                        }
                    } else {
                        anim.animateTo(
                            targetValue = 1f,
                            animationSpec = tween(
                                durationMillis = COLOROS_SUBPAGE_TRANSITION_MS,
                                easing = ColorOSSubPageEasing,
                            ),
                        ) {
                            state.slideFraction = value.coerceIn(0f, 1f)
                        }
                    }
                }
                state.slideFraction = 1f
                state.settledHidden = true
            } finally {
                if (!visible && state.slideFraction >= 1f - COLOROS_SPRING_VISIBILITY_THRESHOLD) {
                    state.settledHidden = true
                }
            }
        }
    }

    // Registered BEFORE overlay() so inner dialog BackHandlers inside overlay() take precedence automatically.
    PredictiveBackHandler(enabled = visible && backEnabled) { backEvents ->
        context.notifyInteractiveMotionForRefreshRate()
        val interrupted = state.cancelJob?.isActive == true || state.openJob?.isActive == true
        val resumeAnchor = if (interrupted) {
            state.slideFraction.coerceIn(0f, COLOROS_BACK_MAX_DRAG_PROGRESS)
        } else {
            0f
        }
        state.openJob?.cancel()
        state.openJob = null
        state.cancelJob?.cancel()
        state.cancelJob = null
        state.isCancelling = false
        state.settledOpen = false
        state.velocityTracker.reset()
        try {
            backEvents.collect { event ->
                context.notifyInteractiveMotionForRefreshRate()
                state.isDragging = true
                state.velocityTracker.record(event.progress)
                state.slideFraction = colorOSAnchoredProgress(resumeAnchor, event.progress)
            }
            state.isDragging = false
            state.commitReleaseVelocity = state.velocityTracker.consumeReleaseVelocity()
            state.gestureCommitting = true
            currentOnDismissed()
        } catch (cancelled: CancellationException) {
            state.isDragging = false
            val startSlide = state.slideFraction.coerceIn(0f, COLOROS_BACK_MAX_DRAG_PROGRESS)
            val cancelVel = clampColorOSCancelVelocity(
                state.velocityTracker.consumeReleaseVelocity(),
                startSlide,
            )
            if (startSlide > COLOROS_SPRING_VISIBILITY_THRESHOLD) {
                state.cancelJob = scope.launch {
                    state.isCancelling = true
                    context.notifyInteractiveMotionForRefreshRate()
                    try {
                        val anim = Animatable(startSlide)
                        anim.updateBounds(0f, 1f)
                        anim.animateTo(
                            targetValue = 0f,
                            animationSpec = ColorOSBackSettleSpring,
                            initialVelocity = cancelVel,
                        ) {
                            state.slideFraction = value.coerceIn(0f, 1f)
                        }
                        state.slideFraction = 0f
                        if (visible) state.settledOpen = true
                    } finally {
                        state.isCancelling = false
                    }
                }
            } else {
                state.slideFraction = 0f
                if (visible) state.settledOpen = true
            }
            throw cancelled
        }
    }

    val requestClose: () -> Unit = {
        if (visible) {
            state.gestureCommitting = false
            state.commitReleaseVelocity = 0f
            currentOnDismissed()
        }
    }

    val overlayMounted = visible || !state.settledHidden
    val underlayBlocked = overlayMounted
    val overlayBlocked = !visible || !state.settledOpen || state.isDragging || state.isCancelling

    Box(Modifier.fillMaxSize()) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .graphicsLayer {
                    transformOrigin = TransformOrigin.Center
                    if (!overlayMounted) {
                        translationX = 0f
                    } else {
                        val cover = (1f - state.slideFraction.coerceIn(0f, 1f)).coerceIn(0f, 1f)
                        translationX = -dir * size.width * COLOROS_BACK_UNDERLAY_PARALLAX_FRACTION * cover
                    }
                }
                .drawWithContent {
                    drawContent()
                    if (overlayMounted) {
                        val dim = (maxDimAlpha * (1f - state.slideFraction.coerceIn(0f, 1f))).coerceIn(0f, 1f)
                        if (dim > 0.001f) {
                            drawRect(Color.Black, alpha = dim)
                        }
                    }
                }
                .blockInactivePage(underlayBlocked),
        ) {
            underlay()
        }

        if (overlayMounted) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .graphicsLayer {
                        transformOrigin = TransformOrigin.Center
                        scaleX = 1f
                        scaleY = 1f
                        translationY = 0f
                        alpha = 1f
                        shadowElevation = 0f
                        val slide = state.slideFraction.coerceIn(0f, 1f)
                        val tx = if (slide <= 0.0001f) 0f else dir * size.width * slide
                        translationX = tx
                        if (shouldClipColorOSLeadingTranslation(tx, size.width, isRtl)) {
                            shape = leadingCornerShape
                            clip = true
                        } else {
                            clip = false
                        }
                    }
                    .blockInactivePage(overlayBlocked),
            ) {
                overlay(requestClose)
            }
        }
    }
}

// ============================================================================
// Open Source Licenses Data & About / Open Source Screens (COUI + MD3 Unified)
// ============================================================================

private data class OpenSourceEntry(
    val name: String,
    val license: String,
    val author: String,
    val url: String,
    val detailsZh: String,
    val detailsEn: String,
)

private fun OpenSourceEntry.displayOrigin(): String {
    val hostAndPath = url.removePrefix("https://")
    val ghSlug = hostAndPath.removePrefix("github.com/")
    return if (ghSlug.length < hostAndPath.length && '/' in ghSlug) ghSlug else hostAndPath
}

private val UpstreamEntries = listOf(
    OpenSourceEntry(
        name = "fcmfix-coloros",
        license = "MIT",
        author = "ByteJuno (Artifical0)",
        url = "https://github.com/ByteJuno/fcmfix-coloros",
        detailsZh = "面向 ColorOS 16/17 的上游适配分支，提供广播真实发送方归属校验、20 秒投递保护窗口与 Google 网络策略修复基准。",
        detailsEn = "Upstream ColorOS 16/17 adaptation providing verified GMS broadcast attribution, 20-second delivery protection windows, and Google network policy fixes.",
    ),
    OpenSourceEntry(
        name = "fcmfix",
        license = "MIT",
        author = "kooritea",
        url = "https://github.com/kooritea/fcmfix",
        detailsZh = "Android FCM 推送唤醒已停止应用与保留通知 Xposed 模块的最初开源实现。",
        detailsEn = "Original Xposed module enabling Android FCM push delivery to stopped apps and preserving notifications.",
    ),
)

private val ThirdPartyDependencies = listOf(
    OpenSourceEntry(
        name = "compose-coui-ui",
        license = "Apache-2.0",
        author = "suqi8",
        url = "https://github.com/suqi8/compose-coui-ui",
        detailsZh = "面向 Compose Multiplatform 的 ColorOS 设计系统组件库，提供超椭圆卡片、实时模糊、顶栏动效与偏好设置组件。",
        detailsEn = "ColorOS design system components for Compose Multiplatform, including squircle cards, real-time blur, top bars, and preferences.",
    ),
    OpenSourceEntry(
        name = "libxposed",
        license = "Apache-2.0",
        author = "libxposed",
        url = "https://github.com/libxposed",
        detailsZh = "现代 Xposed 模块接口与跨进程配置服务库（API 102：libxposed-api / interface / service）。",
        detailsEn = "Modern Xposed module API 102 and remote preferences service libraries.",
    ),
    OpenSourceEntry(
        name = "AndroidX Jetpack",
        license = "Apache-2.0",
        author = "Google / AOSP",
        url = "https://developer.android.com/jetpack",
        detailsZh = "Android 官方 Jetpack Compose 声明式 UI 框架、Material 3 Expressive 组件与 Activity / Lifecycle 基础库。",
        detailsEn = "Official Jetpack Compose UI toolkit, Material 3 Expressive components, and Activity / Lifecycle libraries.",
    ),
    OpenSourceEntry(
        name = "Kotlin Coroutines",
        license = "Apache-2.0",
        author = "JetBrains",
        url = "https://github.com/JetBrains/kotlin",
        detailsZh = "Kotlin 标准库与结构化并发协程运行时。",
        detailsEn = "Kotlin standard library and structured concurrency coroutines runtime.",
    ),
    OpenSourceEntry(
        name = "Material Symbols",
        license = "Apache-2.0",
        author = "Google",
        url = "https://fonts.google.com/icons",
        detailsZh = "Google Material Symbols 矢量图标资源。",
        detailsEn = "Google Material Symbols vector icon assets.",
    ),
)

private const val PROJECT_MIT_LICENSE_TEXT = """MIT License

Copyright (c) 2026 kooritea
Copyright (c) 2026 ByteJuno
Copyright (c) 2026 zopulus

Permission is hereby granted, free of charge, to any person obtaining a copy of this software and associated documentation files (the "Software"), to deal in the Software without restriction, including without limitation the rights to use, copy, modify, merge, publish, distribute, sublicense, and/or sell copies of the Software, and to permit persons to whom the Software is furnished to do so, subject to the following conditions:

The above copyright notice and this permission notice shall be included in all copies or substantial portions of the Software.

THE SOFTWARE IS PROVIDED "AS IS", WITHOUT WARRANTY OF ANY KIND, EXPRESS OR IMPLIED, INCLUDING BUT NOT LIMITED TO THE WARRANTIES OF MERCHANTABILITY, FITNESS FOR A PARTICULAR PURPOSE AND NONINFRINGEMENT. IN NO EVENT SHALL THE AUTHORS OR COPYRIGHT HOLDERS BE LIABLE FOR ANY CLAIM, DAMAGES OR OTHER LIABILITY, WHETHER IN AN ACTION OF CONTRACT, TORT OR OTHERWISE, ARISING FROM, OUT OF OR IN CONNECTION WITH THE SOFTWARE OR THE USE OR OTHER DEALINGS IN THE SOFTWARE."""

private val selfApp = InstalledApp(BuildConfig.APPLICATION_ID, "Fcmfix")

private fun Context.openExternalUrl(url: String) {
    runCatching {
        val intent = Intent(Intent.ACTION_VIEW, url.toUri()).apply {
            if (this@openExternalUrl !is android.app.Activity) {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
        }
        startActivity(intent)
    }
}

@Composable
internal fun CouiAboutScreen(
    versionName: String,
    versionCode: Int,
    isCheckingUpdate: Boolean,
    autoCheckUpdate: Boolean,
    onCheckUpdate: () -> Unit,
    onAutoCheckUpdateChange: (Boolean) -> Unit,
    onOpenLicenses: () -> Unit,
    onBack: () -> Unit,
) {
    val context = LocalContext.current
    val colors = COUITheme.colorScheme
    val isDark = colors.isDark
    val appIconBitmap = AppIcons.bitmap(selfApp, 240)
    val iconShape = remember { SquircleShape(cornerRadius = 17.dp) }
    val badgeShape = remember { SquircleShape(cornerRadius = 13.dp) }
    val afdianAccent = if (isDark) Color(0xFFB392F8) else Color(0xFF946CE6)
    val afdianBadgeBg = Color(0xFF946CE6).copy(alpha = if (isDark) 0.22f else 0.12f)
    val openGitHub = { context.openExternalUrl(AppUpdateChecker.GITHUB_REPO_URL) }
    val openAfdian = { context.openExternalUrl(AppUpdateChecker.AFDIAN_SPONSOR_URL) }

    CouiPageScaffold(
        title = stringResource(R.string.about_title),
        scrollBehavior = COUIScrollBehavior(),
        onBack = onBack,
    ) { padding, behavior ->
        CouiPageList(rememberLazyListState(), padding, behavior) {
            item(key = "about_header") {
                Column(
                    modifier = Modifier.fillMaxWidth().padding(top = 12.dp, bottom = 22.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    Box(
                        modifier = Modifier
                            .size(68.dp)
                            .clip(iconShape)
                            .background(colors.cardBackground),
                        contentAlignment = Alignment.Center,
                    ) {
                        if (appIconBitmap != null) {
                            Image(
                                bitmap = appIconBitmap,
                                contentDescription = null,
                                modifier = Modifier.fillMaxSize(),
                            )
                        }
                    }
                    Spacer(Modifier.height(12.dp))
                    CouiText(
                        text = stringResource(R.string.app_name),
                        fontSize = 18.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = colors.labelPrimary,
                    )
                    Spacer(Modifier.height(4.dp))
                    CouiText(
                        text = stringResource(R.string.about_version, versionName, versionCode),
                        fontSize = 13.5.sp,
                        color = colors.labelSecondary,
                    )
                }
            }

            item(key = "about_sponsor_and_github") {
                PreferenceCategory(title = stringResource(R.string.about_open_source_and_sponsor))
                CouiCard(
                    insideMargin = PaddingValues(horizontal = 18.dp, vertical = 16.dp),
                    modifier = Modifier.fillMaxWidth().couiCardSpacing(),
                ) {
                    CouiText(
                        text = stringResource(R.string.about_sponsor_desc),
                        fontSize = 13.5.sp,
                        lineHeight = 20.sp,
                        color = colors.labelSecondary,
                    )
                    Spacer(Modifier.height(14.dp))
                    CouiHorizontalDivider()
                    Spacer(Modifier.height(16.dp))

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(
                            modifier = Modifier.weight(1f),
                            horizontalAlignment = Alignment.CenterHorizontally,
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(50.dp)
                                    .clip(badgeShape)
                                    .background(colors.secondaryContainer)
                                    .clickable(onClick = openGitHub),
                                contentAlignment = Alignment.Center,
                            ) {
                                Image(
                                    painter = painterResource(R.drawable.ic_github),
                                    contentDescription = stringResource(R.string.about_github),
                                    colorFilter = ColorFilter.tint(colors.labelPrimary),
                                    modifier = Modifier.size(26.dp),
                                )
                            }
                            Spacer(Modifier.height(8.dp))
                            CouiText(
                                text = stringResource(R.string.about_github),
                                fontSize = 14.sp,
                                fontWeight = FontWeight.Medium,
                                color = colors.labelPrimary,
                            )
                            Spacer(Modifier.height(10.dp))
                            CouiTextButton(
                                text = stringResource(R.string.about_repo_button),
                                onClick = openGitHub,
                                modifier = Modifier.fillMaxWidth(),
                            )
                        }

                        Column(
                            modifier = Modifier.weight(1f),
                            horizontalAlignment = Alignment.CenterHorizontally,
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(50.dp)
                                    .clip(badgeShape)
                                    .background(afdianBadgeBg)
                                    .clickable(onClick = openAfdian),
                                contentAlignment = Alignment.Center,
                            ) {
                                Image(
                                    painter = painterResource(R.drawable.ic_afdian),
                                    contentDescription = stringResource(R.string.about_afdian),
                                    colorFilter = ColorFilter.tint(afdianAccent),
                                    modifier = Modifier.size(26.dp),
                                )
                            }
                            Spacer(Modifier.height(8.dp))
                            CouiText(
                                text = stringResource(R.string.about_afdian),
                                fontSize = 14.sp,
                                fontWeight = FontWeight.Medium,
                                color = colors.labelPrimary,
                            )
                            Spacer(Modifier.height(10.dp))
                            CouiTextButton(
                                text = stringResource(R.string.about_sponsor_button),
                                colors = CouiButtonDefaults.textButtonColorsPrimary(),
                                onClick = openAfdian,
                                modifier = Modifier.fillMaxWidth(),
                            )
                        }
                    }
                }
            }

            item(key = "about_update_group") {
                PreferenceCategory(title = stringResource(R.string.about_version_and_license))
                CouiCard(Modifier.couiCardSpacing()) {
                    CardListGroup {
                        item {
                            ArrowPreference(
                                title = stringResource(R.string.about_check_update),
                                enabled = !isCheckingUpdate,
                                endActions = {
                                    CouiSummaryEndText(
                                        if (isCheckingUpdate) stringResource(R.string.about_checking_update)
                                        else versionName
                                    )
                                },
                                onClick = onCheckUpdate,
                            )
                        }
                        item {
                            SwitchPreference(
                                title = stringResource(R.string.about_auto_check_update),
                                checked = autoCheckUpdate,
                                onCheckedChange = onAutoCheckUpdateChange,
                            )
                        }
                        item {
                            ArrowPreference(
                                title = stringResource(R.string.about_licenses),
                                summary = stringResource(R.string.about_licenses_summary),
                                onClick = onOpenLicenses,
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
internal fun CouiOpenSourceScreen(onBack: () -> Unit) {
    val context = LocalContext.current
    val colors = COUITheme.colorScheme
    val isZh = LocalConfiguration.current.locales.get(0)?.language?.startsWith("zh") == true
    var showProjectLicense by remember { mutableStateOf(false) }
    var keepProjectLicenseMounted by remember { mutableStateOf(false) }
    var retainedDep by remember { mutableStateOf<OpenSourceEntry?>(null) }
    var showDepDialog by remember { mutableStateOf(false) }

    CouiPageScaffold(
        title = stringResource(R.string.about_licenses),
        scrollBehavior = COUIScrollBehavior(),
        onBack = onBack,
    ) { padding, behavior ->
        CouiPageList(rememberLazyListState(), padding, behavior) {
            item(key = "oss_project_and_upstream") {
                PreferenceCategory(title = stringResource(R.string.oss_project_group))
                CouiCard(Modifier.couiCardSpacing()) {
                    CardListGroup {
                        item(key = "self_mit") {
                            ArrowPreference(
                                title = stringResource(R.string.app_name),
                                summary = stringResource(R.string.oss_project_summary),
                                endActions = { CouiSummaryEndText("MIT") },
                                onClick = {
                                    keepProjectLicenseMounted = true
                                    showProjectLicense = true
                                },
                            )
                        }
                        UpstreamEntries.forEach { entry ->
                            item(key = entry.name) {
                                ArrowPreference(
                                    title = entry.name,
                                    summary = entry.displayOrigin(),
                                    endActions = { CouiSummaryEndText(entry.license) },
                                    onClick = {
                                        retainedDep = entry
                                        showDepDialog = true
                                    },
                                )
                            }
                        }
                    }
                }
            }

            item(key = "oss_third_party") {
                PreferenceCategory(title = stringResource(R.string.oss_third_party_group))
                CouiCard(Modifier.couiCardSpacing()) {
                    CardListGroup {
                        ThirdPartyDependencies.forEach { dep ->
                            item(key = dep.name) {
                                ArrowPreference(
                                    title = dep.name,
                                    summary = dep.displayOrigin(),
                                    endActions = { CouiSummaryEndText(dep.license) },
                                    onClick = {
                                        retainedDep = dep
                                        showDepDialog = true
                                    },
                                )
                            }
                        }
                    }
                }
            }
        }

        if (keepProjectLicenseMounted) {
            val backdrop = dialogBackdrop()
            OverlayDialog(
                show = showProjectLicense,
                title = stringResource(R.string.oss_mit_dialog_title),
                onDismissRequest = { showProjectLicense = false },
                onDismissFinished = { keepProjectLicenseMounted = false },
                backgroundModifier = backdrop ?: Modifier,
                backgroundColor = if (backdrop == null) DialogDefaults.backgroundColor() else Color.Transparent,
                materialStroke = backdrop != null,
            ) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 24.dp, vertical = 6.dp)
                        .heightIn(max = 260.dp)
                        .verticalScroll(rememberScrollState()),
                ) {
                    CouiText(
                        text = PROJECT_MIT_LICENSE_TEXT,
                        fontSize = 12.5.sp,
                        lineHeight = 18.5.sp,
                        color = colors.labelSecondary,
                    )
                }
                DialogButtonBar(
                    negative = DialogButtonBarAction(stringResource(R.string.action_close)) {
                        showProjectLicense = false
                    },
                    positive = DialogButtonBarAction(stringResource(R.string.oss_project_home)) {
                        showProjectLicense = false
                        context.openExternalUrl(AppUpdateChecker.GITHUB_REPO_URL)
                    },
                )
            }
        }

        val dep = retainedDep
        if (dep != null) {
            val backdrop = dialogBackdrop()
            OverlayDialog(
                show = showDepDialog,
                title = dep.name,
                onDismissRequest = { showDepDialog = false },
                onDismissFinished = { retainedDep = null },
                backgroundModifier = backdrop ?: Modifier,
                backgroundColor = if (backdrop == null) DialogDefaults.backgroundColor() else Color.Transparent,
                materialStroke = backdrop != null,
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 24.dp, vertical = 6.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    CouiText(
                        text = stringResource(R.string.oss_meta_format, dep.license, dep.author),
                        fontSize = 13.sp,
                        fontWeight = FontWeight.Medium,
                        color = colors.primary,
                    )
                    CouiText(
                        text = if (isZh) dep.detailsZh else dep.detailsEn,
                        fontSize = 13.5.sp,
                        lineHeight = 20.sp,
                        color = colors.labelSecondary,
                    )
                }
                DialogButtonBar(
                    negative = DialogButtonBarAction(stringResource(R.string.action_close)) {
                        showDepDialog = false
                    },
                    positive = DialogButtonBarAction(stringResource(R.string.oss_visit_repo)) {
                        val url = dep.url
                        showDepDialog = false
                        context.openExternalUrl(url)
                    },
                )
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalMaterial3ExpressiveApi::class)
@Composable
internal fun Md3AboutScreen(
    versionName: String,
    versionCode: Int,
    isCheckingUpdate: Boolean,
    autoCheckUpdate: Boolean,
    onCheckUpdate: () -> Unit,
    onAutoCheckUpdateChange: (Boolean) -> Unit,
    onOpenLicenses: () -> Unit,
    onBack: () -> Unit,
) {
    val context = LocalContext.current
    val haptics = LocalHapticFeedback.current
    val isDark = isSystemInDarkTheme()
    val appIconBitmap = AppIcons.bitmap(selfApp, 240)
    val scrollBehavior = Md3TopAppBarDefaults.exitUntilCollapsedScrollBehavior(rememberTopAppBarState())
    val scheme = MaterialTheme.colorScheme
    val afdianAccent = if (isDark) Color(0xFFB392F8) else Color(0xFF946CE6)
    val afdianBadgeBg = Color(0xFF946CE6).copy(alpha = if (isDark) 0.22f else 0.12f)
    val openGitHub = {
        haptics.performHapticFeedback(HapticFeedbackType.VirtualKey)
        context.openExternalUrl(AppUpdateChecker.GITHUB_REPO_URL)
    }
    val openAfdian = {
        haptics.performHapticFeedback(HapticFeedbackType.VirtualKey)
        context.openExternalUrl(AppUpdateChecker.AFDIAN_SPONSOR_URL)
    }

    Md3Scaffold(
        containerColor = scheme.surfaceContainer,
        contentWindowInsets = WindowInsets.safeDrawing,
    ) { contentPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(contentPadding)
                .nestedScroll(scrollBehavior.nestedScrollConnection),
        ) {
            TwoRowsTopAppBar(
                expandedHeight = Md3TopAppBarDefaults.LargeFlexibleAppBarWithoutSubtitleExpandedHeight,
                title = { expanded ->
                    Md3Text(
                        stringResource(R.string.about_title),
                        modifier = Modifier.padding(start = 4.dp),
                        style = if (expanded) MaterialTheme.typography.displaySmall else MaterialTheme.typography.titleLarge,
                    )
                },
                navigationIcon = {
                    Md3IconButton(onClick = {
                        haptics.performHapticFeedback(HapticFeedbackType.VirtualKey)
                        onBack()
                    }) {
                        Md3Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = stringResource(R.string.action_back))
                    }
                },
                colors = Md3TopAppBarDefaults.topAppBarColors(
                    containerColor = scheme.surfaceContainer,
                    scrolledContainerColor = scheme.surfaceContainer,
                ),
                windowInsets = WindowInsets(0, 0, 0, 0),
                scrollBehavior = scrollBehavior,
            )

            LazyColumn(
                modifier = Modifier.weight(1f).fillMaxWidth(),
                contentPadding = PaddingValues(start = 20.dp, top = 8.dp, end = 20.dp, bottom = 28.dp),
                verticalArrangement = Arrangement.spacedBy(20.dp),
            ) {
                item(key = "md3_about_header") {
                    Column(
                        modifier = Modifier.fillMaxWidth().padding(top = 4.dp, bottom = 6.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                    ) {
                        Box(
                            modifier = Modifier
                                .size(68.dp)
                                .clip(RoundedCornerShape(18.dp))
                                .background(scheme.surfaceBright),
                            contentAlignment = Alignment.Center,
                        ) {
                            if (appIconBitmap != null) {
                                Image(
                                    bitmap = appIconBitmap,
                                    contentDescription = null,
                                    modifier = Modifier.fillMaxSize(),
                                )
                            }
                        }
                        Spacer(Modifier.height(12.dp))
                        Md3Text(
                            text = stringResource(R.string.app_name),
                            style = MaterialTheme.typography.titleLarge,
                            color = scheme.onSurface,
                        )
                        Spacer(Modifier.height(4.dp))
                        Md3Text(
                            text = stringResource(R.string.about_version, versionName, versionCode),
                            style = MaterialTheme.typography.bodyMedium,
                            color = scheme.onSurfaceVariant,
                        )
                    }
                }

                item(key = "md3_about_sponsor") {
                    Md3GroupTitle(stringResource(R.string.about_open_source_and_sponsor))
                    Surface(
                        modifier = Modifier.fillMaxWidth(),
                        color = scheme.surfaceBright,
                        shape = MaterialTheme.shapes.large,
                    ) {
                        Column(Modifier.padding(horizontal = 20.dp, vertical = 18.dp)) {
                            Md3Text(
                                text = stringResource(R.string.about_sponsor_desc),
                                style = MaterialTheme.typography.bodyMedium,
                                color = scheme.onSurfaceVariant,
                            )
                            Spacer(Modifier.height(14.dp))
                            Md3HorizontalDivider(color = scheme.outlineVariant.copy(alpha = 0.45f))
                            Spacer(Modifier.height(16.dp))

                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(12.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Column(
                                    modifier = Modifier.weight(1f),
                                    horizontalAlignment = Alignment.CenterHorizontally,
                                ) {
                                    Box(
                                        modifier = Modifier
                                            .size(50.dp)
                                            .clip(RoundedCornerShape(14.dp))
                                            .background(scheme.secondaryContainer)
                                            .clickable(onClick = openGitHub),
                                        contentAlignment = Alignment.Center,
                                    ) {
                                        Image(
                                            painter = painterResource(R.drawable.ic_github),
                                            contentDescription = stringResource(R.string.about_github),
                                            colorFilter = ColorFilter.tint(scheme.onSecondaryContainer),
                                            modifier = Modifier.size(26.dp),
                                        )
                                    }
                                    Spacer(Modifier.height(8.dp))
                                    Md3Text(stringResource(R.string.about_github), style = MaterialTheme.typography.titleSmall)
                                    Spacer(Modifier.height(10.dp))
                                    FilledTonalButton(
                                        onClick = openGitHub,
                                        modifier = Modifier.fillMaxWidth(),
                                    ) {
                                        Md3Text(stringResource(R.string.about_repo_button), maxLines = 1)
                                    }
                                }

                                Column(
                                    modifier = Modifier.weight(1f),
                                    horizontalAlignment = Alignment.CenterHorizontally,
                                ) {
                                    Box(
                                        modifier = Modifier
                                            .size(50.dp)
                                            .clip(RoundedCornerShape(14.dp))
                                            .background(afdianBadgeBg)
                                            .clickable(onClick = openAfdian),
                                        contentAlignment = Alignment.Center,
                                    ) {
                                        Image(
                                            painter = painterResource(R.drawable.ic_afdian),
                                            contentDescription = stringResource(R.string.about_afdian),
                                            colorFilter = ColorFilter.tint(afdianAccent),
                                            modifier = Modifier.size(26.dp),
                                        )
                                    }
                                    Spacer(Modifier.height(8.dp))
                                    Md3Text(stringResource(R.string.about_afdian), style = MaterialTheme.typography.titleSmall)
                                    Spacer(Modifier.height(10.dp))
                                    Button(
                                        onClick = openAfdian,
                                        modifier = Modifier.fillMaxWidth(),
                                    ) {
                                        Md3Text(stringResource(R.string.about_sponsor_button), maxLines = 1)
                                    }
                                }
                            }
                        }
                    }
                }

                item(key = "md3_about_version_group") {
                    Md3GroupTitle(stringResource(R.string.about_version_and_license))
                    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        val checkInteraction = remember { MutableInteractionSource() }
                        SegmentedListItem(
                            verticalAlignment = Alignment.CenterVertically,
                            enabled = !isCheckingUpdate,
                            onClick = {
                                haptics.performHapticFeedback(HapticFeedbackType.VirtualKey)
                                onCheckUpdate()
                            },
                            shapes = ListItemDefaults.segmentedShapes(0, 3),
                            interactionSource = checkInteraction,
                            colors = expressiveSegmentedColors(),
                            trailingContent = {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                                ) {
                                    Md3Text(
                                        if (isCheckingUpdate) stringResource(R.string.about_checking_update) else versionName,
                                        style = MaterialTheme.typography.bodyMedium,
                                        color = scheme.onSurfaceVariant,
                                    )
                                    Md3Icon(Icons.AutoMirrored.Filled.ArrowForward, contentDescription = null)
                                }
                            },
                            content = { Md3Text(stringResource(R.string.about_check_update)) },
                        )

                        val autoInteraction = remember { MutableInteractionSource() }
                        SegmentedListItem(
                            verticalAlignment = Alignment.CenterVertically,
                            onClick = {
                                haptics.performHapticFeedback(HapticFeedbackType.VirtualKey)
                                onAutoCheckUpdateChange(!autoCheckUpdate)
                            },
                            shapes = ListItemDefaults.segmentedShapes(1, 3),
                            interactionSource = autoInteraction,
                            colors = expressiveSegmentedColors(),
                            trailingContent = {
                                Switch(
                                    checked = autoCheckUpdate,
                                    onCheckedChange = null,
                                    interactionSource = autoInteraction,
                                    thumbContent = {
                                        Md3Icon(
                                            imageVector = if (autoCheckUpdate) Icons.Filled.Check else Icons.Filled.Close,
                                            contentDescription = null,
                                            modifier = Modifier.size(SwitchDefaults.IconSize),
                                        )
                                    },
                                )
                            },
                            content = { Md3Text(stringResource(R.string.about_auto_check_update)) },
                        )

                        val licenseInteraction = remember { MutableInteractionSource() }
                        SegmentedListItem(
                            verticalAlignment = Alignment.CenterVertically,
                            onClick = {
                                haptics.performHapticFeedback(HapticFeedbackType.VirtualKey)
                                onOpenLicenses()
                            },
                            shapes = ListItemDefaults.segmentedShapes(2, 3),
                            interactionSource = licenseInteraction,
                            colors = expressiveSegmentedColors(),
                            supportingContent = { Md3Text(stringResource(R.string.about_licenses_summary)) },
                            trailingContent = { Md3Icon(Icons.AutoMirrored.Filled.ArrowForward, contentDescription = null) },
                            content = { Md3Text(stringResource(R.string.about_licenses)) },
                        )
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalMaterial3ExpressiveApi::class)
@Composable
internal fun Md3OpenSourceScreen(onBack: () -> Unit) {
    val context = LocalContext.current
    val haptics = LocalHapticFeedback.current
    val isZh = LocalConfiguration.current.locales.get(0)?.language?.startsWith("zh") == true
    val scrollBehavior = Md3TopAppBarDefaults.exitUntilCollapsedScrollBehavior(rememberTopAppBarState())
    val scheme = MaterialTheme.colorScheme
    var showProjectLicense by remember { mutableStateOf(false) }
    var selectedDep by remember { mutableStateOf<OpenSourceEntry?>(null) }

    if (showProjectLicense) {
        AlertDialog(
            onDismissRequest = { showProjectLicense = false },
            title = { Md3Text(stringResource(R.string.oss_mit_dialog_title)) },
            text = {
                Box(Modifier.heightIn(max = 280.dp).verticalScroll(rememberScrollState())) {
                    Md3Text(PROJECT_MIT_LICENSE_TEXT, style = MaterialTheme.typography.bodySmall)
                }
            },
            confirmButton = {
                Md3TextButton(onClick = {
                    showProjectLicense = false
                    context.openExternalUrl(AppUpdateChecker.GITHUB_REPO_URL)
                }) {
                    Md3Text(stringResource(R.string.oss_project_home))
                }
            },
            dismissButton = {
                Md3TextButton(onClick = { showProjectLicense = false }) {
                    Md3Text(stringResource(R.string.action_close))
                }
            },
        )
    }

    selectedDep?.let { dep ->
        AlertDialog(
            onDismissRequest = { selectedDep = null },
            title = { Md3Text(dep.name) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Md3Text(
                        stringResource(R.string.oss_meta_format, dep.license, dep.author),
                        style = MaterialTheme.typography.labelLarge,
                        color = scheme.primary,
                    )
                    Md3Text(
                        if (isZh) dep.detailsZh else dep.detailsEn,
                        style = MaterialTheme.typography.bodyMedium,
                    )
                }
            },
            confirmButton = {
                Md3TextButton(onClick = {
                    val url = dep.url
                    selectedDep = null
                    context.openExternalUrl(url)
                }) {
                    Md3Text(stringResource(R.string.oss_visit_repo))
                }
            },
            dismissButton = {
                Md3TextButton(onClick = { selectedDep = null }) {
                    Md3Text(stringResource(R.string.action_close))
                }
            },
        )
    }

    Md3Scaffold(
        containerColor = scheme.surfaceContainer,
        contentWindowInsets = WindowInsets.safeDrawing,
    ) { contentPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(contentPadding)
                .nestedScroll(scrollBehavior.nestedScrollConnection),
        ) {
            TwoRowsTopAppBar(
                expandedHeight = Md3TopAppBarDefaults.LargeFlexibleAppBarWithoutSubtitleExpandedHeight,
                title = { expanded ->
                    Md3Text(
                        stringResource(R.string.about_licenses),
                        modifier = Modifier.padding(start = 4.dp),
                        style = if (expanded) MaterialTheme.typography.displaySmall else MaterialTheme.typography.titleLarge,
                    )
                },
                navigationIcon = {
                    Md3IconButton(onClick = {
                        haptics.performHapticFeedback(HapticFeedbackType.VirtualKey)
                        onBack()
                    }) {
                        Md3Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = stringResource(R.string.action_back))
                    }
                },
                colors = Md3TopAppBarDefaults.topAppBarColors(
                    containerColor = scheme.surfaceContainer,
                    scrolledContainerColor = scheme.surfaceContainer,
                ),
                windowInsets = WindowInsets(0, 0, 0, 0),
                scrollBehavior = scrollBehavior,
            )

            val projectRowsCount = 1 + UpstreamEntries.size
            LazyColumn(
                modifier = Modifier.weight(1f).fillMaxWidth(),
                contentPadding = PaddingValues(start = 20.dp, top = 8.dp, end = 20.dp, bottom = 28.dp),
                verticalArrangement = Arrangement.spacedBy(20.dp),
            ) {
                item(key = "md3_oss_project") {
                    Md3GroupTitle(stringResource(R.string.oss_project_group))
                    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        val selfInteraction = remember { MutableInteractionSource() }
                        SegmentedListItem(
                            verticalAlignment = Alignment.CenterVertically,
                            onClick = {
                                haptics.performHapticFeedback(HapticFeedbackType.VirtualKey)
                                showProjectLicense = true
                            },
                            shapes = ListItemDefaults.segmentedShapes(0, projectRowsCount),
                            interactionSource = selfInteraction,
                            colors = expressiveSegmentedColors(),
                            supportingContent = { Md3Text(stringResource(R.string.oss_project_summary)) },
                            trailingContent = {
                                Md3Text("MIT", style = MaterialTheme.typography.labelLarge, color = scheme.primary)
                            },
                            content = { Md3Text(stringResource(R.string.app_name)) },
                        )
                        UpstreamEntries.forEachIndexed { index, entry ->
                            key(entry.name) {
                                val interaction = remember { MutableInteractionSource() }
                                SegmentedListItem(
                                    verticalAlignment = Alignment.CenterVertically,
                                    onClick = {
                                        haptics.performHapticFeedback(HapticFeedbackType.VirtualKey)
                                        selectedDep = entry
                                    },
                                    shapes = ListItemDefaults.segmentedShapes(index + 1, projectRowsCount),
                                    interactionSource = interaction,
                                    colors = expressiveSegmentedColors(),
                                    supportingContent = {
                                        Md3Text(
                                            entry.displayOrigin(),
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                    },
                                    trailingContent = {
                                        Md3Text(entry.license, style = MaterialTheme.typography.labelLarge, color = scheme.primary)
                                    },
                                    content = { Md3Text(entry.name) },
                                )
                            }
                        }
                    }
                }

                item(key = "md3_oss_third_party") {
                    Md3GroupTitle(stringResource(R.string.oss_third_party_group))
                    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        ThirdPartyDependencies.forEachIndexed { index, dep ->
                            key(dep.name) {
                                val interaction = remember { MutableInteractionSource() }
                                SegmentedListItem(
                                    verticalAlignment = Alignment.CenterVertically,
                                    onClick = {
                                        haptics.performHapticFeedback(HapticFeedbackType.VirtualKey)
                                        selectedDep = dep
                                    },
                                    shapes = ListItemDefaults.segmentedShapes(index, ThirdPartyDependencies.size),
                                    interactionSource = interaction,
                                    colors = expressiveSegmentedColors(),
                                    supportingContent = {
                                        Md3Text(
                                            dep.displayOrigin(),
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                    },
                                    trailingContent = {
                                        Md3Text(dep.license, style = MaterialTheme.typography.labelLarge, color = scheme.primary)
                                    },
                                    content = { Md3Text(dep.name) },
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
internal fun UpdateAvailableDialog(
    updateInfo: AppUpdateInfo?,
    style: InterfaceStyle,
    onDismiss: () -> Unit,
    retainedCouiInfo: AppUpdateInfo? = null,
    onCouiDismissFinished: () -> Unit = {},
) {
    val context = LocalContext.current

    if (style == InterfaceStyle.COUI) {
        val info = retainedCouiInfo ?: updateInfo ?: return
        CouiScaffold(
            modifier = Modifier.fillMaxSize(),
            containerColor = Color.Transparent,
            contentWindowInsets = WindowInsets(0, 0, 0, 0),
        ) { _ ->
            val backdrop = dialogBackdrop()
            OverlayDialog(
                show = updateInfo != null,
                title = stringResource(R.string.about_update_found, info.versionLabel),
                onDismissRequest = onDismiss,
                onDismissFinished = onCouiDismissFinished,
                backgroundModifier = backdrop ?: Modifier,
                backgroundColor = if (backdrop == null) DialogDefaults.backgroundColor() else Color.Transparent,
                materialStroke = backdrop != null,
            ) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 24.dp, vertical = 6.dp)
                        .heightIn(max = 220.dp)
                        .verticalScroll(rememberScrollState()),
                ) {
                    CouiText(
                        text = info.changelog.ifBlank { stringResource(R.string.about_update_default_notes) },
                        fontSize = 14.sp,
                        lineHeight = 20.sp,
                        color = COUITheme.colorScheme.labelSecondary,
                    )
                }
                DialogButtonBar(
                    negative = DialogButtonBarAction(stringResource(R.string.about_update_later), onClick = onDismiss),
                    positive = DialogButtonBarAction(stringResource(R.string.about_update_now)) {
                        val url = info.downloadUrl
                        onDismiss()
                        context.openExternalUrl(url)
                    },
                )
            }
        }
    } else {
        val info = updateInfo ?: return
        AlertDialog(
            onDismissRequest = onDismiss,
            title = { Md3Text(stringResource(R.string.about_update_found, info.versionLabel)) },
            text = {
                Box(Modifier.heightIn(max = 220.dp).verticalScroll(rememberScrollState())) {
                    Md3Text(
                        info.changelog.ifBlank { stringResource(R.string.about_update_default_notes) },
                        style = MaterialTheme.typography.bodyMedium,
                    )
                }
            },
            confirmButton = {
                Md3TextButton(onClick = {
                    val url = info.downloadUrl
                    onDismiss()
                    context.openExternalUrl(url)
                }) {
                    Md3Text(stringResource(R.string.about_update_now))
                }
            },
            dismissButton = {
                Md3TextButton(onClick = onDismiss) {
                    Md3Text(stringResource(R.string.about_update_later))
                }
            },
        )
    }
}

@Composable
private fun CouiSummaryEndText(text: String) {
    CouiText(
        text = text,
        fontSize = 13.sp,
        color = COUITheme.colorScheme.labelSecondary,
        maxLines = 1,
        softWrap = false,
        overflow = TextOverflow.Ellipsis,
    )
}

@Composable
private fun Md3GroupTitle(title: String) {
    Md3Text(
        title,
        modifier = Modifier.padding(start = 16.dp, bottom = 8.dp),
        style = MaterialTheme.typography.titleSmall,
        color = MaterialTheme.colorScheme.primary,
    )
}
