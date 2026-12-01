package com.riyadm.wakenudge.domain.extras

import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToInt

/**
 * The dark layer between an alarm's picture and the ring screen's text. The screen uses its dark colours over a picture,
 * and [ALPHA] is chosen so that their text keeps WCAG AA contrast (4.5 : 1) even over a white picture (RingScrimTest).
 */
object RingScrim {
    const val ALPHA = 0.78f

    /** Plain: black. */
    const val PLAIN: Int = 0xFF000000.toInt()

    /** While the alarm is intensified for being ignored: a deep red, as the screen turns red without a picture. */
    const val INTENSIFIED: Int = 0xFF1C0000.toInt()

    /** WCAG contrast ratio of two opaque ARGB colours, 1 to 21. */
    fun contrast(a: Int, b: Int): Double {
        val la = luminance(a)
        val lb = luminance(b)
        return (max(la, lb) + 0.05) / (min(la, lb) + 0.05)
    }

    /** [top] at [alpha] over the opaque [bottom], blended per channel as the screen draws it. */
    fun over(top: Int, alpha: Float, bottom: Int): Int {
        val a = alpha.coerceIn(0f, 1f)
        fun ch(shift: Int): Int {
            val t = (top shr shift) and 0xFF
            val b = (bottom shr shift) and 0xFF
            return (t * a + b * (1 - a)).roundToInt().coerceIn(0, 255)
        }
        return (0xFF shl 24) or (ch(16) shl 16) or (ch(8) shl 8) or ch(0)
    }

    /**
     * The colour to draw text and outlines in, straight on the scrim, when the screen would otherwise use [candidate].
     * Without a picture the ring screen picks dark or light content from its gradient; over a picture that gradient is
     * hidden, so [candidate] is kept only when it reaches AA ([MIN_CONTRAST]) on every background the scrim can make
     * (over a black or a white picture, plain or intensified). Otherwise white, which always does.
     */
    fun readableOverPicture(candidate: Int): Int {
        val backgrounds = listOf(PLAIN, INTENSIFIED).flatMap { scrim -> listOf(over(scrim, ALPHA, WHITE), over(scrim, ALPHA, BLACK)) }
        return if (backgrounds.all { contrast(candidate, it) >= MIN_CONTRAST }) candidate else WHITE
    }

    const val MIN_CONTRAST = 4.5
    private const val WHITE: Int = 0xFFFFFFFF.toInt()
    private const val BLACK: Int = 0xFF000000.toInt()

    private fun luminance(color: Int): Double {
        fun lin(c: Int): Double {
            val s = c / 255.0
            return if (s <= 0.03928) s / 12.92 else ((s + 0.055) / 1.055).pow(2.4)
        }
        return 0.2126 * lin((color shr 16) and 0xFF) + 0.7152 * lin((color shr 8) and 0xFF) + 0.0722 * lin(color and 0xFF)
    }
}
