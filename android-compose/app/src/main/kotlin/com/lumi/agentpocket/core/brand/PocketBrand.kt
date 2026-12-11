package com.lumi.agentpocket

import android.content.Context
import androidx.annotation.StringRes
import androidx.compose.runtime.Composable
import androidx.compose.ui.res.stringResource
import java.util.Locale

/**
 * Single runtime entry point for brand display names generated from `config/brand*.json`.
 *
 * - `R.string.app_name` holds the primary app name (`brandName` / `brandNameZh`).
 * - `R.string.app_brand_short` holds the compact brand name (`brandName` / `brandShortZh`).
 */
object PocketBrand {
    const val FALLBACK_NAME: String = "Pocket Cove"

    fun appName(context: Context): String =
        runCatching { context.localizedString(R.string.app_name) }
            .getOrNull()
            ?.trim()
            ?.ifEmpty { null }
            ?: FALLBACK_NAME

    fun brandShort(context: Context): String =
        runCatching { context.localizedString(R.string.app_brand_short) }
            .getOrNull()
            ?.trim()
            ?.ifEmpty { null }
            ?: appName(context)

    fun formatWithAppName(context: Context, @StringRes templateRes: Int): String =
        context.localizedString(templateRes, appName(context))

    fun formatWithBrandShort(context: Context, @StringRes templateRes: Int): String =
        context.localizedString(templateRes, brandShort(context))

    @Composable
    fun appName(): String = stringResource(R.string.app_name)

    @Composable
    fun brandShort(): String = stringResource(R.string.app_brand_short)

    @Composable
    fun formatWithAppName(@StringRes templateRes: Int): String =
        stringResource(templateRes, appName())

    @Composable
    fun formatWithBrandShort(@StringRes templateRes: Int): String =
        stringResource(templateRes, brandShort())

    /**
     * Pure JVM-testable helper for formatting a `%1$s` brand template with a resolved brand label.
     */
    fun formatTemplate(
        template: String,
        brandLabel: String,
        fallbackLabel: String = FALLBACK_NAME
    ): String {
        val effectiveBrand = brandLabel.trim().ifEmpty { fallbackLabel }
        return String.format(Locale.ROOT, template, effectiveBrand)
    }
}
