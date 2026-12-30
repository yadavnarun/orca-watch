package dev.orcawatch.orca

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class Round101ModelsTest {

    // -----------------------------------------------------------------------
    // Capability constants
    // -----------------------------------------------------------------------

    @Test
    fun capabilityConstantsMatchOrcaSourceVerbatim() {
        assertEquals("files.mobile-explorer-mutations.v1", FILES_EXPLORER_MUTATIONS_CAP)
        assertEquals("mobile.project-admission.v1", MOBILE_PROJECT_ADMISSION_CAP)
        assertEquals("files.mobile-write-if-unchanged.v1", FILES_WRITE_IF_UNCHANGED_CAP)
        assertEquals("browser.expect-url.v1", BROWSER_EXPECT_URL_CAP)
        assertEquals("browser.stop-hard-reload.v1", BROWSER_STOP_HARD_RELOAD_CAP)
        assertEquals("browser.mobile-stop.v1", BROWSER_MOBILE_STOP_CAP)
    }

    // -----------------------------------------------------------------------
    // A. browser safe navigation bundle (8 RPCs)
    // -----------------------------------------------------------------------

    @Test
    fun normalizeSafeBrowserUrlAllowsSafeWebUrlsAndRejectsUnsafeInputs() {
        assertEquals("https://example.com/path?a=1#top", normalizeSafeBrowserUrl("  https://example.com/path?a=1#top  "))
        assertEquals("http://127.0.0.1:3000/app", normalizeSafeBrowserUrl("http://127.0.0.1:3000/app"))
        assertEquals("https://[::1]:8080/", normalizeSafeBrowserUrl("https://[::1]:8080/"))
        assertEquals("https://example.com/@handle", normalizeSafeBrowserUrl("https://example.com/@handle"))
        assertNull(normalizeSafeBrowserUrl("about:blank"))
        assertEquals("about:blank", normalizeSafeBrowserUrl("about:blank", allowAboutBlank = true))
        assertEquals("about:blank", normalizeSafeBrowserUrl(" ABOUT:BLANK ", allowAboutBlank = true))

        val rejected = listOf(
            "",
            "   ",
            "https://example.com/\nfoo",
            "https://example.com/\tfoo",
            "https://example.com/\u0000foo",
            "https://example.com/\u202Eevil",
            "https://example.com/\u200Bpath",
            "https://example.com/\u00A0space",
            "\u3000https://example.com/",
            "https://example.com/\u2003x",
            "https://user:pass@example.com/",
            "https://@example.com/",
            "https://user@example.com/path",
            "file:///etc/passwd",
            "file://localhost/etc/passwd",
            "javascript:alert(1)",
            "JAVASCRIPT:void(0)",
            "data:text/html,<script>alert(1)</script>",
            "blob:https://example.com/1234",
            "ftp://example.com/file.txt",
            "chrome://settings",
            "orca://home",
            "/relative/path",
            "relative/path",
            "//example.com/scheme-relative",
            "localhost:3000/app",
            "https://example.com:99999/",
            "https://",
            "https://example.com/" + "a".repeat(8192),
        )
        for (url in rejected) {
            assertNull("Expected rejection for: $url", normalizeSafeBrowserUrl(url))
            assertNull("Expected rejection (allowAboutBlank=true) for: $url", normalizeSafeBrowserUrl(url, allowAboutBlank = true))
        }
    }

    @Test
    fun browserResponseParsersHandleValidAndInvalidPayloads() {
        val page = BrowserPageResult.parse(JSONObject("""{"url":" https://example.com ","title":" Example "}"""))
        assertEquals(BrowserPageResult("https://example.com", "Example"), page)
        assertEquals(BrowserPageResult("", ""), BrowserPageResult.parse(JSONObject("""{"url":"","title":""}""")))
        assertNull(BrowserPageResult.parse(JSONObject("""{"title":"no url"}""")))

        val created = BrowserTabCreatedResult.parse(JSONObject("""{"browserPageId":"pg-1","frameSeq":7}"""))
        assertEquals(BrowserTabCreatedResult("pg-1", 7), created)
        assertEquals(BrowserTabCreatedResult("pg-2", null), BrowserTabCreatedResult.parse(JSONObject("""{"browserPageId":"pg-2","frameSeq":-1}""")))
        assertNull(BrowserTabCreatedResult.parse(JSONObject("""{"browserPageId":" "}""")))

        val dismissed = BrowserDialogDismissResult.parse(
            JSONObject("""{"accepted":true,"browserPageId":"pg-1","checkedUrl":"https://example.com"}"""),
        )
        assertEquals(BrowserDialogDismissResult(true, "pg-1", "https://example.com"), dismissed)
        assertNull(BrowserDialogDismissResult.parse(JSONObject("""{"accepted":"true"}""")))

        val viewport = BrowserViewportResult.parse(
            JSONObject("""{"width":390,"height":844,"deviceScaleFactor":2.0,"mobile":true}"""),
        )
        assertEquals(BrowserViewportResult(390, 844, 2.0, true, false), viewport)
        assertEquals(BrowserViewportResult(reset = true), BrowserViewportResult.parse(JSONObject("""{"reset":true}""")))
        assertNull(BrowserViewportResult.parse(JSONObject("""{"width":0,"height":844}""")))
        assertNull(BrowserViewportResult.parse(JSONObject("{}")))
    }

    @Test
    fun browserBuildersEnforceSafetyAndWireFields() {
        val target = buildBrowserTargetParams(worktree = " id:wt-1 ", page = " pg-1 ", expectUrl = "https://example.com/a")
        assertNotNull(target)
        assertEquals("id:wt-1", target!!.getString("worktree"))
        assertEquals("pg-1", target.getString("page"))
        assertEquals("https://example.com/a", target.getString("expectUrl"))
        assertNull(buildBrowserTargetParams(expectUrl = "javascript:alert(1)"))

        val reload = buildBrowserReloadParams(worktree = "id:wt-1", ignoreCache = true)
        assertNotNull(reload)
        assertTrue(reload!!.getBoolean("ignoreCache"))
        assertFalse(buildBrowserReloadParams(ignoreCache = false)!!.has("ignoreCache"))

        val goto = buildBrowserGotoParams(url = "https://example.com/next", page = "pg-1", expectUrl = "about:blank")
        assertNotNull(goto)
        assertEquals("https://example.com/next", goto!!.getString("url"))
        assertEquals("about:blank", goto.getString("expectUrl"))
        assertNull(buildBrowserGotoParams(url = "about:blank"))
        assertNull(buildBrowserGotoParams(url = "file:///etc/passwd"))
        assertNull(buildBrowserGotoParams(url = "https://user:pw@example.com"))

        val tab = buildBrowserTabCreateParams(url = "about:blank", worktree = "id:wt-1", profileId = "prof-1", activate = false)
        assertNotNull(tab)
        assertEquals("about:blank", tab!!.getString("url"))
        assertEquals("id:wt-1", tab.getString("worktree"))
        assertEquals("prof-1", tab.getString("profileId"))
        assertFalse(tab.getBoolean("activate"))
        assertEquals("caller", tab.getString("navigation"))
        assertEquals("caller", buildBrowserTabCreateParams()!!.getString("navigation"))
        assertNull(buildBrowserTabCreateParams(url = "data:text/html,hi"))

        val vp = buildBrowserViewportParams(width = 1280, height = 720, deviceScaleFactor = 2.0, mobile = false)
        assertNotNull(vp)
        assertEquals(1280, vp!!.getInt("width"))
        assertEquals(720, vp.getInt("height"))
        assertEquals(2.0, vp.getDouble("deviceScaleFactor"), 0.0)
        assertFalse(vp.getBoolean("mobile"))
        assertTrue(buildBrowserViewportParams(reset = true)!!.getBoolean("reset"))
        assertNull(buildBrowserViewportParams(width = 0, height = 720))
        assertNull(buildBrowserViewportParams(width = 16_385, height = 720))
        assertNull(buildBrowserViewportParams(width = 100, height = null))
        assertNull(buildBrowserViewportParams(width = 100, height = 100, deviceScaleFactor = 0.05))
        assertNull(buildBrowserViewportParams(width = 100, height = 100, deviceScaleFactor = 6.0))
    }

    // -----------------------------------------------------------------------
    // B. repo safe remaining (3 RPCs)
    // -----------------------------------------------------------------------

    @Test
    fun cloneTargetCheckParsesEnvelopeAndValidatesUrl() {
        val parsed = CloneTargetCheckResult.parse(
            JSONObject(
                """
                {
                  "target": {
                    "status": "taken",
                    "folderName": "repo",
                    "existingDirectory": true,
                    "reason": "not-empty",
                    "suggestedFolderName": "repo-2"
                  }
                }
                """,
            ),
        )
        assertEquals(CloneTargetCheckResult("taken", "repo", true, "not-empty", "repo-2"), parsed)
        assertEquals(
            CloneTargetCheckResult("free", "app", false, null, null),
            CloneTargetCheckResult.parse(JSONObject("""{"status":"free","folderName":"app"}""")),
        )
        assertNull(CloneTargetCheckResult.parse(JSONObject("""{"target":{"status":"free"}}""")))

        val params = buildCheckCloneTargetParams(
            url = " https://github.com/org/repo.git ",
            destination = " /tmp/dest ",
            folderName = "my-repo",
        )
        assertNotNull(params)
        assertEquals("https://github.com/org/repo.git", params!!.getString("url"))
        assertEquals("/tmp/dest", params.getString("destination"))
        assertEquals("my-repo", params.getString("folderName"))
        assertNull(buildCheckCloneTargetParams("ext::sh -c id", "/tmp/dest"))
        assertNull(buildCheckCloneTargetParams("EXT::foo", "/tmp/dest"))
        assertNull(buildCheckCloneTargetParams("fd::foo", "/tmp/dest"))
        assertNull(buildCheckCloneTargetParams("--upload-pack=evil", "/tmp/dest"))
        assertNull(buildCheckCloneTargetParams("file:///tmp/repo", "/tmp/dest"))
        assertNull(buildCheckCloneTargetParams("FILE://localhost/tmp/repo", "/tmp/dest"))
        assertNull(buildCheckCloneTargetParams("https://github.com/org/repo.git", "   "))
        assertNull(buildCheckCloneTargetParams("https://github.com/org/repo.git", "tmp/repo"))
        assertNull(buildCheckCloneTargetParams("https://github.com/org/repo.git", "C:relative"))
        assertNotNull(buildCheckCloneTargetParams("https://github.com/org/repo.git", "C:\\repos"))
        assertNotNull(buildCheckCloneTargetParams("https://github.com/org/repo.git", "C:/repos"))
        assertNull(buildCheckCloneTargetParams("https://github.com/org/repo.git", "/tmp/dest", "../escape"))
        assertNull(buildCheckCloneTargetParams("https://github.com/org/repo.git", "/tmp/dest", "dir\u202Ename"))
        assertNull(buildCheckCloneTargetParams("https://github.com/org/repo.git", "/tmp/dest", "dir\u200Bname"))
        assertNull(buildCheckCloneTargetParams("https://github.com/org/repo.git", "/tmp/dest", "dir\nname"))
    }

    @Test
    fun cloneDestinationTraversalAndFileBuildersEnforceStrictPathSafety() {
        assertNull(buildCheckCloneTargetParams("https://github.com/org/repo.git", "/workspace/../etc"))
        assertNull(buildCheckCloneTargetParams("https://github.com/org/repo.git", "C:\\work\\..\\etc"))

        val unsafeRelativePaths = listOf(
            "/etc/passwd",
            "\\etc\\passwd",
            "C:\\foo",
            "../secret.txt",
        )
        for (bad in unsafeRelativePaths) {
            assertNull("buildFileCreateParams should reject: $bad", buildFileCreateParams("id:wt-1", bad))
            assertNull("buildFileRenameParams old should reject: $bad", buildFileRenameParams("id:wt-1", bad, "ok.txt"))
            assertNull("buildFileRenameParams new should reject: $bad", buildFileRenameParams("id:wt-1", "ok.txt", bad))
            assertNull("buildFileCopyParams src should reject: $bad", buildFileCopyParams("id:wt-1", bad, "ok.txt"))
            assertNull("buildFileCopyParams dst should reject: $bad", buildFileCopyParams("id:wt-1", "ok.txt", bad))
        }
    }

    @Test
    fun repoAdmissionParsesRepoAndDataErrorAndBuildsSafeParams() {
        val added = RepoAdmissionResult.parse(
            JSONObject("""{"repo":{"id":"repo-1","displayName":"Orca","path":"/src/orca"}}"""),
        )
        assertEquals(RepoAdmissionResult(ok = true, repoId = "repo-1", displayName = "Orca", path = "/src/orca"), added)

        val createErr = RepoAdmissionResult.parse(
            JSONObject(
                """
                {
                  "error": "\"demo\" already exists at this location and is not empty.",
                  "errorCode": "targetNotEmpty",
                  "errorDetail": "EEXIST"
                }
                """,
            ),
        )
        assertEquals(
            RepoAdmissionResult(
                ok = false,
                error = "\"demo\" already exists at this location and is not empty.",
                errorCode = "targetNotEmpty",
            ),
            createErr,
        )
        assertNull(RepoAdmissionResult.parse(JSONObject("{}")))

        val addParams = buildRepoAddParams(path = " /src/orca ", kind = "folder", displayName = " My Folder ")
        assertNotNull(addParams)
        assertEquals("/src/orca", addParams!!.getString("path"))
        assertEquals("folder", addParams.getString("kind"))
        assertEquals("My Folder", addParams.getString("displayName"))
        assertFalse(addParams.has("allowWindowsDrive"))
        assertNull(buildRepoAddParams(path = " "))
        assertNull(buildRepoAddParams(path = "/src/orca", kind = "svn"))

        val createParams = buildRepoCreateParams(parentPath = "/src", name = "demo", kind = "git")
        assertNotNull(createParams)
        assertEquals("/src", createParams!!.getString("parentPath"))
        assertEquals("demo", createParams.getString("name"))
        assertEquals("git", createParams.getString("kind"))
        assertNull(buildRepoCreateParams("/src", " "))
        assertNull(buildRepoCreateParams("/src", "a/b"))
        assertNull(buildRepoCreateParams("/src", "a\\b"))
        assertNull(buildRepoCreateParams("/src", "."))
        assertNull(buildRepoCreateParams("/src", ".."))
        assertNull(buildRepoCreateParams("/src", "evil\u202Etxt"))
        assertNull(buildRepoCreateParams("/src", "evil\u200Bname"))
        assertNull(buildRepoCreateParams("/src", "evil\nname"))
        assertNull(buildRepoCreateParams("/src", "evil\u0000name"))
    }

    // -----------------------------------------------------------------------
    // C. files.writeIfUnchanged (1 RPC)
    // -----------------------------------------------------------------------

    @Test
    fun diskBaselineSignatureMatchesOrcaSourceVerbatim() {
        // Vectors computed directly from ORCA_SRC/src/shared/file-write/disk-baseline-signature.ts via bun.
        assertEquals("811c9dc5-50c5d1f-0", diskBaselineSignature(""))
        assertEquals("d7353d57-6de9a95-c", diskBaselineSignature("hello world\n"))
        assertEquals("3257c365-90634fdf-8", diskBaselineSignature("hi 😀🚀!"))
        assertEquals("3308be7c-cc1c7d96-4", diskBaselineSignature("café"))
    }

    @Test
    fun fileWriteIfUnchangedParsesAndAlwaysSetsStrictPrecondition() {
        assertEquals(
            FileWriteIfUnchangedResult(ok = true, unchanged = false, diskConflict = null),
            FileWriteIfUnchangedResult.parse(JSONObject("""{"ok":true}""")),
        )
        assertEquals(
            FileWriteIfUnchangedResult(ok = true, unchanged = true, diskConflict = null),
            FileWriteIfUnchangedResult.parse(JSONObject("""{"ok":true,"unchanged":true}""")),
        )
        assertEquals(
            FileWriteIfUnchangedResult(ok = false, unchanged = false, diskConflict = "missing"),
            FileWriteIfUnchangedResult.parse(JSONObject("""{"ok":false,"diskConflict":"missing"}""")),
        )
        assertEquals(
            FileWriteIfUnchangedResult(ok = false, unchanged = false, diskConflict = "not-utf8"),
            FileWriteIfUnchangedResult.parse(JSONObject("""{"ok":false,"diskConflict":"not-utf8"}""")),
        )
        assertEquals(
            FileWriteIfUnchangedResult(ok = false, unchanged = false, diskConflict = "changed"),
            FileWriteIfUnchangedResult.parse(JSONObject("""{"ok":false,"diskConflict":"unknown-value"}""")),
        )
        // Legacy hosts answering empty object count as ok = true.
        assertEquals(
            FileWriteIfUnchangedResult(ok = true, unchanged = false, diskConflict = null),
            FileWriteIfUnchangedResult.parse(JSONObject("{}")),
        )

        val sig = diskBaselineSignature("old\n")
        val params = buildWriteIfUnchangedParams("id:wt-1", "src/App.kt", "", sig)
        assertNotNull(params)
        assertEquals("id:wt-1", params!!.getString("worktree"))
        assertEquals("src/App.kt", params.getString("relativePath"))
        assertEquals("", params.getString("content"))
        val pre = params.getJSONObject("diskPrecondition")
        assertEquals(sig, pre.getString("expectedSignature"))
        assertFalse(pre.getBoolean("allowMissing"))
        assertTrue(pre.getBoolean("requireLosslessUtf8"))

        assertNull(buildWriteIfUnchangedParams("id:wt-1", "../secret.txt", "x", sig))
        assertNull(buildWriteIfUnchangedParams("id:wt-1", "/etc/passwd", "x", sig))
        assertNull(buildWriteIfUnchangedParams("id:wt-1", "\\etc\\passwd", "x", sig))
        assertNull(buildWriteIfUnchangedParams("id:wt-1", "C:\\Windows", "x", sig))
        assertNull(buildWriteIfUnchangedParams("id:wt-1", "d:relative.txt", "x", sig))
        assertNull(buildWriteIfUnchangedParams("id:wt-1", "src/App.kt", "x", " "))
        assertNull(buildWriteIfUnchangedParams("id:wt-1", "src/App.kt", "x", "a".repeat(65)))
    }

    // -----------------------------------------------------------------------
    // D. Hidden safe trio
    // -----------------------------------------------------------------------

    @Test
    fun botComposioKeyInfoRetainsOnlyLastFourHintAndIgnoresSecrets() {
        val parsed = BotComposioKeyInfo.parse(
            JSONObject(
                """
                {
                  "key": "ok",
                  "hint": "sk_live_super_secret_abcd",
                  "apiKey": "should-never-be-read",
                  "events": { "project": "proj-1", "here": true, "elsewhere": false }
                }
                """,
            ),
        )
        assertEquals(
            BotComposioKeyInfo(
                keyState = "ok",
                hint = "abcd",
                eventsProject = "proj-1",
                eventsHere = true,
                eventsElsewhere = false,
            ),
            parsed,
        )
        assertFalse(parsed.toString().contains("should-never-be-read"))
        assertFalse(parsed.toString().contains("super_secret"))
        assertNull(BotComposioKeyInfo.parse(JSONObject("{}")))
    }

    @Test
    fun terminalWaitParsesEnvelopeAndClampsTimeout() {
        val parsed = TerminalWaitResult.parse(
            JSONObject(
                """
                {
                  "wait": {
                    "handle": "term-1",
                    "condition": "exit",
                    "satisfied": true,
                    "status": "exited",
                    "exitCode": 0,
                    "exitCause": { "kind": "exited", "exitCode": 0 },
                    "blockedReason": null
                  }
                }
                """,
            ),
        )
        assertEquals(
            TerminalWaitResult("term-1", "exit", true, "exited", 0, "exited", null),
            parsed,
        )

        val unknownCause = TerminalWaitResult.parse(
            JSONObject(
                """
                {
                  "handle": "term-2",
                  "condition": "tui-idle",
                  "satisfied": false,
                  "status": "running",
                  "exitCode": -1,
                  "exitCause": { "kind": "unknown", "reason": "stop_unverified" },
                  "blockedReason": "agent-approval-prompt"
                }
                """,
            ),
        )
        assertEquals("unknown:stop_unverified", unknownCause!!.exitCause)
        assertEquals(-1, unknownCause.exitCode)
        assertEquals("agent-approval-prompt", unknownCause.blockedReason)
        assertNull(TerminalWaitResult.parse(JSONObject("""{"status":"running"}""")))

        val low = buildTerminalWaitParams("term-1", "exit", timeoutMs = 100L)
        assertEquals(1_000L, low!!.getLong("timeoutMs"))
        assertEquals("exit", low.getString("for"))
        val high = buildTerminalWaitParams("term-1", "tui-idle", timeoutMs = 120_000L, expectedIncarnationId = "inc-1")
        assertEquals(55_000L, high!!.getLong("timeoutMs"))
        assertEquals("inc-1", high.getString("expectedIncarnationId"))
        assertEquals(45_000L, buildTerminalWaitParams("term-1", "exit")!!.getLong("timeoutMs"))
        assertNull(buildTerminalWaitParams("term-1", "ready"))
        assertNull(buildTerminalWaitParams("  ", "exit"))
    }

    @Test
    fun speechDictationSetupParamsValidatesAndRequiresAtLeastOneField() {
        assertNull(buildSpeechDictationSetupParams())
        assertNull(buildSpeechDictationSetupParams(modelId = "  ", locale = ""))
        assertNull(buildSpeechDictationSetupParams(enabled = true, dictationMode = "continuous"))

        val params = buildSpeechDictationSetupParams(
            enabled = true,
            modelId = " whisper-small ",
            dictationMode = "hold",
            dictationHoldToRecord = true,
            locale = " en-US ",
        )
        assertNotNull(params)
        assertTrue(params!!.getBoolean("enabled"))
        assertEquals("whisper-small", params.getString("modelId"))
        assertEquals("hold", params.getString("dictationMode"))
        assertTrue(params.getBoolean("dictationHoldToRecord"))
        assertEquals("en-US", params.getString("locale"))

        // Existing parser reused for speech.dictation.setup response.
        val status = SpeechModelsListResult.parse(
            JSONObject("""{"enabled":true,"selectedModelId":"whisper-small","models":[{"id":"whisper-small","label":"Whisper Small","installed":true}]}"""),
        )
        assertTrue(status.ready)
        assertEquals(1, status.models.size)
    }

    // -----------------------------------------------------------------------
    // Round 108 hardening checks
    // -----------------------------------------------------------------------

    @Test
    fun browserPageAndDialogDismissEnforceSafeUrls() {
        assertEquals(BrowserPageResult("", ""), BrowserPageResult.parse(JSONObject("""{"url":"","title":""}""")))
        assertEquals(
            BrowserPageResult("about:blank", "Blank"),
            BrowserPageResult.parse(JSONObject("""{"url":"about:blank","title":"Blank"}""")),
        )

        val unsafeUrls = listOf(
            "javascript:alert(1)",
            "file:///etc/passwd",
            "https://user:pass@example.com/",
            "https://example.com/\u0000a",
            "https://example.com/\na",
            "https://example.com/\u202Ea",
        )
        for (bad in unsafeUrls) {
            assertNull(
                "BrowserPageResult should reject $bad",
                BrowserPageResult.parse(JSONObject().put("url", bad).put("title", "Bad")),
            )
            val dismissed = BrowserDialogDismissResult.parse(
                JSONObject().put("accepted", true).put("browserPageId", "pg-1").put("checkedUrl", bad),
            )
            assertEquals(BrowserDialogDismissResult(true, "pg-1", null), dismissed)
        }

        val blankDismiss = BrowserDialogDismissResult.parse(
            JSONObject("""{"accepted":true,"browserPageId":"pg-1","checkedUrl":"about:blank"}"""),
        )
        assertEquals(BrowserDialogDismissResult(true, "pg-1", "about:blank"), blankDismiss)
    }

    @Test
    fun round101PathAndParamBuildersRejectControlAndFormatChars() {
        val validAdd = buildRepoAddParams("/Users/dev/repo")
        assertNotNull(validAdd)
        assertEquals("/Users/dev/repo", validAdd!!.getString("path"))
        assertNull(buildRepoAddParams("/Users/../etc"))

        val sig = diskBaselineSignature("baseline\n")
        for (ctrl in listOf("\u0000", "\n", "\u202E")) {
            assertNull(cleanSafeRelativePath("src/${ctrl}file.kt"))

            assertNull(buildCheckCloneTargetParams("https://github.com/org/repo${ctrl}.git", "/Users/dev"))
            assertNull(buildCheckCloneTargetParams("https://github.com/org/repo.git", "/Users/${ctrl}dev"))
            assertNull(buildCheckCloneTargetParams("https://github.com/org/repo.git", "/Users/dev", "repo${ctrl}"))

            assertNull(buildRepoAddParams("/Users/dev/${ctrl}repo"))
            assertNull(buildRepoAddParams("/Users/dev/repo", displayName = "Repo${ctrl}"))

            assertNull(buildRepoCreateParams("/Users/${ctrl}dev", "demo"))
            assertNull(buildRepoCreateParams("/Users/dev", "demo${ctrl}"))

            assertNull(buildWriteIfUnchangedParams("id:wt${ctrl}1", "src/App.kt", "x", sig))
            assertNull(buildWriteIfUnchangedParams("id:wt-1", "src/${ctrl}App.kt", "x", sig))
            assertNull(buildWriteIfUnchangedParams("id:wt-1", "src/App.kt", "x", "sig${ctrl}"))

            assertNull(buildTerminalWaitParams("term${ctrl}1", "exit"))
            assertNull(buildTerminalWaitParams("term-1", "exit", expectedIncarnationId = "inc${ctrl}1"))

            assertNull(buildSpeechDictationSetupParams(modelId = "whisper${ctrl}"))
            assertNull(buildSpeechDictationSetupParams(locale = "en${ctrl}US"))
        }
    }
}
