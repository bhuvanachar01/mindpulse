package com.mindful.app.presentation.components

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Card
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.mindful.app.R
import com.mindful.app.domain.model.EcgWaveform

/**
 * A card that draws the current ECG waveform.
 */
@Composable
fun EcgWaveformCard(
    waveform: EcgWaveform,
    modifier: Modifier = Modifier,
    waveformHeight: Dp = 120.dp
) {
    Card(modifier = modifier.fillMaxWidth()) {
        Column(modifier = Modifier.padding(16.dp)) {
            Text(
                text = stringResource(R.string.ecg_card_title),
                style = MaterialTheme.typography.titleMedium
            )
            Spacer(Modifier.height(2.dp))
            Text(
                text = stringResource(R.string.ecg_card_subtitle, waveform.sampleRateHz),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Spacer(Modifier.height(12.dp))
            EcgWaveformTrace(
                samples = waveform.samples,
                traceColor = MaterialTheme.colorScheme.primary,
                modifier = Modifier
                    .fillMaxWidth()
                    .height(waveformHeight)
            )
        }
    }
}

/**
 * Draws [samples] as a single continuous trace, scaled to fill the available space.
 */
@Composable
fun EcgWaveformTrace(
    samples: List<Float>,
    traceColor: Color,
    modifier: Modifier = Modifier
) {
    Canvas(modifier = modifier) {
        if (samples.size < 2) return@Canvas

        val minSample = samples.min()
        val maxSample = samples.max()
        val sampleRange = (maxSample - minSample).takeIf { it > 0.0001f } ?: 1f

        val verticalInset = size.height * 0.08f
        val usableHeight = size.height - (verticalInset * 2f)
        val horizontalStep = size.width / (samples.size - 1).toFloat()

        val trace = Path()
        samples.forEachIndexed { index, sample ->
            val x = index * horizontalStep
            val normalised = (sample - minSample) / sampleRange
            val y = verticalInset + (usableHeight - (normalised * usableHeight))
            if (index == 0) trace.moveTo(x, y) else trace.lineTo(x, y)
        }

        drawPath(
            path = trace,
            color = traceColor,
            style = Stroke(
                width = 2.dp.toPx(),
                cap = StrokeCap.Round,
                join = StrokeJoin.Round
            )
        )
    }
}
