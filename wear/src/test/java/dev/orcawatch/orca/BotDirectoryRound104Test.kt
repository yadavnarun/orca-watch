package dev.orcawatch.orca

import java.lang.reflect.Proxy
import java.nio.ByteBuffer
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec
import okhttp3.WebSocket
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class BotDirectoryRound104Test {
    private val localHost = Host(null, "Mac")
    private val remoteHost = Host("srv-1", "Server")

    private class FakeWire {
        val sentFrames = ArrayList<JSONObject>()
        val client: OrcaClient
        val replies: MutableMap<Any?, Any?>
        private val keys: SessionKeys
        private var sentSeq = 0L

        init {
            val hostKey = ClientKey.generate()
            val offer = PairingOffer("ws://127.0.0.1:1", "tok", hostKey.publicKey)
            client = OrcaClient(offer, post = { it() }, onFailure = {}, callTimeoutMs = 0L)
            val session = OrcaClient::class.java.getDeclaredField("session").apply { isAccessible = true }
                .get(client) as E2eeSession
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
            keys = E2eeSession::class.java.getDeclaredField("keys").apply { isAccessible = true }
                .get(session) as SessionKeys
            val ws = Proxy.newProxyInstance(
                WebSocket::class.java.classLoader,
                arrayOf(WebSocket::class.java),
            ) { _, method, args ->
                when (method.name) {
                    "send" -> {
                        val sealed = args?.firstOrNull() as? String
                        if (sealed != null) {
                            sentFrames += unsealClientText(sealed)
                        }
                        true
                    }
                    "close" -> true
                    "queueSize" -> 0L
                    else -> null
                }
            } as WebSocket
            val stageClass = OrcaClient::class.java.declaredClasses.first { it.simpleName == "Stage" }
            val readyStage = checkNotNull(stageClass.enumConstants).first { (it as Enum<*>).name == "READY" }
            OrcaClient::class.java.getDeclaredField("socket").apply { isAccessible = true }.set(client, ws)
            OrcaClient::class.java.getDeclaredField("stage").apply { isAccessible = true }.set(client, readyStage)
            @Suppress("UNCHECKED_CAST")
            replies = OrcaClient::class.java.getDeclaredField("replies").apply { isAccessible = true }
                .get(client) as MutableMap<Any?, Any?>
        }

        private fun unsealClientText(frameB64: String): JSONObject {
            val frame = E2eeSession.unb64(frameB64)
            val counter = sentSeq++
            val iv = ByteBuffer.allocate(12)
                .put(keys.sessionId[0])
                .put(keys.sessionId[1])
                .put(2)
                .put(((E2eeSession.FROM_CLIENT shl 1) or E2eeSession.TEXT).toByte())
                .putLong(counter)
                .array()
            val aad = ByteBuffer.allocate(42)
                .put(keys.sessionId)
                .put(E2eeSession.FROM_CLIENT.toByte())
                .put(E2eeSession.TEXT.toByte())
                .putLong(counter)
                .array()
            val bodyAt = iv.size + E2eeSession.TAG_BYTES
            val bodyLen = frame.size - bodyAt
            val javaOrder = ByteArray(frame.size - iv.size)
            System.arraycopy(frame, bodyAt, javaOrder, 0, bodyLen)
            System.arraycopy(frame, iv.size, javaOrder, bodyLen, E2eeSession.TAG_BYTES)
            val plain = Cipher.getInstance("AES/GCM/NoPadding").apply {
                init(Cipher.DECRYPT_MODE, SecretKeySpec(keys.toHost, "AES"), GCMParameterSpec(E2eeSession.TAG_BYTES * 8, iv))
                updateAAD(aad)
            }.doFinal(javaOrder)
            return JSONObject(String(plain, Charsets.UTF_8))
        }

        fun replyOk(callId: String, result: JSONObject) {
            val reply = checkNotNull(replies.remove(callId)) { "Missing reply for $callId" }
            val onResultField = reply.javaClass.getDeclaredField("onResult").apply { isAccessible = true }
            @Suppress("UNCHECKED_CAST")
            (onResultField.get(reply) as (JSONObject) -> Unit)(result)
        }

        fun replyError(callId: String, message: String) {
            val reply = checkNotNull(replies.remove(callId)) { "Missing reply for $callId" }
            val onErrorField = reply.javaClass.getDeclaredField("onError").apply { isAccessible = true }
            @Suppress("UNCHECKED_CAST")
            (onErrorField.get(reply) as (RpcError) -> Unit)(RpcError.transport(message))
        }

        fun close() = client.close()
    }

    private fun seedHosts(directory: BotDirectory, vararg hostsToSeed: Host) {
        @Suppress("UNCHECKED_CAST")
        val hosts = BotDirectory::class.java.getDeclaredField("hosts").apply { isAccessible = true }
            .get(directory) as MutableMap<String?, Host>
        hosts.clear()
        hostsToSeed.forEach { hosts[it.id] = it }
    }

    private fun worktreeRow(worktreeId: String, displayName: String, sessionId: String, updatedAt: Long): JSONObject =
        JSONObject()
            .put("worktreeId", worktreeId)
            .put("displayName", displayName)
            .put(
                "agents",
                JSONArray().put(
                    JSONObject()
                        .put("address", "orca_session_id:$sessionId")
                        .put("state", "working")
                        .put("updatedAt", updatedAt),
                ),
            )

    private fun repoRow(id: String, displayName: String): JSONObject =
        JSONObject()
            .put("id", id)
            .put("displayName", displayName)

    @Test
    fun worktreePsRecoveryRetriesOmitAcceptRowDelta() {
        val wire = FakeWire()
        try {
            val coderLists = HashMap<String?, CoderList>()
            coderLists[null] = CoderList(
                snapshot = "snap-1",
                rows = listOf(ProjectRow(null, emptyList())),
            )
            val directory = BotDirectory(wire.client, coderLists = coderLists, onChange = {})
            seedHosts(directory, localHost)

            // Recovery after rowsFromBase baseSnapshotId mismatch omits acceptRowDelta.
            directory.loadCoders(includeRestartResumable = false)
            assertEquals(1, wire.sentFrames.size)
            val firstReq = wire.sentFrames[0]
            assertEquals("worktree.ps", firstReq.getString("method"))
            val firstParams = firstReq.getJSONObject("params")
            assertEquals("snap-1", firstParams.getString("afterSnapshotId"))
            assertTrue(firstParams.getBoolean("acceptRowDelta"))

            wire.replyOk(
                firstReq.getString("id"),
                JSONObject()
                    .put("snapshotId", "snap-2")
                    .put("baseSnapshotId", "snap-0")
                    .put("rowsFromBase", JSONArray().put(0)),
            )
            assertEquals(2, wire.sentFrames.size)
            val mismatchRetry = wire.sentFrames[1]
            assertEquals("worktree.ps", mismatchRetry.getString("method"))
            val mismatchRetryParams = mismatchRetry.getJSONObject("params")
            assertTrue(mismatchRetryParams.isNull("afterSnapshotId"))
            assertFalse("Retry must omit acceptRowDelta", mismatchRetryParams.has("acceptRowDelta"))

            wire.replyOk(
                mismatchRetry.getString("id"),
                JSONObject()
                    .put("snapshotId", "snap-2")
                    .put("worktrees", JSONArray().put(worktreeRow("wt-full", "Full", "s-full", 200L))),
            )
            assertEquals("snap-2", coderLists[null]?.snapshot)
            assertEquals(listOf("s-full"), directory.coders?.map { it.sessionId })

            // Recovery after unchanged=true with missing snapshot also omits acceptRowDelta.
            coderLists.clear()
            directory.loadCoders(includeRestartResumable = false)
            assertEquals(3, wire.sentFrames.size)
            val thirdReq = wire.sentFrames[2]
            assertTrue(thirdReq.getJSONObject("params").getBoolean("acceptRowDelta"))

            wire.replyOk(
                thirdReq.getString("id"),
                JSONObject()
                    .put("snapshotId", "snap-3")
                    .put("unchanged", true),
            )
            assertEquals(4, wire.sentFrames.size)
            val unchangedRetry = wire.sentFrames[3]
            assertEquals("worktree.ps", unchangedRetry.getString("method"))
            val unchangedRetryParams = unchangedRetry.getJSONObject("params")
            assertTrue(unchangedRetryParams.isNull("afterSnapshotId"))
            assertFalse("Retry must omit acceptRowDelta", unchangedRetryParams.has("acceptRowDelta"))

            wire.replyOk(
                unchangedRetry.getString("id"),
                JSONObject()
                    .put("snapshotId", "snap-3")
                    .put("worktrees", JSONArray().put(worktreeRow("wt-3", "Three", "s-3", 300L))),
            )
            assertEquals("snap-3", coderLists[null]?.snapshot)
            assertEquals(listOf("s-3"), directory.coders?.map { it.sessionId })
        } finally {
            wire.close()
        }
    }

    @Test
    fun overlappingLoadCodersAndLoadReposIgnoreStaleResponsesAndRemovedHostErrors() {
        val wire = FakeWire()
        try {
            val directory = BotDirectory(wire.client, onChange = {})
            seedHosts(directory, localHost, remoteHost)

            // Overlapping loadCoders: gen 2 finishes before gen 1; remoteHost removed before its error arrives.
            directory.loadCoders(includeRestartResumable = false)
            val codersOldLocalId = wire.sentFrames[0].getString("id")
            val codersRemoteId = wire.sentFrames[1].getString("id")

            directory.loadCoders(includeRestartResumable = false)
            val codersNewLocalId = wire.sentFrames[2].getString("id")

            wire.replyOk(
                codersNewLocalId,
                JSONObject()
                    .put("snapshotId", "snap-new")
                    .put("worktrees", JSONArray().put(worktreeRow("wt-new", "New Project", "s-new", 500L))),
            )
            assertEquals(listOf("s-new"), directory.coders?.map { it.sessionId })
            assertEquals(listOf("wt-new"), directory.projects?.map { it.id })

            seedHosts(directory, localHost)
            wire.replyOk(
                codersOldLocalId,
                JSONObject()
                    .put("snapshotId", "snap-old")
                    .put("worktrees", JSONArray().put(worktreeRow("wt-old", "Old Project", "s-old", 100L))),
            )
            wire.replyError(codersRemoteId, "Server vanished")

            assertEquals(listOf("s-new"), directory.coders?.map { it.sessionId })
            assertEquals(listOf("wt-new"), directory.projects?.map { it.id })
            assertTrue("Removed-host error must not pollute coderProblems", directory.coderProblems.isEmpty())

            // Overlapping loadRepos: gen 2 finishes before gen 1; removed remoteHost response is ignored.
            seedHosts(directory, localHost, remoteHost)
            val reposStartIndex = wire.sentFrames.size
            directory.loadRepos()
            val reposOldLocalId = wire.sentFrames[reposStartIndex].getString("id")
            val reposRemoteId = wire.sentFrames[reposStartIndex + 1].getString("id")

            directory.loadRepos()
            val reposNewLocalId = wire.sentFrames[reposStartIndex + 2].getString("id")

            wire.replyOk(
                reposNewLocalId,
                JSONObject().put("repos", JSONArray().put(repoRow("repo-new", "Repo New"))),
            )
            assertEquals(listOf("repo-new"), directory.repos?.map { it.id })

            seedHosts(directory, localHost)
            wire.replyOk(
                reposOldLocalId,
                JSONObject().put("repos", JSONArray().put(repoRow("repo-old", "Repo Old"))),
            )
            wire.replyOk(
                reposRemoteId,
                JSONObject().put("repos", JSONArray().put(repoRow("repo-remote", "Repo Remote"))),
            )
            assertEquals(listOf("repo-new"), directory.repos?.map { it.id })
        } finally {
            wire.close()
        }
    }

    @Test
    fun markedCoderReadLruIsBoundedAt512Entries() {
        val wire = FakeWire()
        try {
            val directory = BotDirectory(wire.client, onChange = {})
            @Suppress("UNCHECKED_CAST")
            val marked = BotDirectory::class.java.getDeclaredField("markedCoderRead").apply { isAccessible = true }
                .get(directory) as LinkedHashMap<Pair<String?, String>, Long>

            for (i in 0 until 600) {
                directory.markCoderRead(localHost, "pane-$i", upToTimestamp = 100L)
            }
            assertEquals(512, marked.size)
            assertFalse(marked.containsKey(null to "pane-0"))
            assertFalse(marked.containsKey(null to "pane-87"))
            assertTrue(marked.containsKey(null to "pane-88"))
            assertTrue(marked.containsKey(null to "pane-599"))

            // Accessing pane-88 (timestamp <= cached) refreshes its recency, so pane-89 is evicted next.
            val callsBeforeTouch = wire.sentFrames.size
            directory.markCoderRead(localHost, "pane-88", upToTimestamp = 100L)
            assertEquals(callsBeforeTouch, wire.sentFrames.size)

            directory.markCoderRead(localHost, "pane-600", upToTimestamp = 100L)
            assertEquals(512, marked.size)
            assertTrue(marked.containsKey(null to "pane-88"))
            assertFalse(marked.containsKey(null to "pane-89"))
            assertTrue(marked.containsKey(null to "pane-600"))
        } finally {
            wire.close()
        }
    }

    @Test
    fun metadataCachesDeduplicateInFlightRespectTtlAndBypassOnForce() {
        var clock = 1_000L
        val wire = FakeWire()
        try {
            val directory = BotDirectory(wire.client, now = { clock }, onChange = {})

            fun <T> assertCached(
                label: String,
                expectedMethod: String,
                payloadFor: (Int) -> JSONObject,
                extract: (T) -> String,
                expectedValueFor: (Int) -> String,
                invoke: (force: Boolean, onError: (String) -> Unit, onDone: (T) -> Unit) -> Unit,
            ) {
                val startFrames = wire.sentFrames.size
                val firstResults = ArrayList<String>()
                val secondResults = ArrayList<String>()
                val errors = ArrayList<String>()

                invoke(false, { errors += it }, { firstResults += extract(it) })
                invoke(false, { errors += it }, { secondResults += extract(it) })
                assertEquals("$label should deduplicate in-flight RPCs", startFrames + 1, wire.sentFrames.size)
                val firstReq = wire.sentFrames[startFrames]
                assertEquals(expectedMethod, firstReq.getString("method"))

                wire.replyOk(firstReq.getString("id"), payloadFor(1))
                assertTrue("$label errors: $errors", errors.isEmpty())
                assertEquals(listOf(expectedValueFor(1)), firstResults)
                assertEquals(listOf(expectedValueFor(1)), secondResults)

                // Within 15_000ms TTL: cached value returned without a second RPC.
                clock += 14_999L
                val cachedResults = ArrayList<String>()
                invoke(false, { errors += it }, { cachedResults += extract(it) })
                assertEquals("$label should reuse cache within TTL", startFrames + 1, wire.sentFrames.size)
                assertEquals(listOf(expectedValueFor(1)), cachedResults)

                // force = true bypasses cache immediately.
                val forcedResults = ArrayList<String>()
                invoke(true, { errors += it }, { forcedResults += extract(it) })
                assertEquals("$label force=true should send RPC", startFrames + 2, wire.sentFrames.size)
                wire.replyOk(wire.sentFrames[startFrames + 1].getString("id"), payloadFor(2))
                assertEquals(listOf(expectedValueFor(2)), forcedResults)

                // Advancing 15_000ms expires the refreshed cache entry.
                clock += 15_000L
                val expiredResults = ArrayList<String>()
                invoke(false, { errors += it }, { expiredResults += extract(it) })
                assertEquals("$label should refetch after TTL", startFrames + 3, wire.sentFrames.size)
                wire.replyOk(wire.sentFrames[startFrames + 2].getString("id"), payloadFor(3))
                assertEquals(listOf(expectedValueFor(3)), expiredResults)
                assertTrue("$label unexpected errors: $errors", errors.isEmpty())
            }

            assertCached<BotRosterResult>(
                label = "loadBotRoster",
                expectedMethod = "bots.roster",
                payloadFor = { n ->
                    JSONObject().put("bots", JSONArray().put(JSONObject().put("id", "b-$n").put("name", "Bot $n")))
                },
                extract = { it.bots.single().id },
                expectedValueFor = { "b-$it" },
            ) { force, onError, onDone ->
                directory.loadBotRoster(localHost, allComputers = false, force = force, onError = onError, onDone = onDone)
            }

            assertCached<BotImportSourcesResult>(
                label = "loadBotImportSources",
                expectedMethod = "bots.import.sources",
                payloadFor = { n ->
                    JSONObject().put(
                        "sources",
                        JSONArray().put(JSONObject().put("app", "app-$n").put("home", "/tmp/$n").put("bots", JSONArray())),
                    )
                },
                extract = { it.sources.single().app },
                expectedValueFor = { "app-$it" },
            ) { force, onError, onDone ->
                directory.loadBotImportSources(localHost, force = force, onError = onError, onDone = onDone)
            }

            assertCached<BotAgentChoicesResult>(
                label = "loadBotAgentChoices",
                expectedMethod = "bots.agentChoices",
                payloadFor = { n ->
                    JSONObject().put("agents", JSONArray().put("agent-$n")).put("defaultAgent", "agent-$n")
                },
                extract = { checkNotNull(it.defaultAgent) },
                expectedValueFor = { "agent-$it" },
            ) { force, onError, onDone ->
                directory.loadBotAgentChoices(localHost, proposedName = "Helper", force = force, onError = onError, onDone = onDone)
            }

            assertCached<TerminalAutoRestoreFit>(
                label = "loadTerminalAutoRestoreFit",
                expectedMethod = "terminal.getAutoRestoreFit",
                payloadFor = { n -> JSONObject().put("ms", n * 1_000L) },
                extract = { it.ms.toString() },
                expectedValueFor = { "${it * 1_000L}" },
            ) { force, onError, onDone ->
                directory.loadTerminalAutoRestoreFit(force = force, onError = onError, onDone = onDone)
            }
        } finally {
            wire.close()
        }
    }

    @Test
    fun metadataCacheInvalidatesOnNonReadyServerAndBotMutations() {
        val wire = FakeWire()
        try {
            val directory = BotDirectory(wire.client, now = { 1_000L }, onChange = {})
            val remoteBot = Bot(remoteHost, "bot-1", "Helper", paused = false, asksBeforeActing = true)

            fun replyRoster(index: Int, botId: String) {
                wire.replyOk(
                    wire.sentFrames[index].getString("id"),
                    JSONObject().put("bots", JSONArray().put(JSONObject().put("id", botId).put("name", botId))),
                )
            }

            fun replyImportSources(index: Int, app: String) {
                wire.replyOk(
                    wire.sentFrames[index].getString("id"),
                    JSONObject().put(
                        "sources",
                        JSONArray().put(JSONObject().put("app", app).put("home", "/tmp").put("bots", JSONArray())),
                    ),
                )
            }

            fun replyAgentChoices(index: Int, agent: String) {
                wire.replyOk(
                    wire.sentFrames[index].getString("id"),
                    JSONObject().put("agents", JSONArray().put(agent)).put("defaultAgent", agent),
                )
            }

            fun warmAll() {
                val base = wire.sentFrames.size
                directory.loadBotRoster(remoteHost, allComputers = false) {}
                directory.loadBotRoster(localHost, allComputers = true) {}
                directory.loadBotRoster(localHost, allComputers = false) {}
                directory.loadBotAgentChoices(remoteHost, proposedName = "H") {}
                directory.loadBotImportSources(remoteHost) {}
                assertEquals(base + 5, wire.sentFrames.size)
                replyRoster(base, "r-rem")
                replyRoster(base + 1, "r-all")
                replyRoster(base + 2, "r-loc")
                replyAgentChoices(base + 3, "a-rem")
                replyImportSources(base + 4, "s-rem")
            }

            // 1. readServer() with relay != "ready" invalidates remote entries and (null, true), leaving (null, false).
            warmAll()
            val refreshStart = wire.sentFrames.size
            directory.refresh()
            val statusReq = wire.sentFrames[refreshStart]
            assertEquals("status.get", statusReq.getString("method"))
            wire.replyOk(
                statusReq.getString("id"),
                JSONObject().put("capabilities", JSONArray().put("mobile.desktop-relay.v1")),
            )
            val hostsReq = wire.sentFrames.drop(refreshStart).first { it.getString("method") == "mobileRelay.hosts.list" }
            wire.replyOk(
                hostsReq.getString("id"),
                JSONObject().put(
                    "hosts",
                    JSONArray().put(
                        JSONObject().put("hostId", "srv-1").put("label", "Server").put("relay", "offline"),
                    ),
                ),
            )
            val afterNonReady = wire.sentFrames.size
            directory.loadBotRoster(localHost, allComputers = false) {}
            assertEquals("(null, false) should stay cached", afterNonReady, wire.sentFrames.size)
            directory.loadBotRoster(remoteHost, allComputers = false) {}
            directory.loadBotRoster(localHost, allComputers = true) {}
            directory.loadBotAgentChoices(remoteHost, proposedName = "H") {}
            directory.loadBotImportSources(remoteHost) {}
            assertEquals(afterNonReady + 4, wire.sentFrames.size)
            replyRoster(afterNonReady, "r-rem-2")
            replyRoster(afterNonReady + 1, "r-all-2")
            replyAgentChoices(afterNonReady + 2, "a-rem-2")
            replyImportSources(afterNonReady + 3, "s-rem-2")

            // 2. bots.update (setPaused / setAsksBeforeActing) invalidates host roster and (null, true).
            val beforePause = wire.sentFrames.size
            directory.setPaused(remoteBot, paused = true, onError = {}) {}
            assertEquals("bots.update", wire.sentFrames[beforePause].getString("method"))
            wire.replyOk(wire.sentFrames[beforePause].getString("id"), JSONObject())
            val afterPause = wire.sentFrames.size
            directory.loadBotRoster(remoteHost, allComputers = false) {}
            directory.loadBotRoster(localHost, allComputers = true) {}
            assertEquals(afterPause + 2, wire.sentFrames.size)
            replyRoster(afterPause, "r-rem-3")
            replyRoster(afterPause + 1, "r-all-3")

            val beforeAsk = wire.sentFrames.size
            directory.setAsksBeforeActing(remoteBot, asks = false, onError = {}) {}
            assertEquals("bots.update", wire.sentFrames[beforeAsk].getString("method"))
            wire.replyOk(wire.sentFrames[beforeAsk].getString("id"), JSONObject())
            val afterAsk = wire.sentFrames.size
            directory.loadBotRoster(remoteHost, allComputers = false) {}
            directory.loadBotRoster(localHost, allComputers = true) {}
            assertEquals(afterAsk + 2, wire.sentFrames.size)
            replyRoster(afterAsk, "r-rem-4")
            replyRoster(afterAsk + 1, "r-all-4")

            // 3. bots.offer.answer invalidates host roster, (null, true), and import sources.
            val beforeOffer = wire.sentFrames.size
            directory.answerBotOffer(remoteHost, "bot-1", "Approve") {}
            assertEquals("bots.offer.answer", wire.sentFrames[beforeOffer].getString("method"))
            wire.replyOk(wire.sentFrames[beforeOffer].getString("id"), JSONObject().put("sent", true))
            val afterOffer = wire.sentFrames.size
            directory.loadBotRoster(remoteHost, allComputers = false) {}
            directory.loadBotRoster(localHost, allComputers = true) {}
            directory.loadBotImportSources(remoteHost) {}
            assertEquals(afterOffer + 3, wire.sentFrames.size)
            replyRoster(afterOffer, "r-rem-5")
            replyRoster(afterOffer + 1, "r-all-5")
            replyImportSources(afterOffer + 2, "s-rem-5")

            // 4. bots.share.review invalidates host roster, (null, true), and import sources.
            val beforeReview = wire.sentFrames.size
            directory.reviewBotShare("srv-1", "share_1", onError = {}) {}
            assertEquals("bots.share.review", wire.sentFrames[beforeReview].getString("method"))
            wire.replyOk(
                wire.sentFrames[beforeReview].getString("id"),
                JSONObject().put("review", JSONObject().put("shareId", "share_1")),
            )
            val afterReview = wire.sentFrames.size
            directory.loadBotRoster(remoteHost, allComputers = false) {}
            directory.loadBotRoster(localHost, allComputers = true) {}
            directory.loadBotImportSources(remoteHost) {}
            assertEquals(afterReview + 3, wire.sentFrames.size)
        } finally {
            wire.close()
        }
    }

    @Test
    fun metadataCacheLruIsBoundedAt64Entries() {
        val wire = FakeWire()
        try {
            val directory = BotDirectory(wire.client, now = { 1_000L }, onChange = {})
            for (i in 0 until 70) {
                val frameIdx = wire.sentFrames.size
                directory.loadBotAgentChoices(localHost, proposedName = "choice-$i") {}
                wire.replyOk(
                    wire.sentFrames[frameIdx].getString("id"),
                    JSONObject().put("agents", JSONArray().put("a-$i")).put("defaultAgent", "a-$i"),
                )
            }
            val cache = BotDirectory::class.java.getDeclaredField("botAgentChoicesCache").apply { isAccessible = true }.get(directory)
            val entries = cache.javaClass.getDeclaredField("entries").apply { isAccessible = true }.get(cache) as Map<*, *>
            assertEquals(64, entries.size)
            assertFalse(entries.containsKey(null to "choice-0"))
            assertFalse(entries.containsKey(null to "choice-5"))
            assertTrue(entries.containsKey(null to "choice-6"))
            assertTrue(entries.containsKey(null to "choice-69"))

            // Newest entry hits cache; evicted entry triggers a new RPC.
            val beforeLookup = wire.sentFrames.size
            directory.loadBotAgentChoices(localHost, proposedName = "choice-69") {}
            assertEquals(beforeLookup, wire.sentFrames.size)
            directory.loadBotAgentChoices(localHost, proposedName = "choice-0") {}
            assertEquals(beforeLookup + 1, wire.sentFrames.size)
        } finally {
            wire.close()
        }
    }

    @Test
    fun globalMonotonicGenerationsRejectStaleResponsesAfterHostRemoveAndReAdd() {
        val wire = FakeWire()
        try {
            val directory = BotDirectory(wire.client, onChange = {})
            seedHosts(directory, localHost, remoteHost)

            // Start in-flight loadCoders and loadRepos for remoteHost before removing it.
            val initialStart = wire.sentFrames.size
            directory.loadCoders(includeRestartResumable = false)
            directory.loadRepos()
            val oldCodersRemoteId = wire.sentFrames.drop(initialStart)
                .first { it.getString("method") == "worktree.ps" && it.optString("executionHost") == "srv-1" }
                .getString("id")
            val oldReposRemoteId = wire.sentFrames.drop(initialStart)
                .first { it.getString("method") == "repo.list" && it.optString("executionHost") == "srv-1" }
                .getString("id")

            // Prune remoteHost via refresh() with empty hosts list (removes it from codersGenByHost/reposGenByHost).
            val pruneStart = wire.sentFrames.size
            directory.refresh()
            val statusReq = wire.sentFrames[pruneStart]
            wire.replyOk(
                statusReq.getString("id"),
                JSONObject().put("capabilities", JSONArray().put("mobile.desktop-relay.v1")),
            )
            val hostsReq = wire.sentFrames.drop(pruneStart).first { it.getString("method") == "mobileRelay.hosts.list" }
            wire.replyOk(hostsReq.getString("id"), JSONObject().put("hosts", JSONArray()))

            // Re-add remoteHost and start new loadCoders / loadRepos requests while old ones remain in flight.
            seedHosts(directory, localHost, remoteHost)
            val reAddStart = wire.sentFrames.size
            directory.loadCoders(includeRestartResumable = false)
            directory.loadRepos()
            val newCodersRemoteId = wire.sentFrames.drop(reAddStart)
                .first { it.getString("method") == "worktree.ps" && it.optString("executionHost") == "srv-1" }
                .getString("id")
            val newReposRemoteId = wire.sentFrames.drop(reAddStart)
                .first { it.getString("method") == "repo.list" && it.optString("executionHost") == "srv-1" }
                .getString("id")

            // Stale replies from before removal arrive while new requests are still in flight: must be rejected.
            wire.replyOk(
                oldCodersRemoteId,
                JSONObject()
                    .put("snapshotId", "snap-stale")
                    .put("worktrees", JSONArray().put(worktreeRow("wt-stale", "Stale", "s-stale", 10L))),
            )
            wire.replyOk(
                oldReposRemoteId,
                JSONObject().put("repos", JSONArray().put(repoRow("repo-stale", "Stale Repo"))),
            )
            assertTrue(directory.coders.orEmpty().none { it.sessionId == "s-stale" })
            assertTrue(directory.repos.orEmpty().none { it.id == "repo-stale" })

            // New replies succeed.
            wire.replyOk(
                newCodersRemoteId,
                JSONObject()
                    .put("snapshotId", "snap-fresh")
                    .put("worktrees", JSONArray().put(worktreeRow("wt-fresh", "Fresh", "s-fresh", 20L))),
            )
            wire.replyOk(
                newReposRemoteId,
                JSONObject().put("repos", JSONArray().put(repoRow("repo-fresh", "Fresh Repo"))),
            )
            assertEquals(listOf("s-fresh"), directory.coders?.map { it.sessionId })
            assertEquals(listOf("repo-fresh"), directory.repos?.map { it.id })
        } finally {
            wire.close()
        }
    }

    @Test
    fun readCodersUnchangedWithoutSnapshotIdPreservesCurrentSnapshot() {
        val wire = FakeWire()
        try {
            val existingCoder = checkNotNull(
                Coder.parse(
                    JSONObject()
                        .put("address", "orca_session_id:s-keep")
                        .put("state", "working")
                        .put("updatedAt", 100L),
                    "KeepProj",
                    localHost,
                ),
            )
            val coderLists = HashMap<String?, CoderList>()
            coderLists[null] = CoderList(
                snapshot = "snap-keep",
                rows = listOf(ProjectRow(null, listOf(existingCoder))),
            )
            val directory = BotDirectory(wire.client, coderLists = coderLists, onChange = {})
            seedHosts(directory, localHost)

            directory.loadCoders(includeRestartResumable = false)
            assertEquals(1, wire.sentFrames.size)
            val req = wire.sentFrames[0]
            assertEquals("snap-keep", req.getJSONObject("params").getString("afterSnapshotId"))

            wire.replyOk(req.getString("id"), JSONObject().put("unchanged", true))
            assertEquals("Must not retry when currentLast exists and snapshotId is omitted", 1, wire.sentFrames.size)
            assertEquals("snap-keep", coderLists[null]?.snapshot)
            assertEquals(listOf("s-keep"), directory.coders?.map { it.sessionId })
        } finally {
            wire.close()
        }
    }

    @Test
    fun readServerNonReadyClearsHostCachesAndRejectsStaleStatusGet() {
        var clock = 1_000L
        val wire = FakeWire()
        try {
            val coderLists = HashMap<String?, CoderList>()
            val directory = BotDirectory(wire.client, coderLists = coderLists, now = { clock }, onChange = {})

            // Round 1: srv-1 reports relay="ready", leaving its status.get in flight.
            val r1Start = wire.sentFrames.size
            directory.refresh()
            val r1Status = wire.sentFrames[r1Start]
            assertEquals("status.get", r1Status.getString("method"))
            wire.replyOk(
                r1Status.getString("id"),
                JSONObject().put("capabilities", JSONArray().put("mobile.desktop-relay.v1")),
            )
            val r1Hosts = wire.sentFrames.drop(r1Start).first { it.getString("method") == "mobileRelay.hosts.list" }
            wire.replyOk(
                r1Hosts.getString("id"),
                JSONObject().put(
                    "hosts",
                    JSONArray().put(
                        JSONObject().put("hostId", "srv-1").put("label", "Server").put("relay", "ready"),
                    ),
                ),
            )
            val staleRemoteStatus = wire.sentFrames.drop(r1Start)
                .first { it.getString("method") == "status.get" && it.optString("executionHost") == "srv-1" }

            // Advance past STUCK_MS so refresh() #2 runs while staleRemoteStatus is still pending,
            // then populate per-host caches at the new timestamp so TTL does not expire local entries.
            clock = 31_001L
            coderLists[null] = CoderList("snap-loc", emptyList())
            coderLists["srv-1"] = CoderList("snap-rem", emptyList())

            @Suppress("UNCHECKED_CAST")
            val pairedAsks = BotDirectory::class.java.getDeclaredField("pairedAsksByHost").apply { isAccessible = true }
                .get(directory) as MutableMap<String?, List<PairedServerAsk>>
            pairedAsks[null] = listOf(PairedServerAsk("ask-loc", "Mac", "bot-loc", "Local", "Allow?", null, false, 1, null))
            pairedAsks["srv-1"] = listOf(PairedServerAsk("ask-rem", "Server", "bot-rem", "Remote", "Allow?", null, false, 1, null))

            @Suppress("UNCHECKED_CAST")
            val workCounts = BotDirectory::class.java.getDeclaredField("workItemCounts").apply { isAccessible = true }
                .get(directory) as MutableMap<Triple<String?, String, String>, Pair<Long, Int>>
            workCounts[Triple(null, "repo-loc", "is:issue is:open")] = clock to 7
            workCounts[Triple("srv-1", "repo-rem", "is:issue is:open")] = clock to 4

            val warmStart = wire.sentFrames.size
            directory.loadBotRoster(remoteHost, allComputers = false) {}
            directory.loadBotRoster(localHost, allComputers = true) {}
            directory.loadBotRoster(localHost, allComputers = false) {}
            directory.loadBotAgentChoices(remoteHost, proposedName = "H") {}
            directory.loadBotAgentChoices(localHost, proposedName = "H") {}
            directory.loadBotImportSources(remoteHost) {}
            directory.loadBotImportSources(localHost) {}
            assertEquals(warmStart + 7, wire.sentFrames.size)
            wire.replyOk(wire.sentFrames[warmStart].getString("id"), JSONObject().put("bots", JSONArray().put(JSONObject().put("id", "r-rem").put("name", "r-rem"))))
            wire.replyOk(wire.sentFrames[warmStart + 1].getString("id"), JSONObject().put("bots", JSONArray().put(JSONObject().put("id", "r-all").put("name", "r-all"))))
            wire.replyOk(wire.sentFrames[warmStart + 2].getString("id"), JSONObject().put("bots", JSONArray().put(JSONObject().put("id", "r-loc").put("name", "r-loc"))))
            wire.replyOk(wire.sentFrames[warmStart + 3].getString("id"), JSONObject().put("agents", JSONArray().put("a-rem")).put("defaultAgent", "a-rem"))
            wire.replyOk(wire.sentFrames[warmStart + 4].getString("id"), JSONObject().put("agents", JSONArray().put("a-loc")).put("defaultAgent", "a-loc"))
            wire.replyOk(wire.sentFrames[warmStart + 5].getString("id"), JSONObject().put("sources", JSONArray().put(JSONObject().put("app", "s-rem").put("home", "/tmp").put("bots", JSONArray()))))
            wire.replyOk(wire.sentFrames[warmStart + 6].getString("id"), JSONObject().put("sources", JSONArray().put(JSONObject().put("app", "s-loc").put("home", "/tmp").put("bots", JSONArray()))))

            // Round 2: srv-1 stays in the hosts list (so pruneRemovedHosts keeps it) but turns non-ready.
            val r2Start = wire.sentFrames.size
            directory.refresh()
            val r2Status = wire.sentFrames[r2Start]
            wire.replyOk(
                r2Status.getString("id"),
                JSONObject().put(
                    "capabilities",
                    JSONArray()
                        .put("mobile.desktop-relay.v1")
                        .put("orchestration.client-agent-asks.v1"),
                ),
            )
            val r2Hosts = wire.sentFrames.drop(r2Start).first { it.getString("method") == "mobileRelay.hosts.list" }
            wire.replyOk(
                r2Hosts.getString("id"),
                JSONObject().put(
                    "hosts",
                    JSONArray().put(
                        JSONObject().put("hostId", "srv-1").put("label", "Server").put("relay", "offline"),
                    ),
                ),
            )

            assertTrue(directory.pairedAsks("srv-1").isEmpty())
            assertEquals(listOf("ask-loc"), directory.pairedAsks(null).map { it.messageId })
            assertTrue(workCounts.keys.none { it.first == "srv-1" })
            assertTrue(workCounts.containsKey(Triple(null, "repo-loc", "is:issue is:open")))
            assertFalse(coderLists.containsKey("srv-1"))
            assertEquals("snap-loc", coderLists[null]?.snapshot)

            val afterNonReady = wire.sentFrames.size
            directory.loadBotRoster(localHost, allComputers = false) {}
            directory.loadBotAgentChoices(localHost, proposedName = "H") {}
            directory.loadBotImportSources(localHost) {}
            assertEquals("Local metadata caches must stay warm", afterNonReady, wire.sentFrames.size)

            directory.loadBotRoster(remoteHost, allComputers = false) {}
            directory.loadBotRoster(localHost, allComputers = true) {}
            directory.loadBotAgentChoices(remoteHost, proposedName = "H") {}
            directory.loadBotImportSources(remoteHost) {}
            assertEquals(afterNonReady + 4, wire.sentFrames.size)

            // Late status.get reply for srv-1 from round 1 must be ignored.
            val beforeStaleReply = wire.sentFrames.size
            wire.replyOk(
                staleRemoteStatus.getString("id"),
                JSONObject().put("capabilities", JSONArray().put("bots.items.v1")),
            )
            assertEquals(beforeStaleReply, wire.sentFrames.size)
            assertTrue(directory.connectedHosts.none { it.id == "srv-1" })
        } finally {
            wire.close()
        }
    }

    @Test
    fun metadataCacheUsesSingleNextGenWithoutGenerationsMapAndRejectsStaleOnOk() {
        val wire = FakeWire()
        try {
            val directory = BotDirectory(wire.client, now = { 1_000L }, onChange = {})
            val cache = BotDirectory::class.java.getDeclaredField("botAgentChoicesCache").apply { isAccessible = true }.get(directory)
            val fields = cache.javaClass.declaredFields.map { it.name }
            assertFalse("MetadataCache must not retain a generations map", "generations" in fields)
            assertTrue("MetadataCache must use a single nextGen counter", "nextGen" in fields)
            val entries = cache.javaClass.getDeclaredField("entries").apply { isAccessible = true }.get(cache) as Map<*, *>
            val inFlight = cache.javaClass.getDeclaredField("inFlight").apply { isAccessible = true }.get(cache) as Map<*, *>
            val nextGenField = cache.javaClass.getDeclaredField("nextGen").apply { isAccessible = true }

            // Start two in-flight remote lookups.
            val start = wire.sentFrames.size
            directory.loadBotAgentChoices(remoteHost, proposedName = "stale-only") {}
            directory.loadBotAgentChoices(remoteHost, proposedName = "stale-replaced") {}
            val staleOnlyReq = wire.sentFrames[start]
            val staleReplacedReq = wire.sentFrames[start + 1]
            assertEquals(2, inFlight.size)

            // Trigger invalidateMatching { it.first == "srv-1" } via non-ready readServer().
            val refreshStart = wire.sentFrames.size
            directory.refresh()
            val statusReq = wire.sentFrames[refreshStart]
            wire.replyOk(
                statusReq.getString("id"),
                JSONObject().put("capabilities", JSONArray().put("mobile.desktop-relay.v1")),
            )
            val hostsReq = wire.sentFrames.drop(refreshStart).first { it.getString("method") == "mobileRelay.hosts.list" }
            wire.replyOk(
                hostsReq.getString("id"),
                JSONObject().put(
                    "hosts",
                    JSONArray().put(
                        JSONObject().put("hostId", "srv-1").put("label", "Server").put("relay", "offline"),
                    ),
                ),
            )
            assertTrue(inFlight.isEmpty())

            // Start a fresh request for stale-replaced while both old requests remain pending.
            val freshStart = wire.sentFrames.size
            directory.loadBotAgentChoices(remoteHost, proposedName = "stale-replaced") {}
            val freshReplacedReq = wire.sentFrames[freshStart]

            // Stale onOk replies must not populate entries or disturb the replacement in-flight entry.
            wire.replyOk(
                staleOnlyReq.getString("id"),
                JSONObject().put("agents", JSONArray().put("stale-1")).put("defaultAgent", "stale-1"),
            )
            wire.replyOk(
                staleReplacedReq.getString("id"),
                JSONObject().put("agents", JSONArray().put("stale-2")).put("defaultAgent", "stale-2"),
            )
            assertFalse(entries.containsKey("srv-1" to "stale-only"))
            assertFalse(entries.containsKey("srv-1" to "stale-replaced"))
            assertTrue(inFlight.containsKey("srv-1" to "stale-replaced"))

            val beforeRefetch = wire.sentFrames.size
            directory.loadBotAgentChoices(remoteHost, proposedName = "stale-only") {}
            assertEquals(beforeRefetch + 1, wire.sentFrames.size)

            // Fresh replacement reply populates cache cleanly.
            wire.replyOk(
                freshReplacedReq.getString("id"),
                JSONObject().put("agents", JSONArray().put("fresh-2")).put("defaultAgent", "fresh-2"),
            )
            val cachedValues = ArrayList<String?>()
            val beforeHit = wire.sentFrames.size
            directory.loadBotAgentChoices(remoteHost, proposedName = "stale-replaced") { cachedValues += it.defaultAgent }
            assertEquals(beforeHit, wire.sentFrames.size)
            assertEquals(listOf("fresh-2"), cachedValues)

            // Populate 70 local entries to exercise LRU eviction and confirm no generations field or stale inFlight.
            for (i in 0 until 70) {
                val frameIdx = wire.sentFrames.size
                directory.loadBotAgentChoices(localHost, proposedName = "lru-$i") {}
                wire.replyOk(
                    wire.sentFrames[frameIdx].getString("id"),
                    JSONObject().put("agents", JSONArray().put("a-$i")).put("defaultAgent", "a-$i"),
                )
            }
            assertEquals(64, entries.size)
            assertEquals(1, inFlight.size)
            assertTrue(inFlight.containsKey("srv-1" to "stale-only"))
            assertFalse("generations" in cache.javaClass.declaredFields.map { it.name })
            assertTrue((nextGenField.getLong(cache)) >= 74L)
        } finally {
            wire.close()
        }
    }

    @Test
    fun botsListAndChatTreeSkipMalformedEntriesViaParseOrNull() {
        val wire = FakeWire()
        try {
            val directory = BotDirectory(wire.client, now = { 1_000L }, onChange = {})
            directory.refresh()
            val statusReq = wire.sentFrames[0]
            assertEquals("status.get", statusReq.getString("method"))
            wire.replyOk(
                statusReq.getString("id"),
                JSONObject().put("capabilities", JSONArray().put("bots.items.v1")),
            )

            val botsListReq = wire.sentFrames.first { it.getString("method") == "bots.list" }
            wire.replyOk(
                botsListReq.getString("id"),
                JSONObject().put(
                    "bots",
                    JSONArray()
                        .put(JSONObject().put("id", "bad-no-name"))
                        .put(JSONObject().put("name", "No Id"))
                        .put(JSONObject().put("id", "   ").put("name", "Blank Id"))
                        .put(JSONObject().put("id", "bot-good").put("name", "Good Bot")),
                ),
            )
            assertEquals(listOf("bot-good"), directory.bots.map { it.bot.id })
            val chatTreeReqs = wire.sentFrames.filter { it.getString("method") == "bots.chatTree" }
            val ownerItemReqs = wire.sentFrames.filter { it.getString("method") == "bots.items.owner.list" }
            assertEquals(1, chatTreeReqs.size)
            assertEquals(1, ownerItemReqs.size)

            wire.replyOk(
                chatTreeReqs.single().getString("id"),
                JSONObject().put(
                    "chats",
                    JSONArray()
                        .put(JSONObject().put("title", "Missing Ids"))
                        .put(JSONObject().put("chatId", "   ").put("liveSessionId", JSONObject.NULL).put("title", "Blank Ids"))
                        .put(JSONObject().put("chatId", "c-home").put("title", "Home").put("origin", "home").put("lastActiveAt", 100L))
                        .put(JSONObject().put("liveSessionId", "s-side").put("title", "Side").put("origin", "manual").put("lastActiveAt", 200L)),
                ),
            )
            assertEquals(listOf("c-home", "s-side"), directory.bots.single().chats.map { it.sessionId })
        } finally {
            wire.close()
        }
    }
}
