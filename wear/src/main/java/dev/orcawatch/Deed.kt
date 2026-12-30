package dev.orcawatch

import android.content.Intent
import dev.orcawatch.orca.Approval
import dev.orcawatch.orca.BotDirectory
import org.json.JSONException
import org.json.JSONObject

/** An answer given on an alert, to be passed on once Orca is reached. It names what it answers, so it can't land on anything newer. */
data class Deed(
    val target: Target,
    /** Words for the chat or the item. */
    val text: String? = null,
    /** The item event that asked. */
    val eventId: String? = null,
    /** The approval as it was shown, and the answer to it. */
    val approvalId: String? = null,
    /** Present when answering a worker's approval rather than a chat's own. */
    val dispatchId: String? = null,
    val revision: Int = 0,
    val allow: Boolean = false,
    /** Orca posts an item answer with the same id only once. */
    val requestId: String = BotDirectory.newRequestId(),
    /** Present when answering a paired-server access ask from an alert (`"once"` or `"not_now"` only). */
    val pairedAskDecision: String? = null,
) {
    val isPairedAsk: Boolean
        get() = !target.pairedAskId.isNullOrBlank() && pairedAskDecision in ALLOWED_PAIRED_DECISIONS

    fun answers(approval: Approval) = approval.itemId == approvalId && approval.revision == revision

    fun toJson(): JSONObject = JSONObject()
        .put("text", text)
        .put("eventId", eventId)
        .put("approvalId", approvalId)
        .put("dispatchId", dispatchId)
        .put("revision", revision)
        .put("allow", allow)
        .put("requestId", requestId)
        .put("pairedAskDecision", pairedAskDecision)

    fun into(intent: Intent): Intent = target.into(intent).putExtra(EXTRA, toJson().toString())

    companion object {
        private const val EXTRA = "deed"
        private val ALLOWED_PAIRED_DECISIONS = setOf("once", "not_now")

        internal fun parseJson(target: Target, json: JSONObject, words: String? = null): Deed? {
            fun text(name: String) = if (json.isNull(name)) null else json.optString(name)
            val requestId = text("requestId") ?: return null
            val deed = Deed(
                target = target,
                text = words ?: text("text"),
                eventId = text("eventId"),
                approvalId = text("approvalId"),
                dispatchId = text("dispatchId"),
                revision = json.optInt("revision"),
                allow = json.optBoolean("allow"),
                requestId = requestId,
                pairedAskDecision = text("pairedAskDecision"),
            )
            return deed.takeIf { it.isPairedAsk || it.approvalId != null || !it.text.isNullOrBlank() }
        }

        /** [words] are what was spoken or typed on the alert. */
        fun from(intent: Intent, words: String?): Deed? {
            val target = Target.from(intent) ?: return null
            val raw = intent.getStringExtra(EXTRA) ?: return null
            return try {
                parseJson(target, JSONObject(raw), words)
            } catch (_: JSONException) {
                null
            }
        }
    }
}
