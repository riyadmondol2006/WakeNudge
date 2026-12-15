package com.riyadm.wakenudge.engine

import com.riyadm.wakenudge.data.backup.CountingSurfaces
import com.riyadm.wakenudge.domain.model.CountdownTimer
import com.riyadm.wakenudge.domain.repository.TimerRepository
import com.riyadm.wakenudge.engine.notify.Notifier
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Test

class TimerPromotionTest {
    private class FakeTimers : TimerRepository {
        val rows = LinkedHashMap<Long, CountdownTimer>()
        override fun observeTimers() = throw UnsupportedOperationException()
        override suspend fun getTimers() = rows.values.toList()
        override suspend fun getTimer(id: Long) = rows[id]
        override suspend fun save(timer: CountdownTimer): Long {
            val id = if (timer.id == 0L) (rows.keys.maxOrNull() ?: 0L) + 1 else timer.id
            rows[id] = timer.copy(id = id)
            return id
        }
        override suspend fun delete(id: Long) { rows.remove(id) }
    }

    private fun setup(): Triple<TimerController, FakeTimers, MutableList<Pair<Long, Boolean>>> {
        val calls = mutableListOf<Pair<Long, Boolean>>()
        val notifier = mockk<Notifier>(relaxed = true)
        every { notifier.showTimerRunning(any(), any()) } answers {
            calls += firstArg<CountdownTimer>().id to secondArg<Boolean>()
        }
        val timers = FakeTimers()
        val controller = TimerController(timers, mockk(relaxed = true), notifier, TestClock(), CountingSurfaces())
        return Triple(controller, timers, calls)
    }

    @Test fun `starting a longer timer second keeps the soonest timer promoted`() = runBlocking {
        val (controller, _, calls) = setup()
        val shortId = controller.create(60_000, "short", startNow = true)
        calls.clear()

        val longId = controller.create(300_000, "long", startNow = true)
        assertEquals(listOf(longId to false), calls)
        assert(shortId != longId)
    }

    @Test fun `extending the soonest timer past another promotes the new soonest before demoting`() = runBlocking {
        val (controller, _, calls) = setup()
        val firstId = controller.create(60_000, "first", startNow = true)
        val secondId = controller.create(90_000, "second", startNow = true)
        calls.clear()

        controller.addMinute(firstId)
        assertEquals(listOf(secondId to true, firstId to false), calls)
    }

    @Test fun `pausing the promoted timer hands promotion to the next soonest timer`() = runBlocking {
        val (controller, _, calls) = setup()
        val firstId = controller.create(60_000, "first", startNow = true)
        val secondId = controller.create(180_000, "second", startNow = true)
        calls.clear()

        controller.pause(firstId)
        assertEquals(listOf(firstId to false, secondId to true), calls)
    }

    @Test fun `expired running rows do not steal promotion from active timers`() = runBlocking {
        val (_, timers, calls) = setup()
        val clock = TestClock()
        val freshController = TimerController(timers, mockk(relaxed = true), mockk<Notifier>(relaxed = true).also {
            every { it.showTimerRunning(any(), any()) } answers {
                calls += firstArg<CountdownTimer>().id to secondArg<Boolean>()
            }
        }, clock, CountingSurfaces())
        val staleId = freshController.create(1_000, "stale", startNow = true)
        clock.now += 5_000
        calls.clear()

        val activeId = freshController.create(60_000, "active", startNow = true)
        assertEquals(listOf(activeId to true), calls)
        assert(staleId != activeId)
    }
}
