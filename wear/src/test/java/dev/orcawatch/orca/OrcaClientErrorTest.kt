package dev.orcawatch.orca

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class OrcaClientErrorTest {
    @Test
    fun unwrapsBareAndPrefixedZodIssueArrays() {
        val bare = """[{"code":"custom","path":["branch"],"message":"Branch name is invalid"}]"""
        assertEquals("Branch name is invalid", humanizeRpcError(JSONObject().put("message", bare)))

        val prefixed = "ZodError: $bare"
        assertEquals("Branch name is invalid", humanizeRpcError(JSONObject().put("message", prefixed)))
    }

    @Test
    fun takesFirstUsableIssueFromMultiIssueZodArray() {
        val raw = """[{"code":"custom"},{"code":"custom","message":"First real issue"},{"code":"custom","message":"Second issue"}]"""
        assertEquals("First real issue", humanizeRpcError(JSONObject().put("message", raw)))
    }

    @Test
    fun formatsGenericZodMessagesWithPathLeaf() {
        val required = """[{"code":"invalid_type","path":["params","sessionId"],"message":"Required"}]"""
        assertEquals("Invalid sessionId", humanizeRpcError(JSONObject().put("message", required)))

        val invalidInput = """ZodError: [{"code":"invalid_type","path":["limit"],"message":"Invalid input"}]"""
        assertEquals("Invalid limit", humanizeRpcError(JSONObject().put("message", invalidInput)))
    }

    @Test
    fun fallsBackWhenJsonArrayHasNoUsableMessage() {
        val raw = """[{"code":"custom","path":["foo"]}]"""
        assertEquals("Orca refused the request", humanizeRpcError(JSONObject().put("message", raw)))
        assertEquals(
            "Item changed — refresh and try again",
            humanizeRpcError(JSONObject().put("code", "item_changed").put("message", raw)),
        )
    }

    @Test
    fun unwrapsJsonObjectAndNestedError() {
        val direct = """{"message":"Direct object failure"}"""
        assertEquals("Direct object failure", humanizeRpcError(JSONObject().put("message", direct)))

        val nestedString = """{"error":"timeout"}"""
        assertEquals("Orca took too long to answer", humanizeRpcError(JSONObject().put("message", nestedString)))

        val nestedObject = """{"error":{"message":"Nested failure"}}"""
        assertEquals("Nested failure", humanizeRpcError(JSONObject().put("message", nestedObject)))

        val unusable = """{"code":"internal"}"""
        assertEquals("Orca refused the request", humanizeRpcError(JSONObject().put("message", unusable)))
    }

    @Test
    fun extractsMessageFromTruncatedJsonOrFallsBack() {
        val truncatedWithMessage = """[{"code":"invalid_type","message":"Bad \"branch\" name","path":["a","""
        assertEquals("""Bad "branch" name""", humanizeRpcError(JSONObject().put("message", truncatedWithMessage)))

        val truncatedObject = "{\n  \"message\": \"Saved failed\\\\later\",\n  \"rest\":"
        assertEquals("""Saved failed\later""", humanizeRpcError(JSONObject().put("message", truncatedObject)))

        val truncatedWithoutMessage = """[{"code":"invalid_type","path":["sessionId"""
        assertEquals(
            "Orca took too long to answer",
            humanizeRpcError(JSONObject().put("code", "timeout").put("message", truncatedWithoutMessage)),
        )
        assertEquals(
            "Orca refused the request",
            humanizeRpcError(JSONObject().put("message", truncatedWithoutMessage)),
        )
    }

    @Test
    fun stripsIpcPrefixJsErrorPrefixAndStackTrace() {
        val raw = "Error invoking remote method 'git:diff': Error: Cannot read diff\n    at read (/app/main.js:12:3)\n    at run (/app/main.js:40:1)"
        assertEquals("Cannot read diff", humanizeRpcError(JSONObject().put("message", raw)))

        val typeErr = "Error invoking remote method 'bots:run': TypeError: bad state\n  at tick (a.js:1:2)"
        assertEquals("bad state", humanizeRpcError(JSONObject().put("message", typeErr)))

        val controlChars = "Line\tone\u0007   here\nsecond line"
        assertEquals("Line one here", humanizeRpcError(JSONObject().put("message", controlChars)))
    }

    @Test
    fun preservesCallerHandledPassthroughTokens() {
        assertEquals("look_now_disabled", humanizeRpcError(JSONObject().put("message", "look_now_disabled")))
        assertEquals("tidy_now_busy", humanizeRpcError(JSONObject().put("message", "tidy_now_busy")))
        assertEquals(
            "agent_session_operation_unknown",
            humanizeRpcError(JSONObject().put("code", "agent_session_operation_unknown")),
        )
        assertEquals(
            "agent_launch_tab_closed",
            humanizeRpcError(JSONObject().put("message", "Error: agent_launch_tab_closed")),
        )
    }

    @Test
    fun mapsKnownCodesAndEnoent() {
        assertEquals("Update Orca on this computer to use this", humanizeRpcError(JSONObject().put("code", "method_not_found")))
        assertEquals("That computer isn't reachable right now", humanizeRpcError(JSONObject().put("code", "remote_runtime_unavailable")))
        assertEquals("That computer isn't reachable right now", humanizeRpcError(JSONObject().put("code", "runtime_unavailable")))
        assertEquals("Orca no longer accepts this watch", humanizeRpcError(JSONObject().put("code", "unauthorized")))
        assertEquals("This action isn't allowed from the watch", humanizeRpcError(JSONObject().put("code", "forbidden")))
        assertEquals("Orca took too long to answer", humanizeRpcError(JSONObject().put("code", "timeout")))
        assertEquals("Bots are turned off in Orca", humanizeRpcError(JSONObject().put("code", "bots_disabled")))
        assertEquals("That workspace is no longer open", humanizeRpcError(JSONObject().put("code", "selector_not_found")))
        assertEquals("File is too large for the watch", humanizeRpcError(JSONObject().put("code", "file_too_large")))
        assertEquals("Diff is too large to show here", humanizeRpcError(JSONObject().put("code", "git_diff_too_large")))
        assertEquals("Already answered", humanizeRpcError(JSONObject().put("code", "approval_not_open")))
        assertEquals("Answer this in Orca", humanizeRpcError(JSONObject().put("code", "approval_requires_person")))
        assertEquals("Item changed — refresh and try again", humanizeRpcError(JSONObject().put("message", "item_changed")))
        assertEquals("File not found", humanizeRpcError(JSONObject().put("code", "file_not_found")))
        assertEquals("Team sharing is turned off in Orca", humanizeRpcError(JSONObject().put("code", "shared_bot_phone_refused")))
        assertEquals("That shared agent is no longer available", humanizeRpcError(JSONObject().put("code", "shared_bot_unknown")))
        assertEquals("That agent's computer is offline", humanizeRpcError(JSONObject().put("code", "shared_bot_host_offline")))
        assertEquals("Open this document in Orca", humanizeRpcError(JSONObject().put("code", "renderer_unavailable")))
        assertEquals("That tab is no longer open", humanizeRpcError(JSONObject().put("code", "tab_not_found")))
        assertEquals(
            "File not found",
            humanizeRpcError(JSONObject().put("message", "ENOENT: no such file or directory, open '/tmp/x'")),
        )
    }

    @Test
    fun humanizesUnknownSnakeCaseTokens() {
        assertEquals("Workspace already exists", humanizeRpcError(JSONObject().put("message", "workspace_already_exists")))
        assertEquals("Rate limit hit", humanizeRpcError(JSONObject().put("code", "rate_limit_hit")))
    }

    @Test
    fun passesNormalProseThroughUnchangedAndCapsAt180Chars() {
        val prose = "Please commit your changes before rebasing."
        assertEquals(prose, humanizeRpcError(JSONObject().put("code", "conflict").put("message", prose)))

        val long = "a".repeat(220)
        val capped = humanizeRpcError(JSONObject().put("message", long))
        assertEquals(180, capped.length)
        assertTrue(capped.endsWith("…"))
        assertEquals("a".repeat(179) + "…", capped)
    }

    @Test
    fun handlesNullAndBlankErrorsWithDefaultFallback() {
        assertEquals("Orca refused the request", humanizeRpcError(null))
        assertEquals("Orca refused the request", humanizeRpcError(JSONObject()))
        assertEquals("Orca refused the request", humanizeRpcError(JSONObject().put("message", "   \n\t  ")))
        assertEquals("Orca refused the request", humanizeRpcError(JSONObject().put("code", "internal").put("message", "  ")))
    }

    @Test
    fun parsesMethodNotFoundAndMethodNotSupportedRpcErrors() {
        val notFound = RpcError.parse(JSONObject().put("code", "method_not_found"))
        assertEquals("method_not_found", notFound.code)
        assertEquals("Update Orca on this computer to use this", notFound.message)
        assertNull(notFound.refusalCode)
        assertNull(notFound.refusalReason)

        val notSupported = RpcError.parse(JSONObject().put("code", "method_not_supported"))
        assertEquals("method_not_supported", notSupported.code)
        assertEquals("Method not supported", notSupported.message)
        assertNull(notSupported.refusalCode)
        assertNull(notSupported.refusalReason)
    }

    @Test
    fun parsesJournalUnreadableRefusalReasons() {
        val corruptError = JSONObject()
            .put("code", "agent_session_journal_unreadable")
            .put("message", "Journal unreadable")
            .put(
                "data",
                JSONObject().put(
                    "refusal",
                    JSONObject()
                        .put("code", "journal_unreadable")
                        .put("details", JSONObject().put("reason", "journalCorrupt")),
                ),
            )
        val corrupt = RpcError.parse(corruptError)
        assertEquals("agent_session_journal_unreadable", corrupt.code)
        assertEquals("Journal unreadable", corrupt.message)
        assertEquals("journal_unreadable", corrupt.refusalCode)
        assertEquals("journalCorrupt", corrupt.refusalReason)

        val newerError = JSONObject()
            .put("code", "agent_session_journal_unreadable")
            .put("message", "Journal written by newer Orca")
            .put(
                "data",
                JSONObject().put(
                    "refusal",
                    JSONObject()
                        .put("code", "journal_unreadable")
                        .put("details", JSONObject().put("reason", "journalWrittenByNewerOrca")),
                ),
            )
        val newer = RpcError.parse(newerError)
        assertEquals("agent_session_journal_unreadable", newer.code)
        assertEquals("Journal written by newer Orca", newer.message)
        assertEquals("journal_unreadable", newer.refusalCode)
        assertEquals("journalWrittenByNewerOrca", newer.refusalReason)
    }

    @Test
    fun parsesStructuredAgentSessionUnsupportedRefusalReason() {
        val error = JSONObject()
            .put("code", "structured_agent_session_unsupported")
            .put("message", "Structured agent session unsupported")
            .put(
                "data",
                JSONObject().put(
                    "refusal",
                    JSONObject()
                        .put("code", "structured_agent_session_unsupported")
                        .put("details", JSONObject().put("reason", "clientCapabilityMissing")),
                ),
            )
        val parsed = RpcError.parse(error)
        assertEquals("structured_agent_session_unsupported", parsed.code)
        assertEquals("Structured agent session unsupported", parsed.message)
        assertEquals("structured_agent_session_unsupported", parsed.refusalCode)
        assertEquals("clientCapabilityMissing", parsed.refusalReason)
    }

    @Test
    fun parsesMissingDataRefusalAndNullRpcErrors() {
        val missingData = RpcError.parse(JSONObject().put("code", "timeout"))
        assertEquals("timeout", missingData.code)
        assertEquals("Orca took too long to answer", missingData.message)
        assertNull(missingData.refusalCode)
        assertNull(missingData.refusalReason)

        val missingRefusal = RpcError.parse(
            JSONObject()
                .put("code", "conflict")
                .put("data", JSONObject().put("other", "value")),
        )
        assertEquals("conflict", missingRefusal.code)
        assertEquals("File changed on computer — refresh and try again", missingRefusal.message)
        assertNull(missingRefusal.refusalCode)
        assertNull(missingRefusal.refusalReason)

        val blankAndNonString = RpcError.parse(
            JSONObject()
                .put("code", "  method_not_found  ")
                .put(
                    "data",
                    JSONObject().put(
                        "refusal",
                        JSONObject()
                            .put("code", "   ")
                            .put("details", JSONObject().put("reason", 42)),
                    ),
                ),
        )
        assertEquals("method_not_found", blankAndNonString.code)
        assertEquals("Update Orca on this computer to use this", blankAndNonString.message)
        assertNull(blankAndNonString.refusalCode)
        assertNull(blankAndNonString.refusalReason)

        val nullError = RpcError.parse(null)
        assertNull(nullError.code)
        assertEquals("Orca refused the request", nullError.message)
        assertNull(nullError.refusalCode)
        assertNull(nullError.refusalReason)
    }

    @Test
    fun createsTransportRpcErrorWithoutCodeOrRefusalMetadata() {
        val err = RpcError.transport("Lost the connection to Orca")
        assertNull(err.code)
        assertEquals("Lost the connection to Orca", err.message)
        assertNull(err.refusalCode)
        assertNull(err.refusalReason)
    }

    @Test
    fun usesUpdatedTimeoutsForManagedServerUpdateAndAccountsList() {
        assertEquals(900_000L, timeoutForMethod("managedServer.update"))
        assertEquals(120_000L, timeoutForMethod("accounts.list"))
    }
}
