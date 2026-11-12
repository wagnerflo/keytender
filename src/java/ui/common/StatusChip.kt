package de.wagnerflo.keytender.ui.common

import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import de.wagnerflo.keytender.R
import de.wagnerflo.keytender.data.CertHealth

/**
 * Valid, Renewal due, Error, Expired; "New token needed" overrides
 * them.
 */
@Composable
fun StatusChip(
    health: CertHealth,
    needsToken: Boolean,
    modifier: Modifier = Modifier,
) {
    val colors = MaterialTheme.colorScheme
    // Container and content colors
    val neutral = colors.surfaceVariant to colors.onSurfaceVariant
    val good = colors.primaryContainer to colors.onPrimaryContainer
    val due = colors.tertiaryContainer to colors.onTertiaryContainer
    val bad = colors.errorContainer to colors.onErrorContainer
    val (label, color) = when {
        needsToken -> R.string.health_needs_token to bad
        else -> when (health) {
            CertHealth.NO_CERTIFICATE ->
                R.string.health_no_certificate to neutral
            CertHealth.VALID -> R.string.health_valid to good
            CertHealth.RENEWAL_DUE -> R.string.health_renewal_due to due
            CertHealth.ERROR -> R.string.health_error to bad
            CertHealth.EXPIRED -> R.string.health_expired to bad
        }
    }
    Surface(
        color = color.first,
        contentColor = color.second,
        shape = MaterialTheme.shapes.small,
        modifier = modifier,
    ) {
        Text(
            stringResource(label),
            style = MaterialTheme.typography.labelMedium,
            modifier =
                Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
        )
    }
}
