package dev.orcawatch.orca

import java.security.MessageDigest
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.fail
import org.junit.Test

class MutationsTest {
    private fun sha256(text: String): String =
        MessageDigest.getInstance("SHA-256").digest(text.toByteArray(Charsets.UTF_8)).joinToString("") { "%02x".format(it) }

    private fun keysOf(json: JSONObject): Set<String> = json.keys().asSequence().toSet()

    @Test
    fun canonicalSortsKeysRecursivelyAndHandlesNestedValuesAndNulls() {
        val first = JSONObject()
            .put("z", 1)
            .put(
                "m",
                JSONArray()
                    .put(JSONObject().put("b", true).put("a", JSONObject.NULL))
                    .put("line1\n\"quoted\"\\\t\b\u000c\u0001")
                    .put(JSONObject.NULL)
                    .put(42),
            )
            .put("a", JSONObject().put("d", false).put("c", JSONObject().put("y", 2).put("x", JSONArray())))

        val second = JSONObject()
            .put("a", JSONObject().put("c", JSONObject().put("x", JSONArray()).put("y", 2)).put("d", false))
            .put(
                "m",
                JSONArray()
                    .put(JSONObject().put("a", JSONObject.NULL).put("b", true))
                    .put("line1\n\"quoted\"\\\t\b\u000c\u0001")
                    .put(JSONObject.NULL)
                    .put(42),
            )
            .put("z", 1)

        val expected =
            """{"a":{"c":{"x":[],"y":2},"d":false},"m":[{"a":null,"b":true},"line1\n\"quoted\"\\\t\b\f\u0001",null,42],"z":1}"""

        assertEquals(expected, Mutations.canonical(first))
        assertEquals(expected, Mutations.canonical(second))
        assertEquals("null", Mutations.canonical(null))
        assertEquals("null", Mutations.canonical(JSONObject.NULL))
    }

    @Test
    fun canonicalEscapesLoneSurrogates() {
        assertEquals("\"\\ud800\"", Mutations.canonical("\uD800"))
        assertEquals("\"\\udc00\"", Mutations.canonical("\uDC00"))
        assertEquals("\"\uD83D\uDE00\"", Mutations.canonical("\uD83D\uDE00"))
    }

    @Test
    fun conversationCommandCompactMatchesStrictSchemaAndFingerprint() {
        val request = Mutations.conversationCommand("s1", 7, "op1", "compact")

        assertEquals(setOf("envelope", "command"), keysOf(request))
        assertEquals("compact", request.getString("command"))

        val envelope = request.getJSONObject("envelope")
        assertEquals(
            setOf("sessionId", "clientOperationId", "expectedRuntimeFence", "payloadFingerprint"),
            keysOf(envelope),
        )
        assertEquals("s1", envelope.getString("sessionId"))
        assertEquals("op1", envelope.getString("clientOperationId"))
        assertEquals(7, envelope.getInt("expectedRuntimeFence"))

        val expectedCanonical =
            """{"fields":{"command":"compact"},"method":"agentSession.conversationCommand","sessionId":"s1"}"""
        assertEquals(sha256(expectedCanonical), envelope.getString("payloadFingerprint"))
    }

    @Test
    fun conversationCommandIncludesOptionalFieldsAndUpdatesFingerprint() {
        val base = Mutations.conversationCommand("s1", 7, "op1", "compact")
        val withInstructions = Mutations.conversationCommand("s1", 7, "op1", "compact", instructions = "Keep decisions")
        val withDelivery = Mutations.conversationCommand("s1", 7, "op1", "compact", delivery = "immediate")
        val withBoth = Mutations.conversationCommand(
            "s1",
            7,
            "op1",
            "compact",
            instructions = "Keep decisions",
            delivery = "immediate",
        )

        assertEquals(setOf("envelope", "command", "instructions"), keysOf(withInstructions))
        assertEquals("Keep decisions", withInstructions.getString("instructions"))
        assertEquals(setOf("envelope", "command", "delivery"), keysOf(withDelivery))
        assertEquals("immediate", withDelivery.getString("delivery"))
        assertEquals(setOf("envelope", "command", "instructions", "delivery"), keysOf(withBoth))

        val baseFp = base.getJSONObject("envelope").getString("payloadFingerprint")
        val instrFp = withInstructions.getJSONObject("envelope").getString("payloadFingerprint")
        val delivFp = withDelivery.getJSONObject("envelope").getString("payloadFingerprint")
        val bothFp = withBoth.getJSONObject("envelope").getString("payloadFingerprint")

        assertNotEquals(baseFp, instrFp)
        assertNotEquals(baseFp, delivFp)
        assertNotEquals(instrFp, delivFp)
        assertNotEquals(instrFp, bothFp)
        assertNotEquals(delivFp, bothFp)

        assertEquals(
            sha256(
                """{"fields":{"command":"compact","delivery":"immediate","instructions":"Keep decisions"},"method":"agentSession.conversationCommand","sessionId":"s1"}""",
            ),
            bothFp,
        )
    }

    @Test
    fun sendEnvelopeStructureAndDeterministicFingerprint() {
        val first = Mutations.send("sess-1", 3, "op-a", "hello world  \n")
        val second = Mutations.send("sess-1", 3, "op-b", "hello world")

        assertEquals(setOf("envelope", "body"), keysOf(first))
        val body = first.getJSONObject("body")
        assertEquals(setOf("kind", "role", "blocks"), keysOf(body))
        assertEquals("message", body.getString("kind"))
        assertEquals("user", body.getString("role"))
        val blocks = body.getJSONArray("blocks")
        assertEquals(1, blocks.length())
        assertEquals("text", blocks.getJSONObject(0).getString("type"))
        assertEquals("hello world", blocks.getJSONObject(0).getString("text"))

        val env1 = first.getJSONObject("envelope")
        val env2 = second.getJSONObject("envelope")
        assertEquals(
            setOf("sessionId", "clientOperationId", "expectedRuntimeFence", "payloadFingerprint"),
            keysOf(env1),
        )
        assertEquals("sess-1", env1.getString("sessionId"))
        assertEquals("op-a", env1.getString("clientOperationId"))
        assertEquals(3, env1.getInt("expectedRuntimeFence"))

        val expectedFp = sha256(
            """{"fields":{"body":{"blocks":[{"text":"hello world","type":"text"}],"kind":"message","role":"user"}},"method":"agentSession.send","sessionId":"sess-1"}""",
        )
        assertEquals(expectedFp, env1.getString("payloadFingerprint"))
        assertEquals(env1.getString("payloadFingerprint"), env2.getString("payloadFingerprint"))
    }

    @Test
    fun setOptionEnvelopeStructureAndDeterministicFingerprint() {
        val first = Mutations.setOption("sess-2", 9, "op-1", "effort", "high")
        val second = Mutations.setOption("sess-2", 9, "op-2", "effort", "high")

        assertEquals(setOf("envelope", "key", "value"), keysOf(first))
        assertEquals("effort", first.getString("key"))
        assertEquals("high", first.getString("value"))

        val env1 = first.getJSONObject("envelope")
        val env2 = second.getJSONObject("envelope")
        assertEquals(
            setOf("sessionId", "clientOperationId", "expectedRuntimeFence", "payloadFingerprint"),
            keysOf(env1),
        )
        assertEquals("sess-2", env1.getString("sessionId"))
        assertEquals("op-1", env1.getString("clientOperationId"))
        assertEquals(9, env1.getInt("expectedRuntimeFence"))

        val expectedFp = sha256(
            """{"fields":{"key":"effort","value":"high"},"method":"agentSession.setOption","sessionId":"sess-2"}""",
        )
        assertEquals(expectedFp, env1.getString("payloadFingerprint"))
        assertEquals(env1.getString("payloadFingerprint"), env2.getString("payloadFingerprint"))
    }

    @Test
    fun cancelEnvelopeStructureAndDeterministicFingerprint() {
        val first = Mutations.cancel("sess-3", 12, "op-x", "turn-42")
        val second = Mutations.cancel("sess-3", 12, "op-y", "turn-42")

        assertEquals(setOf("envelope", "turnId"), keysOf(first))
        assertEquals("turn-42", first.getString("turnId"))

        val env1 = first.getJSONObject("envelope")
        val env2 = second.getJSONObject("envelope")
        assertEquals(
            setOf("sessionId", "clientOperationId", "expectedRuntimeFence", "payloadFingerprint"),
            keysOf(env1),
        )
        assertEquals("sess-3", env1.getString("sessionId"))
        assertEquals("op-x", env1.getString("clientOperationId"))
        assertEquals(12, env1.getInt("expectedRuntimeFence"))

        val expectedFp = sha256(
            """{"fields":{"turnId":"turn-42"},"method":"agentSession.cancel","sessionId":"sess-3"}""",
        )
        assertEquals(expectedFp, env1.getString("payloadFingerprint"))
        assertEquals(env1.getString("payloadFingerprint"), env2.getString("payloadFingerprint"))
    }

    @Test
    fun answerApprovalEnvelopeStructureAndFingerprint() {
        val approval = Approval(
            itemId = "appr-1",
            revision = 4,
            title = "Run tests",
            detail = "Execute unit tests",
            allowId = "allow-once",
            denyId = "deny-once",
        )
        val first = Mutations.answerApproval("sess-a", 5, "op-1", approval, approval.allowId)
        val second = Mutations.answerApproval("sess-a", 5, "op-2", approval, approval.allowId)
        val denied = Mutations.answerApproval("sess-a", 5, "op-3", approval, approval.denyId)

        assertEquals(setOf("envelope", "itemId", "expectedRevision", "optionId"), keysOf(first))
        assertEquals("appr-1", first.getString("itemId"))
        assertEquals(4, first.getInt("expectedRevision"))
        assertEquals("allow-once", first.getString("optionId"))

        val env1 = first.getJSONObject("envelope")
        val env2 = second.getJSONObject("envelope")
        assertEquals(
            setOf("sessionId", "clientOperationId", "expectedRuntimeFence", "payloadFingerprint"),
            keysOf(env1),
        )
        assertEquals("sess-a", env1.getString("sessionId"))
        assertEquals("op-1", env1.getString("clientOperationId"))
        assertEquals(5, env1.getInt("expectedRuntimeFence"))

        val expectedFp = sha256(
            """{"fields":{"expectedRevision":4,"itemId":"appr-1","optionId":"allow-once"},"method":"agentSession.respondTo:approval","sessionId":"sess-a"}""",
        )
        assertEquals(expectedFp, env1.getString("payloadFingerprint"))
        assertEquals(env1.getString("payloadFingerprint"), env2.getString("payloadFingerprint"))
        assertNotEquals(
            env1.getString("payloadFingerprint"),
            denied.getJSONObject("envelope").getString("payloadFingerprint"),
        )
    }

    @Test
    fun answerQuestionSingleWithoutOtherMatchesSchemaAndFingerprint() {
        val optA = Ask.Option(label = "Option A", id = "opt-a")
        val optB = Ask.Option(label = "Option B", id = "opt-b")
        val question = Prompt.Question(
            itemId = "ask-1",
            revision = 2,
            asks = listOf(Ask(prompt = "Which one?", options = listOf(optA, optB), id = "q1")),
        )
        val first = Mutations.answerQuestion("sess-q", 8, "op-q1", question, mapOf(0 to Answer(picks = listOf(optB))))
        val second = Mutations.answerQuestion("sess-q", 8, "op-q2", question, mapOf(0 to Answer(picks = listOf(optB))))

        assertEquals(setOf("envelope", "itemId", "expectedRevision", "answers"), keysOf(first))
        assertEquals("ask-1", first.getString("itemId"))
        assertEquals(2, first.getInt("expectedRevision"))

        val answers = first.getJSONArray("answers")
        assertEquals(1, answers.length())
        val entry = answers.getJSONObject(0)
        assertEquals(setOf("questionId", "optionIds"), keysOf(entry))
        assertEquals("q1", entry.getString("questionId"))
        assertEquals(JSONArray(listOf("opt-b")).toString(), entry.getJSONArray("optionIds").toString())

        val env1 = first.getJSONObject("envelope")
        val env2 = second.getJSONObject("envelope")
        assertEquals(
            setOf("sessionId", "clientOperationId", "expectedRuntimeFence", "payloadFingerprint"),
            keysOf(env1),
        )
        assertEquals("sess-q", env1.getString("sessionId"))
        assertEquals("op-q1", env1.getString("clientOperationId"))
        assertEquals(8, env1.getInt("expectedRuntimeFence"))

        val expectedFp = sha256(
            """{"fields":{"answers":[{"optionIds":["opt-b"],"questionId":"q1"}],"expectedRevision":2,"itemId":"ask-1"},"method":"agentSession.respondTo:question","sessionId":"sess-q"}""",
        )
        assertEquals(expectedFp, env1.getString("payloadFingerprint"))
        assertEquals(env1.getString("payloadFingerprint"), env2.getString("payloadFingerprint"))
    }

    @Test
    fun answerQuestionMultiWithOptionalOtherMatchesSchemaAndFingerprint() {
        val opt1 = Ask.Option(label = "Red", id = "opt-1")
        val opt2 = Ask.Option(label = "Blue", id = "opt-2")
        val optX = Ask.Option(label = "Custom", id = "opt-x")
        val question = Prompt.Question(
            itemId = "ask-2",
            revision = 6,
            asks = listOf(
                Ask(prompt = "Colours?", options = listOf(opt1, opt2), multi = true, id = "q-colours"),
                Ask(prompt = "Reason?", options = listOf(optX), id = "q-reason"),
            ),
        )
        val request = Mutations.answerQuestion(
            "sess-q2",
            11,
            "op-multi",
            question,
            mapOf(
                0 to Answer(picks = listOf(opt1, opt2)),
                1 to Answer(picks = listOf(optX), words = "Matches theme"),
            ),
        )

        assertEquals(setOf("envelope", "itemId", "expectedRevision", "answers"), keysOf(request))
        val answers = request.getJSONArray("answers")
        assertEquals(2, answers.length())

        val firstAnswer = answers.getJSONObject(0)
        assertEquals(setOf("questionId", "optionIds"), keysOf(firstAnswer))
        assertEquals("q-colours", firstAnswer.getString("questionId"))
        assertEquals(JSONArray(listOf("opt-1", "opt-2")).toString(), firstAnswer.getJSONArray("optionIds").toString())

        val secondAnswer = answers.getJSONObject(1)
        assertEquals(setOf("questionId", "optionIds", "other"), keysOf(secondAnswer))
        assertEquals("q-reason", secondAnswer.getString("questionId"))
        assertEquals(JSONArray(listOf("opt-x")).toString(), secondAnswer.getJSONArray("optionIds").toString())
        assertEquals("Matches theme", secondAnswer.getString("other"))

        val expectedFp = sha256(
            """{"fields":{"answers":[{"optionIds":["opt-1","opt-2"],"questionId":"q-colours"},{"optionIds":["opt-x"],"other":"Matches theme","questionId":"q-reason"}],"expectedRevision":6,"itemId":"ask-2"},"method":"agentSession.respondTo:question","sessionId":"sess-q2"}""",
        )
        assertEquals(expectedFp, request.getJSONObject("envelope").getString("payloadFingerprint"))
    }

    @Test
    fun sendWithQueueIfActiveDeliveryIncludesFieldAndChangesFingerprint() {
        val plain = Mutations.send("sess-1", 4, "op-1", "follow up")
        val queued = Mutations.send("sess-1", 4, "op-1", "follow up", delivery = "queue-if-active")

        assertEquals(setOf("envelope", "body"), keysOf(plain))
        assertEquals(setOf("envelope", "body", "delivery"), keysOf(queued))
        assertEquals("queue-if-active", queued.getString("delivery"))

        val plainFp = plain.getJSONObject("envelope").getString("payloadFingerprint")
        val queuedFp = queued.getJSONObject("envelope").getString("payloadFingerprint")
        assertNotEquals(plainFp, queuedFp)
        assertEquals(
            sha256(
                """{"fields":{"body":{"blocks":[{"text":"follow up","type":"text"}],"kind":"message","role":"user"},"delivery":"queue-if-active"},"method":"agentSession.send","sessionId":"sess-1"}""",
            ),
            queuedFp,
        )
    }

    @Test
    fun queuedMessageMutationsMatchSchemaAndFingerprints() {
        val sendNow = Mutations.queuedMessageSend("sess-q", 5, "op-s", "msg-1")
        assertEquals(setOf("envelope", "messageId"), keysOf(sendNow))
        assertEquals("msg-1", sendNow.getString("messageId"))
        assertEquals(
            sha256("""{"fields":{"messageId":"msg-1"},"method":"agentSession.queuedMessageSend","sessionId":"sess-q"}"""),
            sendNow.getJSONObject("envelope").getString("payloadFingerprint"),
        )

        val delete = Mutations.queuedMessageDelete("sess-q", 5, "op-d", "msg-2")
        assertEquals(setOf("envelope", "messageId"), keysOf(delete))
        assertEquals("msg-2", delete.getString("messageId"))
        assertEquals(
            sha256("""{"fields":{"messageId":"msg-2"},"method":"agentSession.queuedMessageDelete","sessionId":"sess-q"}"""),
            delete.getJSONObject("envelope").getString("payloadFingerprint"),
        )

        val resume = Mutations.queuedMessagesResume("sess-q", 5, "op-r")
        assertEquals(setOf("envelope"), keysOf(resume))
        assertEquals(
            sha256("""{"fields":{},"method":"agentSession.queuedMessagesResume","sessionId":"sess-q"}"""),
            resume.getJSONObject("envelope").getString("payloadFingerprint"),
        )
    }

    @Test
    fun queuedMessageMoveMutationsMatchStrictUnionSchemaAndFingerprints() {
        val moveBefore = Mutations.queuedMessageMoveBefore("sess-q", 5, "op-mb1", "msg-3", "msg-1")
        assertEquals(setOf("envelope", "messageId", "beforeMessageId"), keysOf(moveBefore))
        assertEquals(false, moveBefore.has("afterMessageId"))
        assertEquals("msg-3", moveBefore.getString("messageId"))
        assertEquals("msg-1", moveBefore.getString("beforeMessageId"))
        val beforeEnv = moveBefore.getJSONObject("envelope")
        assertEquals(
            setOf("sessionId", "clientOperationId", "expectedRuntimeFence", "payloadFingerprint"),
            keysOf(beforeEnv),
        )
        assertEquals("sess-q", beforeEnv.getString("sessionId"))
        assertEquals("op-mb1", beforeEnv.getString("clientOperationId"))
        assertEquals(5L, beforeEnv.getLong("expectedRuntimeFence"))
        assertEquals(
            sha256(
                """{"fields":{"beforeMessageId":"msg-1","messageId":"msg-3"},"method":"agentSession.queuedMessageMove","sessionId":"sess-q"}""",
            ),
            beforeEnv.getString("payloadFingerprint"),
        )

        val moveEnd = Mutations.queuedMessageMoveBefore("sess-q", 5, "op-mb2", "msg-3", null)
        assertEquals(setOf("envelope", "messageId", "beforeMessageId"), keysOf(moveEnd))
        assertEquals(false, moveEnd.has("afterMessageId"))
        assertEquals("msg-3", moveEnd.getString("messageId"))
        assertEquals(true, moveEnd.isNull("beforeMessageId"))
        assertEquals(JSONObject.NULL, moveEnd.get("beforeMessageId"))
        val endEnv = moveEnd.getJSONObject("envelope")
        assertEquals(
            sha256(
                """{"fields":{"beforeMessageId":null,"messageId":"msg-3"},"method":"agentSession.queuedMessageMove","sessionId":"sess-q"}""",
            ),
            endEnv.getString("payloadFingerprint"),
        )

        val moveAfter = Mutations.queuedMessageMoveAfter("sess-q", 5, "op-ma1", "msg-3", "msg-4")
        assertEquals(setOf("envelope", "messageId", "afterMessageId"), keysOf(moveAfter))
        assertEquals(false, moveAfter.has("beforeMessageId"))
        assertEquals("msg-3", moveAfter.getString("messageId"))
        assertEquals("msg-4", moveAfter.getString("afterMessageId"))
        val afterEnv = moveAfter.getJSONObject("envelope")
        assertEquals(
            sha256(
                """{"fields":{"afterMessageId":"msg-4","messageId":"msg-3"},"method":"agentSession.queuedMessageMove","sessionId":"sess-q"}""",
            ),
            afterEnv.getString("payloadFingerprint"),
        )
    }

    @Test
    fun queuedMessagesSendAllMatchesSchemaAndFingerprintWithAndWithoutLiveTurnId() {
        val hex64 = Regex("^[0-9a-f]{64}$")

        val idle = Mutations.queuedMessagesSendAll(
            sessionId = "sess-b",
            operationId = "op-b1",
            expectedFence = 7L,
            revision = "rev-1",
            messageIds = listOf("m1", "m2"),
        )
        assertEquals(setOf("envelope", "batch"), keysOf(idle))
        val idleBatch = idle.getJSONObject("batch")
        assertEquals(setOf("revision", "messageIds"), keysOf(idleBatch))
        assertEquals("rev-1", idleBatch.getString("revision"))
        assertEquals(JSONArray(listOf("m1", "m2")).toString(), idleBatch.getJSONArray("messageIds").toString())
        val idleEnv = idle.getJSONObject("envelope")
        assertEquals(
            setOf("sessionId", "clientOperationId", "expectedRuntimeFence", "payloadFingerprint"),
            keysOf(idleEnv),
        )
        assertEquals("sess-b", idleEnv.getString("sessionId"))
        assertEquals("op-b1", idleEnv.getString("clientOperationId"))
        assertEquals(7L, idleEnv.getLong("expectedRuntimeFence"))
        val idleFp = idleEnv.getString("payloadFingerprint")
        assertEquals(true, hex64.matches(idleFp))
        assertEquals(
            sha256(
                """{"fields":{"batch":{"messageIds":["m1","m2"],"revision":"rev-1"}},"method":"agentSession.queuedMessagesSendAll","sessionId":"sess-b"}""",
            ),
            idleFp,
        )

        val live = Mutations.queuedMessagesSendAll(
            sessionId = "sess-b",
            operationId = "op-b2",
            expectedFence = null,
            revision = "rev-1",
            messageIds = listOf("m1", "m2"),
            liveTurnId = "turn-9",
        )
        assertEquals(setOf("envelope", "batch"), keysOf(live))
        val liveBatch = live.getJSONObject("batch")
        assertEquals(setOf("revision", "messageIds", "liveTurnId"), keysOf(liveBatch))
        assertEquals("turn-9", liveBatch.getString("liveTurnId"))
        val liveEnv = live.getJSONObject("envelope")
        assertEquals(
            setOf("sessionId", "clientOperationId", "expectedRuntimeFence", "payloadFingerprint"),
            keysOf(liveEnv),
        )
        assertEquals(true, liveEnv.isNull("expectedRuntimeFence"))
        val liveFp = liveEnv.getString("payloadFingerprint")
        assertEquals(true, hex64.matches(liveFp))
        assertNotEquals(idleFp, liveFp)
        assertEquals(
            sha256(
                """{"fields":{"batch":{"liveTurnId":"turn-9","messageIds":["m1","m2"],"revision":"rev-1"}},"method":"agentSession.queuedMessagesSendAll","sessionId":"sess-b"}""",
            ),
            liveFp,
        )
    }

    @Test
    fun answerQuestionTrimsWordsAndOmitsBlankOther() {
        val opt = Ask.Option(label = "Other", id = "opt-other")
        val question = Prompt.Question(
            itemId = "ask-blank",
            revision = 1,
            asks = listOf(Ask(prompt = "Why?", options = listOf(opt), id = "q1")),
        )
        val blank = Mutations.answerQuestion("sess-q", 2, "op-b", question, mapOf(0 to Answer(picks = listOf(opt), words = "   \t\n ")))
        val blankEntry = blank.getJSONArray("answers").getJSONObject(0)
        assertEquals(setOf("questionId", "optionIds"), keysOf(blankEntry))
        assertEquals(
            sha256("""{"fields":{"answers":[{"optionIds":["opt-other"],"questionId":"q1"}],"expectedRevision":1,"itemId":"ask-blank"},"method":"agentSession.respondTo:question","sessionId":"sess-q"}"""),
            blank.getJSONObject("envelope").getString("payloadFingerprint"),
        )

        val padded = Mutations.answerQuestion("sess-q", 2, "op-p", question, mapOf(0 to Answer(picks = listOf(opt), words = "  trimmed  ")))
        val paddedEntry = padded.getJSONArray("answers").getJSONObject(0)
        assertEquals("trimmed", paddedEntry.getString("other"))
        assertEquals(
            sha256("""{"fields":{"answers":[{"optionIds":["opt-other"],"other":"trimmed","questionId":"q1"}],"expectedRevision":1,"itemId":"ask-blank"},"method":"agentSession.respondTo:question","sessionId":"sess-q"}"""),
            padded.getJSONObject("envelope").getString("payloadFingerprint"),
        )
    }

    @Test
    fun threadGoalMutationsMatchSchemaAndOrcaFingerprints() {
        val sid = "orca-session-12345678"

        val setReq = Mutations.setThreadGoal(sid, 4, "op-set", "  Ship Round 69  ")
        assertEquals(setOf("envelope", "change"), keysOf(setReq))
        val setChange = setReq.getJSONObject("change")
        assertEquals(setOf("kind", "objective"), keysOf(setChange))
        assertEquals("set", setChange.getString("kind"))
        assertEquals("Ship Round 69", setChange.getString("objective"))
        val setEnv = setReq.getJSONObject("envelope")
        assertEquals(
            setOf("sessionId", "clientOperationId", "expectedRuntimeFence", "payloadFingerprint"),
            keysOf(setEnv),
        )
        assertEquals(sid, setEnv.getString("sessionId"))
        assertEquals("op-set", setEnv.getString("clientOperationId"))
        assertEquals(4, setEnv.getInt("expectedRuntimeFence"))
        assertEquals(
            "f6cf30073a06b25dcf858280bc26e000af95b7521a13c58f20d164fda2ca209b",
            setEnv.getString("payloadFingerprint"),
        )

        val pauseReq = Mutations.setThreadGoalStatus(sid, 4, "op-pause", "paused")
        assertEquals(setOf("envelope", "change"), keysOf(pauseReq))
        val pauseChange = pauseReq.getJSONObject("change")
        assertEquals(setOf("kind", "status"), keysOf(pauseChange))
        assertEquals("status", pauseChange.getString("kind"))
        assertEquals("paused", pauseChange.getString("status"))
        assertEquals(
            "2d0c680efdae5cb979ff2d19ea53c4c1d52d1c60e4ec88fa0d3828d3155fdb34",
            pauseReq.getJSONObject("envelope").getString("payloadFingerprint"),
        )

        val activeReq = Mutations.setThreadGoalStatus(sid, 4, "op-active", "active")
        assertEquals(
            "a09b84479828821be1e9b68420cbdd4d8eb406fb64616fb966d4d9944be4ff3f",
            activeReq.getJSONObject("envelope").getString("payloadFingerprint"),
        )

        val clearReq = Mutations.clearThreadGoal(sid, 4, "op-clear")
        assertEquals(setOf("envelope", "change"), keysOf(clearReq))
        val clearChange = clearReq.getJSONObject("change")
        assertEquals(setOf("kind"), keysOf(clearChange))
        assertEquals("clear", clearChange.getString("kind"))
        assertEquals(
            "5c43777438819680f244babb5dafe1fab54c57aedb35a219bebae0e20ee001cb",
            clearReq.getJSONObject("envelope").getString("payloadFingerprint"),
        )

        val directClear = Mutations.threadGoal(sid, 4, "op-direct", JSONObject().put("kind", "clear"))
        assertEquals(
            "5c43777438819680f244babb5dafe1fab54c57aedb35a219bebae0e20ee001cb",
            directClear.getJSONObject("envelope").getString("payloadFingerprint"),
        )
    }

    @Test
    fun setThreadGoalCapsAtMaxLengthWithoutSplittingSurrogates() {
        val over = "a".repeat(Mutations.MAX_GOAL_OBJECTIVE + 500)
        val overReq = Mutations.setThreadGoal("s1", 1, "op-over", over)
        assertEquals(Mutations.MAX_GOAL_OBJECTIVE, overReq.getJSONObject("change").getString("objective").length)

        val emoji = "\uD83D\uDE00"
        val splitBoundary = "a".repeat(Mutations.MAX_GOAL_OBJECTIVE - 1) + emoji
        val splitReq = Mutations.setThreadGoal("s1", 1, "op-split", splitBoundary)
        val splitOut = splitReq.getJSONObject("change").getString("objective")
        assertEquals(Mutations.MAX_GOAL_OBJECTIVE - 1, splitOut.length)
        assertEquals("a".repeat(Mutations.MAX_GOAL_OBJECTIVE - 1), splitOut)

        val exactBoundary = "a".repeat(Mutations.MAX_GOAL_OBJECTIVE - 2) + emoji
        val exactReq = Mutations.setThreadGoal("s1", 1, "op-exact", exactBoundary)
        assertEquals(exactBoundary, exactReq.getJSONObject("change").getString("objective"))
    }

    @Test
    fun threadGoalRejectsBlankObjectiveAndInvalidStatus() {
        try {
            Mutations.setThreadGoal("s1", 1, "op-blank", "   \n\t  ")
            fail("Expected IllegalArgumentException for blank objective")
        } catch (_: IllegalArgumentException) {
            // expected
        }
        for (bad in listOf("", "blocked", "usageLimited", "budgetLimited", "complete")) {
            try {
                Mutations.setThreadGoalStatus("s1", 1, "op-bad", bad)
                fail("Expected IllegalArgumentException for status=$bad")
            } catch (_: IllegalArgumentException) {
                // expected
            }
        }
    }

    @Test
    fun rewindOmitsRestoreFilesWhenNullAndMatchesSchemaAndFingerprint() {
        val first = Mutations.rewind("sess-r", 6, "op-r1", "item-1", "ep-1")
        val second = Mutations.rewind("sess-r", 6, "op-r2", "item-1", "ep-1")

        assertEquals(setOf("envelope", "itemId", "expectedEpoch"), keysOf(first))
        assertEquals("item-1", first.getString("itemId"))
        assertEquals("ep-1", first.getString("expectedEpoch"))

        val env1 = first.getJSONObject("envelope")
        val env2 = second.getJSONObject("envelope")
        assertEquals(
            setOf("sessionId", "clientOperationId", "expectedRuntimeFence", "payloadFingerprint"),
            keysOf(env1),
        )
        assertEquals("sess-r", env1.getString("sessionId"))
        assertEquals("op-r1", env1.getString("clientOperationId"))
        assertEquals(6, env1.getInt("expectedRuntimeFence"))

        val expectedFp = sha256(
            """{"fields":{"expectedEpoch":"ep-1","itemId":"item-1"},"method":"agentSession.rewind","sessionId":"sess-r"}""",
        )
        assertEquals(expectedFp, env1.getString("payloadFingerprint"))
        assertEquals(env1.getString("payloadFingerprint"), env2.getString("payloadFingerprint"))
    }

    @Test
    fun rewindIncludesRestoreFilesInPayloadAndFingerprint() {
        val omitted = Mutations.rewind("sess-r", 6, "op-r0", "item-1", "ep-1")
        val keepFiles = Mutations.rewind("sess-r", 6, "op-rf", "item-1", "ep-1", restoreFiles = false)
        val restore = Mutations.rewind("sess-r", 6, "op-rt", "item-1", "ep-1", restoreFiles = true)

        assertEquals(setOf("envelope", "itemId", "expectedEpoch", "restoreFiles"), keysOf(keepFiles))
        assertEquals(false, keepFiles.getBoolean("restoreFiles"))
        assertEquals(setOf("envelope", "itemId", "expectedEpoch", "restoreFiles"), keysOf(restore))
        assertEquals(true, restore.getBoolean("restoreFiles"))

        val omittedFp = omitted.getJSONObject("envelope").getString("payloadFingerprint")
        val keepFp = keepFiles.getJSONObject("envelope").getString("payloadFingerprint")
        val restoreFp = restore.getJSONObject("envelope").getString("payloadFingerprint")

        assertNotEquals(omittedFp, keepFp)
        assertNotEquals(omittedFp, restoreFp)
        assertNotEquals(keepFp, restoreFp)

        assertEquals(
            sha256(
                """{"fields":{"expectedEpoch":"ep-1","itemId":"item-1","restoreFiles":false},"method":"agentSession.rewind","sessionId":"sess-r"}""",
            ),
            keepFp,
        )
        assertEquals(
            sha256(
                """{"fields":{"expectedEpoch":"ep-1","itemId":"item-1","restoreFiles":true},"method":"agentSession.rewind","sessionId":"sess-r"}""",
            ),
            restoreFp,
        )
    }
}
