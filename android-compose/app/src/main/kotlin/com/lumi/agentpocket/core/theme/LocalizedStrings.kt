package com.lumi.agentpocket

import android.content.Context
import androidx.annotation.StringRes
import com.lumi.agentpocket.core.theme.AppLanguageStore

internal fun Context.localizedString(@StringRes resId: Int, vararg args: Any): String =
    AppLanguageStore.localizedString(this, resId, *args)
