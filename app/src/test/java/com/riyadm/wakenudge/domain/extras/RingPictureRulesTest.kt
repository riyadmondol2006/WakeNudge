package com.riyadm.wakenudge.domain.extras

import com.riyadm.wakenudge.domain.extras.RingPictureRules.Size
import com.riyadm.wakenudge.domain.extras.RingPictureRules.StoredFile
import com.riyadm.wakenudge.domain.model.RingBackgrounds
import kotlin.random.Random
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class RingPictureRulesTest {

    @Test fun `a new picture's name is random and always allowed`() {
        val random = Random(42)
        val names = (1..500).map { RingPictureRules.newName(random) }
        names.forEach { assertTrue(it, RingBackgrounds.isValidName(it)) }
        assertEquals(names.size, names.toSet().size)
        assertNotEquals(RingPictureRules.newName(Random(1)), RingPictureRules.newName(Random(2)))
    }

    @Test fun `a stored picture is at most 1600 px on its long side and keeps its shape`() {
        assertEquals(Size(1600, 1200), RingPictureRules.storedSize(4000, 3000))
        assertEquals(Size(900, 1600), RingPictureRules.storedSize(2700, 4800))
        assertEquals(Size(1600, 1600), RingPictureRules.storedSize(5000, 5000))
        // Never enlarged.
        assertEquals(Size(800, 600), RingPictureRules.storedSize(800, 600))
        // A panorama keeps at least one pixel across.
        assertEquals(Size(1600, 1), RingPictureRules.storedSize(100_000, 10))
    }

    @Test fun `a picture without a size has none to store`() {
        assertEquals(null, RingPictureRules.storedSize(0, 600))
        assertEquals(null, RingPictureRules.storedSize(-1, -1))
    }

    @Test fun `it is decoded at the smallest power-of-two step still covering the target`() {
        // A 12 MP photo stored at 1600 px: decoded at a quarter (1000 x 750 would be too small, so a half).
        assertEquals(2, RingPictureRules.sampleSize(4000, 3000, 1600, 1200))
        assertEquals(4, RingPictureRules.sampleSize(8000, 6000, 1600, 1200))
        assertEquals(1, RingPictureRules.sampleSize(1600, 1200, 1600, 1200))
        // A stored portrait picture on a 1080 x 2400 screen, cropped to fill it: the height decides.
        assertEquals(1, RingPictureRules.sampleSize(900, 1600, 1080, 2400))
        // A big picture on a small screen.
        assertEquals(2, RingPictureRules.sampleSize(1600, 1600, 720, 720))
        assertEquals(1, RingPictureRules.sampleSize(0, 0, 720, 1280))
        assertEquals(1, RingPictureRules.sampleSize(1600, 1200, 0, 0))
    }

    private val day = 24L * 60 * 60 * 1000
    private val now = 100 * day

    @Test fun `a picture no alarm uses any more goes, once it was in use`() {
        val files = listOf(StoredFile("a.jpg", now - 3 * day), StoredFile("b.jpg", now - 1_000))
        val gone = RingPictureRules.toDelete(files, referenced = setOf("a.jpg"), droppedSinceLastLook = setOf("b.jpg"), now = now)
        assertEquals(listOf("b.jpg"), gone)
    }

    @Test fun `a picture never used is kept for a day, since an editor may be about to save it`() {
        val files = listOf(StoredFile("fresh.jpg", now - day + 1), StoredFile("stale.jpg", now - day), StoredFile("old.jpg", now - 30 * day))
        val gone = RingPictureRules.toDelete(files, referenced = emptySet(), droppedSinceLastLook = emptySet(), now = now)
        assertEquals(listOf("stale.jpg", "old.jpg"), gone)
    }

    @Test fun `a picture any alarm uses is never deleted, even one shared by a duplicated alarm`() {
        val files = listOf(StoredFile("shared.jpg", now - 50 * day))
        val gone = RingPictureRules.toDelete(files, referenced = setOf("shared.jpg"), droppedSinceLastLook = setOf("shared.jpg"), now = now)
        assertTrue(gone.isEmpty())
    }

    @Test fun `a half-written or foreign file is cleaned up after the same day, and a clock moved back keeps a file`() {
        val files = listOf(StoredFile("x1.tmp", now - 2 * day), StoredFile("x2.tmp", now - 1_000), StoredFile("future.jpg", now + 5 * day))
        val gone = RingPictureRules.toDelete(files, referenced = emptySet(), droppedSinceLastLook = emptySet(), now = now)
        assertEquals(listOf("x1.tmp"), gone)
    }

    @Test fun `what was dropped is what an earlier look used and this one does not`() {
        assertEquals(setOf("a.jpg"), RingPictureRules.dropped(before = setOf("a.jpg", "b.jpg"), now = setOf("b.jpg", "c.jpg")))
        assertTrue(RingPictureRules.dropped(before = emptySet(), now = setOf("b.jpg")).isEmpty())
    }
}
