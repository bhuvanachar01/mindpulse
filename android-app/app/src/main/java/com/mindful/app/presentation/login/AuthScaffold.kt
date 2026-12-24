package com.mindful.app.presentation.login

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.mindful.app.R
import com.mindful.app.presentation.theme.MindpulseSizes
import com.mindful.app.presentation.theme.MindpulseSpacing

/** The shared width of every authentication form. */
val AuthFormWidth = 480.dp

/** A field-width modifier shared by all authentication screens. */
fun Modifier.authField(): Modifier = this
    .fillMaxWidth()
    .widthIn(max = AuthFormWidth)

/**
 * The common Mindpulse authentication layout: brand mark, title, supporting
 * line, then the screen's own content.
 */
@Composable
fun AuthScaffold(
    title: String,
    subtitle: String,
    modifier: Modifier = Modifier,
    showBrandMark: Boolean = true,
    content: @Composable () -> Unit
) {
    Column(
        modifier = modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .imePadding()
            .padding(horizontal = MindpulseSpacing.screenHorizontal),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Spacer(Modifier.height(MindpulseSpacing.sectionGap * 2))

        if (showBrandMark) {
            Icon(
                painter = painterResource(id = R.drawable.aimh_logo),
                contentDescription = stringResource(R.string.brand_logo_description),
                tint = MaterialTheme.colorScheme.primary,
                modifier = Modifier.size(MindpulseSizes.brandMarkLarge)
            )
            Spacer(Modifier.height(MindpulseSpacing.md))
            Text(
                text = stringResource(R.string.brand_name),
                style = MaterialTheme.typography.headlineMedium,
                color = MaterialTheme.colorScheme.primary
            )
            Spacer(Modifier.height(MindpulseSpacing.sectionGap))
        }

        Text(
            text = title,
            style = MaterialTheme.typography.headlineSmall,
            color = MaterialTheme.colorScheme.onBackground
        )

        Spacer(Modifier.height(MindpulseSpacing.sm))

        Text(
            text = subtitle,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center
        )

        Spacer(Modifier.height(MindpulseSpacing.xl))

        content()

        Spacer(Modifier.height(MindpulseSpacing.xl))
    }
}
