package com.lumi.agentpocket.block.host

import android.content.Context
import android.net.Uri
import android.view.ContextThemeWrapper
import android.view.View
import android.widget.FrameLayout
import android.widget.ImageView
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.lumi.agentpocket.material.engine.UiDesignTokensV3
import com.yandex.div.DivDataTag
import com.yandex.div.core.Div2Context
import com.yandex.div.core.DivActionHandler
import com.yandex.div.core.DivConfiguration
import com.yandex.div.core.DivCustomContainerViewAdapter
import com.yandex.div.core.DivViewFacade
import com.yandex.div.core.expression.variables.DivVariableController
import com.yandex.div.core.images.DivImageDownloadCallback
import com.yandex.div.core.images.DivImageLoader
import com.yandex.div.core.images.LoadReference
import com.yandex.div.core.state.DivStatePath
import com.yandex.div.core.view2.Div2View
import com.yandex.div.data.DivParsingEnvironment
import com.yandex.div.data.Variable
import com.yandex.div.json.ParsingErrorLogger
import com.yandex.div.json.expressions.ExpressionResolver
import com.yandex.div2.DivAction
import com.yandex.div2.DivCustom
import com.yandex.div2.DivData
import org.json.JSONObject

/**
 * Parses a [V3BlockDescriptor] into a native Yandex DivKit [DivData] tree safely without throwing.
 */
public object V3DivBlockParser {
    public fun parseOrNull(
        block: V3BlockDescriptor,
        onError: ((Throwable) -> Unit)? = null,
    ): DivData? {
        return try {
            val env = DivParsingEnvironment(ParsingErrorLogger { err -> onError?.invoke(err) })
            block.templatesJson?.takeIf { it.isNotBlank() }?.let { rawTemplates ->
                env.parseTemplates(JSONObject(rawTemplates))
            }
            DivData(env, JSONObject(block.divCardJson))
        } catch (err: Throwable) {
            onError?.invoke(err)
            null
        }
    }

    /**
     * Converts the single canonical [UiDesignTokensV3] table into DivKit [Variable] instances
     * so every DivKit JSON building block live-reacts to theme & shader parameter changes.
     */
    public fun toDivVariables(
        tokens: UiDesignTokensV3,
        extraVariables: Map<String, Any> = emptyMap(),
    ): List<Variable> {
        val base = ArrayList<Variable>(12 + extraVariables.size)
        base.add(Variable.ColorVariable("token_canvas_bg", tokens.canvasBg.toArgb()))
        base.add(Variable.ColorVariable("token_surface_bg", tokens.surfaceBg.toArgb()))
        base.add(Variable.ColorVariable("token_inset_bg", tokens.insetBg.toArgb()))
        base.add(Variable.ColorVariable("token_ink_primary", tokens.inkPrimary.toArgb()))
        base.add(Variable.ColorVariable("token_ink_secondary", tokens.inkSecondary.toArgb()))
        base.add(Variable.ColorVariable("token_accent", tokens.accent.toArgb()))
        base.add(Variable.ColorVariable("token_divider", tokens.divider.toArgb()))
        base.add(Variable.ColorVariable("token_scrim", tokens.scrim.toArgb()))
        base.add(Variable.DoubleVariable("token_corner_radius", tokens.cornerRadiusDp.toDouble()))
        base.add(Variable.DoubleVariable("token_sheen_gain", tokens.material.sheenGain.toDouble()))
        base.add(Variable.DoubleVariable("token_rim_intensity", tokens.material.rimIntensity.toDouble()))
        base.add(Variable.DoubleVariable("token_rim_width_dp", tokens.material.rimWidthDp.toDouble()))
        for ((name, value) in extraVariables) {
            if (name.isBlank()) continue
            when (value) {
                is String -> base.add(Variable.StringVariable(name, value))
                is Boolean -> base.add(Variable.BooleanVariable(name, value))
                is Int -> base.add(Variable.IntegerVariable(name, value.toLong()))
                is Long -> base.add(Variable.IntegerVariable(name, value))
                is Float -> if (value.isFinite()) base.add(Variable.DoubleVariable(name, value.toDouble()))
                is Double -> if (value.isFinite()) base.add(Variable.DoubleVariable(name, value))
            }
        }
        return base
    }
}

/**
 * Native slot bridge for embedding host blocks (e.g. streaming chat list or GLES 3.0 material containers)
 * inside Yandex DivKit JSON layouts via `{"type": "custom", "custom_type": "..."}`.
 */
public fun interface V3NativeSlotFactory {
    public fun createView(context: Context, customType: String, props: JSONObject?): View?
}

private object NoOpDivImageLoader : DivImageLoader {
    private val emptyRef = LoadReference {}
    override fun loadImage(imageUrl: String, callback: DivImageDownloadCallback): LoadReference = emptyRef
    override fun loadImage(imageUrl: String, imageView: ImageView): LoadReference = emptyRef
    override fun loadImageBytes(imageUrl: String, callback: DivImageDownloadCallback): LoadReference = emptyRef
}

/**
 * Composable host that renders any gateway-pushed Yandex DivKit [V3BlockDescriptor] natively at 120fps,
 * automatically binds the unified [UiDesignTokensV3] variables, routes DivKit actions to [onAction],
 * and embeds native host slots via [nativeSlotFactory].
 */
@Composable
public fun V3DivBlockHost(
    block: V3BlockDescriptor,
    tokens: UiDesignTokensV3,
    modifier: Modifier = Modifier,
    extraVariables: Map<String, Any> = emptyMap(),
    imageLoader: DivImageLoader = NoOpDivImageLoader,
    nativeSlotFactory: V3NativeSlotFactory? = null,
    onAction: (Uri) -> Boolean = { false },
    onParseError: ((Throwable) -> Unit)? = null,
) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val latestOnAction by rememberUpdatedState(onAction)

    val divData = remember(block.id, block.version, block.divCardJson, block.templatesJson) {
        V3DivBlockParser.parseOrNull(block, onParseError)
    } ?: return

    val variableController = remember { DivVariableController() }

    val divContext = remember(context, lifecycleOwner, imageLoader, nativeSlotFactory, variableController) {
        val builder = DivConfiguration.Builder(imageLoader)
            .divVariableController(variableController)
            .actionHandler(object : DivActionHandler() {
                override fun handleAction(action: DivAction, view: DivViewFacade, resolver: ExpressionResolver): Boolean {
                    val uri = action.url?.evaluate(resolver)
                    if (uri != null && latestOnAction(uri)) return true
                    return super.handleAction(action, view, resolver)
                }
            })
        if (nativeSlotFactory != null) {
            builder.divCustomContainerViewAdapter(object : DivCustomContainerViewAdapter {
                override fun isCustomTypeSupported(type: String): Boolean = true

                override fun createView(
                    div: DivCustom,
                    divView: Div2View,
                    expressionResolver: ExpressionResolver,
                    path: DivStatePath,
                ): View {
                    return nativeSlotFactory.createView(divView.context, div.customType, div.customProps)
                        ?: FrameLayout(divView.context)
                }

                override fun bindView(
                    view: View,
                    div: DivCustom,
                    divView: Div2View,
                    expressionResolver: ExpressionResolver,
                    path: DivStatePath,
                ) = Unit

                override fun release(view: View, div: DivCustom) = Unit
            })
        }
        val wrapped = if (context is ContextThemeWrapper) context else ContextThemeWrapper(context, android.R.style.Theme_DeviceDefault)
        Div2Context(wrapped, builder.build(), lifecycleOwner = lifecycleOwner)
    }

    val tag = remember(block.id, block.version) { DivDataTag("${block.slot}:${block.id}@${block.version}") }

    DisposableEffect(variableController, tokens, extraVariables) {
        val vars = V3DivBlockParser.toDivVariables(tokens, extraVariables)
        variableController.putOrUpdate(*vars.toTypedArray())
        onDispose {}
    }

    AndroidView(
        modifier = modifier,
        factory = { Div2View(divContext) },
        update = { divView ->
            val vars = V3DivBlockParser.toDivVariables(tokens, extraVariables)
            variableController.putOrUpdate(*vars.toTypedArray())
            divView.setData(divData, tag)
        },
    )
}
