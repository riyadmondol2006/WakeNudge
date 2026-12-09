package com.riyadm.wakenudge.data

import android.content.Context
import android.media.MediaPlayer
import android.net.Uri
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.riyadm.wakenudge.data.extras.RecordedSoundStore
import com.riyadm.wakenudge.data.extras.RecordedSoundStore.SaveResult
import com.riyadm.wakenudge.domain.extras.RecordedSoundRules
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import java.io.File
import javax.inject.Inject
import kotlin.math.PI
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * A recorded alarm sound on a real device: the phone's encoder writes it, and MediaPlayer opens its `file://` URI the way
 * the ring does (`setDataSource(context, uri)`); a missing one fails to open, which is what moves the ring on to the
 * built-in tone. No microphone is used: the take is synthesised.
 */
@HiltAndroidTest
@RunWith(AndroidJUnit4::class)
class RecordedSoundInstrumentedTest {
    @get:Rule val hilt = HiltAndroidRule(this)

    @Inject lateinit var store: RecordedSoundStore

    private val context: Context = ApplicationProvider.getApplicationContext()
    private val rate = 44_100
    private val made = mutableListOf<String>()

    @Before fun setUp() = hilt.inject()

    /** Only the files this test made are removed; a user's recordings on the test phone are never touched. */
    @After fun tearDown() = runBlocking { made.forEach { store.discard(it) } }

    private fun tone(seconds: Double, amplitude: Double) =
        ShortArray((seconds * rate).roundToInt()) { (sin(2 * PI * 440 * it / rate) * amplitude * Short.MAX_VALUE).roundToInt().toShort() }

    @Test fun aSavedTakeOpensTheWayTheRingOpensIt() = runBlocking {
        val saved = store.save(tone(3.0, 0.1), rate) as SaveResult.Saved
        made += saved.uri
        assertEquals(3, saved.seconds)
        assertTrue(RecordedSoundRules.isRecording(saved.uri))
        assertTrue(RecordedSoundStore.isPresent(saved.uri))
        assertTrue(saved.uri.startsWith("file://" + File(context.filesDir, RecordedSoundRules.DIR).absolutePath))
        val player = MediaPlayer()
        try {
            player.setDataSource(context, Uri.parse(saved.uri))
            player.prepare()
            // The ends (the taps on Record and Stop) are trimmed: 3 s less 0.3 s, give or take the encoder's frames.
            assertTrue("duration ${player.duration}", player.duration in 2_400..3_100)
        } finally {
            player.release()
        }
        store.discard(saved.uri)
        assertFalse(RecordedSoundStore.isPresent(saved.uri))
    }

    @Test fun aMissingRecordingFailsToOpen() {
        val uri = RecordedSoundRules.uriFor(File(context.filesDir, RecordedSoundRules.DIR).absolutePath, RecordedSoundRules.newName(5))
        assertFalse(RecordedSoundStore.isPresent(uri))
        val player = MediaPlayer()
        try {
            player.setDataSource(context, Uri.parse(uri))
            player.prepare()
            fail("a missing file must not open")
        } catch (_: Exception) {
            // Expected: the ring's prepare() returns null here and the next candidate, the built-in tone, plays.
        } finally {
            player.release()
        }
    }

    @Test fun silenceAndShortTakesAreRefusedAndLeaveNoFile() = runBlocking {
        val folder = File(context.filesDir, RecordedSoundRules.DIR)
        val before = folder.list()?.toSet().orEmpty()
        assertEquals(SaveResult.TooQuiet, store.save(ShortArray(rate * 4), rate))
        assertEquals(SaveResult.TooShort, store.save(tone(1.0, 0.5), rate))
        assertEquals(before, folder.list()?.toSet().orEmpty())
    }
}
