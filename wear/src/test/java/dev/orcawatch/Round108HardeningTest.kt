package dev.orcawatch

import android.content.SharedPreferences
import dev.orcawatch.critter.shouldRescheduleOnPowerSaveChange
import dev.orcawatch.orca.ArtifactSummary
import dev.orcawatch.orca.Bot
import dev.orcawatch.orca.BotToolDetails
import dev.orcawatch.orca.DirectEndpointsResult
import dev.orcawatch.orca.FileStatInfo
import dev.orcawatch.orca.GitHubProjectWorkItemDetail
import dev.orcawatch.orca.GitHubWorkItemBrief
import dev.orcawatch.orca.Host
import dev.orcawatch.orca.LinearIssueAttachmentSummary
import dev.orcawatch.orca.MarkdownSaveTabResult
import dev.orcawatch.orca.MarkdownTabDocument
import dev.orcawatch.orca.McpServerDetails
import dev.orcawatch.orca.NativeChatTranscriptMessage
import dev.orcawatch.orca.SlackMirrorState
import dev.orcawatch.orca.VaultSession
import dev.orcawatch.orca.antigravityListParams
import dev.orcawatch.orca.buildClearOrcaHookTrustParams
import dev.orcawatch.orca.buildCreateTerminalTabParams
import dev.orcawatch.orca.buildMarkdownSaveTabParams
import dev.orcawatch.orca.buildNativeChatSessionParams
import dev.orcawatch.orca.buildUpsertTerminalQuickCommandParams
import dev.orcawatch.orca.earlierOperationsParams
import dev.orcawatch.orca.isRasterDataUrl
import dev.orcawatch.orca.parseRemoteCommitUrl
import dev.orcawatch.orca.prepareVaultHandoffParams
import java.lang.reflect.Proxy
import java.math.BigDecimal
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class Round108HardeningTest {

    // -----------------------------------------------------------------------
    // 1. URL scheme validation across Round93/94/96/97/99 models
    // -----------------------------------------------------------------------

    @Test
    fun artifactSummaryAndGitHubAndLinearAndCommitUrlsEnforceWebSchemes() {
        val validArtifact = ArtifactSummary.parse(
            JSONObject()
                .put("shareUrl", "https://orca.example/a/1")
                .put("artifact", JSONObject().put("slug", "s1").put("sourceContentType", "text/html")),
        )
        assertEquals("https://orca.example/a/1", validArtifact?.shareUrl)

        val unsafeWebUrls = listOf(
            "javascript:alert(1)",
            "data:text/html,<script>x</script>",
            "file:///etc/passwd",
            "https://user:pass@orca.example/a/1",
            "https://orca.example/\u202Ea",
            "https://orca.example/\na",
            "ws://orca.example/ws",
            "ssh://git@github.com/org/repo",
        )
        for (bad in unsafeWebUrls) {
            assertNull(
                "ArtifactSummary should reject $bad",
                ArtifactSummary.parse(
                    JSONObject()
                        .put("shareUrl", bad)
                        .put("artifact", JSONObject().put("slug", "s1").put("sourceContentType", "text/html")),
                ),
            )
            val ghItem = GitHubWorkItemBrief.parse(
                JSONObject().put("number", 7).put("type", "issue").put("title", "Bug").put("url", bad),
            )
            assertNotNull(ghItem)
            assertNull("GitHubWorkItemBrief should drop unsafe url $bad", ghItem!!.url)

            assertNull(
                "LinearIssueAttachmentSummary must not leak unsafe url $bad into title",
                LinearIssueAttachmentSummary.parse(JSONObject().put("url", bad)),
            )
            val linearWithTitle = LinearIssueAttachmentSummary.parse(
                JSONObject().put("title", "Spec").put("url", bad),
            )
            assertEquals("Spec", linearWithTitle?.title)
            assertNull(linearWithTitle?.url)

            val projItem = GitHubProjectWorkItemDetail.parse(
                JSONObject().put("number", 9).put("type", "pr").put("title", "Fix").put("url", bad),
            )
            assertNotNull(projItem)
            assertNull("GitHubProjectWorkItemDetail should drop unsafe url $bad", projItem!!.url)

            assertNull(
                "parseRemoteCommitUrl should reject $bad",
                parseRemoteCommitUrl(JSONObject().put("value", bad)),
            )
        }

        assertEquals(
            "https://github.com/org/repo/issues/7",
            GitHubWorkItemBrief.parse(
                JSONObject()
                    .put("number", 7)
                    .put("type", "issue")
                    .put("title", "Bug")
                    .put("url", "https://github.com/org/repo/issues/7"),
            )?.url,
        )
        assertEquals(
            LinearIssueAttachmentSummary(title = "https://linear.app/doc/1", url = "https://linear.app/doc/1"),
            LinearIssueAttachmentSummary.parse(JSONObject().put("url", "https://linear.app/doc/1")),
        )
        assertEquals(
            "https://github.com/org/repo/pull/9",
            GitHubProjectWorkItemDetail.parse(
                JSONObject()
                    .put("item", JSONObject().put("number", 9).put("type", "pr").put("title", "Fix").put("url", "javascript:alert(1)"))
                    .put("url", "https://github.com/org/repo/pull/9"),
            )?.url,
        )
        assertEquals(
            "https://github.com/org/repo/commit/abc123",
            parseRemoteCommitUrl(JSONObject().put("value", "https://github.com/org/repo/commit/abc123")),
        )
    }

    @Test
    fun mcpAndBotToolAndDirectEndpointsEnforceAllowedSchemes() {
        for (okUrl in listOf("http://localhost:8080/mcp", "https://mcp.example/v1", "ws://localhost:9000/ws", "wss://mcp.example/ws")) {
            val mcp = McpServerDetails.parse(JSONObject().put("id", "m1").put("name", "Docs").put("url", okUrl))
            assertEquals(okUrl, mcp?.url)
            val tool = BotToolDetails.parse(JSONObject().put("name", "Docs").put("url", okUrl))
            assertEquals(okUrl, tool?.url)
        }

        for (badUrl in listOf("javascript:alert(1)", "file:///tmp/mcp", "ftp://example.com/mcp", "https://user:pass@example.com/mcp")) {
            assertNull(McpServerDetails.parse(JSONObject().put("id", "m1").put("name", "Docs").put("url", badUrl)))
            assertNull(BotToolDetails.parse(JSONObject().put("name", "Docs").put("url", badUrl)))
            val mcpCmd = McpServerDetails.parse(
                JSONObject().put("id", "m1").put("name", "Docs").put("command", "npx").put("url", badUrl),
            )
            assertNull(mcpCmd?.url)
        }

        val direct = DirectEndpointsResult.parse(
            JSONObject()
                .put("v", 1)
                .put(
                    "endpoints",
                    JSONArray()
                        .put("ws://127.0.0.1:4000/rpc")
                        .put("wss://relay.example.com/rpc")
                        .put("http://127.0.0.1:4000/rpc")
                        .put("https://relay.example.com/rpc")
                        .put("javascript:alert(1)")
                        .put("wss://user:pass@relay.example.com/rpc"),
                ),
        )
        assertEquals(
            DirectEndpointsResult(1, listOf("ws://127.0.0.1:4000/rpc", "wss://relay.example.com/rpc")),
            direct,
        )
    }

    // -----------------------------------------------------------------------
    // 2. Round95Models optionalNonNegativeTimestamp
    // -----------------------------------------------------------------------

    @Test
    fun round95OptionalNonNegativeTimestampTruncatesFractionalEpochMsAndRejectsOverflowBigDecimals() {
        assertEquals(
            1L,
            FileStatInfo.parse(JSONObject().put("size", 10L).put("isDirectory", false).put("mtime", BigDecimal("1.5")))?.mtime,
        )
        assertEquals(
            0L,
            FileStatInfo.parse(
                JSONObject().put("size", 10L).put("isDirectory", false).put("mtime", BigDecimal("1e-1000000")),
            )?.mtime,
        )
        assertNull(
            FileStatInfo.parse(
                JSONObject().put("size", 10L).put("isDirectory", false).put("mtime", BigDecimal("1e1000000")),
            )?.mtime,
        )
        assertNull(
            FileStatInfo.parse(
                JSONObject().put("size", 10L).put("isDirectory", false).put("mtime", BigDecimal("9223372036854775808")),
            )?.mtime,
        )
        assertNull(
            FileStatInfo.parse(
                JSONObject().put("size", 10L).put("isDirectory", false).put("ctime", 9223372036854775808.0),
            )?.ctime,
        )
        assertEquals(
            1234L,
            FileStatInfo.parse(
                JSONObject().put("size", 10L).put("isDirectory", false).put("mtime", BigDecimal("1234.0")),
            )?.mtime,
        )
    }

    // -----------------------------------------------------------------------
    // 3. Round99Models exact longs, lone surrogates, control chars, length caps
    // -----------------------------------------------------------------------

    @Test
    fun round99ExactNonNegativeLongRejectsTwoTo63() {
        val msg = NativeChatTranscriptMessage.parse(
            JSONObject()
                .put("id", "m1")
                .put("role", "assistant")
                .put("text", "hi")
                .put("timestamp", 9223372036854775808.0)
                .put("transcriptOrder", 1700000000000.0),
        )
        assertNotNull(msg)
        assertNull(msg!!.timestamp)
        assertEquals(1700000000000L, msg.transcriptOrder)
    }

    @Test
    fun round99MarkdownSaveTabHandlesLoneSurrogateUtf8LimitAndValidation() {
        val atLimit = "\uD800".repeat(87_381) // 87,381 * 3 = 262,143 bytes <= 262,144
        val overLimit = "\uD800".repeat(87_382) // 87,382 * 3 = 262,146 bytes > 262,144
        assertNotNull(buildMarkdownSaveTabParams("/repo", "tab-1", "v1", atLimit))
        assertNull(buildMarkdownSaveTabParams("/repo", "tab-1", "v1", overLimit))

        assertNull(buildMarkdownSaveTabParams("/repo\u0000", "tab-1", "v1", "ok"))
        assertNull(buildMarkdownSaveTabParams("/repo", "tab\n1", "v1", "ok"))
        assertNull(buildMarkdownSaveTabParams("/repo", "tab-1", "v\u202E1", "ok"))
        assertNull(buildMarkdownSaveTabParams("w".repeat(4_097), "tab-1", "v1", "ok"))
        assertNull(buildMarkdownSaveTabParams("/repo", "t".repeat(513), "v1", "ok"))
        assertNull(buildMarkdownSaveTabParams("/repo", "tab-1", "v".repeat(513), "ok"))
    }

    @Test
    fun round99BuildersEnforceControlCharsAndLengthCaps() {
        assertNotNull(buildNativeChatSessionParams("a".repeat(256), "s".repeat(512), transcriptPath = "p".repeat(4_096)))
        assertNull(buildNativeChatSessionParams("a".repeat(257), "s1"))
        assertNull(buildNativeChatSessionParams("agent", "s".repeat(513)))
        assertNull(buildNativeChatSessionParams("agent", "s1", transcriptPath = "p".repeat(4_097)))

        val multilineQuick = buildUpsertTerminalQuickCommandParams("id-1", "Build", "echo hi\n\tprintf ok")
        assertNotNull(multilineQuick)
        assertEquals("echo hi\n\tprintf ok", multilineQuick!!.getJSONObject("mutation").getJSONObject("command").getString("command"))
        assertNotNull(buildUpsertTerminalQuickCommandParams("i".repeat(80), "l".repeat(80), "c".repeat(4_000), repoId = "r".repeat(200)))
        assertNull(buildUpsertTerminalQuickCommandParams("i".repeat(81), "Build", "echo hi"))
        assertNull(buildUpsertTerminalQuickCommandParams("id-1", "l".repeat(81), "echo hi"))
        assertNull(buildUpsertTerminalQuickCommandParams("id-1", "Build", "c".repeat(4_001)))
        assertNull(buildUpsertTerminalQuickCommandParams("id-1", "Build", "echo hi", repoId = "r".repeat(201)))

        assertNotNull(buildClearOrcaHookTrustParams("r".repeat(256)))
        assertNull(buildClearOrcaHookTrustParams("r".repeat(257)))
        assertNull(buildClearOrcaHookTrustParams("__proto__"))
        assertNull(buildClearOrcaHookTrustParams("constructor"))
        assertNull(buildClearOrcaHookTrustParams("prototype"))

        assertNotNull(buildCreateTerminalTabParams("w".repeat(4_096), shell = "s".repeat(256)))
        assertNull(buildCreateTerminalTabParams("w".repeat(4_097)))
        assertNull(buildCreateTerminalTabParams("/repo", shell = "s".repeat(257)))

        for (ctrl in listOf("\u0000", "\n", "\u202E")) {
            assertNull(buildNativeChatSessionParams("ag${ctrl}", "s1"))
            assertNull(buildNativeChatSessionParams("agent", "s${ctrl}1"))
            assertNull(buildNativeChatSessionParams("agent", "s1", transcriptPath = "/p${ctrl}"))

            assertNull(buildUpsertTerminalQuickCommandParams("id${ctrl}", "Build", "echo hi"))
            assertNull(buildUpsertTerminalQuickCommandParams("id-1", "Build${ctrl}", "echo hi"))
            assertNull(buildUpsertTerminalQuickCommandParams("id-1", "Build", "echo hi", repoId = "r${ctrl}"))

            assertNull(buildClearOrcaHookTrustParams("repo${ctrl}"))

            assertNull(buildCreateTerminalTabParams("/repo${ctrl}"))
            assertNull(buildCreateTerminalTabParams("/repo", shell = "zsh${ctrl}"))
        }
        assertNull(buildUpsertTerminalQuickCommandParams("id-1", "Build", "echo\u0000hi"))
        assertNull(buildUpsertTerminalQuickCommandParams("id-1", "Build", "echo\u202Ehi"))
        assertNull(buildUpsertTerminalQuickCommandParams("id-1", "Build\n", "echo hi"))
        assertNull(buildUpsertTerminalQuickCommandParams("id-1", "Build\t", "echo hi"))
    }

    // -----------------------------------------------------------------------
    // 4. P3 checks
    // -----------------------------------------------------------------------

    @Test
    fun p3SlackMirrorEarlierOpsAntigravityVaultHandoffRasterDataAndMarkdownVersions() {
        val validMirror = SlackMirrorState.parse(JSONObject().put("status", JSONObject().put("channelName", "ops")))
        assertEquals("ops", validMirror?.channelName)
        assertNull(
            SlackMirrorState.parse(JSONObject().put("status", JSONObject().put("channelName", "c".repeat(201))))?.channelName,
        )
        for (ctrl in listOf("\u0000", "\n", "\u202E")) {
            assertNull(
                SlackMirrorState.parse(JSONObject().put("status", JSONObject().put("channelName", "ops${ctrl}")))?.channelName,
            )
            assertNull(earlierOperationsParams("s${ctrl}", listOf("op-1"), 10L))
            assertNull(earlierOperationsParams("s1", listOf("op${ctrl}"), 10L))
            assertNull(earlierOperationsParams("s1", listOf("op-1"), 10L, epoch = "e${ctrl}"))
            assertThrows(IllegalArgumentException::class.java) {
                antigravityListParams(runtime = "wsl", wslDistro = "Ubuntu${ctrl}")
            }
        }
        assertEquals(
            JSONArray(listOf("op-1", "op-2")).toString(),
            earlierOperationsParams("s1", listOf("op-1", "op-1", "op-2"), 10L, epoch = "e1")!!
                .getJSONArray("operationIds")
                .toString(),
        )
        assertEquals("Ubuntu", antigravityListParams(runtime = "wsl", wslDistro = " Ubuntu ").getString("wslDistro"))
        assertFalse(antigravityListParams(runtime = "host", wslDistro = "ignored\u0000").has("wslDistro"))
        assertThrows(IllegalArgumentException::class.java) {
            antigravityListParams(runtime = "wsl", wslDistro = "d".repeat(256))
        }

        val host = Host(null, "Mac")
        val okSession = VaultSession(
            host = host,
            id = "sess-1",
            agent = "claude",
            title = "Work",
            folder = "app",
            branch = "main",
            model = null,
            messageCount = 1,
            updatedAt = 1L,
            filePath = "/tmp/sess.jsonl",
            cwd = "/repo",
        )
        assertNotNull(prepareVaultHandoffParams(okSession))
        assertNull(prepareVaultHandoffParams(okSession.copy(agent = "claude\u0000")))
        assertNull(prepareVaultHandoffParams(okSession.copy(filePath = "/tmp/sess\u202E.jsonl")))
        val scrubbed = prepareVaultHandoffParams(okSession.copy(id = "sess\n1", cwd = "/repo\u0000"))!!
        assertFalse(scrubbed.has("sessionId"))
        assertTrue(scrubbed.isNull("cwd"))

        assertTrue(isRasterDataUrl("data:image/png;base64,iVBORw=="))
        for (badData in listOf(
            "data:image/png;base64,",
            "data:image/png;base64,   \t\n",
            "data:image/png;base64,\u200B\u202E",
            "data:image/png;base64,\u0000",
            "data:image/svg+xml;base64,PHN2Zz4=",
        )) {
            assertFalse("Expected isRasterDataUrl=false for $badData", isRasterDataUrl(badData))
        }

        for (nonFinite in listOf(Double.NaN, Double.POSITIVE_INFINITY, Double.NEGATIVE_INFINITY)) {
            val jsonWithNonFinite = object : JSONObject() {
                override fun opt(name: String?): Any? =
                    if (name == "version") nonFinite else super.opt(name)
            }.put("tabId", "t1").put("content", "hi").put("version", "placeholder")
            val doc = MarkdownTabDocument.parse(jsonWithNonFinite)
            assertNotNull(doc)
            assertNull("MarkdownTabDocument should drop non-finite version $nonFinite", doc!!.version)

            assertNull(
                "MarkdownSaveTabResult should reject non-finite version $nonFinite",
                MarkdownSaveTabResult.parse(jsonWithNonFinite),
            )
        }
        assertEquals(
            "42",
            MarkdownTabDocument.parse(JSONObject().put("tabId", "t1").put("content", "hi").put("version", 42))?.version,
        )
        assertEquals(
            "v2",
            MarkdownSaveTabResult.parse(JSONObject().put("tabId", "t1").put("content", "hi").put("version", "v2"))?.version,
        )
    }

    // -----------------------------------------------------------------------
    // 5. Background.kt pure helpers
    // -----------------------------------------------------------------------

    @Test
    fun alertsKeysRequestCodesAndCollisionSafetyWork() {
        assertEquals("FB".hashCode(), "Ea".hashCode())
        val fb = Deed(Target("null/b", "Title", "s1", null, 0, said = "FB"), text = "ok", requestId = "req-1")
        val ea = Deed(Target("null/b", "Title", "s1", null, 0, said = "Ea"), text = "ok", requestId = "req-2")
        assertEquals(Alerts.answerRequestCode(fb, "ok"), Alerts.answerRequestCode(ea, "ok"))
        assertNotEquals(Alerts.answerDataKey(fb, "ok"), Alerts.answerDataKey(ea, "ok"))
        assertEquals("answer:2:FB:ok", Alerts.answerDataKey(fb, "ok"))
        assertEquals("answer:2:Ea:ok", Alerts.answerDataKey(ea, "ok"))

        val noSaid = Deed(Target("null/b", "Title", "s1", null, 0, said = null), text = "go", requestId = "req-99")
        assertEquals("req-99 go".hashCode(), Alerts.answerRequestCode(noSaid, "go"))
        assertEquals("answer:6:req-99:go", Alerts.answerDataKey(noSaid, "go"))

        val amb1 = Deed(Target("null/b", "Title", "s1", null, 0, said = "a:b"), text = "ok", requestId = "r1")
        val amb2 = Deed(Target("null/b", "Title", "s1", null, 0, said = "a"), text = "ok", requestId = "r2")
        assertNotEquals(Alerts.answerDataKey(amb1, "c"), Alerts.answerDataKey(amb2, "b:c"))

        assertEquals("open:key:summary", Alerts.openingDataKey(3, Target("null/b", "T", null, null, 0, said = "s1"), key = "summary"))
        assertEquals("open:said:s1", Alerts.openingDataKey(3, Target("null/b", "T", null, null, 0, said = "s1")))
        assertEquals("open:code:42", Alerts.openingDataKey(42, null))
    }

    @Test
    fun workServiceClampGroupSummaryNotSentAndRunTrackedStartWork() {
        assertEquals(1L, WorkService.clampNewsAwakeMs(Long.MIN_VALUE))
        assertEquals(1L, WorkService.clampNewsAwakeMs(-5L))
        assertEquals(1L, WorkService.clampNewsAwakeMs(0L))
        assertEquals(1L, WorkService.clampNewsAwakeMs(1L))
        assertEquals(500L, WorkService.clampNewsAwakeMs(500L))
        assertEquals(60_000L, WorkService.clampNewsAwakeMs(60_000L))
        assertEquals(60_000L, WorkService.clampNewsAwakeMs(60_001L))
        assertEquals(60_000L, WorkService.clampNewsAwakeMs(Long.MAX_VALUE))

        assertFalse(shouldShowGroupSummary(0))
        assertFalse(shouldShowGroupSummary(1))
        assertTrue(shouldShowGroupSummary(2))
        assertTrue(shouldShowGroupSummary(5))

        val tracked = LinkedHashMap<String, String?>()
        assertEquals(emptyList<String>(), recordNotSent(tracked, "t1", "s1", maxTracked = 2))
        assertEquals(emptyList<String>(), recordNotSent(tracked, "t2", "s2", maxTracked = 2))
        // Touching t1 moves it to newest, so adding t3 evicts t2.
        assertEquals(emptyList<String>(), recordNotSent(tracked, "t1", "s1", maxTracked = 2))
        assertEquals(listOf("t2"), recordNotSent(tracked, "t3", "s1", maxTracked = 2))
        assertEquals(listOf("t1"), takeNotSentForSaid(tracked, "s1", excludeTag = "t3"))
        assertEquals(setOf("t3"), tracked.keys)

        val pending = LinkedHashSet<Long>()
        assertTrue(runTrackedStart(1L, pending, launch = { assertTrue(it in pending) }))
        assertTrue(1L in pending)

        var failure: RuntimeException? = null
        val ok = runTrackedStart(
            gen = 2L,
            pending = pending,
            launch = {
                assertTrue(it in pending)
                throw IllegalStateException("blocked")
            },
            onFailure = { failure = it },
        )
        assertFalse(ok)
        assertFalse(2L in pending)
        assertTrue(failure is IllegalStateException)
    }

    // -----------------------------------------------------------------------
    // 6. Hub.kt, OrcaLink.kt, and Stage.kt pure helpers
    // -----------------------------------------------------------------------

    @Test
    fun nextToldKeysPruneTasksAndNextKnownHostsEnforceCapsAndTtl() {
        assertEquals(emptySet<String>(), nextToldKeys(setOf("a"), emptySet(), setOf("b"), maxTold = 0) { false })
        assertEquals(emptySet<String>(), nextToldKeys(setOf("a"), emptySet(), setOf("b"), maxTold = -3) { false })
        assertEquals(
            setOf("k3", "k4"),
            nextToldKeys(setOf("old"), emptySet(), setOf("k1", "k2", "k3", "k4"), maxTold = 2) { false },
        )
        val pruned = nextToldKeys(
            told = setOf("covered-1", "uncovered-1", "uncovered-2", "gone-1"),
            gone = setOf("gone-1"),
            keys = setOf("new-1"),
            maxTold = 2,
            covers = { it.startsWith("covered") },
        )
        assertEquals(2, pruned.size)
        assertEquals(setOf("new-1", "uncovered-2"), pruned)

        val bot = Bot(Host(null, "Mac"), "b1", "Bot", paused = false, asksBeforeActing = false)
        val now = 10_000_000L
        val ttl = 1_000L
        val ttlTasks = LinkedHashMap<String, Task>()
        ttlTasks["expired"] = Task(bot, "Expired", null, "s1", "m1", createdAt = now - ttl - 1L)
        ttlTasks["boundary"] = Task(bot, "Boundary", null, "s2", "m2", createdAt = now - ttl)
        assertTrue(pruneTasks(ttlTasks, now, maxTasks = 50, ttlMs = ttl))
        assertFalse(ttlTasks.containsKey("expired"))
        assertTrue(ttlTasks.containsKey("boundary"))

        val tasks = LinkedHashMap<String, Task>()
        tasks["legacy"] = Task(bot, "Legacy", null, "s0", "m0", createdAt = 0L)
        tasks["expired"] = Task(bot, "Expired", null, "s1", "m1", createdAt = now - ttl - 1L)
        tasks["boundary"] = Task(bot, "Boundary", null, "s2", "m2", createdAt = now - ttl)
        for (i in 1..53) {
            tasks["t$i"] = Task(bot, "T$i", null, "s-$i", "m-$i", createdAt = now + i)
        }
        assertTrue(pruneTasks(tasks, now, maxTasks = 50, ttlMs = ttl))
        assertEquals(50, tasks.size)
        assertFalse(tasks.containsKey("expired"))
        assertFalse(tasks.containsKey("boundary"))
        assertFalse(tasks.containsKey("legacy"))
        assertTrue(tasks.containsKey("t53"))

        // Legacy timestamp is stamped once and not re-stamped on subsequent prunes.
        val legacyOnly = LinkedHashMap<String, Task>()
        legacyOnly["legacy"] = Task(bot, "Legacy", null, "s0", "m0", createdAt = 0L)
        assertTrue(pruneTasks(legacyOnly, now, maxTasks = 50, ttlMs = ttl))
        assertEquals(now, legacyOnly["legacy"]!!.createdAt)
        assertFalse(pruneTasks(legacyOnly, now + 10L, maxTasks = 50, ttlMs = ttl))
        assertEquals(now, legacyOnly["legacy"]!!.createdAt)

        val existingHosts = (1..70).map { "old-$it" }.toSet()
        val mergedHosts = nextKnownHosts(existingHosts, active = listOf("act-1", "act-2"), maxHosts = 64)
        assertEquals(64, mergedHosts.size)
        assertTrue("act-1" in mergedHosts && "act-2" in mergedHosts)
        assertFalse("old-1" in mergedHosts)
        assertTrue("old-70" in mergedHosts)
        val manyActive = (1..80).map { "act-$it" }
        assertEquals((17..80).map { "act-$it" }.toSet(), nextKnownHosts(existingHosts, manyActive, maxHosts = 64))
        assertEquals(emptySet<String>(), nextKnownHosts(existingHosts, manyActive, maxHosts = 0))
    }

    @Test
    fun safePrefHelpersRecoverFromClassCastExceptionAndReturnImmutableSetCopy() {
        val rawSet = mutableSetOf("a", "b")
        val prefs = fakeSharedPreferences(
            values = mapOf(
                "str" to "hello",
                "badStr" to 123,
                "set" to rawSet,
                "badSet" to "not-a-set",
                "bool" to true,
                "badBool" to "not-a-bool",
            ),
        )

        assertEquals("hello", safeStringPref(prefs, "str", "fallback"))
        assertEquals("fallback", safeStringPref(prefs, "badStr", "fallback"))
        assertNull(safeStringPref(prefs, "badStr"))

        val readSet = safeStringSetPref(prefs, "set")
        rawSet.add("mutated")
        assertEquals(setOf("a", "b"), readSet)
        assertEquals(emptySet<String>(), safeStringSetPref(prefs, "badSet"))

        assertTrue(safeBooleanPref(prefs, "bool", false))
        assertFalse(safeBooleanPref(prefs, "badBool", false))
        assertTrue(safeBooleanPref(prefs, "badBool", true))
    }

    @Test
    fun shouldRescheduleOnPowerSaveChangeOnlyWhenLeavingPowerSaveWhileTicking() {
        assertTrue(shouldRescheduleOnPowerSaveChange(powerSave = false, shouldTick = true))
        assertFalse(shouldRescheduleOnPowerSaveChange(powerSave = false, shouldTick = false))
        assertFalse(shouldRescheduleOnPowerSaveChange(powerSave = true, shouldTick = true))
        assertFalse(shouldRescheduleOnPowerSaveChange(powerSave = true, shouldTick = false))
    }

    private fun fakeSharedPreferences(values: Map<String, Any?>): SharedPreferences =
        Proxy.newProxyInstance(
            SharedPreferences::class.java.classLoader,
            arrayOf(SharedPreferences::class.java),
        ) { _, method, args ->
            val key = args?.getOrNull(0) as? String
            when (method.name) {
                "getString" -> {
                    val value = values[key]
                    when {
                        !values.containsKey(key) -> args?.getOrNull(1)
                        value == null || value is String -> value
                        else -> throw ClassCastException("Expected String for $key")
                    }
                }
                "getStringSet" -> {
                    val value = values[key]
                    when {
                        !values.containsKey(key) -> args?.getOrNull(1)
                        value == null || value is Set<*> -> value
                        else -> throw ClassCastException("Expected Set for $key")
                    }
                }
                "getBoolean" -> {
                    val value = values[key]
                    when {
                        !values.containsKey(key) -> args?.getOrNull(1)
                        value is Boolean -> value
                        else -> throw ClassCastException("Expected Boolean for $key")
                    }
                }
                else -> throw UnsupportedOperationException("Unexpected SharedPreferences call: ${method.name}")
            }
        } as SharedPreferences
}
