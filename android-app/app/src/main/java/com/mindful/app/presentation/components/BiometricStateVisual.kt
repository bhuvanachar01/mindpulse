package com.mindful.app.presentation.components

import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.mindful.app.R
import com.mindful.app.domain.model.StressAssessment
import com.mindful.app.domain.model.StressCategory
import com.mindful.app.presentation.theme.MindpulseSizes
import com.mindful.app.presentation.theme.MindpulseSpacing
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

/**
 * The current state, drawn as a calm organic form rather than a chart.
 *
 * The drawing carries real information: the ring colour is the stress
 * category, and how far the outline departs from a circle follows the stress
 * score. A settled state is almost perfectly round; a raised one is visibly
 * less even. The category and the score are always written out as text, so the
 * drawing supports the reading rather than replacing it.
 */
@Composable
fun BiometricStateVisual(
    assessment: StressAssessment?,
    status: String,
    modifier: Modifier = Modifier
) {
    val accent = assessment?.category?.stateColor ?: MaterialTheme.colorScheme.outline
    val level = assessment?.score?.let { StressCategory.levelOfScore(it) }

    val transition = rememberInfiniteTransition(label = "biometric-state")
    val breath by transition.animateFloat(
        initialValue = 0f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 5200, easing = FastOutSlowInEasing),
            repeatMode = RepeatMode.Reverse
        ),
        label = "breath"
    )

    // How irregular the outline becomes. Settled states stay near-circular.
    val irregularity = when (assessment?.category) {
        null, StressCategory.RELAXED -> 0.015f
        StressCategory.NORMAL -> 0.028f
        StressCategory.STRESS -> 0.045f
        StressCategory.HIGHLY_STRESSED -> 0.060f
    }

    Column(
        modifier = modifier.fillMaxWidth(),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(MindpulseSizes.stateVisual),
            contentAlignment = Alignment.Center
        ) {
            Canvas(modifier = Modifier.fillMaxSize()) {
                val centreX = size.width / 2f
                val centreY = size.height / 2f
                val baseRadius = minOf(size.width, size.height) / 2f * 0.80f

                // Three concentric outlines, the outer ones fainter.
                val rings = listOf(
                    Triple(0.70f, 0.14f, 1.4f),
                    Triple(0.86f, 0.26f, 1.8f),
                    Triple(1.00f, 0.85f, 2.6f)
                )

                rings.forEach { (scale, alpha, strokeWidth) ->
                    val radius = baseRadius * scale * (0.985f + 0.015f * breath)
                    val path = Path()
                    val steps = 180

                    for (step in 0..steps) {
                        val angle = (step.toFloat() / steps) * 2f * PI.toFloat()
                        // Two gentle harmonics read as an organic form rather
                        // than a pointed trefoil.
                        val wobble = 1f + irregularity * scale * (
                            0.62f * sin(3f * angle + breath * PI.toFloat()) +
                                0.38f * sin(5f * angle - breath * PI.toFloat() * 0.5f)
                            )
                        val x = centreX + radius * wobble * cos(angle)
                        val y = centreY + radius * wobble * sin(angle)
                        if (step == 0) path.moveTo(x, y) else path.lineTo(x, y)
                    }
                    path.close()

                    drawPath(
                        path = path,
                        color = accent.copy(alpha = alpha),
                        style = Stroke(width = strokeWidth.dp.toPx())
                    )
                }
            }

            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.Center,
                modifier = Modifier.padding(horizontal = MindpulseSpacing.xl)
            ) {
                Text(
                    text = assessment?.let { stringResource(it.category.labelResId()) } ?: stringResource(R.string.dashboard_state_none),
                    style = MaterialTheme.typography.headlineLarge,
                    color = MaterialTheme.colorScheme.onBackground,
                    textAlign = TextAlign.Center
                )
                if (level != null) {
                    Spacer(Modifier.height(MindpulseSpacing.xs))
                    Text(
                        text = stringResource(R.string.dashboard_state_score, level),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        }

        Spacer(Modifier.height(MindpulseSpacing.md))

        if (assessment != null) {
            Text(
                text = stringResource(assessment.category.captionResId()),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center
            )
            Spacer(Modifier.height(MindpulseSpacing.xs))
        }
        Text(
            text = status,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center
        )
        if (assessment != null) {
            Spacer(Modifier.height(MindpulseSpacing.xs))
            Text(
                text = assessment.modelNote,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center
            )
        }
    }
}

/**
 * The plain-language caption shown under the state visual.
 */
private fun StressCategory.captionResId(): Int = when (this) {
    StressCategory.RELAXED -> R.string.dashboard_state_caption_relaxed
    StressCategory.NORMAL -> R.string.dashboard_state_caption_normal
    StressCategory.STRESS -> R.string.dashboard_state_caption_stress
    StressCategory.HIGHLY_STRESSED -> R.string.dashboard_state_caption_highly_stressed
}
