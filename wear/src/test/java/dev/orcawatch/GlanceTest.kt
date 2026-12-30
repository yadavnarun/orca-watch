package dev.orcawatch

import dev.orcawatch.orca.Bot
import dev.orcawatch.orca.BotState
import dev.orcawatch.orca.Chat
import dev.orcawatch.orca.Host
import dev.orcawatch.orca.Item
import dev.orcawatch.orca.PairedServerAsk
import org.junit.Assert.assertEquals
import org.junit.Test

class GlanceTest {
    private fun stateWithPairedAsk(): BotState {
        val bot = Bot(Host(null, "Mac"), "busy-bot", "Busy bot", paused = false, asksBeforeActing = false)
        val homeWaiting = Chat("home-1", "Home", "home", needsYou = true, replying = false, busyWith = emptyList(), closed = false, lastActiveAt = 10L, waitingWorkers = emptyList())
        val sideWaiting = Chat("side-1", "Deploy notes", "side", needsYou = true, replying = false, busyWith = emptyList(), closed = false, lastActiveAt = 20L, waitingWorkers = emptyList())
        val item = Item("i1", 1, "Review spec", "needs_you", "Approve spec?", "e1", 30L, 0L)
        val ask = PairedServerAsk(
            messageId = "mail-srv-1",
            serverName = "Build Box",
            botId = "busy-bot",
            botName = "Busy bot",
            subject = "Need logs",
            body = "Can I read logs?",
            isServerAccess = true,
            waitingCount = 1,
            createdAt = "2026-12-29T18:00:00Z",
        )
        return BotState(
            bot = bot,
            needsYou = listOf(item),
            chats = listOf(homeWaiting, sideWaiting),
            pairedAsks = listOf(ask),
        )
    }

    @Test
    fun parsesGlanceLinesSafelyEvenWhenCorrupted() {
        assertEquals(listOf("Pick a release day", "Checkout page: Running tests…"), Glance.parseLines("""["Pick a release day","Checkout page: Running tests…",""]"""))
        assertEquals(emptyList<String>(), Glance.parseLines(null))
        assertEquals(emptyList<String>(), Glance.parseLines("{not-an-array"))
    }

    @Test
    fun buildGlanceCountsPairedAsksWithoutDoubleCountingHomeNeedsYou() {
        val glance = buildGlance(listOf(stateWithPairedAsk()), coders = null, updatedAt = 1_234L)
        // 1 paired ask + 1 item + 1 side chat (Home waiting chat deduplicated against pairedAsks)
        assertEquals(3, glance.count)
        assertEquals(0, glance.working)
        assertEquals(1_234L, glance.updatedAt)
    }

    @Test
    fun buildGlancePrependsPairedAskHeadlineBeforeItemsAndChats() {
        val glance = buildGlance(listOf(stateWithPairedAsk()), coders = null, updatedAt = 5_000L)
        assertEquals(listOf("Build Box asks Busy bot", "Approve spec?"), glance.first)
    }
}
