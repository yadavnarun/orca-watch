package dev.orcawatch.orca

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class Round91CurrentRequestsTest {
    private data class ReadCall(
        val params: JSONObject,
        val onError: (RpcError) -> Unit,
        val onResult: (JSONObject) -> Unit,
        var cancelled: Boolean = false,
    )

    private data class RetryCall(
        val delayMs: Long,
        val work: () -> Unit,
        var cancelled: Boolean = false,
    )

    private class Harness {
        val reads = mutableListOf<ReadCall>()
        val retries = mutableListOf<RetryCall>()
        var changes = 0

        val reader = CurrentRequestsReader(
            read = { params, onError, onResult ->
                val call = ReadCall(params, onError, onResult)
                reads.add(call)
                val cancel: () -> Unit = { call.cancelled = true }
                cancel
            },
            scheduleRetry = { delayMs, work ->
                val call = RetryCall(delayMs, work)
                retries.add(call)
                val cancel: () -> Unit = { call.cancelled = true }
                cancel
            },
            onChanged = { changes += 1 },
        )
    }

    private fun marker(
        sessionId: String = SID,
        epoch: String = EPOCH,
        publisher: String = PUB_1,
        revision: Long = 1L,
        owner: String = "$publisher:view-1",
        version: String = uuidFor(revision.toInt()),
        contract: String = CURRENT_REQUESTS_CAPABILITY,
    ) = CurrentRequestsMarker(
        contract = contract,
        sessionId = sessionId,
        epoch = epoch,
        publisher = publisher,
        revision = revision,
        owner = owner,
        version = version,
    )

    private fun markerJson(
        m: CurrentRequestsMarker = marker(),
    ): JSONObject = JSONObject()
        .put("contract", m.contract)
        .put("sessionId", m.sessionId)
        .put("epoch", m.epoch)
        .put("publisher", m.publisher)
        .put("revision", m.revision)
        .put("owner", m.owner)
        .put("version", m.version)

    private fun pieceJson(
        m: CurrentRequestsMarker,
        json: String,
        nextCursor: Int? = null,
        restart: Boolean = false,
    ): JSONObject = JSONObject()
        .put("marker", markerJson(m))
        .put("json", json)
        .put("nextCursor", nextCursor ?: JSONObject.NULL)
        .apply { if (restart) put("restart", true) }

    private fun approvalItem(
        id: String = "approval-1",
        description: String = "git status",
        resolutionState: String = "pending",
    ): JSONObject = JSONObject()
        .put("itemId", id)
        .put("sequence", 2)
        .put("revision", 1)
        .put("observedAt", 1000L)
        .put(
            "body",
            JSONObject()
                .put("kind", "approval")
                .put("title", "Run command")
                .put("description", description)
                .put("resolution", JSONObject().put("state", resolutionState)),
        )

    private fun questionItem(
        id: String = "question-1",
        resolutionState: String = "pending",
    ): JSONObject = JSONObject()
        .put("itemId", id)
        .put("sequence", 3)
        .put("revision", 1)
        .put("observedAt", 1001L)
        .put(
            "body",
            JSONObject()
                .put("kind", "question")
                .put("question", "Continue?")
                .put("resolution", JSONObject().put("state", resolutionState)),
        )

    @Test
    fun singleChunkValidApprovalAndQuestionBecomeAuthoritative() {
        val h = Harness()
        val m = marker()
        val payload = JSONArray().put(approvalItem()).put(questionItem()).toString()

        h.reader.onOpeningFrame(SID, EPOCH, m, sameJournal = false, retainable = false)
        assertTrue(h.reader.state.awaitingAuthority)
        assertFalse(h.reader.state.retained)
        assertEquals(emptyList<JSONObject>(), h.reader.state.items)
        assertEquals(1, h.reads.size)
        assertEquals(SID, h.reads[0].params.getString("sessionId"))
        assertEquals(m.version, h.reads[0].params.getString("version"))
        assertFalse(h.reads[0].params.has("cursor"))

        h.reads[0].onResult(pieceJson(m, payload, nextCursor = null))

        assertFalse(h.reader.state.awaitingAuthority)
        assertFalse(h.reader.state.retained)
        assertEquals(m, h.reader.state.authority)
        assertEquals(m, h.reader.state.marker)
        assertEquals(2, h.reader.state.items?.size)
        assertEquals("approval-1", h.reader.state.items?.get(0)?.getString("itemId"))
        assertEquals("question-1", h.reader.state.items?.get(1)?.getString("itemId"))
        assertEquals(0, h.retries.size)
        assertEquals(2, h.changes)
    }

    @Test
    fun multiChunkReassemblesSurrogatePairSplitAcross24576Boundary() {
        val h = Harness()
        val m = marker()
        val rocket = "\uD83D\uDE80"
        val basePayload = JSONArray().put(approvalItem(description = rocket)).toString()
        val rocketIndex = basePayload.indexOf(rocket)
        assertTrue(rocketIndex >= 0)
        val padLength = CHUNK_SIZE - 1 - rocketIndex
        val fullDescription = "a".repeat(padLength) + rocket + " after"
        val fullPayload = JSONArray().put(approvalItem(description = fullDescription)).toString()
        assertTrue(fullPayload.length > CHUNK_SIZE)
        assertEquals('\uD83D', fullPayload[CHUNK_SIZE - 1])
        assertEquals('\uDE80', fullPayload[CHUNK_SIZE])

        val chunk1 = fullPayload.substring(0, CHUNK_SIZE)
        val chunk2 = fullPayload.substring(CHUNK_SIZE)

        h.reader.onOpeningFrame(SID, EPOCH, m, sameJournal = false, retainable = false)
        assertEquals(1, h.reads.size)
        assertFalse(h.reads[0].params.has("cursor"))

        h.reads[0].onResult(pieceJson(m, chunk1, nextCursor = CHUNK_SIZE))
        assertTrue(h.reader.state.awaitingAuthority)
        assertEquals(2, h.reads.size)
        assertEquals(CHUNK_SIZE, h.reads[1].params.getInt("cursor"))

        h.reads[1].onResult(pieceJson(m, chunk2, nextCursor = null))
        assertEquals(m, h.reader.state.authority)
        assertEquals(1, h.reader.state.items?.size)
        val parsedDesc = h.reader.state.items!![0].getJSONObject("body").getString("description")
        assertEquals(fullDescription, parsedDesc)
        assertTrue(parsedDesc.contains(rocket))
    }

    @Test
    fun restartReplacesVersionAndRespectsMaxRestartsCap() {
        val h = Harness()
        val m1 = marker(revision = 1L, version = uuidFor(1))
        val m2 = marker(revision = 2L, version = uuidFor(2))
        val m2OtherOwner = marker(revision = 3L, owner = "$PUB_1:view-2", version = uuidFor(22))

        // First test: restart with different owner clears prior items and succeeds at cursor 0.
        h.reader.onOpeningFrame(SID, EPOCH, m1, sameJournal = false, retainable = false)
        h.reads[0].onResult(pieceJson(m1, JSONArray().put(approvalItem("old")).toString()))
        h.reader.onBatch(SID, EPOCH, m2, epochChanged = false, fenceChanged = false)
        assertEquals(1, h.reader.state.items?.size)

        h.reads[1].onResult(pieceJson(m2OtherOwner, "", nextCursor = 0, restart = true))
        assertEquals(m2OtherOwner, h.reader.state.marker)
        assertNull(h.reader.state.authority)
        assertEquals(emptyList<JSONObject>(), h.reader.state.items)
        assertEquals(m2OtherOwner.version, h.reads[2].params.getString("version"))
        assertFalse(h.reads[2].params.has("cursor"))

        h.reads[2].onResult(pieceJson(m2OtherOwner, JSONArray().put(questionItem("new")).toString()))
        assertEquals(m2OtherOwner, h.reader.state.authority)
        assertEquals("new", h.reader.state.items?.single()?.getString("itemId"))

        // Second test: restart loop capped at CURRENT_REQUESTS_MAX_RESTARTS (8).
        val h2 = Harness()
        val start = marker(revision = 1L, version = uuidFor(100))
        h2.reader.onOpeningFrame(SID, EPOCH, start, sameJournal = true, retainable = true)
        assertTrue(h2.reader.state.retained)

        for (step in 1..CURRENT_REQUESTS_MAX_RESTARTS) {
            val next = marker(revision = 1L + step, version = uuidFor(100 + step))
            h2.reads.last().onResult(pieceJson(next, "", nextCursor = 0, restart = true))
            assertEquals(next, h2.reader.state.marker)
            assertEquals(step + 1, h2.reads.size)
        }
        val overflow = marker(revision = 1L + CURRENT_REQUESTS_MAX_RESTARTS + 1, version = uuidFor(200))
        h2.reads.last().onResult(pieceJson(overflow, "", nextCursor = 0, restart = true))
        assertEquals(CURRENT_REQUESTS_MAX_RESTARTS + 1, h2.reads.size)
        assertTrue(h2.reader.state.failed)
        assertFalse(h2.reader.state.awaitingAuthority)
        assertFalse(h2.reader.state.retained)
        assertNull(h2.reader.state.authority)
        assertEquals(emptyList<JSONObject>(), h2.reader.state.items)
        assertEquals(0, h2.retries.size)
    }

    @Test
    fun restartPreservesAuthorityOnlyForSameOwner() {
        val h = Harness()
        val m1 = marker(revision = 1L, version = uuidFor(1))
        val m2 = marker(revision = 2L, version = uuidFor(2))
        val m3SameOwner = marker(revision = 3L, owner = m1.owner, version = uuidFor(3))
        val m4OtherOwner = marker(revision = 4L, owner = "$PUB_1:view-2", version = uuidFor(4))

        h.reader.onOpeningFrame(SID, EPOCH, m1, sameJournal = false, retainable = false)
        h.reads[0].onResult(pieceJson(m1, JSONArray().put(approvalItem("old")).toString()))
        assertEquals(m1, h.reader.state.authority)
        assertFalse(h.reader.state.awaitingAuthority)

        h.reader.onBatch(SID, EPOCH, m2, epochChanged = false, fenceChanged = false)
        assertEquals(m1, h.reader.state.authority)
        assertFalse(h.reader.state.awaitingAuthority)

        h.reads[1].onResult(pieceJson(m3SameOwner, "", nextCursor = 0, restart = true))
        assertEquals(m3SameOwner, h.reader.state.marker)
        assertEquals(m1, h.reader.state.authority)
        assertFalse(h.reader.state.awaitingAuthority)
        assertFalse(h.reader.state.failed)
        assertEquals("old", h.reader.state.items?.single()?.getString("itemId"))
        assertEquals(m3SameOwner.version, h.reads[2].params.getString("version"))
        assertFalse(h.reads[2].params.has("cursor"))

        h.reads[2].onResult(pieceJson(m4OtherOwner, "", nextCursor = 0, restart = true))
        assertEquals(m4OtherOwner, h.reader.state.marker)
        assertNull(h.reader.state.authority)
        assertTrue(h.reader.state.awaitingAuthority)
        assertFalse(h.reader.state.failed)
        assertEquals(emptyList<JSONObject>(), h.reader.state.items)
        assertEquals(m4OtherOwner.version, h.reads[3].params.getString("version"))
        assertFalse(h.reads[3].params.has("cursor"))

        h.reads[3].onResult(pieceJson(m4OtherOwner, JSONArray().put(questionItem("new")).toString()))
        assertEquals(m4OtherOwner, h.reader.state.authority)
        assertFalse(h.reader.state.awaitingAuthority)
        assertFalse(h.reader.state.failed)
        assertEquals("new", h.reader.state.items?.single()?.getString("itemId"))
    }

    @Test
    fun duplicateAndRegressiveMarkersAreIgnored() {
        val h = Harness()
        val m2 = marker(revision = 2L, version = uuidFor(2))
        val m2Dup = marker(revision = 3L, version = uuidFor(2))
        val m1Regressive = marker(revision = 1L, version = uuidFor(1))
        val m2EqualRev = marker(revision = 2L, version = uuidFor(22))
        val mOtherPub = marker(publisher = PUB_2, revision = 1L, version = uuidFor(30))

        h.reader.onOpeningFrame(SID, EPOCH, m2, sameJournal = false, retainable = false)
        assertEquals(1, h.reads.size)

        h.reader.onBatch(SID, EPOCH, m2Dup, epochChanged = false, fenceChanged = false)
        h.reader.onBatch(SID, EPOCH, m1Regressive, epochChanged = false, fenceChanged = false)
        h.reader.onBatch(SID, EPOCH, m2EqualRev, epochChanged = false, fenceChanged = false)
        assertEquals(1, h.reads.size)
        assertFalse(h.reads[0].cancelled)

        // Different publisher with lower revision is accepted.
        h.reader.onBatch(SID, EPOCH, mOtherPub, epochChanged = false, fenceChanged = false)
        assertTrue(h.reads[0].cancelled)
        assertEquals(2, h.reads.size)
        assertEquals(mOtherPub.version, h.reads[1].params.getString("version"))
    }

    @Test
    fun qualifyRequestMarkerChecksSessionEpochAndContract() {
        val valid = marker()
        val cursorFrame = JSONObject()
            .put("sessionId", SID)
            .put("cursor", JSONObject().put("epoch", EPOCH))
            .put("currentRequests", markerJson(valid))
        assertEquals(valid, qualifyRequestMarker(cursorFrame, SID))

        val pageFrame = JSONObject()
            .put("sessionId", SID)
            .put("page", JSONObject().put("epoch", EPOCH))
            .put("currentRequests", markerJson(valid))
        assertEquals(valid, qualifyRequestMarker(pageFrame, SID))

        val batchFrame = JSONObject()
            .put("type", "batch")
            .put("sessionId", SID)
            .put("batch", JSONObject().put("cursor", JSONObject().put("epoch", EPOCH)))
            .put("currentRequests", markerJson(valid))
        assertEquals(valid, qualifyRequestMarker(batchFrame, SID))

        assertNull(qualifyRequestMarker(cursorFrame, "other-session"))
        assertNull(qualifyRequestMarker(JSONObject().put("currentRequests", markerJson(valid)), SID))
        assertNull(
            qualifyRequestMarker(
                JSONObject()
                    .put("cursor", JSONObject().put("epoch", JSONObject.NULL))
                    .put("currentRequests", markerJson(valid.copy(epoch = "null"))),
                SID,
            ),
        )
        assertNull(
            qualifyRequestMarker(
                JSONObject()
                    .put("cursor", JSONObject().put("epoch", "other-epoch"))
                    .put("currentRequests", markerJson(valid)),
                SID,
            ),
        )
        assertNull(
            qualifyRequestMarker(
                JSONObject()
                    .put("cursor", JSONObject().put("epoch", EPOCH))
                    .put("currentRequests", markerJson(valid.copy(contract = "future.v2"))),
                SID,
            ),
        )
        assertNull(
            qualifyRequestMarker(
                JSONObject()
                    .put("cursor", JSONObject().put("epoch", EPOCH))
                    .put("currentRequests", markerJson(valid.copy(sessionId = "other-session"))),
                SID,
            ),
        )
    }

    @Test
    fun openingFrameRetentionAndEmptyAuthoritativeResponse() {
        val h = Harness()
        val m = marker()

        h.reader.onOpeningFrame(SID, EPOCH, m, sameJournal = true, retainable = true)
        assertTrue(h.reader.state.awaitingAuthority)
        assertTrue(h.reader.state.retained)
        assertNull(h.reader.state.items)

        // Error clears retained state to emptyList().
        h.reads[0].onError(RpcError.transport("offline"))
        assertTrue(h.reader.state.awaitingAuthority)
        assertFalse(h.reader.state.retained)
        assertEquals(emptyList<JSONObject>(), h.reader.state.items)
        assertEquals(1, h.retries.size)

        // Non-retainable opening frame starts directly with emptyList().
        h.reader.onOpeningFrame(SID, EPOCH, m, sameJournal = true, retainable = false)
        assertFalse(h.reader.state.retained)
        assertEquals(emptyList<JSONObject>(), h.reader.state.items)

        // Retained frame cleared authoritatively by empty "[]".
        h.reader.onOpeningFrame(SID, EPOCH, m, sameJournal = true, retainable = true)
        assertTrue(h.reader.state.retained)
        h.reads.last().onResult(pieceJson(m, "[]", nextCursor = null))
        assertFalse(h.reader.state.awaitingAuthority)
        assertFalse(h.reader.state.retained)
        assertEquals(m, h.reader.state.authority)
        assertEquals(emptyList<JSONObject>(), h.reader.state.items)
    }

    @Test
    fun permanentRefusalsScheduleZeroRetries() {
        val refusals = listOf(
            RpcError(code = "method_not_found", message = "missing", refusalCode = null, refusalReason = null),
            RpcError(code = "method_not_supported", message = "unsupported", refusalCode = null, refusalReason = null),
            RpcError(code = "invalid_argument", message = "bad params", refusalCode = null, refusalReason = null),
            RpcError(
                code = "conflict",
                message = "corrupt",
                refusalCode = "agent_session_journal_unreadable",
                refusalReason = "journalCorrupt",
            ),
            RpcError(
                code = "conflict",
                message = "newer",
                refusalCode = "agent_session_journal_unreadable",
                refusalReason = "journalWrittenByNewerOrca",
            ),
            RpcError(
                code = "conflict",
                message = "capability",
                refusalCode = "structured_agent_session_unsupported",
                refusalReason = "clientCapabilityMissing",
            ),
        )
        for (error in refusals) {
            assertTrue("Expected permanent refusal for $error", isPermanentCurrentRequestsRefusal(error))
            val h = Harness()
            val m = marker()
            h.reader.onOpeningFrame(SID, EPOCH, m, sameJournal = true, retainable = true)
            h.reads[0].onError(error)
            assertTrue("Expected failed for $error", h.reader.state.failed)
            assertFalse("Expected !awaitingAuthority for $error", h.reader.state.awaitingAuthority)
            assertFalse("Expected !retained for $error", h.reader.state.retained)
            assertNull("Expected null authority for $error", h.reader.state.authority)
            assertEquals(emptyList<JSONObject>(), h.reader.state.items)
            assertEquals(0, h.retries.size)
            h.reader.retryNow()
            assertEquals(1, h.reads.size)
        }
        assertFalse(
            isPermanentCurrentRequestsRefusal(
                RpcError(
                    code = "conflict",
                    message = "other reason",
                    refusalCode = "agent_session_journal_unreadable",
                    refusalReason = "ioTimeout",
                ),
            ),
        )
    }

    @Test
    fun permanentRefusalClearsPriorAuthorityAndNewMarkerResetsFailed() {
        val h = Harness()
        val m1 = marker(revision = 1L, version = uuidFor(1))
        val m2 = marker(revision = 2L, version = uuidFor(2))
        val m3 = marker(revision = 3L, version = uuidFor(3))

        h.reader.onOpeningFrame(SID, EPOCH, m1, sameJournal = false, retainable = false)
        h.reads[0].onResult(pieceJson(m1, JSONArray().put(approvalItem("old")).toString()))
        assertEquals(m1, h.reader.state.authority)
        assertFalse(h.reader.state.failed)

        h.reader.onBatch(SID, EPOCH, m2, epochChanged = false, fenceChanged = false)
        h.reads[1].onError(
            RpcError(
                code = "conflict",
                message = "corrupt",
                refusalCode = "agent_session_journal_unreadable",
                refusalReason = "journalCorrupt",
            ),
        )
        assertTrue(h.reader.state.failed)
        assertFalse(h.reader.state.awaitingAuthority)
        assertFalse(h.reader.state.retained)
        assertNull(h.reader.state.authority)
        assertEquals(emptyList<JSONObject>(), h.reader.state.items)
        assertEquals(0, h.retries.size)

        h.reader.onBatch(SID, EPOCH, m3, epochChanged = false, fenceChanged = false)
        assertFalse(h.reader.state.failed)
        assertTrue(h.reader.state.awaitingAuthority)
        assertEquals(emptyList<JSONObject>(), h.reader.state.items)

        h.reads[2].onResult(pieceJson(m3, JSONArray().put(questionItem("recovered")).toString()))
        assertFalse(h.reader.state.failed)
        assertFalse(h.reader.state.awaitingAuthority)
        assertEquals(m3, h.reader.state.authority)
        assertEquals("recovered", h.reader.state.items?.single()?.getString("itemId"))
    }

    @Test
    fun transientFailuresBackoffExponentiallyAndResetAfterSuccess() {
        val h = Harness()
        val m1 = marker(revision = 1L, version = uuidFor(1))
        val m2 = marker(revision = 2L, version = uuidFor(2))
        val expectedDelays = listOf(750L, 1_500L, 3_000L, 6_000L, 12_000L, 24_000L, 30_000L, 30_000L)

        h.reader.onOpeningFrame(SID, EPOCH, m1, sameJournal = false, retainable = false)
        for ((index, expectedDelay) in expectedDelays.withIndex()) {
            h.reads.last().onError(RpcError.transport("transient-$index"))
            assertEquals(expectedDelay, h.retries.last().delayMs)
            h.retries.last().work()
        }

        // Recovery resets backoff counter to 750ms.
        h.reads.last().onResult(pieceJson(m1, JSONArray().put(approvalItem()).toString()))
        assertEquals(m1, h.reader.state.authority)

        h.reader.onBatch(SID, EPOCH, m2, epochChanged = false, fenceChanged = false)
        h.reads.last().onError(RpcError.transport("transient-again"))
        assertEquals(CURRENT_REQUESTS_FIRST_RETRY_MS, h.retries.last().delayMs)

        // retryNow runs immediately and cancels waiting retry timer.
        h.reader.retryNow()
        assertTrue(h.retries.last().cancelled)
        assertEquals(expectedDelays.size + 3, h.reads.size)
    }

    @Test
    fun contractViolationsFailWithoutRetry() {
        val m = marker()
        val cases = listOf(
            "malformed json" to listOf(pieceJson(m, "[{broken")),
            "non-array json" to listOf(pieceJson(m, "{}")),
            "non-pending item" to listOf(pieceJson(m, JSONArray().put(approvalItem(resolutionState = "resolved")).toString())),
            "invalid body kind" to listOf(
                pieceJson(
                    m,
                    JSONArray().put(
                        JSONObject().put(
                            "body",
                            JSONObject().put("kind", "tool").put("resolution", JSONObject().put("state", "pending")),
                        ),
                    ).toString(),
                ),
            ),
            "non-increasing nextCursor" to listOf(pieceJson(m, "[", nextCursor = 0)),
            "decreasing nextCursor" to listOf(
                pieceJson(m, "[{", nextCursor = 2),
                pieceJson(m, "}", nextCursor = 1),
            ),
            "empty non-restart chunk" to listOf(pieceJson(m, "", nextCursor = 1)),
            "mismatched non-restart marker" to listOf(
                pieceJson(m.copy(owner = "$PUB_1:other"), JSONArray().put(approvalItem()).toString()),
            ),
            "non-integer nextCursor" to listOf(
                JSONObject()
                    .put("marker", markerJson(m))
                    .put("json", "[")
                    .put("nextCursor", "abc"),
            ),
        )
        for ((name, pieces) in cases) {
            val h = Harness()
            h.reader.onOpeningFrame(SID, EPOCH, m, sameJournal = true, retainable = true)
            for (piece in pieces) {
                h.reads.last().onResult(piece)
            }
            assertNull("Expected no authority for $name", h.reader.state.authority)
            assertTrue("Expected failed for $name", h.reader.state.failed)
            assertFalse("Expected !awaitingAuthority for $name", h.reader.state.awaitingAuthority)
            assertFalse("Expected !retained for $name", h.reader.state.retained)
            assertEquals("Expected cleared retained items for $name", emptyList<JSONObject>(), h.reader.state.items)
            assertEquals("Expected zero retries for $name", 0, h.retries.size)
        }
    }

    @Test
    fun invalidateAndResetCancelHandlesAndIgnoreLateCallbacks() {
        val h = Harness()
        val m = marker()
        h.reader.onOpeningFrame(SID, EPOCH, m, sameJournal = true, retainable = true)
        val firstRead = h.reads[0]
        firstRead.onError(RpcError.transport("flaky"))
        val firstRetry = h.retries[0]

        h.reader.invalidate()
        assertTrue(firstRetry.cancelled)
        assertEquals(m, h.reader.state.marker) // invalidate preserves state

        firstRetry.work()
        assertEquals(1, h.reads.size)

        h.reader.onOpeningFrame(SID, EPOCH, m, sameJournal = false, retainable = false)
        val secondRead = h.reads[1]
        h.reader.reset()
        assertTrue(secondRead.cancelled)
        assertNull(h.reader.state.marker)
        assertNull(h.reader.state.authority)
        assertNull(h.reader.state.items)
        assertFalse(h.reader.state.failed)

        secondRead.onResult(pieceJson(m, JSONArray().put(approvalItem()).toString()))
        assertNull(h.reader.state.authority)
        assertNull(h.reader.state.items)
        assertEquals(1, h.retries.size)
    }

    @Test
    fun markerAndPieceParseRejectInvalidFields() {
        val validMarker = markerJson()
        assertNotNull(CurrentRequestsMarker.parse(validMarker))
        assertNull(CurrentRequestsMarker.parse(null))
        assertNull(CurrentRequestsMarker.parse(JSONObject(validMarker.toString()).put("revision", -1)))
        assertNull(CurrentRequestsMarker.parse(JSONObject(validMarker.toString()).put("revision", 1.5)))
        assertNull(CurrentRequestsMarker.parse(JSONObject(validMarker.toString()).put("version", "   ")))
        assertNull(CurrentRequestsMarker.parse(JSONObject(validMarker.toString()).put("owner", JSONObject.NULL)))

        val restartPiece = CurrentRequestsPiece.parse(pieceJson(marker(), "", nextCursor = 0, restart = true))
        assertNotNull(restartPiece)
        assertEquals("", restartPiece?.json)
        assertEquals(0, restartPiece?.nextCursor)
        assertTrue(restartPiece!!.restart)

        val stringRestart = CurrentRequestsPiece.parse(
            pieceJson(marker(), "[]", nextCursor = null).put("restart", "true"),
        )
        assertNotNull(stringRestart)
        assertFalse(stringRestart!!.restart)
    }

    private companion object {
        const val SID = "sess-1"
        const val EPOCH = "epoch-1"
        const val PUB_1 = "pub-1"
        const val PUB_2 = "pub-2"
        const val CHUNK_SIZE = 24 * 1024

        fun uuidFor(n: Int): String = "00000000-0000-4000-8000-${n.toString().padStart(12, '0')}"
    }
}
