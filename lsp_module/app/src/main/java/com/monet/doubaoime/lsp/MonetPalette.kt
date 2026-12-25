package com.monet.doubaoime.lsp

import android.content.Context
import android.graphics.Color
import android.os.Build
import java.util.Locale
import kotlin.math.roundToInt

/**
 * 实时读取 Android 系统 Monet 动态调色板（兼容 API 30-36+）。
 */
data class MonetPalette(
    val bgLight: Int,
    val keyLight: Int,
    val funcLight: Int,
    val actionLight: Int,
    val textLight: Int,
    val actionTextLight: Int,
    val primaryLight: Int,
    val bgDark: Int,
    val keyDark: Int,
    val funcDark: Int,
    val actionDark: Int,
    val textDark: Int,
    val actionTextDark: Int,
    val primaryDark: Int
) {
    fun signature(): Int {
        var h = bgLight
        h = 31 * h + funcLight
        h = 31 * h + actionLight
        h = 31 * h + primaryLight
        h = 31 * h + bgDark
        h = 31 * h + funcDark
        h = 31 * h + actionDark
        h = 31 * h + primaryDark
        return h
    }

    companion object {
        private fun getSystemColor(context: Context, resId: Int, fallback: Int): Int {
            return try {
                context.getColor(resId)
            } catch (_: Throwable) {
                fallback
            }
        }

        fun from(context: Context): MonetPalette {
            val sdk = Build.VERSION.SDK_INT
            if (sdk >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                val bgL = getSystemColor(context, android.R.color.system_surface_container_light, 0xFFF3ECE9.toInt())
                val funcL = getSystemColor(context, android.R.color.system_secondary_container_light, 0xFFE8D9D4.toInt())
                val actionL = getSystemColor(context, android.R.color.system_primary_container_light, 0xFFF9DCD4.toInt())
                val textL = getSystemColor(context, android.R.color.system_on_surface_light, 0xFF1E1B1A.toInt())
                val actionTextL = getSystemColor(context, android.R.color.system_on_primary_container_light, textL)
                val primaryL = getSystemColor(context, android.R.color.system_primary_light, 0xFF8C4E44.toInt())

                val bgD = getSystemColor(context, android.R.color.system_surface_container_dark, 0xFF1E1A19.toInt())
                val keyD = getSystemColor(context, android.R.color.system_surface_container_high_dark, 0xFF2D2523.toInt())
                val funcD = getSystemColor(context, android.R.color.system_secondary_container_dark, 0xFF473A36.toInt())
                val actionD = getSystemColor(context, android.R.color.system_primary_container_dark, 0xFF5D4039.toInt())
                val textD = getSystemColor(context, android.R.color.system_on_surface_dark, 0xFFF0DFDA.toInt())
                val actionTextD = getSystemColor(context, android.R.color.system_on_primary_container_dark, textD)
                val primaryD = getSystemColor(context, android.R.color.system_primary_dark, 0xFFFFB3A7.toInt())

                return MonetPalette(
                    bgLight = bgL,
                    keyLight = Color.WHITE,
                    funcLight = funcL,
                    actionLight = actionL,
                    textLight = textL,
                    actionTextLight = actionTextL,
                    primaryLight = primaryL,
                    bgDark = bgD,
                    keyDark = keyD,
                    funcDark = funcD,
                    actionDark = actionD,
                    textDark = textD,
                    actionTextDark = actionTextD,
                    primaryDark = primaryD
                )
            }

            if (sdk >= Build.VERSION_CODES.S) {
                val bgL = getSystemColor(context, android.R.color.system_neutral1_50, 0xFFF3ECE9.toInt())
                val funcL = getSystemColor(context, android.R.color.system_accent1_100, 0xFFE8D9D4.toInt())
                val actionL = getSystemColor(context, android.R.color.system_accent1_200, 0xFFF9DCD4.toInt())
                val primaryL = getSystemColor(context, android.R.color.system_accent1_600, 0xFF8C4E44.toInt())

                val bgD = getSystemColor(context, android.R.color.system_neutral1_900, 0xFF1E1A19.toInt())
                val keyD = getSystemColor(context, android.R.color.system_neutral1_800, 0xFF2D2523.toInt())
                val funcD = getSystemColor(context, android.R.color.system_accent2_700, 0xFF473A36.toInt())
                val actionD = getSystemColor(context, android.R.color.system_accent1_700, 0xFF5D4039.toInt())
                val primaryD = getSystemColor(context, android.R.color.system_accent1_200, 0xFFFFB3A7.toInt())

                return MonetPalette(
                    bgLight = bgL,
                    keyLight = Color.WHITE,
                    funcLight = funcL,
                    actionLight = actionL,
                    textLight = 0xFF181818.toInt(),
                    actionTextLight = 0xFF181818.toInt(),
                    primaryLight = primaryL,
                    bgDark = bgD,
                    keyDark = keyD,
                    funcDark = funcD,
                    actionDark = actionD,
                    textDark = 0xFFF0DFDA.toInt(),
                    actionTextDark = 0xFFF0DFDA.toInt(),
                    primaryDark = primaryD
                )
            }

            return MonetPalette(
                bgLight = 0xFFF9ECE4.toInt(),
                keyLight = Color.WHITE,
                funcLight = 0xFFF8DDD4.toInt(),
                actionLight = 0xFFF4CEC2.toInt(),
                textLight = 0xFF181818.toInt(),
                actionTextLight = 0xFF181818.toInt(),
                primaryLight = 0xFF8C4E44.toInt(),
                bgDark = 0xFF1E1A19.toInt(),
                keyDark = 0xFF2D2523.toInt(),
                funcDark = 0xFF473A36.toInt(),
                actionDark = 0xFF5D4039.toInt(),
                textDark = 0xFFF0DFDA.toInt(),
                actionTextDark = 0xFFF0DFDA.toInt(),
                primaryDark = 0xFFFFB3A7.toInt()
            )
        }

        fun toRgba(colorInt: Int, alphaOverride: Float? = null): String {
            val r = Color.red(colorInt)
            val g = Color.green(colorInt)
            val b = Color.blue(colorInt)
            val a = alphaOverride ?: (Color.alpha(colorInt) / 255f)
            return if (a >= 0.999f) {
                "rgba($r, $g, $b, 1.0)"
            } else if (a <= 0.001f) {
                "rgba($r, $g, $b, 0)"
            } else {
                String.format(Locale.US, "rgba(%d, %d, %d, %.2f)", r, g, b, a)
            }
        }

        fun toHex8(colorInt: Int): String {
            return String.format(Locale.US, "#%08X", colorInt)
        }

        fun blend(baseColor: Int, overlayColor: Int, ratio: Float): Int {
            val inv = 1f - ratio
            val r = (Color.red(baseColor) * inv + Color.red(overlayColor) * ratio).roundToInt().coerceIn(0, 255)
            val g = (Color.green(baseColor) * inv + Color.green(overlayColor) * ratio).roundToInt().coerceIn(0, 255)
            val b = (Color.blue(baseColor) * inv + Color.blue(overlayColor) * ratio).roundToInt().coerceIn(0, 255)
            return Color.argb(255, r, g, b)
        }
    }
}
