package dev.orcawatch

import dev.orcawatch.orca.Approval
import dev.orcawatch.orca.Bot
import dev.orcawatch.orca.Coder
import dev.orcawatch.orca.Host
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class HubDeedTest {
    private val local = Host(null, "Mac")
    private val remote = Host("studio", "Studio")
    private val watchBot = Bot(local, "watch-bot", "Watch", paused = false, asksBeforeActing = true)
    private val coder = Coder(
        host = local,
        sessionId = "s-42",
        workspace = "shop",
        agent = "claude",
        status = Coder.Status.NEEDS_YOU,
        title = "Fix checkout",
        updatedAt = 1_000L,
    )

    @Test
    fun resolvesRegularBotCoderOpenChatAndSyntheticCoderFallback() {
        // 1. Regular bot from directory
        val botTarget = Target(watchBot.key, "Watch", "home", null, 0)
        assertEquals(watchBot, resolveDeedBot(botTarget, listOf(watchBot), listOf(coder), emptyList()))

        // 2. Coding agent from directory.coders (fixes "This bot is gone" on coder alert actions)
        val coderTarget = Target(coder.asBot.key, "Fix checkout", coder.sessionId, null, 0)
        assertEquals(coder.asBot, resolveDeedBot(coderTarget, listOf(watchBot), listOf(coder), emptyList()))

        // 3. Fallback to open chats when bot list doesn't contain it yet
        val openOnly = Bot(remote, "remote-bot", "Remote", paused = false, asksBeforeActing = false)
        assertEquals(openOnly, resolveDeedBot(Target(openOnly.key, "Remote", "s1", null, 0), listOf(watchBot), emptyList(), listOf(openOnly)))

        // 4. Synthetic coding agent when session moved out of waiting coders list
        val vanishedCoderKey = "null/${Coder.PREFIX}s-old"
        val synth = resolveDeedBot(Target(vanishedCoderKey, "Old", "s-old", null, 0), listOf(watchBot), emptyList(), emptyList())
        assertEquals(vanishedCoderKey, synth?.key)
        assertEquals(local, synth?.host)

        // 5. Missing regular bot returns null
        assertNull(resolveDeedBot(Target("null/missing-bot", "Gone", "s1", null, 0), listOf(watchBot), listOf(coder), emptyList()))
    }

    @Test
    fun roundTripsSavedTaskJson() {
        val task = Task(watchBot, "Home", null, "sess-1", "msg-1")
        val parsed = Task.parse(task.toJson())
        assertEquals(task.bot.key, parsed.bot.key)
        assertEquals(task.title, parsed.title)
        assertEquals(task.asked, parsed.asked)
        assertEquals(task.session, parsed.session)
        assertEquals(task.message, parsed.message)
    }

    @Test
    fun roundTripsTaskHostCapabilitiesAndDefaultsMissingHostCan() {
        val caps = setOf("agent-session.structured.v1", "orchestration.person-approvals.v1")
        val capBot = Bot(Host("studio", "Studio", caps), "watch-bot", "Watch", paused = false, asksBeforeActing = true)
        val parsed = Task.parse(Task(capBot, "Deploy", "parent", "sess-cap", "msg-cap").toJson())
        assertEquals(caps, parsed.bot.host.capabilities)

        val emptyParsed = Task.parse(Task(watchBot, "Home", null, "sess-empty", "msg-empty").toJson())
        assertEquals(emptySet<String>(), emptyParsed.bot.host.capabilities)

        val legacyJson = Task(capBot, "Legacy", null, "sess-legacy", "msg-legacy").toJson().apply { remove("hostCan") }
        assertEquals(emptySet<String>(), Task.parse(legacyJson).bot.host.capabilities)

        val nullCanJson = Task(capBot, "NullCan", null, "sess-null", "msg-null").toJson().put("hostCan", JSONObject.NULL)
        assertEquals(emptySet<String>(), Task.parse(nullCanJson).bot.host.capabilities)

        val noisyCanJson = Task(capBot, "Noisy", null, "sess-noisy", "msg-noisy").toJson()
            .put("hostCan", JSONArray().put("cap.a").put(JSONObject.NULL).put("").put("cap.b"))
        assertEquals(setOf("cap.a", "cap.b"), Task.parse(noisyCanJson).bot.host.capabilities)
    }

    @Test
    fun matchesDeedApprovalOnlyWhenItemIdAndRevisionMatch() {
        val target = Target(watchBot.key, "Watch", "s-1", null, 0)
        val deed = Deed(target, approvalId = "ap-1", revision = 3, allow = true)
        assertTrue(deed.answers(Approval("ap-1", 3, "Title", "Detail", "yes", "no")))
        assertFalse(deed.answers(Approval("ap-2", 3, "Title", "Detail", "yes", "no")))
        assertFalse(deed.answers(Approval("ap-1", 4, "Title", "Detail", "yes", "no")))
        assertFalse(deed.answers(Approval("ap-2", 4, "Title", "Detail", "yes", "no")))
    }

    @Test
    fun resolvesRemoteSyntheticCodersRejectsMalformedKeysAndRespectsPrecedence() {
        val remoteBot = Bot(remote, "remote-bot", "Remote Bot", paused = false, asksBeforeActing = false)
        val remoteCoder = Coder(remote, "s-live", "api", "codex", Coder.Status.WORKING, "Refactor", 2_000L)
        val vanishedRemoteKey = "${remote.id}/${Coder.PREFIX}s-old"

        // Synthetic coder on a remote host known via bots
        val viaBots = resolveDeedBot(Target(vanishedRemoteKey, "Old", "s-old", null, 0), listOf(remoteBot), emptyList(), emptyList())!!
        assertEquals(remote, viaBots.host)
        assertEquals("${Coder.PREFIX}s-old", viaBots.id)

        // Synthetic coder on a remote host known via coders
        val viaCoders = resolveDeedBot(Target(vanishedRemoteKey, "Old", "s-old", null, 0), emptyList(), listOf(remoteCoder), emptyList())!!
        assertEquals(remote, viaCoders.host)
        assertEquals("${Coder.PREFIX}s-old", viaCoders.id)

        // Unknown remote host returns null
        assertNull(resolveDeedBot(Target(vanishedRemoteKey, "Old", "s-old", null, 0), listOf(watchBot), listOf(coder), emptyList()))

        // botKey without '/' cannot match a synthetic coder
        assertNull(resolveDeedBot(Target("${Coder.PREFIX}s-old", "Old", "s-old", null, 0), listOf(watchBot), listOf(coder), emptyList()))

        // Precedence: bots > coders > openChats
        val key = coder.asBot.key
        val botOverride = Bot(local, coder.asBot.id, "From Bots", paused = true, asksBeforeActing = true)
        val openOverride = Bot(local, coder.asBot.id, "From Open", paused = false, asksBeforeActing = false)
        assertEquals(botOverride, resolveDeedBot(Target(key, "T", coder.sessionId, null, 0), listOf(botOverride), listOf(coder), listOf(openOverride)))
        assertEquals(coder.asBot, resolveDeedBot(Target(key, "T", coder.sessionId, null, 0), emptyList(), listOf(coder), listOf(openOverride)))
    }

    @Test
    fun parsesRemoteTaskNullFieldsAndRejectsMissingRequiredFields() {
        val remoteBot = Bot(remote, "remote-bot", "Remote Bot", paused = false, asksBeforeActing = false)
        val remoteTask = Task.parse(Task(remoteBot, "Deploy", "parent-sess", "sess-2", "msg-2").toJson())
        assertEquals("studio", remoteTask.bot.host.id)
        assertEquals("Studio", remoteTask.bot.host.name)
        assertEquals("parent-sess", remoteTask.asked)

        val nullFields = Task.parse(
            JSONObject()
                .put("host", JSONObject.NULL)
                .put("hostName", "Mac")
                .put("bot", "watch-bot")
                .put("name", "Watch")
                .put("title", "Home")
                .put("asked", JSONObject.NULL)
                .put("session", "sess-3")
                .put("message", "msg-3"),
        )
        assertNull(nullFields.bot.host.id)
        assertNull(nullFields.asked)

        val complete = Task(watchBot, "Home", null, "sess-4", "msg-4").toJson()
        for (required in listOf("hostName", "bot", "name", "title", "session", "message")) {
            val missing = JSONObject(complete.toString()).apply { remove(required) }
            assertThrows(required, JSONException::class.java) { Task.parse(missing) }
        }
    }

    @Test
    fun roundTripsPairedAskOnceAndNotNowDeeds() {
        for (decision in listOf("once", "not_now")) {
            val target = Target(
                botKey = watchBot.key,
                title = "Build Box asks Watch",
                session = null,
                uid = null,
                number = 0,
                said = "${watchBot.key}/paired-ask/mail-srv-1",
                pairedAskId = "mail-srv-1",
            )
            val deed = Deed(target = target, requestId = "req-$decision", pairedAskDecision = decision)
            assertTrue(deed.isPairedAsk)
            val json = deed.toJson()
            assertEquals(decision, json.optString("pairedAskDecision"))

            val parsed = Deed.parseJson(target, json)!!
            assertTrue(parsed.isPairedAsk)
            assertEquals(decision, parsed.pairedAskDecision)
            assertEquals("mail-srv-1", parsed.target.pairedAskId)
            assertEquals("req-$decision", parsed.requestId)
            assertNull(parsed.approvalId)
            assertNull(parsed.text)
        }
    }

    @Test
    fun rejectsDisallowedPairedAskDecisionsAndMissingOrBlankPairedAskId() {
        val validTarget = Target(watchBot.key, "Ask", null, null, 0, pairedAskId = "mail-srv-1")
        for (badDecision in listOf("always", "allow", "", null)) {
            val deed = Deed(target = validTarget, requestId = "req-bad", pairedAskDecision = badDecision)
            assertFalse("decision=$badDecision", deed.isPairedAsk)
            assertNull("decision=$badDecision", Deed.parseJson(validTarget, deed.toJson()))
        }

        for (badId in listOf(null, "", "   ")) {
            val badTarget = Target(watchBot.key, "Ask", null, null, 0, pairedAskId = badId)
            val deed = Deed(target = badTarget, requestId = "req-no-id", pairedAskDecision = "once")
            assertFalse("pairedAskId=$badId", deed.isPairedAsk)
            assertNull("pairedAskId=$badId", Deed.parseJson(badTarget, deed.toJson()))
        }

        assertNull(Deed.parseJson(validTarget, JSONObject().put("pairedAskDecision", "once")))
    }

    @Test
    fun preservesApprovalAndTextDeedsThroughJsonRoundTrip() {
        val target = Target(watchBot.key, "Watch", "s-1", "i-1", 7)
        val approval = Deed(
            target = target,
            approvalId = "ap-9",
            dispatchId = "disp-2",
            revision = 4,
            allow = true,
            requestId = "req-ap",
        )
        val parsedApproval = Deed.parseJson(target, approval.toJson())!!
        assertFalse(parsedApproval.isPairedAsk)
        assertEquals("ap-9", parsedApproval.approvalId)
        assertEquals("disp-2", parsedApproval.dispatchId)
        assertEquals(4, parsedApproval.revision)
        assertTrue(parsedApproval.allow)
        assertEquals("req-ap", parsedApproval.requestId)
        assertNull(parsedApproval.pairedAskDecision)

        val textDeed = Deed(target = target, text = "Ship it", eventId = "ev-9", requestId = "req-text")
        val parsedText = Deed.parseJson(target, textDeed.toJson())!!
        assertFalse(parsedText.isPairedAsk)
        assertEquals("Ship it", parsedText.text)
        assertEquals("ev-9", parsedText.eventId)
        assertEquals("req-text", parsedText.requestId)

        val overridden = Deed.parseJson(target, textDeed.toJson(), words = "Wait")!!
        assertEquals("Wait", overridden.text)

        val empty = Deed(target = target, text = "   ", requestId = "req-empty")
        assertNull(Deed.parseJson(target, empty.toJson()))
    }

    @Test
    fun addDeedIfNewDeduplicatesByRequestId() {
        val target = Target(watchBot.key, "Watch", "s-1", null, 0)
        val first = Deed(target = target, text = "Yes", requestId = "req-dup")
        val duplicate = Deed(target = target, text = "Yes again", requestId = "req-dup")
        val distinct = Deed(target = target, text = "No", requestId = "req-other")
        val queue = ArrayList<Deed>()

        assertTrue(addDeedIfNew(queue, first))
        assertFalse(addDeedIfNew(queue, duplicate))
        assertTrue(addDeedIfNew(queue, distinct))
        assertEquals(listOf(first, distinct), queue)
    }

    @Test
    fun nextToldKeysPrunesCoveredKeysBeforeEvictingUncoveredOnes() {
        val coveredGone = setOf("covered-1", "covered-2")
        val offlineUncovered = setOf("offline-1", "offline-2", "offline-3")
        val activeKeys = setOf("active-1")
        val told = coveredGone + offlineUncovered

        // Removing covered keys drops size to 4 <= maxTold, keeping all uncovered offline keys.
        val prunedCoveredOnly = nextToldKeys(
            told = told,
            gone = emptySet(),
            keys = activeKeys,
            maxTold = 4,
            covers = { it in coveredGone },
        )
        assertEquals(offlineUncovered + activeKeys, prunedCoveredOnly)

        // When still over maxTold after pruning covered keys, keep active keys and trim uncovered ones to fit.
        val trimmed = nextToldKeys(
            told = told,
            gone = coveredGone,
            keys = activeKeys,
            maxTold = 3,
            covers = { it in coveredGone },
        )
        assertEquals(3, trimmed.size)
        assertTrue("active-1" in trimmed)
        assertTrue(trimmed.none { it in coveredGone })
        assertEquals(2, trimmed.count { it in offlineUncovered })
    }

    @Test
    fun shouldWaitForCarryOutCoversAllCombinations() {
        assertTrue(shouldWaitForCarryOut(loaded = false, awaitingCurrentRequests = false))
        assertTrue(shouldWaitForCarryOut(loaded = false, awaitingCurrentRequests = true))
        assertTrue(shouldWaitForCarryOut(loaded = true, awaitingCurrentRequests = true))
        assertFalse(shouldWaitForCarryOut(loaded = true, awaitingCurrentRequests = false))
    }

    @Test
    fun shouldSettleChatAlertReflectsAwaitingCurrentRequests() {
        assertFalse(shouldSettleChatAlert(awaitingCurrentRequests = true))
        assertTrue(shouldSettleChatAlert(awaitingCurrentRequests = false))
    }

    @Test
    fun shouldDropFinishedChatHonorsActiveEditHoldAndOtherGuards() {
        fun canDrop(
            taskFinished: Boolean = true,
            shown: Boolean = false,
            matchingDeedsEmpty: Boolean = true,
            hasSessionDeed: Boolean = false,
            unsentNull: Boolean = true,
            working: Boolean = false,
            pendingSend: Boolean = false,
            hasActiveEditHold: Boolean = false,
            awaitingCurrentRequests: Boolean = false,
        ): Boolean = shouldDropFinishedChat(
            taskFinished = taskFinished,
            shown = shown,
            matchingDeedsEmpty = matchingDeedsEmpty,
            hasSessionDeed = hasSessionDeed,
            unsentNull = unsentNull,
            working = working,
            pendingSend = pendingSend,
            hasActiveEditHold = hasActiveEditHold,
            awaitingCurrentRequests = awaitingCurrentRequests,
        )

        assertTrue(canDrop(hasActiveEditHold = false))
        assertFalse(canDrop(hasActiveEditHold = true))
        assertTrue(canDrop(awaitingCurrentRequests = false))
        assertFalse(canDrop(awaitingCurrentRequests = true))
        assertFalse(canDrop(taskFinished = false))
        assertFalse(canDrop(shown = true))
        assertFalse(canDrop(matchingDeedsEmpty = false))
        assertFalse(canDrop(hasSessionDeed = true))
        assertFalse(canDrop(unsentNull = false))
        assertFalse(canDrop(working = true))
        assertFalse(canDrop(pendingSend = true))
    }

    @Test
    fun deferredPendingDropDropsOnceBlockerClearsAndClearsWhenShownOrWorking() {
        fun canDrop(
            taskFinished: Boolean,
            pendingDrop: Boolean,
            shown: Boolean = false,
            working: Boolean = false,
            hasActiveEditHold: Boolean = false,
            awaitingCurrentRequests: Boolean = false,
        ): Boolean = shouldDropFinishedChat(
            taskFinished = taskFinished || pendingDrop,
            shown = shown,
            matchingDeedsEmpty = true,
            hasSessionDeed = false,
            unsentNull = true,
            working = working,
            pendingSend = false,
            hasActiveEditHold = hasActiveEditHold,
            awaitingCurrentRequests = awaitingCurrentRequests,
        )

        // Deferred while awaitingCurrentRequests is true, then drops on the next event when it clears.
        var pendingDrop = false
        assertFalse(canDrop(taskFinished = true, pendingDrop = pendingDrop, awaitingCurrentRequests = true))
        pendingDrop = true
        assertTrue(canDrop(taskFinished = false, pendingDrop = pendingDrop, awaitingCurrentRequests = false))

        // Deferred while hasActiveEditHold is true, then drops on the next event when it clears.
        pendingDrop = false
        assertFalse(canDrop(taskFinished = true, pendingDrop = pendingDrop, hasActiveEditHold = true))
        pendingDrop = true
        assertTrue(canDrop(taskFinished = false, pendingDrop = pendingDrop, hasActiveEditHold = false))

        // Opening the chat or starting a new turn clears pendingDrop so it is not dropped afterward.
        pendingDrop = false
        assertFalse(canDrop(taskFinished = false, pendingDrop = pendingDrop, shown = false, working = false))
    }

    @Test
    fun mergeNotifCursorHandlesColdStartMonotonicAdvanceEpochRolloverAndInvalidInputs() {
        // Cold start.
        assertEquals("e-1" to null, mergeNotifCursor(null, null, "e-1", null))
        assertEquals("e-1" to 0L, mergeNotifCursor(null, null, "e-1", 0L))
        assertEquals(null to null, mergeNotifCursor(null, null, null, 5L))
        assertEquals(null to null, mergeNotifCursor(null, null, "   ", 5L))

        // Monotonic advance within the same epoch.
        assertEquals("e-1" to 5L, mergeNotifCursor("e-1", 2L, "e-1", 5L))
        assertEquals("e-1" to 7L, mergeNotifCursor("e-1", 7L, "e-1", null))

        // Untagged (null/blank epoch) sequence cannot jump curEpoch.
        assertEquals("e1" to 5L, mergeNotifCursor("e1", 5L, null, 99L))
        assertEquals("e-1" to 5L, mergeNotifCursor("e-1", 5L, null, 6L))
        assertEquals("e-1" to 6L, mergeNotifCursor("e-1", 6L, "  ", 7L))

        // Out-of-order lower sequence is ignored.
        assertEquals("e-1" to 7L, mergeNotifCursor("e-1", 7L, "e-1", 3L))
        assertEquals("e-1" to 7L, mergeNotifCursor("e-1", 7L, null, 4L))

        // Epoch rollover resets or replaces the sequence.
        assertEquals("e-2" to null, mergeNotifCursor("e-1", 9L, "e-2", null))
        assertEquals("e-2" to 2L, mergeNotifCursor("e-1", 9L, "e-2", 2L))
        assertEquals("e-2" to null, mergeNotifCursor("e-1", 9L, "e-2", -1L))

        // Blank epoch and negative seq are ignored without clobbering the current cursor.
        assertEquals("e-1" to 4L, mergeNotifCursor("e-1", 4L, "", -2L))
        assertEquals("e-1" to 4L, mergeNotifCursor("e-1", 4L, "   ", -1L))
        assertEquals("e-1" to 4L, mergeNotifCursor("e-1", 4L, "e-1", -1L))
    }

    @Test
    fun shouldClearFollowingOnServiceStopMatchesGenerationOrder() {
        assertTrue(shouldClearFollowingOnServiceStop(handledGen = 0L, startGen = 0L))
        assertTrue(shouldClearFollowingOnServiceStop(handledGen = 5L, startGen = 5L))
        assertTrue(shouldClearFollowingOnServiceStop(handledGen = 6L, startGen = 5L))
        assertFalse(shouldClearFollowingOnServiceStop(handledGen = 4L, startGen = 5L))
        assertFalse(shouldClearFollowingOnServiceStop(handledGen = 0L, startGen = 1L))
    }
}
