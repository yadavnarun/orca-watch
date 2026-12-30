package dev.orcawatch.orca

import java.security.MessageDigest
import java.util.UUID
import org.json.JSONArray
import org.json.JSONObject

/** Orca only accepts a write whose fingerprint matches what it computes from the same fields. */
internal object Mutations {
    internal const val MAX_GOAL_OBJECTIVE = 4000
    private const val MAX_SAFE_INTEGER = 9_007_199_254_740_991.0

    /** Message body keys excluded from provider echo and queued-edit body fingerprints. */
    val STRIPPED_MESSAGE_PAYLOAD_KEYS: Set<String> = setOf(
        "from",
        "typedBy",
        "quoted",
        "origin",
        "asker",
        "connectorConversation",
        "leaveEligible",
        "connectorDelivery",
        "connectorClaim",
        "carriedCards",
        "carriedAskers",
        "memorySource",
        "triggeredBy",
        "automationRun",
        "itemOwner",
    )

    /** Returns a shallow clone of [body] without [STRIPPED_MESSAGE_PAYLOAD_KEYS], never mutating [body]. */
    fun agentSessionMessagePayload(body: JSONObject): JSONObject {
        val copy = JSONObject()
        val keys = body.keys()
        while (keys.hasNext()) {
            val key = keys.next()
            if (key !in STRIPPED_MESSAGE_PAYLOAD_KEYS) {
                copy.put(key, body.get(key))
            }
        }
        return copy
    }

    /** Body-only fingerprint matching Orca's `agentSessionSendBodyFingerprint` (method `agentSession.send`). */
    fun queuedMessageBodyFingerprint(sessionId: String, body: JSONObject): String {
        val normalized = if (body.opt("kind") == "message") agentSessionMessagePayload(body) else body
        return fingerprint("agentSession.send", sessionId, JSONObject().put("body", normalized))
    }

    fun send(sessionId: String, fence: Int, operationId: String, text: String, delivery: String? = null): JSONObject {
        val body = JSONObject()
            .put("kind", "message")
            .put("role", "user")
            .put("blocks", JSONArray().put(JSONObject().put("type", "text").put("text", text.trimEnd())))
        val fields = JSONObject().put("body", body)
        if (delivery != null) fields.put("delivery", delivery)
        return wrap("agentSession.send", sessionId, fence, operationId, fields)
    }

    fun answerApproval(sessionId: String, fence: Int, operationId: String, approval: Approval, optionId: String): JSONObject =
        // Orca fingerprints approvals under this name, not under the method it is called by.
        wrap(
            "agentSession.respondTo:approval", sessionId, fence, operationId,
            JSONObject().put("itemId", approval.itemId).put("expectedRevision", approval.revision).put("optionId", optionId),
        )

    fun answerQuestion(sessionId: String, fence: Int, operationId: String, question: Prompt.Question, answers: Map<Int, Answer>): JSONObject {
        val given = JSONArray()
        question.asks.forEachIndexed { index, ask ->
            val answer = answers.getValue(index)
            val json = JSONObject().put("questionId", ask.id).put("optionIds", JSONArray(answer.picks.map { it.id }))
            answer.words?.trim()?.ifEmpty { null }?.let { json.put("other", it) }
            given.put(json)
        }
        return wrap(
            "agentSession.respondTo:question", sessionId, fence, operationId,
            JSONObject().put("itemId", question.itemId).put("expectedRevision", question.revision).put("answers", given),
        )
    }

    /** Stops [turnId], and nothing else should another turn have begun since. */
    fun cancel(sessionId: String, fence: Int, operationId: String, turnId: String): JSONObject =
        wrap("agentSession.cancel", sessionId, fence, operationId, JSONObject().put("turnId", turnId))

    /** Changes one chat option (such as "model" or "effort") for the next turn. */
    fun setOption(sessionId: String, fence: Int, operationId: String, key: String, value: String): JSONObject =
        wrap("agentSession.setOption", sessionId, fence, operationId, JSONObject().put("key", key).put("value", value))

    /** Runs a conversation command (such as "clear" or "compact") on the chat. */
    fun conversationCommand(
        sessionId: String,
        fence: Int,
        operationId: String,
        command: String,
        instructions: String? = null,
        delivery: String? = null,
    ): JSONObject {
        val fields = JSONObject().put("command", command)
        if (instructions != null) fields.put("instructions", instructions)
        if (delivery != null) fields.put("delivery", delivery)
        return wrap("agentSession.conversationCommand", sessionId, fence, operationId, fields)
    }

    /** Sends a queued message immediately. */
    fun queuedMessageSend(sessionId: String, fence: Int, operationId: String, messageId: String): JSONObject =
        wrap("agentSession.queuedMessageSend", sessionId, fence, operationId, JSONObject().put("messageId", messageId))

    /** Removes a queued message from this chat's queue. */
    fun queuedMessageDelete(sessionId: String, fence: Int, operationId: String, messageId: String): JSONObject =
        wrap("agentSession.queuedMessageDelete", sessionId, fence, operationId, JSONObject().put("messageId", messageId))

    /** Moves a queued message before [beforeMessageId], or to the end of the queue when null. */
    fun queuedMessageMoveBefore(
        sessionId: String,
        fence: Int,
        operationId: String,
        messageId: String,
        beforeMessageId: String?,
    ): JSONObject {
        val fields = JSONObject()
            .put("messageId", messageId)
            .put("beforeMessageId", beforeMessageId ?: JSONObject.NULL)
        return wrap("agentSession.queuedMessageMove", sessionId, fence, operationId, fields)
    }

    /** Moves a queued message immediately after [afterMessageId]. */
    fun queuedMessageMoveAfter(
        sessionId: String,
        fence: Int,
        operationId: String,
        messageId: String,
        afterMessageId: String,
    ): JSONObject {
        val fields = JSONObject()
            .put("messageId", messageId)
            .put("afterMessageId", afterMessageId)
        return wrap("agentSession.queuedMessageMove", sessionId, fence, operationId, fields)
    }

    /** Resumes sending waiting messages after the queue was paused. */
    fun queuedMessagesResume(sessionId: String, fence: Int, operationId: String): JSONObject =
        wrap("agentSession.queuedMessagesResume", sessionId, fence, operationId, JSONObject())

    /**
     * Updates the text of a queued message, matching strict `QueuedMessageUpdateParams`.
     * Omits `images` and `skills` so Orca preserves existing attachments.
     */
    fun queuedMessageUpdate(
        sessionId: String,
        expectedRuntimeFence: Long?,
        clientOperationId: String,
        messageId: String,
        expectedBodyFingerprint: String,
        text: String,
    ): JSONObject {
        val fields = JSONObject()
            .put("messageId", messageId)
            .put("expectedBodyFingerprint", expectedBodyFingerprint)
            .put("text", text)
        val envelope = JSONObject()
            .put("sessionId", sessionId)
            .put("clientOperationId", clientOperationId)
            .put("expectedRuntimeFence", expectedRuntimeFence ?: JSONObject.NULL)
            .put("payloadFingerprint", fingerprint("agentSession.queuedMessageUpdate", sessionId, fields))
        return JSONObject(fields, fields.keys().asSequence().toList().toTypedArray()).put("envelope", envelope)
    }

    /** Acquires an ephemeral edit hold on a queued message. */
    fun queuedMessageEditHoldAcquire(
        sessionId: String,
        messageId: String,
        editId: String,
        expectedBodyFingerprint: String,
    ): JSONObject = JSONObject()
        .put("action", "acquire")
        .put("sessionId", sessionId)
        .put("messageId", messageId)
        .put("editId", editId)
        .put("expectedBodyFingerprint", expectedBodyFingerprint)

    /** Renews an active edit hold on a queued message. */
    fun queuedMessageEditHoldRenew(
        sessionId: String,
        messageId: String,
        editId: String,
    ): JSONObject = JSONObject()
        .put("action", "renew")
        .put("sessionId", sessionId)
        .put("messageId", messageId)
        .put("editId", editId)

    /** Releases an active edit hold on a queued message. */
    fun queuedMessageEditHoldRelease(
        sessionId: String,
        messageId: String,
        editId: String,
    ): JSONObject = JSONObject()
        .put("action", "release")
        .put("sessionId", sessionId)
        .put("messageId", messageId)
        .put("editId", editId)

    /** Sends multiple waiting queued messages together as one batch. */
    fun queuedMessagesSendAll(
        sessionId: String,
        operationId: String,
        expectedFence: Long?,
        revision: String,
        messageIds: List<String>,
        liveTurnId: String? = null,
    ): JSONObject {
        val batch = JSONObject()
            .put("revision", revision)
            .put("messageIds", JSONArray(messageIds))
        if (liveTurnId != null) batch.put("liveTurnId", liveTurnId)
        val fields = JSONObject().put("batch", batch)
        return wrapWithFence("agentSession.queuedMessagesSendAll", sessionId, expectedFence, operationId, fields)
    }

    /** Changes this chat's thread goal. */
    fun threadGoal(sessionId: String, fence: Int, operationId: String, change: JSONObject): JSONObject =
        wrap("agentSession.threadGoal", sessionId, fence, operationId, JSONObject().put("change", change))

    /** Sets or replaces this chat's thread goal objective. */
    fun setThreadGoal(sessionId: String, fence: Int, operationId: String, objective: String): JSONObject {
        val trimmed = objective.trim()
        val clean = if (trimmed.length > MAX_GOAL_OBJECTIVE) {
            val cut = trimmed.substring(0, MAX_GOAL_OBJECTIVE)
            if (Character.isHighSurrogate(cut.last())) cut.dropLast(1) else cut
        } else {
            trimmed
        }
        require(clean.isNotEmpty()) { "Goal objective cannot be empty" }
        return threadGoal(sessionId, fence, operationId, JSONObject().put("kind", "set").put("objective", clean))
    }

    /** Pauses or resumes this chat's thread goal. */
    fun setThreadGoalStatus(sessionId: String, fence: Int, operationId: String, status: String): JSONObject {
        require(status == "active" || status == "paused") { "Invalid thread goal status: $status" }
        return threadGoal(sessionId, fence, operationId, JSONObject().put("kind", "status").put("status", status))
    }

    /** Clears this chat's thread goal. */
    fun clearThreadGoal(sessionId: String, fence: Int, operationId: String): JSONObject =
        threadGoal(sessionId, fence, operationId, JSONObject().put("kind", "clear"))

    /** Rewinds the chat transcript back to [itemId], omitting `restoreFiles` unless explicitly requested. */
    fun rewind(
        sessionId: String,
        fence: Int,
        operationId: String,
        itemId: String,
        expectedEpoch: String,
        restoreFiles: Boolean? = null,
    ): JSONObject {
        val fields = JSONObject()
            .put("itemId", itemId)
            .put("expectedEpoch", expectedEpoch)
        if (restoreFiles != null) fields.put("restoreFiles", restoreFiles)
        return wrap("agentSession.rewind", sessionId, fence, operationId, fields)
    }

    /**
     * Builds an at-rest draft `agentSession.create` payload.
     * Omits `firstMessage`, `resumeFrom`, `forkFrom`, `tabId`, and `optionsMode`.
     */
    fun createSession(
        sessionId: String,
        operationId: String,
        worktree: String,
        agent: String,
        options: Map<String, String>? = null,
    ): JSONObject {
        val fields = JSONObject()
            .put("worktree", worktree)
            .put("agent", agent)
        val optionsJson = if (!options.isNullOrEmpty()) {
            JSONObject().apply {
                for ((key, value) in options) put(key, value)
            }
        } else {
            null
        }
        if (optionsJson != null) fields.put("options", optionsJson)
        val envelope = JSONObject()
            .put("sessionId", sessionId)
            .put("clientOperationId", operationId)
            .put("expectedRuntimeFence", JSONObject.NULL)
            .put("payloadFingerprint", fingerprint("agentSession.create", sessionId, fields))
        val request = JSONObject()
            .put("envelope", envelope)
            .put("worktree", worktree)
            .put("agent", agent)
        if (optionsJson != null) request.put("options", optionsJson)
        return request
    }

    /**
     * Builds an `agentSession.ensure` payload fingerprinted under `agentSession.attach`.
     * Omits `adoptedProviderHandle` and includes `providerHandle` only when non-null.
     */
    fun ensureSession(
        sessionId: String,
        expectedRuntimeFence: Long?,
        operationId: String,
        location: JSONObject,
        provider: String,
        agent: String,
        accountHome: JSONObject,
        providerHandle: JSONObject? = null,
    ): JSONObject {
        val fence: Any = expectedRuntimeFence ?: JSONObject.NULL
        val fields = JSONObject()
            .put("location", location)
            .put("provider", provider)
            .put("agent", agent)
            .put("accountHome", accountHome)
            .put("runtimeKind", "native")
            .put("expectedRuntimeFence", fence)
        if (providerHandle != null) fields.put("providerHandle", providerHandle)
        val envelope = JSONObject()
            .put("sessionId", sessionId)
            .put("clientOperationId", operationId)
            .put("expectedRuntimeFence", fence)
            .put("payloadFingerprint", fingerprint("agentSession.attach", sessionId, fields))
        val request = JSONObject()
            .put("envelope", envelope)
            .put("location", location)
            .put("provider", provider)
            .put("agent", agent)
            .put("accountHome", accountHome)
            .put("runtimeKind", "native")
        if (providerHandle != null) request.put("providerHandle", providerHandle)
        return request
    }

    fun newOperationId(now: Long = System.currentTimeMillis()): String = "$now-${UUID.randomUUID().toString().replace("-", "")}"

    fun fingerprint(method: String, sessionId: String, fields: JSONObject): String {
        val text = canonical(JSONObject().put("method", method).put("sessionId", sessionId).put("fields", fields))
        return MessageDigest.getInstance("SHA-256").digest(text.toByteArray()).joinToString("") { "%02x".format(it) }
    }

    private fun wrap(method: String, sessionId: String, fence: Int, operationId: String, fields: JSONObject): JSONObject =
        wrapWithFence(method, sessionId, fence.toLong(), operationId, fields)

    private fun wrapWithFence(
        method: String,
        sessionId: String,
        expectedFence: Long?,
        operationId: String,
        fields: JSONObject,
    ): JSONObject {
        val envelope = JSONObject()
            .put("sessionId", sessionId)
            .put("clientOperationId", operationId)
            .put("expectedRuntimeFence", expectedFence ?: JSONObject.NULL)
            .put("payloadFingerprint", fingerprint(method, sessionId, fields))
        return JSONObject(fields, fields.keys().asSequence().toList().toTypedArray()).put("envelope", envelope)
    }

    /** Sorted keys and JavaScript's string escaping, so the hash equals Orca's. */
    internal fun canonical(value: Any?): String = when (value) {
        is JSONObject -> value.keys().asSequence().sorted().joinToString(",", "{", "}") { "${quote(it)}:${canonical(value.get(it))}" }
        is JSONArray -> (0 until value.length()).joinToString(",", "[", "]") { canonical(value.get(it)) }
        is String -> quote(value)
        is Double -> formatCanonicalNumber(value) ?: value.toString()
        is Float -> formatCanonicalNumber(value.toDouble()) ?: value.toDouble().toString()
        else -> value.toString()
    }

    private fun formatCanonicalNumber(value: Double): String? =
        if (value.isFinite() && value % 1.0 == 0.0 && Math.abs(value) <= MAX_SAFE_INTEGER) {
            value.toLong().toString()
        } else {
            null
        }

    private fun quote(text: String): String = buildString {
        append('"')
        text.forEachIndexed { i, c ->
            when {
                c == '"' -> append("\\\"")
                c == '\\' -> append("\\\\")
                c == '\b' -> append("\\b")
                c == '\u000C' -> append("\\f")
                c == '\n' -> append("\\n")
                c == '\r' -> append("\\r")
                c == '\t' -> append("\\t")
                c < ' ' || isLoneSurrogate(text, i) -> append("\\u%04x".format(c.code))
                else -> append(c)
            }
        }
        append('"')
    }

    private fun isLoneSurrogate(text: String, at: Int): Boolean {
        val c = text[at]
        return (c.isHighSurrogate() && text.getOrNull(at + 1)?.isLowSurrogate() != true) ||
            (c.isLowSurrogate() && text.getOrNull(at - 1)?.isHighSurrogate() != true)
    }
}
