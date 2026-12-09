package com.riyadm.wakenudge.ui.edit

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Keeps the recorded alarm sound away from the alarm: only two places may open the microphone (snore listening and the
 * recorder's take), the recorder only reads the ring, and the ring engine needs no change to play a recording.
 */
class RecordedSoundGuardTest {

    // Unit tests run with the module directory (app/) as the working directory.
    private val sources = File("src/main/java/com/riyadm/wakenudge")
    private fun source(path: String) = File(sources, path).readText()
    private fun kotlinFiles() = sources.walkTopDown().filter { it.isFile && it.extension == "kt" }.toList()

    @Test fun `only snore listening and the recorder's take open the microphone`() {
        val openers = kotlinFiles().filter { Regex("""\bAudioRecord\(""").containsMatchIn(it.readText()) }
            .map { it.relativeTo(sources).path.replace('\\', '/') }.sorted()
        assertEquals(listOf("data/extras/MicTake.kt", "engine/sleeptrack/SoundMonitor.kt"), openers)
    }

    @Test fun `the take is used only by the recorder sheet's view model`() {
        val users = kotlinFiles().filter { it.name != "MicTake.kt" && Regex("""\bMicTake\(""").containsMatchIn(it.readText()) }.map { it.name }
        assertEquals(listOf("SoundRecorderViewModel.kt"), users)
    }

    @Test fun `the recorder and the clean-up only read the ring`() {
        for (path in listOf("ui/edit/SoundRecorderViewModel.kt", "data/extras/RecordedSoundJanitor.kt")) {
            val text = source(path)
            assertTrue(path, text.contains("RingSessionStore"))
            assertFalse("$path changes the ring", Regex("""ringStore\.(set|update|setUiVisible)\(""").containsMatchIn(text))
            assertFalse("$path reaches the ring controller", text.contains("RingController"))
            // Collected dispatched, as sleep tracking does, never inside the call that changed the ring.
            assertFalse("$path collects the ring immediately", text.contains("Main.immediate"))
        }
    }

    @Test fun `the ring opens a recording like any custom sound, with the fallback chain unchanged`() {
        val engine = source("engine/audio/AlarmAudioEngine.kt")
        assertFalse(engine.contains("RecordedSound"))
        assertTrue(engine.contains("add(SoundResolver.fallback())"))
    }
}
