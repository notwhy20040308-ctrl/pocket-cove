package com.lumi.agentpocket.ext.aistudio

import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.unit.dp
import com.lumi.agentpocket.ui.contract.extension.ExtensionRoleIcon
import java.util.Locale

private const val STARBURST_SHOULDER_RATIO = 0.43f
private const val STARBURST_WING_FULLNESS = 0.035f

private fun Path.addAiStudioStarburst(cx: Float, cy: Float, r: Float) {
    val sx = r * STARBURST_SHOULDER_RATIO
    val sy = r * STARBURST_SHOULDER_RATIO
    val wx = r * STARBURST_WING_FULLNESS
    val wy = r * STARBURST_WING_FULLNESS
    moveTo(cx, cy - r)
    cubicTo(cx + wx, cy - sy, cx + sx, cy - wy, cx + r, cy)
    cubicTo(cx + sx, cy + wy, cx + wx, cy + sy, cx, cy + r)
    cubicTo(cx - wx, cy + sy, cx - sx, cy + wy, cx - r, cy)
    cubicTo(cx - sx, cy - wy, cx - wx, cy - sy, cx, cy - r)
    close()
}

internal fun DrawScope.drawAiStudioTile(
    w: Float,
    h: Float,
    cr: CornerRadius,
    nightMode: Boolean,
) {
    val tint = Color(0xFF6366F1)
    val bodyBrush = if (nightMode) {
        Brush.linearGradient(
            colors = listOf(
                Color(0xFF161B26).copy(alpha = 0.78f),
                Color(0xFF0A0D14).copy(alpha = 0.84f),
                Color(0xFF06080D).copy(alpha = 0.88f),
            ),
            start = Offset.Zero,
            end = Offset(w, h),
        )
    } else {
        Brush.linearGradient(
            colors = listOf(
                Color.White.copy(alpha = 0.86f),
                Color.White.copy(alpha = 0.64f),
                tint.copy(alpha = 0.14f),
            ),
            start = Offset.Zero,
            end = Offset(w, h),
        )
    }
    drawRoundRect(brush = bodyBrush, cornerRadius = cr)

    drawRoundRect(
        brush = Brush.radialGradient(
            colors = listOf(
                tint.copy(alpha = if (nightMode) 0.28f else 0.18f),
                tint.copy(alpha = if (nightMode) 0.08f else 0.04f),
                Color.Transparent,
            ),
            center = Offset(w * 0.50f, h * 0.56f),
            radius = w * 0.76f,
        ),
        cornerRadius = cr,
    )

    val cx = w * 0.5f
    val cy = h * 0.5f
    val r = w * 0.30f
    val star = Path().apply { addAiStudioStarburst(cx = cx, cy = cy, r = r) }
    drawPath(
        path = star,
        brush = Brush.linearGradient(
            colors = listOf(Color(0xFF38BDF8), Color(0xFF818CF8), Color(0xFF2DD4BF)),
            start = Offset(cx - r, cy - r),
            end = Offset(cx + r, cy + r),
        ),
    )

    drawRoundRect(
        brush = Brush.verticalGradient(
            0.00f to Color.White.copy(alpha = if (nightMode) 0.24f else 0.62f),
            0.34f to Color.White.copy(alpha = if (nightMode) 0.04f else 0.14f),
            0.76f to Color.Transparent,
            1.00f to tint.copy(alpha = if (nightMode) 0.22f else 0.16f),
        ),
        cornerRadius = cr,
    )

    drawRoundRect(
        brush = Brush.linearGradient(
            0.00f to Color.White.copy(alpha = if (nightMode) 0.58f else 0.98f),
            0.46f to tint.copy(alpha = if (nightMode) 0.36f else 0.34f),
            1.00f to Color.White.copy(alpha = if (nightMode) 0.16f else 0.55f),
            start = Offset.Zero,
            end = Offset(w, h),
        ),
        cornerRadius = cr,
        style = Stroke(width = maxOf(w * 0.038f, 1.dp.toPx())),
    )
}

internal object AiStudioRoleIcon : ExtensionRoleIcon {
    override fun matches(iconKeyOrRole: String): Boolean {
        val k = iconKeyOrRole.lowercase(Locale.ROOT)
        return "aistudio" in k || "ai_studio" in k || "ai-studio" in k || "gemini" in k
    }

    override fun fallbackAccent(nightMode: Boolean): Color =
        if (nightMode) Color(0xFF8EB8F0) else Color(0xFF3E689B)

    override fun drawTile(
        scope: DrawScope,
        w: Float,
        h: Float,
        cr: CornerRadius,
        nightMode: Boolean,
    ) {
        scope.drawAiStudioTile(w, h, cr, nightMode)
    }
}
