package com.riyadm.wakenudge.domain.extras

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The ring screen over a picture is drawn with the dark colours, and a scrim between them. Whatever the picture is, every
 * text has to keep WCAG AA contrast (4.5 : 1), so these are checked over the worst pixel a picture can have: white.
 */
class RingScrimTest {

    private val white = 0xFFFFFFFF.toInt()
    private val black = 0xFF000000.toInt()

    @Test fun `contrast is the WCAG ratio`() {
        assertEquals(21.0, RingScrim.contrast(white, black), 0.01)
        assertEquals(1.0, RingScrim.contrast(white, white), 0.001)
        // A well-known pair: #767676 on white is 4.54.
        assertEquals(4.54, RingScrim.contrast(0xFF767676.toInt(), white), 0.01)
    }

    @Test fun `blending over takes the alpha's share of the top colour`() {
        assertEquals(white, RingScrim.over(black, 0f, white))
        assertEquals(black, RingScrim.over(black, 1f, white))
        val half = RingScrim.over(black, 0.5f, white)
        for (shift in listOf(0, 8, 16)) assertEquals(128.0, ((half shr shift) and 0xFF).toDouble(), 1.0)
        assertEquals(0xFF, half ushr 24)
    }

    /** Text colours the ring screen draws straight onto its background in the app's dark colours, and a floor for wallpaper ones. */
    private val texts = mapOf(
        "onPrimaryContainer" to 0xFFE5DFFF.toInt(),
        "onTertiaryContainer" to 0xFFFFDBCD.toInt(),
        "primary (text buttons)" to 0xFFC8BFFF.toInt(),
        "onSurface" to 0xFFE5E1E9.toInt(),
        "onSurfaceVariant" to 0xFFC9C4D0.toInt(),
        "error" to 0xFFFFB4AB.toInt(),
        // Material's dark colours put text at tone 70 or lighter; a grey of tone 70 stands for wallpaper colours.
        "tone 70 grey" to 0xFFABABAB.toInt(),
    )

    @Test fun `every text keeps AA over a white picture, with the plain and the alarmed scrim`() {
        for ((scrimName, scrim) in mapOf("plain" to RingScrim.PLAIN, "intensified" to RingScrim.INTENSIFIED)) {
            val worst = RingScrim.over(scrim, RingScrim.ALPHA, white)
            for ((name, text) in texts) {
                val ratio = RingScrim.contrast(text, worst)
                assertTrue("$name on the $scrimName scrim: $ratio", ratio >= 4.5)
            }
            // The ring screen also draws some lines at 85 % (the date, a mission's purpose), in onPrimaryContainer (tone 90).
            for (name in listOf("onPrimaryContainer", "onSurface")) {
                val faded = RingScrim.over(texts.getValue(name), 0.85f, worst)
                assertTrue("$name at 85 % on the $scrimName scrim", RingScrim.contrast(faded, worst) >= 4.5)
            }
        }
    }

    @Test fun `a dark content colour chosen for a light gradient becomes readable over a picture`() {
        // Seen on a Pixel 6: the gradient's lower end was light, so the controls under it were drawn in a dark brown
        // (onTertiaryContainer); over a picture that brown sat on the near-black scrim.
        val darkBrown = 0xFF390C00.toInt()
        val lightPink = 0xFFFFDAD5.toInt()
        for (scrim in listOf(RingScrim.PLAIN, RingScrim.INTENSIFIED)) {
            for (picture in listOf(white, 0xFF000000.toInt(), 0xFF7F7F7F.toInt())) {
                val behind = RingScrim.over(scrim, RingScrim.ALPHA, picture)
                for (candidate in listOf(darkBrown, lightPink, 0xFF6B4A1A.toInt())) {
                    val shown = RingScrim.readableOverPicture(candidate)
                    assertTrue("${Integer.toHexString(candidate)} over ${Integer.toHexString(behind)}", RingScrim.contrast(shown, behind) >= 4.5)
                }
            }
        }
        assertEquals("a colour that is already readable is kept", lightPink, RingScrim.readableOverPicture(lightPink))
        assertEquals(0xFFFFFFFF.toInt(), RingScrim.readableOverPicture(darkBrown))
    }

    @Test fun `the scrim still lets the picture show`() {
        assertTrue(RingScrim.ALPHA <= 0.85f)
    }
}
