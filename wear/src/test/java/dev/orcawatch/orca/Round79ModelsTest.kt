package dev.orcawatch.orca

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class Round79ModelsTest {
    @Test
    fun hostUpdateStatusParsesExternallyManagedAndManualOnly() {
        val defaults = HostUpdateStatus.parse(
            JSONObject()
                .put("appVersion", "1.0.0")
                .put("status", JSONObject().put("state", "available"))
                .put("support", JSONObject().put("automatic", true)),
        )!!
        assertFalse(defaults.externallyManaged)
        assertFalse(defaults.manualOnly)
        assertTrue(defaults.canDownload)

        val managedAndManual = HostUpdateStatus.parse(
            JSONObject()
                .put("appVersion", "1.0.0")
                .put(
                    "status",
                    JSONObject()
                        .put("state", "available")
                        .put("externallyManaged", true),
                )
                .put(
                    "support",
                    JSONObject()
                        .put("automatic", true)
                        .put("manualOnly", true),
                ),
        )!!
        assertTrue(managedAndManual.externallyManaged)
        assertTrue(managedAndManual.manualOnly)
        assertFalse(managedAndManual.canDownload)

        // Flags are scoped to `status.externallyManaged` and `support.manualOnly`.
        val topLevelIgnored = HostUpdateStatus.parse(
            JSONObject()
                .put("appVersion", "1.0.0")
                .put("externallyManaged", true)
                .put("manualOnly", true)
                .put("status", JSONObject().put("state", "available"))
                .put("support", JSONObject().put("automatic", true)),
        )!!
        assertFalse(topLevelIgnored.externallyManaged)
        assertFalse(topLevelIgnored.manualOnly)
        assertTrue(topLevelIgnored.canDownload)

        val nullAndWrongTypes = HostUpdateStatus.parse(
            JSONObject()
                .put("appVersion", "1.0.0")
                .put(
                    "status",
                    JSONObject()
                        .put("state", "available")
                        .put("externallyManaged", JSONObject.NULL),
                )
                .put(
                    "support",
                    JSONObject()
                        .put("automatic", true)
                        .put("manualOnly", 1),
                ),
        )!!
        assertFalse(nullAndWrongTypes.externallyManaged)
        assertFalse(nullAndWrongTypes.manualOnly)
        assertTrue(nullAndWrongTypes.canDownload)

        // Backward-compatible constructor defaults remain false.
        val legacy = HostUpdateStatus(
            appVersion = "1.0.0",
            runtimeId = "rt-1",
            automatic = true,
            installMode = "auto",
            supportReason = "supported",
            state = "available",
            version = "1.1.0",
            percent = null,
            message = null,
            installing = false,
            delayedUpdate = false,
            pinnedVersion = null,
        )
        assertFalse(legacy.externallyManaged)
        assertFalse(legacy.manualOnly)
        assertTrue(legacy.canDownload)
    }

    @Test
    fun hostUpdateStatusCanDownloadTruthTable() {
        val states = listOf(
            "idle",
            "checking",
            "available",
            "not-available",
            "downloading",
            "downloaded",
            "error",
        )
        for (state in states) {
            for (automatic in listOf(false, true)) {
                for (externallyManaged in listOf(false, true)) {
                    for (manualOnly in listOf(false, true)) {
                        val parsed = HostUpdateStatus.parse(
                            JSONObject()
                                .put("appVersion", "1.0.0")
                                .put(
                                    "status",
                                    JSONObject()
                                        .put("state", state)
                                        .put("externallyManaged", externallyManaged),
                                )
                                .put(
                                    "support",
                                    JSONObject()
                                        .put("automatic", automatic)
                                        .put("manualOnly", manualOnly),
                                ),
                        )!!
                        val expected = state == "available" && automatic && !externallyManaged && !manualOnly
                        assertEquals(
                            "state=$state automatic=$automatic externallyManaged=$externallyManaged manualOnly=$manualOnly",
                            expected,
                            parsed.canDownload,
                        )
                    }
                }
            }
        }
    }

    @Test
    fun gitLabCommentResultParsesSuccessWithComment() {
        val result = GitLabCommentResult.parse(
            JSONObject()
                .put("ok", true)
                .put(
                    "comment",
                    JSONObject()
                        .put("id", 77L)
                        .put("author", "alice")
                        .put("body", "Looks good!")
                        .put("createdAt", "2026-12-29T21:00:00Z")
                        .put("isBot", false)
                        .put("path", "src/Main.kt")
                        .put("isResolved", false)
                        .put("threadId", "disc-77"),
                )
                .put("error", JSONObject.NULL),
        )
        assertTrue(result.ok)
        assertNull(result.error)
        val comment = result.comment
        assertNotNull(comment)
        assertEquals(77L, comment!!.id)
        assertEquals("alice", comment.author)
        assertEquals("Looks good!", comment.body)
        assertEquals("2026-12-29T21:00:00Z", comment.createdAt)
        assertFalse(comment.isBot)
        assertEquals("src/Main.kt", comment.path)
        assertEquals(false, comment.isResolved)
        assertEquals("disc-77", comment.threadId)

        val invalidComment = GitLabCommentResult.parse(
            JSONObject()
                .put("ok", true)
                .put("comment", JSONObject().put("id", 0L).put("body", "No id")),
        )
        assertTrue(invalidComment.ok)
        assertNull(invalidComment.comment)
        assertNull(invalidComment.error)
    }

    @Test
    fun gitLabCommentResultParsesStringError() {
        val result = GitLabCommentResult.parse(
            JSONObject()
                .put("ok", false)
                .put("error", "Comment body is empty"),
        )
        assertFalse(result.ok)
        assertNull(result.comment)
        assertEquals("Comment body is empty", result.error)

        val blank = GitLabCommentResult.parse(
            JSONObject()
                .put("ok", false)
                .put("error", "   "),
        )
        assertFalse(blank.ok)
        assertNull(blank.error)
    }

    @Test
    fun gitLabCommentResultParsesClassifiedErrorObject() {
        val withMessageAndCode = GitLabCommentResult.parse(
            JSONObject()
                .put("ok", false)
                .put(
                    "error",
                    JSONObject()
                        .put("code", "rate_limited")
                        .put("message", "Too many requests"),
                ),
        )
        assertFalse(withMessageAndCode.ok)
        assertNull(withMessageAndCode.comment)
        assertEquals("Too many requests", withMessageAndCode.error)

        val codeFallback = GitLabCommentResult.parse(
            JSONObject()
                .put("ok", false)
                .put(
                    "error",
                    JSONObject()
                        .put("message", "   ")
                        .put("code", "forbidden"),
                ),
        )
        assertFalse(codeFallback.ok)
        assertEquals("forbidden", codeFallback.error)

        val emptyObject = GitLabCommentResult.parse(
            JSONObject()
                .put("ok", false)
                .put("error", JSONObject()),
        )
        assertFalse(emptyObject.ok)
        assertNull(emptyObject.error)
    }

    @Test
    fun gitLabCommentResultHandlesMissingNullAndWrongTypedFields() {
        val missing = GitLabCommentResult.parse(JSONObject())
        assertFalse(missing.ok)
        assertNull(missing.comment)
        assertNull(missing.error)

        val nulls = GitLabCommentResult.parse(
            JSONObject()
                .put("ok", JSONObject.NULL)
                .put("comment", JSONObject.NULL)
                .put("error", JSONObject.NULL),
        )
        assertFalse(nulls.ok)
        assertNull(nulls.comment)
        assertNull(nulls.error)

        val wrongTypes = GitLabCommentResult.parse(
            JSONObject()
                .put("ok", "yes")
                .put("comment", JSONArray())
                .put("error", 404),
        )
        assertFalse(wrongTypes.ok)
        assertNull(wrongTypes.comment)
        assertNull(wrongTypes.error)
    }
}
