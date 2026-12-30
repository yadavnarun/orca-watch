package dev.orcawatch.orca

import java.time.Instant
import java.util.Base64
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class Round98ModelsTest {

    // -----------------------------------------------------------------------
    // 1. Capability constants
    // -----------------------------------------------------------------------

    @Test
    fun capabilityConstantsMatchOrcaContract() {
        assertEquals("bots.offer-answer.v1", BOTS_OFFER_ANSWER_CAP)
        assertEquals("files.readDocPreview", FILES_READ_DOC_PREVIEW_CAP)
        assertEquals("files.pathsExist", FILES_PATHS_EXIST_CAP)
        assertEquals("agent-session.staged-target-selection.v1", STAGED_TARGET_SELECTION_CAP)
        assertEquals("native-chat.text-attachment-read.v1", TEXT_ATTACHMENT_READ_CAP)
        assertEquals("agent-session.live-text-viewer.v1", LIVE_TEXT_VIEWER_CAP)
        assertEquals("Dismiss", BOT_OFFER_DISMISS_ANSWER)
        assertEquals("Import all of it.", BOT_IMPORT_ACCEPT_ANSWER)
    }

    // -----------------------------------------------------------------------
    // 2. Cluster A: bots.* (7 RPCs)
    // -----------------------------------------------------------------------

    @Test
    fun botOwnWorkResultParsesChatsAndOthersWorkSummaries() {
        val parsed = BotOwnWorkResult.parse(
            JSONObject(
                """
                {
                  "chats": {
                    "bot-1": [
                      { "paneKey": "chat:sess-1", "title": "  Review PR  " },
                      { "paneKey": "chat:sess-2" },
                      { "title": "Missing paneKey" }
                    ],
                    "bot-empty": [
                      { "paneKey": "   " }
                    ],
                    "   ": [
                      { "paneKey": "chat:ignored", "title": "Ignored" }
                    ]
                  },
                  "othersWork": {
                    "bot-1": {
                      "chatIds": ["c1", "c2"],
                      "paneKeys": ["p1", "p2", "p3"],
                      "dispatchIds": ["d1"],
                      "workspaces": [{ "key": "wt:1" }, { "key": "wt:2", "environmentId": "env-1" }],
                      "automationIds": []
                    },
                    "bot-counts": {
                      "chatCount": 4,
                      "paneCount": 2,
                      "dispatchCount": -1,
                      "workspaceCount": 1,
                      "automationCount": 3
                    }
                  }
                }
                """,
            ),
        )
        assertEquals(
            mapOf(
                "bot-1" to listOf(
                    BotOwnSideChat(paneKey = "chat:sess-1", title = "Review PR"),
                    BotOwnSideChat(paneKey = "chat:sess-2", title = ""),
                ),
            ),
            parsed.chatsByBot,
        )
        assertEquals(
            mapOf(
                "bot-1" to BotOthersWorkSummary(
                    chatCount = 2,
                    paneCount = 3,
                    dispatchCount = 1,
                    workspaceCount = 2,
                    automationCount = 0,
                ),
                "bot-counts" to BotOthersWorkSummary(
                    chatCount = 4,
                    paneCount = 2,
                    dispatchCount = 0,
                    workspaceCount = 1,
                    automationCount = 3,
                ),
            ),
            parsed.othersWorkByBot,
        )
    }

    @Test
    fun botAvatarReadResultHandlesPresentNullAndBlankPng() {
        val present = BotAvatarReadResult.parse(JSONObject("""{"png":"  iVBORw0KGgo=  "}"""))
        assertTrue(present.hasAvatar)
        assertEquals("iVBORw0KGgo=", present.pngBase64)

        val empty = BotAvatarReadResult.parse(JSONObject("""{"png":null}"""))
        assertFalse(empty.hasAvatar)
        assertNull(empty.pngBase64)

        val blank = BotAvatarReadResult.parse(JSONObject("""{"png":"   "}"""))
        assertFalse(blank.hasAvatar)
        assertNull(blank.pngBase64)
    }

    @Test
    fun botShareStatusResultParsesOkWithIsoAndEpochTimestampsAndErrors() {
        val createdIso = "2026-10-01T12:34:56Z"
        val pinnedIso = "2026-10-02T08:00:00Z"
        val ok = BotShareStatusResult.parse(
            JSONObject(
                """
                {
                  "status": "ok",
                  "value": [
                    {
                      "id": "share-1",
                      "url": "https://orca.example/s/1",
                      "name": "bot-abc",
                      "canonical": true,
                      "createdAt": "$createdIso",
                      "pinnedPublishedAt": "$pinnedIso"
                    },
                    {
                      "id": "share-2",
                      "url": "https://orca.example/s/2",
                      "name": "bot-def",
                      "createdAt": 1700000000000,
                      "pinnedPublishedAt": "not-a-date"
                    },
                    {
                      "id": "missing-url",
                      "name": "bot-bad"
                    }
                  ]
                }
                """,
            ),
        )
        assertEquals("ok", ok.status)
        assertNull(ok.error)
        assertEquals(
            listOf(
                BotOwnedShare(
                    id = "share-1",
                    url = "https://orca.example/s/1",
                    name = "bot-abc",
                    canonical = true,
                    createdAt = Instant.parse(createdIso).toEpochMilli(),
                    pinnedPublishedAt = Instant.parse(pinnedIso).toEpochMilli(),
                ),
                BotOwnedShare(
                    id = "share-2",
                    url = "https://orca.example/s/2",
                    name = "bot-def",
                    canonical = false,
                    createdAt = 1_700_000_000_000L,
                    pinnedPublishedAt = null,
                ),
            ),
            ok.shares,
        )

        val unconfigured = BotShareStatusResult.parse(
            JSONObject("""{"status":"unconfigured","message":"Cloud sharing disabled"}"""),
        )
        assertEquals("unconfigured", unconfigured.status)
        assertTrue(unconfigured.shares.isEmpty())
        assertEquals("Cloud sharing disabled", unconfigured.error)

        val reconnect = BotShareStatusResult.parse(JSONObject("""{"status":"reconnect-required"}"""))
        assertEquals("reconnect-required", reconnect.status)
        assertNull(reconnect.error)
    }

    @Test
    fun botRequestOutcomeResultParsesAllFields() {
        val parsed = BotRequestOutcomeResult.parse(
            JSONObject(
                """
                {
                  "outcome": "answered",
                  "answer": "All checks passed.",
                  "mailIds": ["m1", "  ", "m2"],
                  "chatId": "sess-9",
                  "botName": "OpsBot",
                  "delivered": true
                }
                """,
            ),
        )
        assertEquals("answered", parsed.outcome)
        assertEquals("All checks passed.", parsed.answer)
        assertEquals(listOf("m1", "m2"), parsed.mailIds)
        assertEquals("sess-9", parsed.chatId)
        assertEquals("OpsBot", parsed.botName)
        assertTrue(parsed.delivered)

        val pending = BotRequestOutcomeResult.parse(
            JSONObject("""{"outcome":null,"answer":null,"mailIds":[],"chatId":null}"""),
        )
        assertNull(pending.outcome)
        assertNull(pending.answer)
        assertTrue(pending.mailIds.isEmpty())
        assertNull(pending.chatId)
        assertNull(pending.botName)
        assertFalse(pending.delivered)
    }

    @Test
    fun botImportSourcesResultOmitsAbsolutePathAndDropsIncompleteRows() {
        val parsed = BotImportSourcesResult.parse(
            JSONObject(
                """
                {
                  "sources": [
                    {
                      "app": "openclaw",
                      "home": "~/.openclaw",
                      "bots": [
                        {
                          "agent": "main",
                          "name": "Molty",
                          "path": "~/.openclaw/workspace",
                          "absolutePath": "/Users/dev/.openclaw/workspace",
                          "importedAs": { "botId": "b1", "name": "Molty (Imported)" }
                        },
                        {
                          "agent": "helper",
                          "name": "Helper",
                          "path": "~/.openclaw/workspace-helper"
                        },
                        { "agent": "missing-path", "name": "Broken" }
                      ]
                    },
                    { "app": "hermes" }
                  ]
                }
                """,
            ),
        )
        assertEquals(
            listOf(
                BotImportSourceGroup(
                    app = "openclaw",
                    home = "~/.openclaw",
                    bots = listOf(
                        BotImportableAgent(
                            agent = "main",
                            name = "Molty",
                            path = "~/.openclaw/workspace",
                            importedAsName = "Molty (Imported)",
                        ),
                        BotImportableAgent(
                            agent = "helper",
                            name = "Helper",
                            path = "~/.openclaw/workspace-helper",
                            importedAsName = null,
                        ),
                    ),
                ),
            ),
            parsed.sources,
        )
    }

    @Test
    fun botSendRunAgainAndOfferAnswerParseProperly() {
        assertEquals(
            BotSendRunAgainResult("sess-resend-1"),
            BotSendRunAgainResult.parse(JSONObject("""{"sessionId":"  sess-resend-1  "}""")),
        )
        assertNull(BotSendRunAgainResult.parse(JSONObject("""{"sessionId":"   "}""")))
        assertNull(BotSendRunAgainResult.parse(JSONObject("{}")))

        assertTrue(BotOfferAnswerResult.parse(JSONObject("""{"sent":true}""")).sent)
        assertFalse(BotOfferAnswerResult.parse(JSONObject("""{"sent":false}""")).sent)
        assertFalse(BotOfferAnswerResult.parse(JSONObject("""{"sent":"true"}""")).sent)
    }

    // -----------------------------------------------------------------------
    // 3. Cluster B: github.* (5 RPCs)
    // -----------------------------------------------------------------------

    @Test
    fun gitHubIssueTypesAndPrMutationAndReviewCommentParseProperly() {
        val typesOk = GitHubIssueTypesResult.parse(
            JSONObject(
                """
                {
                  "ok": true,
                  "types": [
                    { "id": "IT_1", "name": "Bug", "color": "red", "description": "Broken behavior" },
                    { "id": "IT_2", "name": "Task", "color": null, "description": null },
                    { "id": "IT_missing_name" }
                  ]
                }
                """,
            ),
        )
        assertTrue(typesOk.ok)
        assertNull(typesOk.error)
        assertEquals(
            listOf(
                GitHubIssueTypeOption("IT_1", "Bug", color = "red", description = "Broken behavior"),
                GitHubIssueTypeOption("IT_2", "Task"),
            ),
            typesOk.types,
        )

        val typesErr = GitHubIssueTypesResult.parse(
            JSONObject("""{"ok":false,"error":{"type":"rate_limit","message":"Slow down"}}"""),
        )
        assertFalse(typesErr.ok)
        assertTrue(typesErr.types.isEmpty())
        assertEquals("Slow down", typesErr.error)

        assertEquals(
            GitHubPrMutationResult(ok = true),
            GitHubPrMutationResult.parse(JSONObject("""{"ok":true}""")),
        )
        assertEquals(
            GitHubPrMutationResult(ok = false, error = "Conflict"),
            GitHubPrMutationResult.parse(JSONObject("""{"ok":false,"error":"Conflict"}""")),
        )

        val comment = GitHubPrReviewCommentResult.parse(
            JSONObject(
                """
                {
                  "ok": true,
                  "comment": {
                    "id": 987654321,
                    "author": "octocat",
                    "body": "Looks good!"
                  }
                }
                """,
            ),
        )
        assertTrue(comment.ok)
        assertEquals("987654321", comment.commentId)
        assertEquals("octocat", comment.author)
        assertEquals("Looks good!", comment.body)
        assertNull(comment.error)

        val nestedAuthor = GitHubPrReviewCommentResult.parse(
            JSONObject(
                """
                {
                  "ok": true,
                  "comment": { "id": "c-12", "author": { "login": "hubot" }, "body": "Fixed" }
                }
                """,
            ),
        )
        assertEquals("c-12", nestedAuthor.commentId)
        assertEquals("hubot", nestedAuthor.author)
        assertEquals("Fixed", nestedAuthor.body)

        val failedComment = GitHubPrReviewCommentResult.parse(
            JSONObject("""{"ok":false,"error":{"code":"forbidden"}}"""),
        )
        assertFalse(failedComment.ok)
        assertNull(failedComment.commentId)
        assertEquals("forbidden", failedComment.error)
    }

    // -----------------------------------------------------------------------
    // 4. Cluster C: files.* (8 RPCs)
    // -----------------------------------------------------------------------

    @Test
    fun workspaceFileListReadChunkAndDocPreviewParseAndDecode() {
        val list = WorkspaceFileListResult.parse(
            JSONObject(
                """
                {
                  "worktree": "wt-1",
                  "rootPath": "/repo",
                  "files": [
                    { "relativePath": "src/App.kt", "basename": "App.kt", "kind": "text" },
                    { "relativePath": "assets/logo.png" },
                    { "basename": "orphan.kt" }
                  ],
                  "totalCount": 50,
                  "truncated": true
                }
                """,
            ),
        )
        assertEquals("wt-1", list.worktree)
        assertEquals("/repo", list.rootPath)
        assertEquals(50, list.totalCount)
        assertTrue(list.truncated)
        assertEquals(
            listOf(
                WorkspaceFileListEntry("src/App.kt", "App.kt", "text"),
                WorkspaceFileListEntry("assets/logo.png", "logo.png", "text"),
            ),
            list.files,
        )

        val readEmpty = WorkspaceFileReadResult.parse(
            JSONObject("""{"worktree":"wt-1","relativePath":"empty.txt","content":"","truncated":false,"byteLength":0}"""),
        )
        assertEquals(
            WorkspaceFileReadResult("wt-1", "empty.txt", "", truncated = false, byteLength = 0),
            readEmpty,
        )
        assertNull(WorkspaceFileReadResult.parse(JSONObject("""{"worktree":"wt-1","relativePath":"a.txt"}""")))

        val text = "Hello watch ✓"
        val b64 = Base64.getEncoder().encodeToString(text.toByteArray(Charsets.UTF_8))
        val chunk = WorkspaceFileChunkResult.parse(
            JSONObject("""{"contentBase64":"$b64","bytesRead":15,"eof":true,"size":15,"mtime":123456}"""),
        )!!
        assertEquals(text, chunk.decodeUtf8Text())
        assertEquals(15, chunk.bytesRead)
        assertTrue(chunk.eof)
        assertEquals(15L, chunk.size)
        assertEquals(123456L, chunk.mtime)
        assertEquals("", WorkspaceFileChunkResult("", 0, true).decodeUtf8Text())
        assertNull(WorkspaceFileChunkResult.parse(JSONObject("""{"contentBase64":"","bytesRead":-1,"eof":true}""")))

        val preview = DocPreviewFileResult.parse(
            JSONObject("""{"content":"# Notes","isBinary":false,"mimeType":"text/markdown"}"""),
        )
        assertEquals(DocPreviewFileResult("# Notes", isBinary = false, mimeType = "text/markdown"), preview)
        assertNull(DocPreviewFileResult.parse(JSONObject("""{"isBinary":true}""")))
    }

    @Test
    fun pathExistenceChatImageAndFileOpenParseProperly() {
        val paths = listOf("a.kt", "missing.kt", "bad.kt", "tail.kt")
        val existence = PathExistenceItem.parseList(
            paths,
            JSONObject(
                """
                {
                  "items": [
                    { "exists": true },
                    { "exists": false },
                    { "error": "permission_denied" }
                  ]
                }
                """,
            ),
        )
        assertEquals(
            listOf(
                PathExistenceItem("a.kt", exists = true, error = null),
                PathExistenceItem("missing.kt", exists = false, error = null),
                PathExistenceItem("bad.kt", exists = false, error = "permission_denied"),
            ),
            existence,
        )
        assertTrue(PathExistenceItem.parseList(paths, JSONObject("{}")).isEmpty())

        val image = ChatImageReadResult.parse(
            JSONObject(
                """
                {
                  "content": "AAAA",
                  "isBinary": true,
                  "isImage": true,
                  "mimeType": "image/png",
                  "imageDimensions": { "width": 640, "height": 480 }
                }
                """,
            ),
        )
        assertEquals(ChatImageReadResult("AAAA", "image/png", 640, 480), image)
        assertNull(ChatImageReadResult.parse(JSONObject("""{"content":"AAAA","isBinary":false,"mimeType":"text/plain"}""")))

        val opened = FileOpenResult.parse(
            JSONObject("""{"worktree":"wt-1","relativePath":"README.md","kind":"markdown","opened":true}"""),
        )
        assertEquals(FileOpenResult("wt-1", "README.md", "markdown", opened = true), opened)
        assertNull(FileOpenResult.parse(JSONObject("""{"worktree":"wt-1","opened":true}""")))
    }

    // -----------------------------------------------------------------------
    // 5. Cluster D: agentSession.* & agentSessionAttachment.* + visual helpers
    // -----------------------------------------------------------------------

    @Test
    fun readVisualImageResultAndStrictParamsValidateInputs() {
        val page = AgentSessionVisualImageResult.parse(
            JSONObject(
                """
                {
                  "ok": true,
                  "revision": "0123456789abcdef",
                  "mimeType": "image/png",
                  "sizeBytes": 1200,
                  "offset": 300,
                  "base64": "AQID"
                }
                """,
            ),
        )
        assertTrue(page.ok)
        assertEquals("0123456789abcdef", page.revision)
        assertEquals("image/png", page.mimeType)
        assertEquals(1200, page.sizeBytes)
        assertEquals(300, page.offset)
        assertEquals("AQID", page.base64)
        assertFalse(page.unchanged)
        assertNull(page.error)

        val unchanged = AgentSessionVisualImageResult.parse(
            JSONObject("""{"ok":true,"revision":"0123456789abcdef","unchanged":true}"""),
        )
        assertTrue(unchanged.ok)
        assertTrue(unchanged.unchanged)
        assertNull(unchanged.base64)

        val params = readVisualImageParams(
            sessionId = "session_1234",
            src = "plots/chart.png",
            knownRevision = "0123456789abcdef",
            offset = 3,
            maxBytes = 4096,
        )
        assertEquals("session_1234", params.getString("sessionId"))
        assertEquals("plots/chart.png", params.getString("src"))
        assertEquals("0123456789abcdef", params.getString("knownRevision"))
        assertEquals(3, params.getInt("offset"))
        assertEquals(4096, params.getInt("maxBytes"))

        val minimal = readVisualImageParams(sessionId = "session_1234", src = "./img.webp")
        assertFalse(minimal.has("knownRevision"))
        assertFalse(minimal.has("offset"))
        assertEquals(4 * 1024 * 1024, minimal.getInt("maxBytes"))
        assertEquals(
            8 * 1024 * 1024,
            readVisualImageParams(sessionId = "session_1234", src = "./img.webp", maxBytes = 8 * 1024 * 1024).getInt("maxBytes"),
        )

        expectIllegalArgument { readVisualImageParams("short", "a.png") }
        expectIllegalArgument { readVisualImageParams("bad session!", "a.png") }
        expectIllegalArgument { readVisualImageParams("session_1234", "a.png", knownRevision = "NOTHEX") }
        expectIllegalArgument { readVisualImageParams("session_1234", "a.png", knownRevision = "0123456789abcde") }
        expectIllegalArgument { readVisualImageParams("session_1234", "https://example.com/a.png") }
        expectIllegalArgument { readVisualImageParams("session_1234", "../secret.png") }
        expectIllegalArgument { readVisualImageParams("session_1234", "a.png", offset = -1) }
        expectIllegalArgument { readVisualImageParams("session_1234", "a.png", maxBytes = 8 * 1024 * 1024 + 1) }
    }

    @Test
    fun targetSelectionAndTextAttachmentChunkValidateAndParse() {
        val staged = AgentSessionTargetSelectionResult.parse(
            JSONObject(
                """
                {
                  "ok": true,
                  "replayed": false,
                  "fence": 3,
                  "value": { "stagedTargetSelection": { "agent": "codex" } }
                }
                """,
            ),
        )
        assertTrue(staged.ok)
        assertEquals("codex", staged.stagedAgent)
        assertNull(staged.refusal)

        val refused = AgentSessionTargetSelectionResult.parse(
            JSONObject("""{"ok":false,"refusal":{"code":"stale_fence","message":"Reload session"}}"""),
        )
        assertFalse(refused.ok)
        assertNull(refused.stagedAgent)
        assertEquals("Reload session", refused.refusal)

        val body = "line1\nline2"
        val chunkJson = JSONObject()
            .put("snapshot", "a".repeat(64))
            .put("size", body.toByteArray().size.toLong())
            .put("contentBase64", Base64.getEncoder().encodeToString(body.toByteArray(Charsets.UTF_8)))
            .put("bytesRead", body.toByteArray().size)
            .put("eof", true)
        val chunk = TextAttachmentChunkResult.parse(chunkJson)!!
        assertEquals("a".repeat(64), chunk.snapshot)
        assertEquals(body, chunk.decodeUtf8Text())
        assertTrue(chunk.eof)
        assertNull(TextAttachmentChunkResult.parse(JSONObject("""{"snapshot":"abc"}""")))

        val sha = "0123456789abcdef".repeat(4)
        val attParams = textAttachmentChunkParams(
            path = "/store/upload/notes.txt",
            offset = 10,
            length = 1024,
            expectedSnapshot = sha,
        )
        assertEquals("/store/upload/notes.txt", attParams.getString("path"))
        assertEquals(10, attParams.getInt("offset"))
        assertEquals(1024, attParams.getInt("length"))
        assertEquals(sha, attParams.getString("expectedSnapshot"))

        val attMinimal = textAttachmentChunkParams("/store/upload/notes.txt")
        assertFalse(attMinimal.has("expectedSnapshot"))
        assertEquals(0, attMinimal.getInt("offset"))
        assertEquals(32_768, attMinimal.getInt("length"))

        expectIllegalArgument { textAttachmentChunkParams("  ") }
        expectIllegalArgument { textAttachmentChunkParams("../escape.txt") }
        expectIllegalArgument { textAttachmentChunkParams("/a.txt", offset = -1) }
        expectIllegalArgument { textAttachmentChunkParams("/a.txt", length = 0) }
        expectIllegalArgument { textAttachmentChunkParams("/a.txt", length = 262_145) }
        expectIllegalArgument { textAttachmentChunkParams("/a.txt", expectedSnapshot = "deadbeef") }
        expectIllegalArgument { textAttachmentChunkParams("/a.txt", expectedSnapshot = "A".repeat(64)) }
    }

    @Test
    fun visualDirectiveAndImageSrcExtractorsFilterUnsafeInputs() {
        val text = """
            Intro text
            ::orca-visual{file="chart.html" title="Daily Usage"}
               ::orca-visual{title="Summary" file="summary-2.html" extra="ignored"}
            ::orca-visual{file="chart.html" title="Duplicate"}
            ::orca-visual{file="dir/nested.html"}
            ::orca-visual{file="../escape.html"}
            ::orca-visual{file="CON.html"}
            ::orca-visual{file="script.js"}
            ::orca-visual{file="dup.html" file="dup2.html"}
            ::orca-visual{file="bad\slash.html"}
                ::orca-visual{file="too-indented.html"}
            ::orca-visual{file="no-title.html" title="   "}
            inline ::orca-visual{file="inline.html"}
        """.trimIndent()
        assertEquals(
            listOf(
                VisualDirectiveRef(file = "chart.html", title = "Daily Usage"),
                VisualDirectiveRef(file = "summary-2.html", title = "Summary"),
                VisualDirectiveRef(file = "no-title.html", title = null),
            ),
            extractVisualFileRefs(text),
        )

        val html = """
            <!-- <img src="comment.png"> -->
            <script>const s = '<img src="script.png">';</script>
            <img alt="a > b" src="charts/main.png">
            <img src='./sub/detail.webp?v=2'>
            <img src="charts/main.png">
            <img src="C#/plot.png?v=1">
            <img src="https://evil.example/tracker.png">
            <img src="http://example.com/a.png">
            <img src="data:image/png;base64,AAAA">
            <img src="javascript:alert(1).png">
            <img src="//cdn.example/a.png">
            <img src="../secret.png">
            <img src="/abs/path.png">
            <img src="C:\win\a.png">
            <img src="diagram.svg">
            <img data-src="ignored.png" src="extra.jpg">
            <img src="over-limit.png">
        """.trimIndent()
        assertEquals(
            listOf("charts/main.png", "./sub/detail.webp", "C#/plot.png", "diagram.svg"),
            extractVisualImageSrcs(html, limit = 4),
        )
        assertTrue(extractVisualImageSrcs(html, limit = 0).isEmpty())
    }

    // -----------------------------------------------------------------------
    // 6. Cluster E: session.*, aiVault.*, orchestration.*, repo.*, terminal.*
    // -----------------------------------------------------------------------

    @Test
    fun moveSessionTabReorderParamsBuildsStrictUnion() {
        val params = moveSessionTabReorderParams(
            worktree = "wt-1",
            tabId = "tab-2",
            targetGroupId = "grp-main",
            tabOrder = listOf("tab-2", "tab-1"),
        )
        assertEquals("wt-1", params.getString("worktree"))
        assertEquals("tab-2", params.getString("tabId"))
        assertEquals("grp-main", params.getString("targetGroupId"))
        assertEquals("reorder", params.getString("kind"))
        assertEquals(JSONArray(listOf("tab-2", "tab-1")).toString(), params.getJSONArray("tabOrder").toString())

        expectIllegalArgument { moveSessionTabReorderParams("", "t", "g", listOf("t")) }
        expectIllegalArgument { moveSessionTabReorderParams("w", " ", "g", listOf("t")) }
        expectIllegalArgument { moveSessionTabReorderParams("w", "t", "g", emptyList()) }
        expectIllegalArgument { moveSessionTabReorderParams("w", "t", "g", listOf("t", " ")) }
    }

    @Test
    fun vaultResumeParamsAndResultMatchOrcaContract() {
        val parsed = AiVaultPrepareResumeResult.parse(
            JSONObject(
                """
                {
                  "useRealCodexHome": true,
                  "substituteCodexHome": "/alt/codex",
                  "forkedSession": { "sessionId": "fork-1", "agent": "opencode" }
                }
                """,
            ),
        )
        assertTrue(parsed.useRealCodexHome)
        assertEquals("/alt/codex", parsed.substituteCodexHome)
        assertEquals("fork-1", parsed.forkedSessionId)
        assertEquals("opencode", parsed.forkedAgent)

        val nullHome = prepareVaultResumeParams(
            agent = "claude",
            filePath = "/sessions/s1.jsonl",
            codexHome = null,
        )
        assertEquals("claude", nullHome.getString("agent"))
        assertEquals("/sessions/s1.jsonl", nullHome.getString("filePath"))
        assertTrue(nullHome.has("codexHome"))
        assertTrue(nullHome.isNull("codexHome"))
        assertFalse(nullHome.has("sessionId"))
        assertFalse(nullHome.has("executionHostId"))
        assertFalse(nullHome.has("fork"))

        val withAll = prepareVaultResumeParams(
            agent = "codex",
            filePath = "/sessions/s2.jsonl",
            codexHome = "/home/dev/.codex",
            sessionId = "sess-2",
            executionHostId = "local",
            fork = true,
        )
        assertEquals("/home/dev/.codex", withAll.getString("codexHome"))
        assertEquals("sess-2", withAll.getString("sessionId"))
        assertEquals("local", withAll.getString("executionHostId"))
        assertTrue(withAll.getBoolean("fork"))

        expectIllegalArgument { prepareVaultResumeParams(" ", "/a") }
        expectIllegalArgument { prepareVaultResumeParams("claude", " ") }
    }

    @Test
    fun orchestrationPartyOpenRepoRefsAndTerminalRenameParseProperly() {
        val chatLoc = OrchestrationPartyOpenResult.parse(
            JSONObject("""{"location":{"kind":"chat","sessionId":"sess-7","worktreeId":"wt-7"}}"""),
        )
        assertEquals(
            OrchestrationPartyOpenResult(opened = true, worktreeId = "wt-7", paneKey = "sess-7"),
            chatLoc,
        )

        val termLoc = OrchestrationPartyOpenResult.parse(
            JSONObject("""{"location":{"kind":"terminal","handle":"term_1"}}"""),
        )
        assertEquals(
            OrchestrationPartyOpenResult(opened = true, paneKey = "term_1"),
            termLoc,
        )

        val lost = OrchestrationPartyOpenResult.parse(
            JSONObject("""{"location":null,"lost":"terminal"}"""),
        )
        assertFalse(lost.opened)
        assertEquals("terminal", lost.reason)

        val flat = OrchestrationPartyOpenResult.parse(
            JSONObject("""{"opened":true,"worktreeId":"wt-2","paneKey":"pane-2","tabId":"tab-2"}"""),
        )
        assertEquals(
            OrchestrationPartyOpenResult(opened = true, worktreeId = "wt-2", paneKey = "pane-2", tabId = "tab-2"),
            flat,
        )

        val refs = RepoRefSearchResult.parse(
            JSONObject("""{"refs":["main","  ","origin/feat"],"truncated":true}"""),
        )
        assertEquals(RepoRefSearchResult(refs = listOf("main", "origin/feat"), truncated = true), refs)

        val wrappedRename = TerminalRenameResult.parse(
            JSONObject("""{"rename":{"handle":"term_1","tabId":"tab-9","title":"Build"}}"""),
        )
        assertEquals(TerminalRenameResult("term_1", "tab-9", "Build"), wrappedRename)

        val unwrappedRename = TerminalRenameResult.parse(
            JSONObject("""{"handle":"term_2","tabId":"tab-10","title":null}"""),
        )
        assertEquals(TerminalRenameResult("term_2", "tab-10", null), unwrappedRename)
        assertNull(TerminalRenameResult.parse(JSONObject("""{"rename":{"tabId":"tab-9"}}""")))
    }

    private fun expectIllegalArgument(block: () -> Unit) {
        try {
            block()
            fail("Expected IllegalArgumentException")
        } catch (_: IllegalArgumentException) {
            // expected
        }
    }
}
