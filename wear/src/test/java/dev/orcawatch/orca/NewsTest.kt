package dev.orcawatch.orca

import java.lang.reflect.Proxy
import okhttp3.WebSocket
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class NewsTest {
    @Test
    fun concernsItemsIgnoresNonBotsChanged() {
        val filter = NewsFilter()
        assertFalse(filter.concernsItems(JSONObject().put("type", "ready")))
        assertFalse(filter.concernsItems(JSONObject().put("type", "notification").put("agentState", "blocked")))
        assertFalse(filter.concernsItems(JSONObject()))
    }

    @Test
    fun concernsItemsSkipsWhenKindsDoesNotContainItems() {
        val filter = NewsFilter()
        assertFalse(
            filter.concernsItems(
                JSONObject()
                    .put("type", "botsChanged")
                    .put("kinds", JSONArray().put("chats").put("profile")),
            ),
        )
        assertTrue(
            filter.concernsItems(
                JSONObject()
                    .put("type", "botsChanged")
                    .put("kinds", JSONArray()),
            ),
        )
    }

    @Test
    fun concernsItemsHandlesNullAndNonStringKindsWithoutThrowing() {
        val filter = NewsFilter()
        val withoutItems = JSONObject()
            .put("type", "botsChanged")
            .put("kinds", JSONArray().put(JSONObject.NULL).put(42).put(true).put(JSONObject()))
        assertFalse(filter.concernsItems(withoutItems))

        val withItems = JSONObject()
            .put("type", "botsChanged")
            .put("kinds", JSONArray().put(JSONObject.NULL).put(42).put("items"))
        assertTrue(filter.concernsItems(withItems))
    }

    @Test
    fun concernsItemsDeduplicatesIdenticalCountsAndRetriggersOnChange() {
        val filter = NewsFilter()
        val first = JSONObject()
            .put("type", "botsChanged")
            .put("kinds", JSONArray().put("items"))
            .put(
                "needsYou",
                JSONObject()
                    .put("counts", JSONObject().put("a", 1).put("b", 2))
                    .put("othersLast", "ev-1"),
            )
        assertTrue(filter.concernsItems(first))

        val sameReordered = JSONObject()
            .put("type", "botsChanged")
            .put("kinds", JSONArray().put("items"))
            .put(
                "needsYou",
                JSONObject()
                    .put("counts", JSONObject().put("b", 2).put("a", 1))
                    .put("othersLast", "ev-1"),
            )
        assertFalse(filter.concernsItems(sameReordered))

        val changedCounts = JSONObject()
            .put("type", "botsChanged")
            .put("kinds", JSONArray().put("items"))
            .put(
                "needsYou",
                JSONObject()
                    .put("counts", JSONObject().put("a", 2).put("b", 2))
                    .put("othersLast", "ev-1"),
            )
        assertTrue(filter.concernsItems(changedCounts))
        assertFalse(filter.concernsItems(changedCounts))

        val changedOthersLast = JSONObject()
            .put("type", "botsChanged")
            .put("kinds", JSONArray().put("items"))
            .put(
                "needsYou",
                JSONObject()
                    .put("counts", JSONObject().put("a", 2).put("b", 2))
                    .put("othersLast", "ev-2"),
            )
        assertTrue(filter.concernsItems(changedOthersLast))
        assertFalse(filter.concernsItems(changedOthersLast))
    }

    @Test
    fun concernsItemsReturnsTrueWhenNeedsYouIsOmitted() {
        val filter = NewsFilter()
        val event = JSONObject().put("type", "botsChanged")
        assertTrue(filter.concernsItems(event))
        assertTrue(filter.concernsItems(event))
    }

    @Test
    fun concernsItemsMatchesAlertKindsAndDropsNoisyKinds() {
        val filter = NewsFilter()
        assertTrue(
            filter.concernsItems(
                JSONObject()
                    .put("type", "botsChanged")
                    .put("kinds", JSONArray().put("chats").put("bot")),
            ),
        )
        assertTrue(
            filter.concernsItems(
                JSONObject()
                    .put("type", "botsChanged")
                    .put("kinds", JSONArray().put("access")),
            ),
        )
        assertFalse(
            filter.concernsItems(
                JSONObject()
                    .put("type", "botsChanged")
                    .put("kinds", JSONArray().put("chats")),
            ),
        )
        assertFalse(
            filter.concernsItems(
                JSONObject()
                    .put("type", "botsChanged")
                    .put("kinds", JSONArray().put("status")),
            ),
        )
        assertFalse(
            filter.concernsItems(
                JSONObject()
                    .put("type", "botsChanged")
                    .put("kinds", JSONArray().put("workers")),
            ),
        )
    }

    @Test
    fun concernsItemsNeverSuppressesCoalescedAlertKindsWithUnchangedNeedsYou() {
        val filter = NewsFilter()
        val needs = JSONObject()
            .put("counts", JSONObject().put("a", 1))
            .put("othersLast", "ev-1")
        assertTrue(
            filter.concernsItems(
                JSONObject()
                    .put("type", "botsChanged")
                    .put("kinds", JSONArray().put("items"))
                    .put("needsYou", needs),
            ),
        )
        assertTrue(
            filter.concernsItems(
                JSONObject()
                    .put("type", "botsChanged")
                    .put("kinds", JSONArray().put("items").put("bot"))
                    .put("needsYou", needs),
            ),
        )
        assertTrue(
            filter.concernsItems(
                JSONObject()
                    .put("type", "botsChanged")
                    .put("kinds", JSONArray().put("items").put("access"))
                    .put("needsYou", needs),
            ),
        )
        assertFalse(
            filter.concernsItems(
                JSONObject()
                    .put("type", "botsChanged")
                    .put("kinds", JSONArray().put("items"))
                    .put("needsYou", needs),
            ),
        )
    }

    @Test
    fun concernsChatsFiltersByTypeAndAgentState() {
        val filter = NewsFilter()
        assertTrue(filter.concernsChats(JSONObject().put("type", "notification").put("agentState", "blocked")))
        assertTrue(filter.concernsChats(JSONObject().put("type", "notification").put("agentState", "waiting")))
        assertFalse(filter.concernsChats(JSONObject().put("type", "notification").put("agentState", "working")))
        assertFalse(filter.concernsChats(JSONObject().put("type", "notification").put("agentState", "done")))
        assertTrue(filter.concernsChats(JSONObject().put("type", "dismiss")))
        assertFalse(filter.concernsChats(JSONObject().put("type", "ready")))
    }

    @Test
    fun recordCursorTracksHighestSeqIgnoresNegativesAndResetsOnEpochChange() {
        val filter = NewsFilter()
        assertNull(filter.lastEpoch)
        assertNull(filter.lastSeenSeq)

        filter.recordCursor("epoch-1", 0L)
        assertEquals("epoch-1", filter.lastEpoch)
        assertEquals(0L, filter.lastSeenSeq)

        filter.recordCursor("epoch-1", 5L)
        assertEquals(5L, filter.lastSeenSeq)

        filter.recordCursor("epoch-1", 3L)
        assertEquals(5L, filter.lastSeenSeq)

        filter.recordCursor(null, 8L)
        assertEquals("epoch-1", filter.lastEpoch)
        assertEquals(8L, filter.lastSeenSeq)

        filter.recordCursor("epoch-1", -1L)
        assertEquals(8L, filter.lastSeenSeq)

        filter.recordCursor("epoch-2", null)
        assertEquals("epoch-2", filter.lastEpoch)
        assertNull(filter.lastSeenSeq)

        filter.recordCursor("epoch-2", 2L)
        assertEquals("epoch-2", filter.lastEpoch)
        assertEquals(2L, filter.lastSeenSeq)

        filter.recordCursor("epoch-3", 1L)
        assertEquals("epoch-3", filter.lastEpoch)
        assertEquals(1L, filter.lastSeenSeq)
    }

    @Test
    fun recordNotificationCapturesReadyEpochAndEventSeqs() {
        val filter = NewsFilter()
        filter.recordNotification(
            JSONObject()
                .put("type", "ready")
                .put("subscriptionId", "n")
                .put("epoch", "e-1"),
        )
        assertEquals("e-1", filter.lastEpoch)
        assertNull(filter.lastSeenSeq)

        filter.recordNotification(
            JSONObject()
                .put("type", "notification")
                .put("agentState", "working")
                .put("notificationSeq", 4),
        )
        assertEquals("e-1", filter.lastEpoch)
        assertEquals(4L, filter.lastSeenSeq)

        filter.recordNotification(
            JSONObject()
                .put("type", "dismiss")
                .put("notificationSeq", 7L),
        )
        assertEquals(7L, filter.lastSeenSeq)

        // Non-integer and negative sequence values are ignored without throwing.
        filter.recordNotification(
            JSONObject()
                .put("type", "notification")
                .put("notificationSeq", "99"),
        )
        filter.recordNotification(
            JSONObject()
                .put("type", "notification")
                .put("notificationSeq", -3),
        )
        assertEquals(7L, filter.lastSeenSeq)
    }

    @Test
    fun missedSinceParamsRequiresEpochAndNonNegativeSeq() {
        assertNull(NewsFilter.missedSinceParams(null, null))
        assertNull(NewsFilter.missedSinceParams("e-1", null))
        assertNull(NewsFilter.missedSinceParams("", 4L))
        assertNull(NewsFilter.missedSinceParams("e-1", -1L))

        val params = NewsFilter.missedSinceParams("e-1", 4L)
        assertNotNull(params)
        assertEquals(4L, params?.getLong("lastSeenSeq"))
        assertEquals("e-1", params?.getString("epoch"))
        assertEquals(true, params?.getBoolean("includeDesktopSuppressed"))
    }

    @Test
    fun handleMissedNotificationsUpdatesCursorAndReportsChatRelevance() {
        val filter = NewsFilter(initialEpoch = "e-1", initialSeq = 2L)
        val nonChat = JSONObject()
            .put("epoch", "e-1")
            .put(
                "notifications",
                JSONArray()
                    .put(JSONObject().put("type", "notification").put("agentState", "working").put("notificationSeq", 3))
                    .put(JSONObject().put("type", "notification").put("agentState", "done").put("notificationSeq", 4)),
            )
        assertFalse(filter.handleMissedNotifications(nonChat))
        assertEquals("e-1", filter.lastEpoch)
        assertEquals(4L, filter.lastSeenSeq)

        val mixed = JSONObject()
            .put("epoch", "e-1")
            .put(
                "notifications",
                JSONArray()
                    .put(JSONObject().put("type", "notification").put("agentState", "blocked").put("notificationSeq", 5))
                    .put(JSONObject().put("type", "notification").put("agentState", "working").put("notificationSeq", 9))
                    .put(JSONObject.NULL),
            )
        assertTrue(filter.handleMissedNotifications(mixed))
        assertEquals("e-1", filter.lastEpoch)
        assertEquals(9L, filter.lastSeenSeq)

        val newEpochEmpty = JSONObject()
            .put("epoch", "e-2")
            .put("notifications", JSONArray())
        assertFalse(filter.handleMissedNotifications(newEpochEmpty))
        assertEquals("e-2", filter.lastEpoch)
        assertNull(filter.lastSeenSeq)
    }

    @Test
    fun notificationEpochUpdatesEpochAndResetsSeqInLiveAndMissedEvents() {
        val filter = NewsFilter(initialEpoch = "e-1", initialSeq = 10L)

        // Live notification prefers notificationEpoch over epoch and resets seq on epoch change.
        filter.recordNotification(
            JSONObject()
                .put("type", "notification")
                .put("agentState", "blocked")
                .put("epoch", "e-1")
                .put("notificationEpoch", "e-2")
                .put("notificationSeq", 1L),
        )
        assertEquals("e-2", filter.lastEpoch)
        assertEquals(1L, filter.lastSeenSeq)

        // Live dismiss with notificationEpoch and no seq resets lastSeenSeq.
        filter.recordNotification(
            JSONObject()
                .put("type", "dismiss")
                .put("notificationEpoch", "e-3"),
        )
        assertEquals("e-3", filter.lastEpoch)
        assertNull(filter.lastSeenSeq)

        // Ready keeps reading epoch, not notificationEpoch.
        filter.recordNotification(
            JSONObject()
                .put("type", "ready")
                .put("epoch", "e-4")
                .put("notificationEpoch", "ignored"),
        )
        assertEquals("e-4", filter.lastEpoch)
        assertNull(filter.lastSeenSeq)

        // Missed notification entries prefer notificationEpoch over epoch and top-level epoch
        // before any live epoch has been observed.
        val missedFilter = NewsFilter(initialEpoch = "e-4")
        val missedNotification = JSONObject()
            .put("epoch", "e-4")
            .put(
                "notifications",
                JSONArray()
                    .put(
                        JSONObject()
                            .put("type", "notification")
                            .put("agentState", "working")
                            .put("notificationSeq", 8L),
                    )
                    .put(
                        JSONObject()
                            .put("type", "notification")
                            .put("agentState", "waiting")
                            .put("epoch", "e-4")
                            .put("notificationEpoch", "e-5")
                            .put("notificationSeq", 2L),
                    ),
            )
        assertTrue(missedFilter.handleMissedNotifications(missedNotification))
        assertEquals("e-5", missedFilter.lastEpoch)
        assertEquals(2L, missedFilter.lastSeenSeq)

        // Missed dismiss entry with notificationEpoch and no seq resets lastSeenSeq.
        val missedDismiss = JSONObject()
            .put("epoch", "e-5")
            .put(
                "notifications",
                JSONArray()
                    .put(
                        JSONObject()
                            .put("type", "dismiss")
                            .put("notificationEpoch", "e-6"),
                    ),
            )
        assertTrue(missedFilter.handleMissedNotifications(missedDismiss))
        assertEquals("e-6", missedFilter.lastEpoch)
        assertNull(missedFilter.lastSeenSeq)
    }

    @Test
    fun staleMissedNotificationsDoNotRevertLiveEpochOrResetSeq() {
        val filter = NewsFilter(initialEpoch = "e-1", initialSeq = 2L)
        filter.recordNotification(
            JSONObject()
                .put("type", "ready")
                .put("epoch", "e-2"),
        )
        filter.recordNotification(
            JSONObject()
                .put("type", "notification")
                .put("agentState", "working")
                .put("epoch", "e-2")
                .put("notificationSeq", 5L),
        )
        assertEquals("e-2", filter.lastEpoch)
        assertEquals(5L, filter.lastSeenSeq)

        // Out-of-order getMissedSince reply for the older epoch preserves cursor while reporting chat relevance.
        val staleReply = JSONObject()
            .put("epoch", "e-1")
            .put(
                "notifications",
                JSONArray()
                    .put(
                        JSONObject()
                            .put("type", "notification")
                            .put("agentState", "working")
                            .put("notificationSeq", 9L),
                    )
                    .put(
                        JSONObject()
                            .put("type", "notification")
                            .put("agentState", "blocked")
                            .put("epoch", "e-1")
                            .put("notificationSeq", 1L),
                    )
                    .put(
                        JSONObject()
                            .put("type", "notification")
                            .put("agentState", "working")
                            .put("notificationEpoch", "e-3")
                            .put("notificationSeq", 12L),
                    ),
            )
        assertTrue(filter.handleMissedNotifications(staleReply))
        assertEquals("e-2", filter.lastEpoch)
        assertEquals(5L, filter.lastSeenSeq)

        // An empty stale reply does not clear the live cursor.
        assertFalse(
            filter.handleMissedNotifications(
                JSONObject()
                    .put("epoch", "e-1")
                    .put("notifications", JSONArray()),
            ),
        )
        assertEquals("e-2", filter.lastEpoch)
        assertEquals(5L, filter.lastSeenSeq)

        // An entry whose effective epoch matches the live epoch still advances lastSeenSeq.
        val matchingEntryInStaleReply = JSONObject()
            .put("epoch", "e-1")
            .put(
                "notifications",
                JSONArray().put(
                    JSONObject()
                        .put("type", "notification")
                        .put("agentState", "working")
                        .put("notificationEpoch", "e-2")
                        .put("notificationSeq", 7L),
                ),
            )
        assertFalse(filter.handleMissedNotifications(matchingEntryInStaleReply))
        assertEquals("e-2", filter.lastEpoch)
        assertEquals(7L, filter.lastSeenSeq)

        // Once a live epoch is observed, a different entry epoch in a same-epoch reply cannot switch it either.
        val mismatchedEntry = JSONObject()
            .put("epoch", "e-2")
            .put(
                "notifications",
                JSONArray().put(
                    JSONObject()
                        .put("type", "dismiss")
                        .put("notificationEpoch", "e-3"),
                ),
            )
        assertTrue(filter.handleMissedNotifications(mismatchedEntry))
        assertEquals("e-2", filter.lastEpoch)
        assertEquals(7L, filter.lastSeenSeq)
    }

    private fun createReadyFakeClient(): Pair<OrcaClient, MutableMap<Any?, Any?>> {
        val hostKey = ClientKey.generate()
        val offer = PairingOffer("ws://127.0.0.1:1", "tok", hostKey.publicKey)
        val client = OrcaClient(offer, post = { it() }, onFailure = {})
        val session = OrcaClient::class.java.getDeclaredField("session").apply { isAccessible = true }.get(client) as E2eeSession
        val hello = JSONObject(session.hello())
        val ready = JSONObject()
            .put("type", "e2ee_ready")
            .put("v", 2)
            .put("desktopPublicKeyB64", E2eeSession.b64(hostKey.publicKey))
            .put("clientNonceB64", hello.getString("clientNonceB64"))
            .put("desktopNonceB64", E2eeSession.b64(ByteArray(32) { 9 }))
            .put(
                "selection",
                JSONObject()
                    .put("framing", 2)
                    .put("payloadKinds", JSONArray(listOf("text", "binary")))
                    .put("cipher", E2eeSession.CIPHER),
            )
            .put(
                "context",
                JSONObject()
                    .put("protocol", "orca-mobile-e2ee")
                    .put("initiator", "mobile")
                    .put("responder", "desktop")
                    .put("transport", "direct"),
            )
        session.acceptReady(ready.toString())
        val ws = Proxy.newProxyInstance(
            WebSocket::class.java.classLoader,
            arrayOf(WebSocket::class.java),
        ) { _, method, _ ->
            when (method.name) {
                "send", "close" -> true
                "queueSize" -> 0L
                else -> null
            }
        } as WebSocket
        val stageClass = OrcaClient::class.java.declaredClasses.first { it.simpleName == "Stage" }
        val readyStage = checkNotNull(stageClass.enumConstants).first { (it as Enum<*>).name == "READY" }
        OrcaClient::class.java.getDeclaredField("socket").apply { isAccessible = true }.set(client, ws)
        OrcaClient::class.java.getDeclaredField("stage").apply { isAccessible = true }.set(client, readyStage)
        @Suppress("UNCHECKED_CAST")
        val replies = OrcaClient::class.java.getDeclaredField("replies").apply { isAccessible = true }.get(client) as MutableMap<Any?, Any?>
        return client to replies
    }

    private fun deliverResult(replies: MutableMap<Any?, Any?>, callId: String, payload: JSONObject, remove: Boolean = false) {
        val reply = checkNotNull(if (remove) replies.remove(callId) else replies[callId]) { "Missing reply for $callId" }
        val onResultField = reply.javaClass.getDeclaredField("onResult").apply { isAccessible = true }
        @Suppress("UNCHECKED_CAST")
        (onResultField.get(reply) as (JSONObject) -> Unit)(payload)
    }

    @Test
    fun newsOnCursorFiresOnReadyAdvanceEpochChangeAndMissedNotifications() {
        val (client, replies) = createReadyFakeClient()
        try {
            val cursors = ArrayList<Pair<String?, Long?>>()
            var newsCount = 0
            val news = News(
                client = client,
                onNews = { newsCount++ },
                onCursor = { epoch, seq -> cursors += epoch to seq },
            )
            news.start()

            // watch-0 is runtime.clientEvents.subscribe, watch-1 is notifications.subscribe.
            deliverResult(
                replies,
                "watch-1",
                JSONObject().put("type", "ready").put("subscriptionId", "n-1").put("epoch", "e-1"),
            )
            assertEquals(listOf("e-1" to null), cursors)
            assertEquals(0, newsCount)

            // Repeated ready with the same epoch does not re-fire onCursor.
            deliverResult(
                replies,
                "watch-1",
                JSONObject().put("type", "ready").put("subscriptionId", "n-1").put("epoch", "e-1"),
            )
            assertEquals(listOf("e-1" to null), cursors)

            // Advancing notification fires onCursor; non-advancing seq does not.
            deliverResult(
                replies,
                "watch-1",
                JSONObject().put("type", "notification").put("agentState", "working").put("notificationSeq", 4L),
            )
            deliverResult(
                replies,
                "watch-1",
                JSONObject().put("type", "notification").put("agentState", "working").put("notificationSeq", 3L),
            )
            deliverResult(
                replies,
                "watch-1",
                JSONObject().put("type", "notification").put("agentState", "working").put("notificationSeq", 4L),
            )
            assertEquals(listOf("e-1" to null, "e-1" to 4L), cursors)
            assertEquals(0, newsCount)

            // Advancing dismiss fires both onCursor and onNews.
            deliverResult(
                replies,
                "watch-1",
                JSONObject().put("type", "dismiss").put("notificationSeq", 7L),
            )
            assertEquals(listOf("e-1" to null, "e-1" to 4L, "e-1" to 7L), cursors)
            assertEquals(1, newsCount)

            // Epoch change with new seq fires onCursor with the new epoch and seq.
            deliverResult(
                replies,
                "watch-1",
                JSONObject()
                    .put("type", "notification")
                    .put("agentState", "blocked")
                    .put("notificationEpoch", "e-2")
                    .put("notificationSeq", 1L),
            )
            assertEquals(listOf("e-1" to null, "e-1" to 4L, "e-1" to 7L, "e-2" to 1L), cursors)
            assertEquals(2, newsCount)

            // Epoch change with no seq resets seq to null and fires onCursor.
            deliverResult(
                replies,
                "watch-1",
                JSONObject().put("type", "dismiss").put("notificationEpoch", "e-3"),
            )
            assertEquals(listOf("e-1" to null, "e-1" to 4L, "e-1" to 7L, "e-2" to 1L, "e-3" to null), cursors)
            assertEquals(3, newsCount)
        } finally {
            client.close()
        }
    }

    @Test
    fun newsOnCursorHandlesMissedNotificationsAndIgnoresUnchangedOrStaleEpochReplies() {
        // 1. Advancing missed reply fires onCursor; unchanged reply does not.
        val (client1, replies1) = createReadyFakeClient()
        try {
            val cursors = ArrayList<Pair<String?, Long?>>()
            var newsCount = 0
            val news = News(
                client = client1,
                onNews = { newsCount++ },
                initialEpoch = "e-1",
                initialSeq = 2L,
                onCursor = { epoch, seq -> cursors += epoch to seq },
            )
            news.start()

            deliverResult(
                replies1,
                "watch-2",
                JSONObject()
                    .put("epoch", "e-1")
                    .put(
                        "notifications",
                        JSONArray().put(
                            JSONObject()
                                .put("type", "notification")
                                .put("agentState", "working")
                                .put("notificationSeq", 5L),
                        ),
                    ),
                remove = true,
            )
            assertEquals(listOf("e-1" to 5L), cursors)
            assertEquals(0, newsCount)
        } finally {
            client1.close()
        }

        // 2. Unchanged missed reply does not fire onCursor.
        val (client2, replies2) = createReadyFakeClient()
        try {
            val cursors = ArrayList<Pair<String?, Long?>>()
            val news = News(
                client = client2,
                onNews = {},
                initialEpoch = "e-1",
                initialSeq = 5L,
                onCursor = { epoch, seq -> cursors += epoch to seq },
            )
            news.start()

            deliverResult(
                replies2,
                "watch-2",
                JSONObject()
                    .put("epoch", "e-1")
                    .put(
                        "notifications",
                        JSONArray().put(
                            JSONObject()
                                .put("type", "notification")
                                .put("agentState", "working")
                                .put("notificationSeq", 5L),
                        ),
                    ),
                remove = true,
            )
            assertTrue(cursors.isEmpty())
        } finally {
            client2.close()
        }

        // 3. Epoch change via missed reply before any live epoch fires onCursor.
        val (client3, replies3) = createReadyFakeClient()
        try {
            val cursors = ArrayList<Pair<String?, Long?>>()
            val news = News(
                client = client3,
                onNews = {},
                initialEpoch = "e-1",
                initialSeq = 2L,
                onCursor = { epoch, seq -> cursors += epoch to seq },
            )
            news.start()

            deliverResult(
                replies3,
                "watch-2",
                JSONObject().put("epoch", "e-2").put("notifications", JSONArray()),
                remove = true,
            )
            assertEquals(listOf("e-2" to null), cursors)
        } finally {
            client3.close()
        }

        // 4. Stale-epoch missed reply after live epoch does not fire onCursor or revert cursor.
        val (client4, replies4) = createReadyFakeClient()
        try {
            val cursors = ArrayList<Pair<String?, Long?>>()
            var newsCount = 0
            val news = News(
                client = client4,
                onNews = { newsCount++ },
                initialEpoch = "e-1",
                initialSeq = 2L,
                onCursor = { epoch, seq -> cursors += epoch to seq },
            )
            news.start()

            deliverResult(
                replies4,
                "watch-1",
                JSONObject().put("type", "ready").put("subscriptionId", "n-1").put("epoch", "e-2"),
            )
            deliverResult(
                replies4,
                "watch-1",
                JSONObject()
                    .put("type", "notification")
                    .put("agentState", "working")
                    .put("notificationEpoch", "e-2")
                    .put("notificationSeq", 5L),
            )
            assertEquals(listOf("e-2" to null, "e-2" to 5L), cursors)

            deliverResult(
                replies4,
                "watch-2",
                JSONObject()
                    .put("epoch", "e-1")
                    .put(
                        "notifications",
                        JSONArray()
                            .put(
                                JSONObject()
                                    .put("type", "notification")
                                    .put("agentState", "blocked")
                                    .put("notificationSeq", 9L),
                            )
                            .put(
                                JSONObject()
                                    .put("type", "notification")
                                    .put("agentState", "working")
                                    .put("notificationEpoch", "e-3")
                                    .put("notificationSeq", 12L),
                            ),
                    ),
                remove = true,
            )
            assertEquals(listOf("e-2" to null, "e-2" to 5L), cursors)
            assertEquals("e-2", news.lastEpoch)
            assertEquals(5L, news.lastSeenSeq)
            assertEquals(1, newsCount)
        } finally {
            client4.close()
        }
    }
}
