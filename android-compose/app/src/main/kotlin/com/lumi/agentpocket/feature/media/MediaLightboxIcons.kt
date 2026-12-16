package com.lumi.agentpocket

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathFillType
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.path
import androidx.compose.ui.unit.dp

/**
 * Crisp 24dp Material-rounded vector icons for the immersive media lightbox.
 * Built directly with [ImageVector.Builder] because `:app` intentionally depends on
 * `material-icons-core` only (without `material-icons-extended`).
 */
internal object MediaLightboxIcons {
    private val ink = SolidColor(Color.Black)

    val Pause: ImageVector by lazy {
        vector("MediaLightbox.Pause") {
            path(fill = ink) {
                // Left rounded bar (6..10, 5..19)
                moveTo(8f, 5f)
                curveTo(9.1f, 5f, 10f, 5.9f, 10f, 7f)
                verticalLineTo(17f)
                curveTo(10f, 18.1f, 9.1f, 19f, 8f, 19f)
                curveTo(6.9f, 19f, 6f, 18.1f, 6f, 17f)
                verticalLineTo(7f)
                curveTo(6f, 5.9f, 6.9f, 5f, 8f, 5f)
                close()
                // Right rounded bar (14..18, 5..19)
                moveTo(16f, 5f)
                curveTo(17.1f, 5f, 18f, 5.9f, 18f, 7f)
                verticalLineTo(17f)
                curveTo(18f, 18.1f, 17.1f, 19f, 16f, 19f)
                curveTo(14.9f, 19f, 14f, 18.1f, 14f, 17f)
                verticalLineTo(7f)
                curveTo(14f, 5.9f, 14.9f, 5f, 16f, 5f)
                close()
            }
        }
    }

    val VolumeUp: ImageVector by lazy {
        vector("MediaLightbox.VolumeUp") {
            path(
                stroke = ink,
                strokeLineWidth = 1.9f,
                strokeLineCap = StrokeCap.Round,
                strokeLineJoin = StrokeJoin.Round,
            ) {
                // Speaker body
                moveTo(4f, 9.5f)
                horizontalLineTo(7.5f)
                lineTo(12f, 5.5f)
                verticalLineTo(18.5f)
                lineTo(7.5f, 14.5f)
                horizontalLineTo(4f)
                curveTo(3.45f, 14.5f, 3f, 14.05f, 3f, 13.5f)
                verticalLineTo(10.5f)
                curveTo(3f, 9.95f, 3.45f, 9.5f, 4f, 9.5f)
                close()
            }
            path(
                stroke = ink,
                strokeLineWidth = 1.9f,
                strokeLineCap = StrokeCap.Round,
            ) {
                // Inner wave
                moveTo(15.5f, 8.8f)
                curveTo(16.7f, 10f, 16.7f, 14f, 15.5f, 15.2f)
                // Outer wave
                moveTo(18.3f, 6.2f)
                curveTo(21f, 9f, 21f, 15f, 18.3f, 17.8f)
            }
        }
    }

    val VolumeOff: ImageVector by lazy {
        vector("MediaLightbox.VolumeOff") {
            path(
                stroke = ink,
                strokeLineWidth = 1.9f,
                strokeLineCap = StrokeCap.Round,
                strokeLineJoin = StrokeJoin.Round,
            ) {
                // Speaker body
                moveTo(4f, 9.5f)
                horizontalLineTo(7.5f)
                lineTo(12f, 5.5f)
                verticalLineTo(18.5f)
                lineTo(7.5f, 14.5f)
                horizontalLineTo(4f)
                curveTo(3.45f, 14.5f, 3f, 14.05f, 3f, 13.5f)
                verticalLineTo(10.5f)
                curveTo(3f, 9.95f, 3.45f, 9.5f, 4f, 9.5f)
                close()
            }
            path(
                stroke = ink,
                strokeLineWidth = 1.9f,
                strokeLineCap = StrokeCap.Round,
            ) {
                // X mute cross
                moveTo(16f, 9.5f)
                lineTo(21f, 14.5f)
                moveTo(21f, 9.5f)
                lineTo(16f, 14.5f)
            }
        }
    }

    val Repeat: ImageVector by lazy {
        vector("MediaLightbox.Repeat") {
            path(
                stroke = ink,
                strokeLineWidth = 1.9f,
                strokeLineCap = StrokeCap.Round,
                strokeLineJoin = StrokeJoin.Round,
            ) {
                // Top forward track + arrowhead
                moveTo(17f, 4.5f)
                lineTo(20f, 7.5f)
                lineTo(17f, 10.5f)
                moveTo(4f, 11.5f)
                verticalLineTo(9.5f)
                curveTo(4f, 8.4f, 4.9f, 7.5f, 6f, 7.5f)
                horizontalLineTo(19.5f)
                // Bottom return track + arrowhead
                moveTo(7f, 19.5f)
                lineTo(4f, 16.5f)
                lineTo(7f, 13.5f)
                moveTo(20f, 12.5f)
                verticalLineTo(14.5f)
                curveTo(20f, 15.6f, 19.1f, 16.5f, 18f, 16.5f)
                horizontalLineTo(4.5f)
            }
        }
    }

    val Download: ImageVector by lazy {
        vector("MediaLightbox.Download") {
            path(
                stroke = ink,
                strokeLineWidth = 1.9f,
                strokeLineCap = StrokeCap.Round,
                strokeLineJoin = StrokeJoin.Round,
            ) {
                // Arrow shaft & head
                moveTo(12f, 4f)
                verticalLineTo(15f)
                moveTo(7.8f, 11.2f)
                lineTo(12f, 15.4f)
                lineTo(16.2f, 11.2f)
                // Tray
                moveTo(5f, 17f)
                verticalLineTo(18.5f)
                curveTo(5f, 19.33f, 5.67f, 20f, 6.5f, 20f)
                horizontalLineTo(17.5f)
                curveTo(18.33f, 20f, 19f, 19.33f, 19f, 18.5f)
                verticalLineTo(17f)
            }
        }
    }

    val RotateLandscape: ImageVector by lazy {
        vector("MediaLightbox.RotateLandscape") {
            path(
                stroke = ink,
                strokeLineWidth = 1.85f,
                strokeLineCap = StrokeCap.Round,
                strokeLineJoin = StrokeJoin.Round,
            ) {
                // Landscape frame
                moveTo(4.5f, 9f)
                horizontalLineTo(16.5f)
                curveTo(17.33f, 9f, 18f, 9.67f, 18f, 10.5f)
                verticalLineTo(17.5f)
                curveTo(18f, 18.33f, 17.33f, 19f, 16.5f, 19f)
                horizontalLineTo(4.5f)
                curveTo(3.67f, 19f, 3f, 18.33f, 3f, 17.5f)
                verticalLineTo(10.5f)
                curveTo(3f, 9.67f, 3.67f, 9f, 4.5f, 9f)
                close()
                // Curved rotation arrow above right corner
                moveTo(13.5f, 4.5f)
                curveTo(17.2f, 4.5f, 20.2f, 7.1f, 20.8f, 10.6f)
                moveTo(18.2f, 9.6f)
                lineTo(20.9f, 11.1f)
                lineTo(21.7f, 8.1f)
            }
        }
    }

    val FitScreen: ImageVector by lazy {
        vector("MediaLightbox.FitScreen") {
            path(
                stroke = ink,
                strokeLineWidth = 1.9f,
                strokeLineCap = StrokeCap.Round,
                strokeLineJoin = StrokeJoin.Round,
            ) {
                // Four corner brackets
                moveTo(4f, 8.5f)
                verticalLineTo(6f)
                curveTo(4f, 5.45f, 4.45f, 5f, 5f, 5f)
                horizontalLineTo(7.5f)
                moveTo(16.5f, 5f)
                horizontalLineTo(19f)
                curveTo(19.55f, 5f, 20f, 5.45f, 20f, 6f)
                verticalLineTo(8.5f)
                moveTo(20f, 15.5f)
                verticalLineTo(18f)
                curveTo(20f, 18.55f, 19.55f, 19f, 19f, 19f)
                horizontalLineTo(16.5f)
                moveTo(7.5f, 19f)
                horizontalLineTo(5f)
                curveTo(4.45f, 19f, 4f, 18.55f, 4f, 18f)
                verticalLineTo(15.5f)
                // Centered contained media box
                moveTo(8.5f, 9f)
                horizontalLineTo(15.5f)
                verticalLineTo(15f)
                horizontalLineTo(8.5f)
                close()
            }
        }
    }

    val CropFill: ImageVector by lazy {
        vector("MediaLightbox.CropFill") {
            path(
                stroke = ink,
                strokeLineWidth = 1.9f,
                strokeLineCap = StrokeCap.Round,
                strokeLineJoin = StrokeJoin.Round,
            ) {
                // Top-left outward arrow
                moveTo(9.5f, 9.5f)
                lineTo(4.5f, 4.5f)
                moveTo(4.5f, 8.5f)
                verticalLineTo(4.5f)
                horizontalLineTo(8.5f)
                // Bottom-right outward arrow
                moveTo(14.5f, 14.5f)
                lineTo(19.5f, 19.5f)
                moveTo(15.5f, 19.5f)
                horizontalLineTo(19.5f)
                verticalLineTo(15.5f)
                // Top-right outward arrow
                moveTo(14.5f, 9.5f)
                lineTo(19.5f, 4.5f)
                moveTo(15.5f, 4.5f)
                horizontalLineTo(19.5f)
                verticalLineTo(8.5f)
                // Bottom-left outward arrow
                moveTo(9.5f, 14.5f)
                lineTo(4.5f, 19.5f)
                moveTo(4.5f, 15.5f)
                verticalLineTo(19.5f)
                horizontalLineTo(8.5f)
            }
        }
    }

    val Replay5: ImageVector by lazy {
        vector("MediaLightbox.Replay5") {
            path(
                stroke = ink,
                strokeLineWidth = 1.85f,
                strokeLineCap = StrokeCap.Round,
                strokeLineJoin = StrokeJoin.Round,
            ) {
                // Counter-clockwise arc from top (12, 5) around right/bottom/left
                moveTo(12f, 5f)
                arcTo(
                    horizontalEllipseRadius = 7.5f,
                    verticalEllipseRadius = 7.5f,
                    theta = 0f,
                    isMoreThanHalf = true,
                    isPositiveArc = true,
                    x1 = 5.4f,
                    y1 = 9f,
                )
                // Arrowhead pointing left at top (counter-clockwise rewind)
                moveTo(12f, 5f)
                horizontalLineTo(10.5f)
                moveTo(13.2f, 2.5f)
                lineTo(10.5f, 5f)
                lineTo(13.2f, 7.5f)
            }
            // Crisp center "5"
            path(
                stroke = ink,
                strokeLineWidth = 1.65f,
                strokeLineCap = StrokeCap.Round,
                strokeLineJoin = StrokeJoin.Round,
            ) {
                moveTo(14.2f, 10.3f)
                horizontalLineTo(10.6f)
                lineTo(10.3f, 12.7f)
                curveTo(10.9f, 12.3f, 11.6f, 12.2f, 12.3f, 12.2f)
                curveTo(13.6f, 12.2f, 14.4f, 13f, 14.4f, 14.2f)
                curveTo(14.4f, 15.5f, 13.4f, 16.3f, 12f, 16.3f)
                curveTo(11f, 16.3f, 10.3f, 15.9f, 9.9f, 15.3f)
            }
        }
    }

    val Forward5: ImageVector by lazy {
        vector("MediaLightbox.Forward5") {
            path(
                stroke = ink,
                strokeLineWidth = 1.85f,
                strokeLineCap = StrokeCap.Round,
                strokeLineJoin = StrokeJoin.Round,
            ) {
                // Clockwise arc from top (12, 5) around left/bottom/right
                moveTo(12f, 5f)
                arcTo(
                    horizontalEllipseRadius = 7.5f,
                    verticalEllipseRadius = 7.5f,
                    theta = 0f,
                    isMoreThanHalf = true,
                    isPositiveArc = false,
                    x1 = 18.6f,
                    y1 = 9f,
                )
                // Arrowhead pointing right at top (clockwise forward)
                moveTo(12f, 5f)
                horizontalLineTo(13.5f)
                moveTo(10.8f, 2.5f)
                lineTo(13.5f, 5f)
                lineTo(10.8f, 7.5f)
            }
            // Crisp center "5"
            path(
                stroke = ink,
                strokeLineWidth = 1.65f,
                strokeLineCap = StrokeCap.Round,
                strokeLineJoin = StrokeJoin.Round,
            ) {
                moveTo(14.2f, 10.3f)
                horizontalLineTo(10.6f)
                lineTo(10.3f, 12.7f)
                curveTo(10.9f, 12.3f, 11.6f, 12.2f, 12.3f, 12.2f)
                curveTo(13.6f, 12.2f, 14.4f, 13f, 14.4f, 14.2f)
                curveTo(14.4f, 15.5f, 13.4f, 16.3f, 12f, 16.3f)
                curveTo(11f, 16.3f, 10.3f, 15.9f, 9.9f, 15.3f)
            }
        }
    }

    val Speed: ImageVector by lazy {
        vector("MediaLightbox.Speed") {
            path(
                stroke = ink,
                strokeLineWidth = 1.9f,
                strokeLineCap = StrokeCap.Round,
                strokeLineJoin = StrokeJoin.Round,
            ) {
                // Speedometer arc
                moveTo(4.2f, 17.5f)
                arcTo(
                    horizontalEllipseRadius = 8.8f,
                    verticalEllipseRadius = 8.8f,
                    theta = 0f,
                    isMoreThanHalf = true,
                    isPositiveArc = true,
                    x1 = 19.8f,
                    y1 = 17.5f,
                )
                // Needle pointing upper-right
                moveTo(12f, 15.5f)
                lineTo(16.2f, 10.2f)
            }
            path(fill = ink, pathFillType = PathFillType.NonZero) {
                moveTo(12f, 14f)
                arcTo(1.5f, 1.5f, 0f, true, true, 12f, 17f)
                arcTo(1.5f, 1.5f, 0f, true, true, 12f, 14f)
                close()
            }
        }
    }

    val HdBadge: ImageVector by lazy {
        vector("MediaLightbox.HdBadge") {
            path(
                stroke = ink,
                strokeLineWidth = 1.75f,
                strokeLineCap = StrokeCap.Round,
                strokeLineJoin = StrokeJoin.Round,
            ) {
                // Rounded badge frame
                moveTo(4.5f, 5.5f)
                horizontalLineTo(19.5f)
                curveTo(20.6f, 5.5f, 21.5f, 6.4f, 21.5f, 7.5f)
                verticalLineTo(16.5f)
                curveTo(21.5f, 17.6f, 20.6f, 18.5f, 19.5f, 18.5f)
                horizontalLineTo(4.5f)
                curveTo(3.4f, 18.5f, 2.5f, 17.6f, 2.5f, 16.5f)
                verticalLineTo(7.5f)
                curveTo(2.5f, 6.4f, 3.4f, 5.5f, 4.5f, 5.5f)
                close()
                // "H"
                moveTo(6.5f, 9f)
                verticalLineTo(15f)
                moveTo(10.5f, 9f)
                verticalLineTo(15f)
                moveTo(6.5f, 12f)
                horizontalLineTo(10.5f)
                // "D"
                moveTo(13.5f, 9f)
                verticalLineTo(15f)
                horizontalLineTo(15.6f)
                curveTo(17.1f, 15f, 18f, 13.9f, 18f, 12f)
                curveTo(18f, 10.1f, 17.1f, 9f, 15.6f, 9f)
                close()
            }
        }
    }

    private inline fun vector(
        name: String,
        block: ImageVector.Builder.() -> Unit,
    ): ImageVector = ImageVector.Builder(
        name = name,
        defaultWidth = 24.dp,
        defaultHeight = 24.dp,
        viewportWidth = 24f,
        viewportHeight = 24f,
    ).apply(block).build()
}
