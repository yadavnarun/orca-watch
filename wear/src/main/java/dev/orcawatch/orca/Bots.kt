package dev.orcawatch.orca

import org.json.JSONArray
import org.json.JSONObject
import java.math.BigDecimal
import java.math.BigInteger
import java.net.URI
import java.time.Instant
import java.util.Locale
import kotlin.math.roundToInt

/** A computer running Orca bots. [id] is null for the one the watch is paired with. */
data class Host(val id: String?, val name: String, val capabilities: Set<String> = emptySet())

/** Capability advertised by hosts supporting ready-for-review MR updates (`gitlab.updateMR`). */
const val GITLAB_READY_FOR_REVIEW = "gitlab.updateMR.readyForReview.v1"

/** Capability advertised by hosts supporting `targetTag` on `updater.check` and `expectedVersion` on `updater.install`. */
const val UPDATER_PINNED_VERSION = "updater.pinned-version.v1"

/** Prefix stripped when marking a GitLab draft/WIP merge request ready for review. */
val GITLAB_DRAFT_TITLE_PREFIX = Regex(
    """^(?:(?:draft|wip)\s*:\s*|(?:draft|wip)\s+-\s+|\[(?:draft|wip)\]\s*|\((?:draft|wip)\)\s*)""",
    RegexOption.IGNORE_CASE,
)

/** A bot's proactive Look around schedule and optional focus, matching Orca's `BotLookAround`. */
data class LookAround(
    val on: Boolean = true,
    val every: String = "every-4h",
    val weekdaysOnly: Boolean = true,
    val focus: String = "",
) {
    val everyLabel: String
        get() = when (every) {
            "every-2h" -> "Every 2 hours"
            "every-4h" -> "Every 4 hours"
            "twice-daily" -> "Twice a day"
            "mornings" -> "Each morning"
            else -> "Every 4 hours"
        }

    val summary: String
        get() = if (!on) "Off" else "$everyLabel · ${if (weekdaysOnly) "Weekdays" else "Every day"}"

    fun toJson(): JSONObject = JSONObject()
        .put("on", on)
        .put("every", every)
        .put("weekdaysOnly", weekdaysOnly)
        .put("focus", focus)

    companion object {
        val CHOICES = listOf(
            "every-2h" to "Every 2 hours",
            "every-4h" to "Every 4 hours",
            "twice-daily" to "Twice a day",
            "mornings" to "Each morning",
        )

        fun parse(json: JSONObject?): LookAround {
            if (json == null) return LookAround()
            val rawEvery = json.text("every")
            val every = if (CHOICES.any { it.first == rawEvery }) rawEvery!! else "every-4h"
            return LookAround(
                on = json.optBoolean("on", true),
                every = every,
                weekdaysOnly = json.optBoolean("weekdaysOnly", true),
                focus = json.optString("focus", "").trim(),
            )
        }
    }
}

/** [colour] and [outfit] are how its owner dressed it in Orca, if they did. */
data class Bot(
    val host: Host,
    val id: String,
    val name: String,
    val paused: Boolean,
    val asksBeforeActing: Boolean,
    val colour: String? = null,
    val outfit: String? = null,
    val lookAround: LookAround = LookAround(),
    val folderWorkspaceId: String? = null,
    val agent: String? = null,
    val firstRun: Boolean = false,
    val remoteOfferKickoff: Boolean = false,
) {
    val key: String get() = "${host.id}/$id"

    /** As Orca lists it, for [parse] to read back later. */
    fun toJson(): JSONObject = JSONObject().put("id", id).put("name", name).put("paused", paused)
        .put("permissionMode", if (asksBeforeActing) "ask" else "").put("avatarColor", colour).put("avatarOutfit", outfit)
        .put("lookAround", lookAround.toJson()).put("folderWorkspaceId", folderWorkspaceId)
        .apply {
            if (agent != null) put("agent", agent)
            if (firstRun) put("firstRun", true)
            if (remoteOfferKickoff) put("remoteOfferKickoff", true)
        }

    companion object {
        fun parse(json: JSONObject, host: Host) = Bot(
            host, json.getString("id"), json.getString("name"), json.optBoolean("paused"), json.optString("permissionMode") == "ask",
            json.text("avatarColor"), json.text("avatarOutfit"), LookAround.parse(json.optJSONObject("lookAround")),
            json.text("folderWorkspaceId"),
            agent = json.text("agent"),
            firstRun = json.opt("firstRun") == true,
            remoteOfferKickoff = json.opt("remoteOfferKickoff") == true,
        )

        fun parseOrNull(json: JSONObject, host: Host): Bot? {
            val id = json.text("id") ?: return null
            val name = json.text("name") ?: return null
            return Bot(
                host,
                id,
                name,
                json.optBoolean("paused"),
                json.optString("permissionMode") == "ask",
                json.text("avatarColor"),
                json.text("avatarOutfit"),
                LookAround.parse(json.optJSONObject("lookAround")),
                json.text("folderWorkspaceId"),
                agent = json.text("agent"),
                firstRun = json.opt("firstRun") == true,
                remoteOfferKickoff = json.opt("remoteOfferKickoff") == true,
            )
        }
    }
}

/** One remembered fact parsed from a bot's `MEMORY.md`, matching Orca's `parseBotMemoryFacts`. */
data class MemoryFact(
    val text: String,
    val date: String? = null,
    val source: String? = null,
) {
    companion object {
        private const val SOURCE_SEP = " · from: "
        private const val SEED_INTRO = "One line per fact, newest first. Longer notes go in memory/<topic>.md."
        private val FACT_LINE = Regex("""^\s*[-*]\s+(.*)$""")
        private val NOT_A_FACT = Regex("""^(?:#{1,6}(?:\s|$)|\||<!--|[\s*_=:-]+$)""")
        private val DATED = Regex("""^(\d{4}-\d{2}-\d{2})(?:\s*[:\u2013\u2014-]\s*|\s+)(.*)$""")
        private val FENCE = Regex("""^\s*(`{3,}|~{3,})""")

        fun parseAll(markdown: String): List<MemoryFact> {
            val out = ArrayList<MemoryFact>()
            var fenceMarker: Char? = null
            var fenceLen = 0
            for (raw in markdown.lineSequence()) {
                val fence = FENCE.find(raw)?.groupValues?.get(1)
                if (fence != null) {
                    val ch = fence[0]
                    if (fenceMarker == null) {
                        fenceMarker = ch
                        fenceLen = fence.length
                        continue
                    } else if (fenceMarker == ch && fence.length >= fenceLen && raw.trim().all { it == ch }) {
                        fenceMarker = null
                        fenceLen = 0
                        continue
                    }
                }
                if (fenceMarker != null) continue
                val body = FACT_LINE.matchEntire(raw)?.groupValues?.get(1)?.trim() ?: continue
                if (body.isEmpty() || body == SEED_INTRO || NOT_A_FACT.containsMatchIn(body)) continue
                val sepAt = body.lastIndexOf(SOURCE_SEP)
                val (beforeSource, source) = if (sepAt > 0) {
                    body.substring(0, sepAt).trim() to body.substring(sepAt + SOURCE_SEP.length).trim().ifEmpty { null }
                } else {
                    body to null
                }
                val dated = DATED.matchEntire(beforeSource)
                val date = dated?.groupValues?.get(1)
                val text = (dated?.groupValues?.get(2) ?: beforeSource).trim()
                if (text.isNotEmpty() && text != SEED_INTRO) out += MemoryFact(text, date, source)
            }
            return out
        }
    }
}

/** One of a bot's chats. [title] and [preview] are as Orca lists them. */
data class Chat(
    val sessionId: String,
    val title: String,
    val origin: String,
    val needsYou: Boolean,
    val replying: Boolean,
    /** Titles of the work its workers are busy with. */
    val busyWith: List<String>,
    val closed: Boolean,
    val lastActiveAt: Long,
    /** Titles of its workers that wait on the owner; those are answered in Orca. */
    val waitingWorkers: List<String>,
) {
    val isHome: Boolean get() = origin == "home"
    val working: Boolean get() = replying || busyWith.isNotEmpty()

    companion object {
        fun parse(json: JSONObject) = Chat(
            sessionId = json.text("liveSessionId") ?: json.getString("chatId"),
            title = json.text("title") ?: "Chat",
            origin = json.optString("origin"),
            needsYou = json.optString("live") == "needs-you",
            replying = json.optString("live") == "replying",
            busyWith = json.optJSONArray("running").objects()
                .filter { it.optString("state") in setOf("running", "asking-bot") && !it.optBoolean("idle") }.map { it.text("title") ?: "A task" },
            closed = json.optBoolean("closed"),
            lastActiveAt = json.optLong("lastActiveAt"),
            waitingWorkers = json.optJSONArray("running").objects()
                .filter { it.optString("state") == "needs-you" }.map { it.text("title") ?: "Worker" },
        )

        fun parseOrNull(json: JSONObject): Chat? {
            val sessionId = json.text("liveSessionId") ?: json.text("chatId") ?: return null
            val running = json.optJSONArray("running").objects()
            return Chat(
                sessionId = sessionId,
                title = json.text("title") ?: "Chat",
                origin = json.optString("origin"),
                needsYou = json.optString("live") == "needs-you",
                replying = json.optString("live") == "replying",
                busyWith = running
                    .filter { it.optString("state") in setOf("running", "asking-bot") && !it.optBoolean("idle") }
                    .map { it.text("title") ?: "A task" },
                closed = json.optBoolean("closed"),
                lastActiveAt = json.optLong("lastActiveAt"),
                waitingWorkers = running
                    .filter { it.optString("state") == "needs-you" }
                    .map { it.text("title") ?: "Worker" },
            )
        }
    }
}

/** One question with its suggested answers. [canSpeak]: it also takes the person's own words. */
data class Ask(val prompt: String, val options: List<Option>, val multi: Boolean = false, val canSpeak: Boolean = true, val id: String = "") {
    data class Option(val label: String, val detail: String? = null, val recommended: Boolean = false, val id: String = label)
}

/** What the person chose for one [Ask]. */
data class Answer(val picks: List<Ask.Option> = emptyList(), val words: String? = null) {
    val isEmpty: Boolean get() = picks.isEmpty() && words.isNullOrBlank()
    val text: String get() = (picks.map { it.label } + listOfNotNull(words?.trim()?.ifEmpty { null })).joinToString(", ")
}

/** A picture sent along with a question or comment, kept on the bot's computer. */
data class Picture(val path: String, val name: String) {
    companion object {
        fun all(data: JSONObject?): List<Picture> = data?.optJSONArray("images").objects().mapNotNull { json ->
            json.text("path")?.let { Picture(it, json.text("name") ?: "Picture") }
        }
    }
}

/** The question an item waits on. Without [asks], [context] is the whole question, answered in words. */
data class ItemQuestion(val eventId: String, val context: String, val asks: List<Ask>, val pictures: List<Picture>, val partlyAnswered: Boolean) {
    /** The comment that answers it, or null when nothing is answered yet. Orca pairs each line to its question. */
    fun answerText(answers: Map<Int, Answer>): String? {
        val given = answers.filter { (i, a) -> !a.isEmpty && (asks.isEmpty() || i in asks.indices) }.toSortedMap()
        if (given.isEmpty()) return null
        if (asks.size <= 1) return given.values.first().text
        return given.entries.joinToString("\n") { (index, answer) ->
            "${questionLine(asks[index].prompt)} → ${answer.text.replace(LINE_BREAK, " ")}"
        }
    }

    companion object {
        private val LINE_BREAK = Regex("""\r?\n|\r""")
        private val LEADING_MD = Regex("""^(#{1,6}|>|[-*+]|\d+[.)])\s+""")
        private val BOLD_MD = Regex("""(\*\*|__)(.+?)\1""")
        private val ITALIC_STAR_MD = Regex("""(^|[^\w*])\*([^\s*](?:[^*]*[^\s*])?)\*(?=[^\w*]|$)""")
        private val ITALIC_UNDER_MD = Regex("""(^|[^\w*])_([^\s_](?:[^_]*[^\s_])?)_(?=[^\w*]|$)""")
        private val CODE_MD = Regex("`([^`]*)`")

        fun ofEvent(event: JSONObject, partlyAnswered: Boolean): ItemQuestion =
            ofEventOrNull(event, partlyAnswered) ?: throw org.json.JSONException("Malformed item question event")

        fun ofEventOrNull(event: JSONObject, partlyAnswered: Boolean): ItemQuestion? {
            val eventId = event.text("id") ?: return null
            val data = event.optJSONObject("data") ?: return null
            val ask = data.optJSONObject("ask")
            val asks = if (ask != null) {
                val questions = ask.optJSONArray("questions").objects()
                val parsed = ArrayList<Ask>(questions.size)
                for (question in questions) {
                    val prompt = question.text("prompt") ?: return null
                    val best = question.optInt("recommended", -1)
                    val rawOptions = question.optJSONArray("options").objects()
                    val options = ArrayList<Ask.Option>(rawOptions.size)
                    for ((i, o) in rawOptions.withIndex()) {
                        val label = o.text("label") ?: return null
                        options += Ask.Option(label, o.text("detail"), i == best)
                    }
                    parsed += Ask(prompt, options, question.optBoolean("multi"))
                }
                parsed
            } else {
                emptyList()
            }
            return ItemQuestion(
                eventId = eventId,
                context = (if (ask != null) ask.text("context") else data.text("text")).orEmpty(),
                asks = asks,
                pictures = Picture.all(data),
                partlyAnswered = partlyAnswered,
            )
        }

        /** The question's first line without Markdown, as Orca's `botItemQuestionLeads` matches it. */
        internal fun questionLine(prompt: String): String {
            val first = prompt.split('\n').firstOrNull { it.isNotBlank() }.orEmpty().trim()
            return stripMarkdownLinksLinear(first.replace(LEADING_MD, ""))
                .replace(BOLD_MD, "$2")
                .replace(ITALIC_STAR_MD, "$1$2")
                .replace(ITALIC_UNDER_MD, "$1$2")
                .replace(CODE_MD, "$1").trim()
        }
    }
}

internal fun stripMarkdownLinksLinear(s: String): String {
    val len = s.length
    if (len < 4) return s
    var sb: StringBuilder? = null
    var copyFrom = 0
    var i = 0
    while (i < len) {
        val isBang = s[i] == '!' && i + 1 < len && s[i + 1] == '['
        val bracketStart = if (isBang) i + 1 else if (s[i] == '[') i else -1
        if (bracketStart != -1) {
            val closeBracket = s.indexOf(']', bracketStart + 1)
            if (closeBracket == -1 || closeBracket + 1 >= len) break
            if (s[closeBracket + 1] == '(') {
                val closeParen = s.indexOf(')', closeBracket + 2)
                if (closeParen == -1) break
                val out = sb ?: StringBuilder(len).also { sb = it }
                out.append(s, copyFrom, i)
                out.append(s, bracketStart + 1, closeBracket)
                copyFrom = closeParen + 1
                i = closeParen + 1
                continue
            }
            // No '[' inside (bracketStart..closeBracket) can pair with an earlier ']'.
            i = closeBracket + 1
            continue
        }
        i++
    }
    val out = sb ?: return s
    if (copyFrom < len) out.append(s, copyFrom, len)
    return out.toString()
}

/** A row of a bot's Items list. */
data class Item(
    val uid: String,
    val number: Int,
    val title: String,
    val status: String,
    val gist: String?,
    /** The event that asked its question, so a new question on the same item counts as new. */
    val askedIn: String?,
    val lastActivityAt: Long,
    val snoozedUntil: Long,
    /** The newest event by anyone but the owner. Orca refuses to snooze over a newer one. */
    val othersLast: String? = null,
    /** The newest event on this item, passed to `bots.items.owner.opened` to sync read state. */
    val lastEventId: String? = null,
    /** The suggested answers, when it asks one plain question that one of them settles. */
    val choices: List<String> = emptyList(),
    /** Whether a few words can answer it without seeing more than its question. */
    val simple: Boolean = false,
) {
    val isOpen: Boolean get() = status != "done" && status != "canceled"

    /** Numeric event sequence from [othersLast] (accepts `"e41"` or `"41"`), or `null` if invalid or `<= 0`. */
    val othersLastEventNumber: Int?
        get() {
            val raw = othersLast?.trim()?.takeIf { it.isNotEmpty() } ?: return null
            val digits = raw.removePrefix("e")
            if (digits.isEmpty() || !digits.all { it in '0'..'9' }) return null
            return digits.toIntOrNull()?.takeIf { it > 0 }
        }

    fun needsYou(now: Long): Boolean = status == "needs_you" && snoozedUntil <= now

    companion object {
        fun parse(json: JSONObject): Item {
            val question = json.optJSONObject("question")
            val decisions = question?.optJSONArray("decisions").objects()
            val simple = question != null && decisions.size <= 1 && question.optJSONArray("images").objects().isEmpty() && !question.optBoolean("partiallyAnswered")
            return Item(
                uid = json.getString("uid"),
                number = json.getInt("number"),
                title = json.getString("title"),
                status = json.getString("status"),
                gist = question?.optJSONArray("decisions").objects().firstOrNull()?.text("question") ?: question?.text("gist"),
                askedIn = question?.text("eventId"),
                lastActivityAt = json.optLong("lastActivityAt"),
                snoozedUntil = json.optLong("snoozedUntil"),
                othersLast = json.text("othersLastEventId"),
                lastEventId = json.text("lastEventId"),
                choices = decisions.singleOrNull()?.takeIf { simple && !it.optBoolean("multi") }?.optJSONArray("replies").objects().mapNotNull { it.text("label") },
                simple = simple,
            )
        }

        fun parseOrNull(json: JSONObject): Item? {
            val uid = json.text("uid") ?: return null
            val number = json.optionalInt("number") ?: return null
            val title = json.text("title") ?: return null
            val status = json.text("status") ?: return null
            val question = json.optJSONObject("question")
            val decisions = question?.optJSONArray("decisions").objects()
            val simple = question != null && decisions.size <= 1 && question.optJSONArray("images").objects().isEmpty() && !question.optBoolean("partiallyAnswered")
            return Item(
                uid = uid,
                number = number,
                title = title,
                status = status,
                gist = decisions.firstOrNull()?.text("question") ?: question?.text("gist"),
                askedIn = question?.text("eventId"),
                lastActivityAt = json.optLong("lastActivityAt"),
                snoozedUntil = json.optLong("snoozedUntil"),
                othersLast = json.text("othersLastEventId"),
                lastEventId = json.text("lastEventId"),
                choices = decisions.singleOrNull()?.takeIf { simple && !it.optBoolean("multi") }?.optJSONArray("replies").objects().mapNotNull { it.text("label") },
                simple = simple,
            )
        }
    }
}

/** Work a bot starts by itself, by the clock or when something happens. */
data class Automation(val id: String, val name: String, val enabled: Boolean, val nextRunAt: Long, val lastStatus: String?, val lastRunAt: Long) {
    companion object {
        fun parse(row: JSONObject): Automation {
            val json = row.getJSONObject("automation")
            val last = row.optJSONObject("lastRun")
            val nextAt = json.optLong("nextRunAt").takeIf { it > 0 } ?: json.optJSONObject("once")?.optLong("by") ?: 0L
            return Automation(json.getString("id"), json.text("name") ?: "Automation", json.optBoolean("enabled"), nextAt, last?.text("status"), last?.optLong("at") ?: 0)
        }

        fun parseOrNull(row: JSONObject): Automation? {
            val json = row.optJSONObject("automation") ?: return null
            val id = json.text("id") ?: return null
            val last = row.optJSONObject("lastRun")
            val nextAt = json.optLong("nextRunAt").takeIf { it > 0 } ?: json.optJSONObject("once")?.optLong("by") ?: 0L
            return Automation(id, json.text("name") ?: "Automation", json.optBoolean("enabled"), nextAt, last?.text("status"), last?.optLong("at") ?: 0)
        }
    }
}

/** One historical or live run of an automation, from `automation.runs`. */
data class AutomationRun(
    val id: String,
    val status: String,
    val trigger: String,
    val at: Long,
    val occurrenceCount: Int,
    val chatSessionId: String?,
    val output: String?,
    val error: String?,
    val waitingOn: String?,
    val waitingWhat: String?,
) {
    val needsYou: Boolean get() = waitingOn == "permission" || waitingOn == "question"
    val failed: Boolean get() = status == "dispatch_failed"
    val active: Boolean get() = status == "pending" || status == "dispatching" || status == "dispatched"

    val statusLabel: String
        get() = when {
            waitingOn == "permission" -> "Needs approval"
            waitingOn == "question" -> "Needs answer"
            status == "completed" -> "Completed"
            status == "dispatched" -> "Running"
            status == "pending" || status == "dispatching" -> "Starting"
            status == "dispatch_failed" -> "Failed"
            status.startsWith("skipped") -> "Skipped"
            else -> status
        }

    val snippet: String?
        get() = waitingWhat ?: error ?: output?.lineSequence()?.firstOrNull { it.isNotBlank() }?.trim()

    companion object {
        fun parse(json: JSONObject): AutomationRun? {
            val id = json.text("id") ?: return null
            val count = json.optInt("occurrenceCount", 1).coerceAtLeast(1)
            val baseAt = json.optLong("dispatchedAt").takeIf { it > 0 }
                ?: json.optLong("startedAt").takeIf { it > 0 }
                ?: json.optLong("scheduledFor").takeIf { it > 0 }
                ?: json.optLong("createdAt")
            val foldedAt = json.optLong("lastOccurrenceAt").takeIf { count > 1 && it > baseAt }
            val waiting = json.optJSONObject("waiting")
            val output = json.optJSONObject("outputSnapshot")?.text("content")
            return AutomationRun(
                id = id,
                status = json.text("status") ?: "completed",
                trigger = json.text("trigger") ?: "scheduled",
                at = foldedAt ?: baseAt,
                occurrenceCount = count,
                chatSessionId = json.text("chatSessionId"),
                output = output,
                error = json.text("error"),
                waitingOn = waiting?.text("on"),
                waitingWhat = waiting?.text("what"),
            )
        }
    }
}

/** One recorded change to a bot's `MEMORY.md`, from `bots.memory.history`. */
data class MemoryChange(
    val id: String,
    val at: Long,
    val byLabel: String,
    val added: List<String>,
    val removed: List<String>,
    val undoable: Boolean,
) {
    val isAddition: Boolean get() = added.isNotEmpty() && removed.isEmpty()
    val isRemoval: Boolean get() = removed.isNotEmpty() && added.isEmpty()
    val summary: String
        get() = when {
            added.isNotEmpty() -> cleanBullet(added.first())
            removed.isNotEmpty() -> "Forgot: ${cleanBullet(removed.first())}"
            else -> "Memory updated"
        }

    companion object {
        private fun cleanBullet(line: String) = line.trim().removePrefix("- ").removePrefix("* ").trim()

        private fun lines(change: JSONObject?, key: String): List<String> =
            change?.optJSONArray(key).objects().mapNotNull { it.text("line") }

        fun parse(json: JSONObject): MemoryChange? {
            val id = json.text("id") ?: return null
            val by = json.optJSONObject("by")
            val byLabel = when (by?.optString("kind")) {
                "owner" -> "You"
                "tidy-up" -> "Tidy-up"
                "undo" -> "Undo"
                else -> json.text("chat") ?: "Chat"
            }
            val change = json.optJSONObject("change")
            return MemoryChange(
                id = id,
                at = json.optLong("at"),
                byLabel = byLabel,
                added = lines(change, "added"),
                removed = lines(change, "removed"),
                undoable = json.optBoolean("undoable"),
            )
        }
    }
}

/** A bot's memory Tidy-up schedule and last run summary, from `bots.tidyUp.get`. */
data class TidyUpStatus(
    val enabled: Boolean,
    val scheduleLabel: String,
    val running: Boolean,
    val lastAt: Long,
    val lastRowId: String?,
    val lastSummary: String?,
    val lastUndone: Boolean,
    val error: String?,
) {
    companion object {
        fun parse(json: JSONObject): TidyUpStatus? {
            val view = json.optJSONObject("tidyUp") ?: json
            val setting = view.optJSONObject("setting") ?: return null
            val enabled = setting.optBoolean("on", true)
            val every = if (setting.optString("every") == "week") "Weekly" else "Nightly"
            val at = setting.text("at")
            val schedule = if (!enabled) "Off" else listOfNotNull(every, at?.let { "at $it" }).joinToString(" ")
            val last = view.optJSONObject("last")
            val summary = last?.let {
                val learned = it.optJSONArray("learned")?.length() ?: 0
                val replaced = it.optJSONArray("replaced")?.length() ?: 0
                val moved = it.optInt("moved")
                val merged = it.optInt("merged")
                listOfNotNull(
                    learned.takeIf { n -> n > 0 }?.let { n -> "$n learned" },
                    replaced.takeIf { n -> n > 0 }?.let { n -> "$n updated" },
                    moved.takeIf { n -> n > 0 }?.let { n -> "$n archived" },
                    merged.takeIf { n -> n > 0 }?.let { n -> "$n merged" },
                ).joinToString(" · ").ifEmpty { "No changes" }
            }
            return TidyUpStatus(
                enabled = enabled,
                scheduleLabel = schedule,
                running = view.optBoolean("running"),
                lastAt = last?.optLong("at") ?: 0L,
                lastRowId = last?.text("rowId"),
                lastSummary = summary,
                lastUndone = last?.optBoolean("undone") == true,
                error = view.text("error"),
            )
        }
    }
}

/** One MCP server or plugin attached to a bot, from `bots.tools.list`. */
data class BotTool(
    val name: String,
    val detail: String?,
    val remote: Boolean,
    val inherited: Boolean,
    val plugin: Boolean = false,
    val keyMissing: Boolean = false,
)

/** One health issue reported for a bot's tool, from `bots.tools.problems`. */
data class BotToolProblem(val kind: String, val message: String) {
    companion object {
        fun parse(json: JSONObject): BotToolProblem {
            val kind = json.text("kind") ?: "failed"
            val msg = when {
                json.text("reason") == "lost-login" -> "Saved sign-in or key is missing"
                json.text("detail") != null -> json.text("detail")!!
                kind == "sign-in" -> "Needs sign-in in Orca"
                else -> "Unavailable"
            }
            return BotToolProblem(kind, msg)
        }
    }
}

/** Connected tools and host MCP sharing setting for one bot, from `bots.tools.list`. */
data class BotToolsView(
    val agent: String?,
    val own: List<BotTool>,
    val inherited: List<BotTool>,
    val hostMcpServers: Boolean?,
) {
    companion object {
        fun parse(json: JSONObject): BotToolsView {
            val own = json.optJSONArray("own").objects().mapNotNull { t ->
                val name = t.text("name") ?: return@mapNotNull null
                BotTool(
                    name = name,
                    detail = t.text("detail"),
                    remote = t.optBoolean("remote"),
                    inherited = false,
                    keyMissing = t.optBoolean("keyMissing"),
                )
            }
            val inherited = json.optJSONArray("inherited").objects().mapNotNull { t ->
                val name = t.text("name") ?: return@mapNotNull null
                BotTool(
                    name = name,
                    detail = if (t.optBoolean("plugin")) "Plugin" else "Inherited",
                    remote = false,
                    inherited = true,
                    plugin = t.optBoolean("plugin"),
                )
            }
            val hostMcp = if (json.has("hostMcpServers") && !json.isNull("hostMcpServers")) json.optBoolean("hostMcpServers") else null
            return BotToolsView(json.text("agent"), own, inherited, hostMcp)
        }
    }
}

/** One topic thread inside a multi-bot group chat room. */
data class BotGroupThread(
    val id: String,
    val title: String?,
    val createdAt: Long,
) {
    companion object {
        fun parse(json: JSONObject): BotGroupThread? {
            val id = json.text("id") ?: return null
            return BotGroupThread(
                id = id,
                title = json.text("title"),
                createdAt = json.optLong("createdAt"),
            )
        }
    }
}

/** One multi-bot group chat room, from `bots.groups.list`. */
data class BotGroup(
    val id: String,
    val name: String,
    val revision: Int,
    val memberCount: Int,
    val latestAuthor: String?,
    val latestText: String?,
    val latestAt: Long,
    val threads: List<BotGroupThread> = emptyList(),
    val replyMode: String = "all",
    val sidebarOrder: Int? = null,
    val createdAt: Long = 0L,
) {
    val replyModeLabel: String
        get() = when (replyMode) {
            "mentions" -> "Only when @mentioned"
            "bot" -> "One lead bot"
            else -> "All bots"
        }

    companion object {
        fun parse(json: JSONObject): BotGroup? {
            val id = json.text("id") ?: return null
            val name = json.text("name") ?: return null
            val rev = json.optInt("revision", 1).coerceAtLeast(1)
            val members = (json.optJSONArray("members")?.length() ?: 0) + (json.optJSONArray("remoteMembers")?.length() ?: 0)
            val latest = json.optJSONObject("latest")
            val threads = json.optJSONArray("threads").objects()
                .mapNotNull(BotGroupThread::parse)
                .sortedByDescending { it.createdAt }
            val mode = json.optJSONObject("replyMode")?.text("kind") ?: "all"
            return BotGroup(
                id = id,
                name = name,
                revision = rev,
                memberCount = members,
                latestAuthor = latest?.text("authorName"),
                latestText = latest?.text("text"),
                latestAt = latest?.optLong("at") ?: 0L,
                threads = threads,
                replyMode = mode,
                sidebarOrder = json.optionalInt("sidebarOrder")?.takeIf { it >= 0 },
                createdAt = json.optionalLong("createdAt")?.takeIf { it >= 0L } ?: 0L,
            )
        }
    }
}

/** One rendered bubble in a group chat transcript. */
data class GroupLine(
    val author: String,
    val text: String,
    val mine: Boolean,
    val working: Boolean = false,
    val error: Boolean = false,
    val operationId: String? = null,
)

/** Parsed room transcript from `bots.groups.read`. */
data class GroupTranscript(val group: BotGroup?, val lines: List<GroupLine>, val anyWorking: Boolean) {
    companion object {
        private const val MAX_LINES = 24

        fun parse(json: JSONObject): GroupTranscript {
            val group = json.optJSONObject("group")?.let(BotGroup::parse)
            val out = ArrayList<GroupLine>()
            var working = false
            for (msg in json.optJSONArray("messages").objects()) {
                val authorObj = msg.optJSONObject("author")
                val mine = authorObj?.optString("kind") == "owner"
                val authorName = if (mine) "You" else authorObj?.text("name") ?: "Bot"
                val text = msg.text("text")
                if (text != null) out += GroupLine(authorName, text, mine)
                for (turn in msg.optJSONArray("turns").objects()) {
                    val botName = turn.text("botName") ?: "Bot"
                    val reply = turn.text("reply") ?: turn.text("answer")
                    val err = turn.text("error")
                    val outcome = turn.text("outcome")
                    val operationId = turn.text("operationId")
                    when {
                        reply != null -> out += GroupLine(botName, reply, mine = false, operationId = operationId)
                        err != null -> out += GroupLine(botName, err, mine = false, error = true, operationId = operationId)
                        outcome == null && !turn.has("reply") -> {
                            working = true
                            out += GroupLine(botName, "Working…", mine = false, working = true, operationId = operationId)
                        }
                    }
                }
                for (ask in msg.optJSONArray("remoteAsks").objects()) {
                    val botName = ask.text("name") ?: "Bot"
                    val replyObj = ask.optJSONObject("reply")
                    val replyText = replyObj?.takeIf { it.optString("kind") == "answer" }?.text("text")
                    val err = ask.text("error")
                    val state = ask.optString("state")
                    val stopped = ask.optBoolean("stopped")
                    when {
                        replyText != null -> out += GroupLine(botName, replyText, mine = false)
                        err != null -> out += GroupLine(botName, err, mine = false, error = true)
                        replyObj == null && !stopped && (state == "sending" || state == "sent") -> {
                            working = true
                            val computer = ask.text("computer")
                            val label = if (computer != null) "Asking on $computer…" else "Asking…"
                            out += GroupLine(botName, label, mine = false, working = true)
                        }
                    }
                }
            }
            return GroupTranscript(group, out.takeLast(MAX_LINES), working)
        }
    }
}

/** One preview message inside a past coding-agent session from `aiVault.listSessions`. */
data class VaultMessage(val role: String, val text: String)

/** One past coding-agent session from `aiVault.listSessions` or `aiVault.searchSessions`. */
data class VaultSession(
    val host: Host,
    val id: String,
    val agent: String,
    val title: String,
    val folder: String?,
    val branch: String?,
    val model: String?,
    val messageCount: Int,
    val updatedAt: Long,
    val preview: List<VaultMessage> = emptyList(),
    val snippet: String? = null,
    val structuredSessionId: String? = null,
    val filePath: String? = null,
    val cwd: String? = null,
) {
    val agentName: String get() = Coder.agentName(agent)

    companion object {
        private const val MAX_PREVIEW = 8

        private fun isoMs(raw: String?): Long = if (raw == null) 0L else try {
            Instant.parse(raw).toEpochMilli()
        } catch (_: Exception) {
            0L
        }

        private fun folderOf(cwd: String?): String? = cwd
            ?.trimEnd('/', '\\')
            ?.substringAfterLast('/')
            ?.substringAfterLast('\\')
            ?.ifEmpty { null }

        fun parse(json: JSONObject, host: Host): VaultSession? {
            val id = json.text("sessionId") ?: json.text("id") ?: return null
            val agent = json.text("agent") ?: "agent"
            val title = json.text("title") ?: id
            val preview = json.optJSONArray("previewMessages").objects().mapNotNull { msg ->
                val role = msg.text("role") ?: "unknown"
                val text = msg.text("text") ?: return@mapNotNull null
                if (role == "user" || role == "assistant") VaultMessage(role, text) else null
            }.takeLast(MAX_PREVIEW)
            val cwd = json.text("cwd")
            return VaultSession(
                host = host,
                id = id,
                agent = agent,
                title = title,
                folder = folderOf(cwd),
                branch = json.text("branch"),
                model = json.text("model"),
                messageCount = json.optInt("messageCount").coerceAtLeast(0),
                updatedAt = isoMs(json.text("updatedAt") ?: json.text("modifiedAt")),
                preview = preview,
                structuredSessionId = json.optJSONObject("structuredSession")?.text("sessionId"),
                filePath = json.text("filePath"),
                cwd = cwd,
            )
        }

        fun parseHit(json: JSONObject, host: Host): VaultSession? {
            val id = json.text("sessionId") ?: return null
            val agent = json.text("agent") ?: "agent"
            val title = json.text("title") ?: id
            val snippet = json.optJSONObject("evidence")?.text("snippet")
            val cwd = json.text("cwd")?.trim()?.ifEmpty { null }
            return VaultSession(
                host = host,
                id = id,
                agent = agent,
                title = title,
                folder = folderOf(cwd),
                branch = json.text("branch"),
                model = null,
                messageCount = json.optInt("messageCount").coerceAtLeast(0),
                updatedAt = isoMs(json.text("updatedAt")),
                snippet = snippet,
                structuredSessionId = json.optJSONObject("structuredSession")?.text("sessionId"),
                cwd = cwd,
            )
        }
    }
}

/** Result of `aiVault.searchSessions`, including unavailable-index notice when search is off/indexing. */
data class VaultSearchResult(val sessions: List<VaultSession>, val unavailable: String? = null)

/** One incoming webhook attached to a bot, from `webhooks.list`. Never carries any secret. */
data class BotWebhook(
    val hookId: String,
    val automationName: String,
    val state: String,
    val adapter: String?,
    val hostOnline: Boolean,
    val pendingCalls: Int,
    val lastCallAt: Long?,
    val lastCallState: String?,
    val lastCallSigValid: Boolean,
) {
    val isPaused: Boolean get() = state == "paused"

    val stateLabel: String
        get() = when (state) {
            "live" -> "Live"
            "paused" -> "Paused"
            "pending" -> "Pending"
            "orphaned" -> "Orphaned"
            else -> state.replaceFirstChar { it.uppercase() }
        }

    val adapterLabel: String
        get() = when (adapter) {
            null -> "Key-only"
            "github" -> "GitHub"
            "stripe" -> "Stripe"
            "linear" -> "Linear"
            "slack" -> "Slack"
            "sentry" -> "Sentry"
            "vercel" -> "Vercel"
            else -> adapter.replaceFirstChar { it.uppercase() }
        }

    companion object {
        fun parse(json: JSONObject): BotWebhook? {
            val hookId = json.text("hookId") ?: return null
            val name = json.text("automationName") ?: hookId
            val last = json.optJSONObject("lastCall")
            return BotWebhook(
                hookId = hookId,
                automationName = name,
                state = json.text("state") ?: "pending",
                adapter = json.text("adapter"),
                hostOnline = json.text("host") != "offline",
                pendingCalls = json.optInt("pendingCalls").coerceAtLeast(0),
                lastCallAt = last?.optLong("at")?.takeIf { it > 0L },
                lastCallState = last?.text("state"),
                lastCallSigValid = last?.optBoolean("signatureValid", true) ?: true,
            )
        }
    }
}

/** One recent call or rolled-up rejection row for a webhook, from `webhooks.calls`. */
data class WebhookCall(
    val kind: String,
    val state: String?,
    val at: Long,
    val count: Int = 1,
    val runNumber: Int? = null,
    val reason: String? = null,
    val sample: Boolean = false,
) {
    val headline: String
        get() = when (kind) {
            "call" -> {
                val base = when (state) {
                    "completed", "done", "succeeded" -> "Completed"
                    "started", "running" -> "Running"
                    "admitted", "queued", "matched" -> "Queued"
                    "ignored", "unmatched", "filtered" -> "Filtered"
                    "failed" -> "Failed"
                    "refused" -> "Refused"
                    "unavailable" -> "Unavailable"
                    else -> state?.replace('_', ' ')?.replaceFirstChar { it.uppercase() } ?: "Call"
                }
                val num = runNumber?.let { " #$it" } ?: ""
                val tag = if (sample) " (sample)" else ""
                "$base$num$tag"
            }
            "over_budget" -> "$count over budget"
            "duplicate" -> if (count == 1) "1 duplicate" else "$count duplicates"
            else -> "$count refused"
        }

    companion object {
        fun parse(json: JSONObject): WebhookCall? {
            val kind = json.text("kind") ?: return null
            return if (kind == "call") {
                WebhookCall(
                    kind = kind,
                    state = json.text("state"),
                    at = json.optLong("receivedAt"),
                    count = 1,
                    runNumber = json.optInt("runNumber").takeIf { it > 0 },
                    reason = json.text("reason"),
                    sample = json.optBoolean("sample"),
                )
            } else {
                WebhookCall(
                    kind = kind,
                    state = null,
                    at = json.optLong("minute"),
                    count = json.optInt("count", 1).coerceAtLeast(1),
                )
            }
        }
    }
}

/** Someone asking to be added to a bot's allowed list, from `bots.access.list`. */
data class AccessRequest(
    val requestId: String,
    val botId: String,
    val source: String,
    val workspaceName: String,
    val requesterName: String,
    val requesterHandle: String?,
    val requesterDetail: String?,
    val createdAt: Long,
    val expiresAt: Long,
) {
    val sourceLabel: String
        get() = when (source) {
            "slack" -> "Slack"
            "linear" -> "Linear"
            else -> source.replaceFirstChar { it.uppercase() }
        }

    companion object {
        fun parse(json: JSONObject): AccessRequest? {
            val requestId = json.text("requestId") ?: return null
            val botId = json.text("botId") ?: return null
            val req = json.optJSONObject("requester") ?: return null
            val handle = req.text("handle")
            val detail = req.text("detail")
            val name = req.text("name") ?: handle ?: detail ?: return null
            return AccessRequest(
                requestId = requestId,
                botId = botId,
                source = json.text("source") ?: "slack",
                workspaceName = json.text("workspaceName") ?: "",
                requesterName = name,
                requesterHandle = handle,
                requesterDetail = detail,
                createdAt = json.optLong("createdAt"),
                expiresAt = json.optLong("expiresAt"),
            )
        }
    }
}

/** A paired server asking to talk to a bot on this computer, from `pairedServerAsks.list`. */
data class PairedServerAsk(
    val messageId: String,
    val serverName: String,
    val botId: String,
    val botName: String?,
    val subject: String?,
    val body: String?,
    val isServerAccess: Boolean,
    val waitingCount: Int,
    val createdAt: String?,
) {
    companion object {
        fun parse(json: JSONObject): PairedServerAsk? {
            val messageId = json.text("messageId") ?: return null
            val fromObj = json.optJSONObject("from")
            val serverName = json.text("serverName")
                ?: fromObj?.text("label")
                ?: fromObj?.optJSONObject("sender")?.text("computer")
                ?: json.text("environmentId")
                ?: return null
            val botId = json.text("botId") ?: return null
            val waiting = json.optJSONArray("waitingMessageIds")?.length()?.coerceAtLeast(1) ?: 1
            return PairedServerAsk(
                messageId = messageId,
                serverName = serverName,
                botId = botId,
                botName = json.text("botName"),
                subject = json.text("subject"),
                body = json.text("body"),
                isServerAccess = json.optString("kind") == "server_access",
                waitingCount = waiting,
                createdAt = json.text("createdAt"),
            )
        }
    }
}

/** Uncommitted/ignored local files at risk if a workspace checkout is removed or archived. */
data class AtRiskLocalFiles(val count: Int, val samplePaths: List<String>, val complete: Boolean) {
    val hasRisk: Boolean get() = count > 0 || !complete
    val warningLabel: String?
        get() = when {
            count > 0 -> {
                val sample = samplePaths.take(2).joinToString(", ") { it.substringAfterLast('/') }
                val base = if (count == 1) "1 local file at risk" else "$count local files at risk"
                if (sample.isNotEmpty()) "$base ($sample)" else base
            }
            !complete -> "Couldn't finish checking local files"
            else -> null
        }

    companion object {
        fun parse(json: JSONObject): AtRiskLocalFiles = AtRiskLocalFiles(
            count = json.optInt("count").coerceAtLeast(0),
            samplePaths = json.optJSONArray("samplePaths").strings(),
            complete = json.optBoolean("complete", true),
        )
    }
}

/** One Jira issue, from `jira.listIssues`, `jira.searchIssues`, or `jira.getIssue`. */
data class JiraIssue(
    val id: String,
    val key: String,
    val title: String,
    val description: String?,
    val status: String?,
    val statusCategory: String?,
    val priority: String?,
    val issueType: String?,
    val assignee: String?,
    val sprint: String?,
    val labels: List<String>,
    val siteId: String?,
) {
    val isClosed: Boolean get() = statusCategory == "done"

    companion object {
        fun parse(json: JSONObject): JiraIssue? {
            val key = json.text("key") ?: return null
            val title = json.text("title") ?: return null
            val statusObj = json.optJSONObject("status")
            val labels = json.optJSONArray("labels").strings()
            return JiraIssue(
                id = json.text("id") ?: key,
                key = key,
                title = title,
                description = json.text("description"),
                status = statusObj?.text("name"),
                statusCategory = statusObj?.text("categoryKey"),
                priority = json.optJSONObject("priority")?.text("name"),
                issueType = json.optJSONObject("issueType")?.text("name"),
                assignee = json.optJSONObject("assignee")?.text("displayName"),
                sprint = json.text("sprint"),
                labels = labels,
                siteId = json.text("siteId"),
            )
        }
    }
}

/** One comment on a Jira issue, from `jira.issueComments`. */
data class JiraComment(
    val id: String,
    val author: String?,
    val body: String,
) {
    companion object {
        fun parse(json: JSONObject): JiraComment? {
            val id = json.text("id") ?: return null
            val body = json.text("body") ?: return null
            return JiraComment(
                id = id,
                author = json.optJSONObject("user")?.text("displayName"),
                body = body,
            )
        }
    }
}

/** One row in a bot's `inProgress` or `completed` feed, from `bots.activity`. */
data class ActivityRow(
    val key: String,
    val kind: String,
    val title: String,
    val dot: String?,
    val detail: String?,
    val at: Long = 0L,
) {
    companion object {
        private fun sourceLabel(source: String?): String? = when (source) {
            null -> null
            "slack" -> "Slack"
            "linear" -> "Linear"
            "github" -> "GitHub"
            "jira" -> "Jira"
            "email" -> "Email"
            else -> source.replace('_', ' ').replaceFirstChar { it.uppercase() }
        }

        private fun originLabel(origin: JSONObject?): String? = when (origin?.text("kind")) {
            "chat" -> "Chat"
            "thread" -> sourceLabel(origin.text("source"))?.let { "$it thread" } ?: "Thread"
            "automation" -> origin.text("name")
            "session" -> origin.text("label")
            else -> null
        }

        private fun runStatusLabel(status: String?): String? = when (status) {
            "completed" -> "Completed"
            "dispatched" -> "Running"
            "dispatching", "pending" -> "Starting"
            "dispatch_failed" -> "Failed to start"
            "skipped_precheck" -> "Skipped (check)"
            "skipped_missed" -> "Missed window"
            "skipped_unavailable" -> "Computer offline"
            "skipped_needs_interactive_auth" -> "Needs sign-in"
            null -> null
            else -> status.replace('_', ' ').replaceFirstChar { it.uppercase() }
        }

        fun parse(json: JSONObject): ActivityRow? {
            val kind = json.text("kind") ?: return null
            val key = json.text("key") ?: return null
            return when (kind) {
                "worker" -> {
                    val title = json.text("title") ?: return null
                    val tool = json.optJSONObject("tool")?.let { t ->
                        t.text("name")?.let { name -> step(name, t.opt("input")) }
                    }
                    val origin = originLabel(json.optJSONObject("origin"))
                    val detail = listOfNotNull(tool, origin).joinToString(" · ").ifEmpty { null }
                    ActivityRow(key, kind, title, json.text("dot"), detail, json.optLong("at"))
                }
                "run" -> {
                    val title = json.text("automationName") ?: return null
                    val status = runStatusLabel(json.text("status"))
                    ActivityRow(key, kind, title, json.text("dot"), status, json.optLong("at"))
                }
                "thread" -> {
                    val title = json.text("title") ?: return null
                    val source = sourceLabel(json.text("source"))
                    ActivityRow(key, kind, title, json.text("dot"), source, json.optLong("at"))
                }
                else -> null
            }
        }
    }
}

/** A workspace or repository where a new coding agent can be started. */
data class Project(
    val host: Host,
    val id: String,
    val name: String,
    val repo: String,
    val branch: String,
    val lastActivityAt: Long,
    /** True when starting here creates a brand-new worktree in the repository [id]. */
    val createInRepo: Boolean = false,
    val repoId: String? = null,
    val linkedPr: PullRequest? = null,
    val pinned: Boolean = false,
    val isMainWorktree: Boolean = false,
    val linkedIssue: Int? = null,
    val linkedLinear: String? = null,
    val note: String? = null,
    val forkSyncMode: String? = null,
    val issueSourcePreference: String? = null,
) {
    val issueTag: String? get() = linkedLinear ?: linkedIssue?.let { "Issue #$it" }

    val detail: String?
        get() {
            if (createInRepo) {
                return listOfNotNull("New workspace", host.name.ifEmpty { null }).joinToString(" · ")
            }
            val sameAsName = branch.replace(SLUG, " ").equals(name.trim(), ignoreCase = true)
            return listOfNotNull(
                repo.takeIf { it.isNotEmpty() && it != name },
                branch.takeIf { it.isNotEmpty() && !sameAsName && it != repo },
                host.name.ifEmpty { null },
            ).joinToString(" · ").ifEmpty { null }
        }

    companion object {
        private const val FLOATING = "global-floating-terminal"
        private val SLUG = Regex("[-_/]+")

        fun parse(json: JSONObject, host: Host, coders: List<Coder>): Project? {
            if (json.text("bot") != null || json.optBoolean("botHome") || json.optBoolean("isArchived")) return null
            val id = json.text("worktreeId")?.takeIf { it != FLOATING } ?: return null
            val repo = json.text("repo").orEmpty()
            val name = json.text("displayName") ?: repo.ifEmpty { "Project" }
            val branch = json.text("branch")?.removePrefix("refs/heads/").orEmpty()
            val activity = maxOf(json.optLong("lastOutputAt"), coders.maxOfOrNull { it.updatedAt } ?: 0L)
            val repoId = json.text("repoId") ?: id.substringBefore("::", "").takeIf { it.isNotEmpty() && !id.startsWith("folder:") }
            val linkedPr = json.optJSONObject("linkedPR")?.let(PullRequest::parseLinked)
            val linkedIssue = json.optInt("linkedIssue").takeIf { it > 0 }
            val linkedLinear = json.text("linkedLinearIssue")
            return Project(
                host, id, name, repo, branch, activity,
                repoId = repoId,
                linkedPr = linkedPr,
                pinned = json.optBoolean("isPinned"),
                isMainWorktree = json.optBoolean("isMainWorktree"),
                linkedIssue = linkedIssue,
                linkedLinear = linkedLinear,
                note = json.text("comment"),
            )
        }

        /** One Git repository from `repo.list`, for starting an agent in a fresh worktree. */
        fun parseRepo(json: JSONObject, host: Host): Project? {
            if (json.optString("kind") == "folder") return null
            // Skip repos owned by a different relayed runtime when listing the local host.
            val exec = json.text("executionHostId")
            if (host.id == null && exec != null && exec.startsWith("runtime:")) return null
            val id = json.text("id") ?: return null
            val name = json.text("displayName") ?: json.text("path")?.trimEnd('/')?.substringAfterLast('/') ?: id
            return Project(
                host,
                id,
                name,
                name,
                "",
                json.optLong("addedAt"),
                createInRepo = true,
                repoId = id,
                forkSyncMode = json.text("forkSyncMode")?.trim(),
                issueSourcePreference = json.text("issueSourcePreference")?.trim(),
            )
        }
    }
}

/** One changed file in a GitHub pull request, from `github.workItemDetails`. */
data class PrChangedFile(
    val path: String,
    val oldPath: String? = null,
    val status: String,
    val additions: Int = 0,
    val deletions: Int = 0,
    val viewed: Boolean = false,
) {
    companion object {
        fun parse(json: JSONObject): PrChangedFile? {
            val path = json.text("path")?.trim() ?: return null
            val oldPath = (json.text("oldPath") ?: json.text("previous_filename"))?.trim()
            val status = json.text("status")?.trim() ?: "modified"
            val additions = json.optInt("additions", 0).coerceAtLeast(0)
            val deletions = json.optInt("deletions", 0).coerceAtLeast(0)
            val viewed = json.opt("viewed") == true || json.text("viewerViewedState")?.trim() == "VIEWED"
            return PrChangedFile(
                path = path,
                oldPath = oldPath,
                status = status,
                additions = additions,
                deletions = deletions,
                viewed = viewed,
            )
        }
    }
}

/** Pull request metadata and CI rollup for a workspace branch. */
data class PullRequest(
    val number: Int,
    val title: String?,
    val state: String,
    val checksStatus: String?,
    val checksPassed: Int = 0,
    val checksFailed: Int = 0,
    val checksPending: Int = 0,
    val checksTotal: Int = 0,
    val reviewDecision: String? = null,
    val conflicting: Boolean = false,
    val headSha: String? = null,
    val failingChecks: List<String> = emptyList(),
    val canMerge: Boolean = true,
    val mergeMethod: String = "squash",
    val autoMergeAllowed: Boolean = false,
    val autoMergeEnabled: Boolean = false,
    val baseRef: String? = null,
    val author: String? = null,
    val branchName: String? = null,
    val requestedReviewers: List<String> = emptyList(),
    val baseSha: String? = null,
    val pullRequestId: String? = null,
    val isCrossRepository: Boolean = false,
    val prRepoOwner: String? = null,
    val prRepoName: String? = null,
    val prRepoHost: String? = null,
    val files: List<PrChangedFile> = emptyList(),
) {
    val mergeLabel: String
        get() = when (mergeMethod) {
            "rebase" -> "Rebase & merge"
            "merge" -> "Merge PR"
            else -> "Squash & merge"
        }

    val stateLabel: String
        get() = when (state) {
            "open" -> "Open"
            "draft" -> "Draft"
            "merged" -> "Merged"
            "closed" -> "Closed"
            else -> "PR"
        }

    val reviewLabel: String?
        get() = when (reviewDecision) {
            "APPROVED" -> "Approved"
            "CHANGES_REQUESTED" -> "Changes requested"
            "REVIEW_REQUIRED" -> "Review needed"
            else -> null
        }

    val checksLabel: String?
        get() = when {
            checksFailed > 0 -> "$checksFailed failing"
            checksPending > 0 -> "$checksPending running"
            checksTotal > 0 && checksPassed == checksTotal -> "$checksPassed/$checksTotal passing"
            checksStatus == "failure" -> "Checks failing"
            checksStatus == "pending" -> "Checks running"
            checksStatus == "success" -> "Checks passing"
            else -> null
        }

    val summaryLine: String?
        get() = listOfNotNull(
            "Conflicts".takeIf { conflicting },
            checksLabel,
            reviewLabel,
            title?.takeIf { checksLabel == null && reviewLabel == null },
        ).joinToString(" · ").ifEmpty { null }

    companion object {
        fun parseLinked(json: JSONObject): PullRequest? {
            val number = json.optInt("number")
            if (number <= 0) return null
            val summary = json.optJSONObject("checksSummary")
            return PullRequest(
                number = number,
                title = json.text("title"),
                state = json.text("state") ?: "unknown",
                checksStatus = json.text("checksStatus") ?: summary?.text("state")?.takeIf { it != "none" },
                checksPassed = summary?.optionalLong("passed")?.coerceIn(0L, Int.MAX_VALUE.toLong())?.toInt() ?: 0,
                checksFailed = summary?.optionalLong("failed")?.coerceIn(0L, Int.MAX_VALUE.toLong())?.toInt() ?: 0,
                checksPending = summary?.optionalLong("pending")?.coerceIn(0L, Int.MAX_VALUE.toLong())?.toInt() ?: 0,
                checksTotal = summary?.optionalLong("total")?.coerceIn(0L, Int.MAX_VALUE.toLong())?.toInt() ?: 0,
            )
        }

        fun parseInfo(json: JSONObject): PullRequest? {
            val base = parseLinked(json) ?: return null
            val failing = json.optJSONArray("failingCheckNames").strings()
            val requested = json.optJSONArray("reviewRequests")?.let { arr ->
                (0 until arr.length()).mapNotNull { i ->
                    arr.optJSONObject(i)?.text("login") ?: (arr.opt(i) as? String)?.takeIf(String::isNotBlank)
                }
            }.orEmpty()
            val prRepo = json.optJSONObject("prRepo")
            return base.copy(
                reviewDecision = json.text("reviewDecision"),
                conflicting = json.optString("mergeable") == "CONFLICTING",
                headSha = json.text("headSha"),
                failingChecks = failing,
                canMerge = (!json.has("viewerCanMerge") || json.isNull("viewerCanMerge") || json.optBoolean("viewerCanMerge", true)) && !json.optBoolean("mergeQueueRequired"),
                mergeMethod = json.optJSONObject("mergeMethodSettings")?.text("defaultMethod")?.takeIf { it in setOf("merge", "squash", "rebase") } ?: "squash",
                autoMergeAllowed = json.optBoolean("autoMergeAllowed"),
                autoMergeEnabled = json.optBoolean("autoMergeEnabled"),
                baseRef = json.text("baseRefName") ?: json.text("baseRef"),
                author = json.text("author"),
                branchName = json.text("branchName") ?: json.text("headRefName"),
                requestedReviewers = requested,
                baseSha = json.text("baseSha"),
                pullRequestId = json.text("pullRequestId"),
                isCrossRepository = json.optBoolean("isCrossRepository", false),
                prRepoOwner = prRepo?.text("owner"),
                prRepoName = prRepo?.text("repo"),
                prRepoHost = prRepo?.text("host"),
                files = json.optJSONArray("files").objects().mapNotNull(PrChangedFile::parse),
            )
        }

        /** Parses a `github.workItemDetails` response for a pull request. */
        fun parseWorkItemDetails(json: JSONObject): PullRequest? {
            val itemObj = json.optJSONObject("item")
            val item = itemObj?.let(::parseInfo) ?: parseInfo(json) ?: return null
            val prRepoObj = itemObj?.optJSONObject("prRepo") ?: json.optJSONObject("prRepo")
            val files = json.optJSONArray("files")?.let { it.objects().mapNotNull(PrChangedFile::parse) } ?: item.files
            return item.copy(
                headSha = json.text("headSha") ?: item.headSha,
                baseSha = json.text("baseSha") ?: item.baseSha,
                pullRequestId = json.text("pullRequestId") ?: item.pullRequestId,
                isCrossRepository = item.isCrossRepository || json.optBoolean("isCrossRepository", false),
                prRepoOwner = prRepoObj?.text("owner"),
                prRepoName = prRepoObj?.text("repo"),
                prRepoHost = prRepoObj?.text("host"),
                files = files,
            )
        }
    }
}

/** One assignable collaborator in a GitHub repository, from `github.listAssignableUsers`. */
data class GitHubUser(val login: String, val name: String?) {
    companion object {
        fun parse(json: JSONObject): GitHubUser? {
            val login = json.text("login") ?: return null
            return GitHubUser(login = login, name = json.text("name")?.takeIf { !it.equals(login, ignoreCase = true) })
        }
    }
}

/** One CI check run on a pull request, from `github.prChecks`. */
data class PrCheck(
    val name: String,
    val status: String,
    val conclusion: String?,
    val checkRunId: Long? = null,
    val workflowRunId: Long? = null,
    val url: String? = null,
) {
    val isFailed: Boolean get() = conclusion in setOf("failure", "timed_out", "cancelled", "action_required")
    val isPending: Boolean get() = status != "completed" || conclusion == "pending" || conclusion == null
    val isPassed: Boolean get() = conclusion == "success"

    val statusLabel: String
        get() = when {
            conclusion == "failure" -> "Failed"
            conclusion == "timed_out" -> "Timed out"
            conclusion == "cancelled" -> "Cancelled"
            conclusion == "action_required" -> "Needs approval"
            status == "in_progress" -> "Running"
            status == "queued" || conclusion == "pending" -> "Queued"
            conclusion == "success" -> "Passed"
            conclusion == "skipped" -> "Skipped"
            conclusion == "neutral" -> "Neutral"
            else -> status.replace('_', ' ').replaceFirstChar(Char::uppercase)
        }

    val sortOrder: Int
        get() = when {
            isFailed -> 0
            isPending -> 1
            isPassed -> 2
            else -> 3
        }

    companion object {
        fun parse(json: JSONObject): PrCheck? {
            val name = json.text("name") ?: return null
            return PrCheck(
                name = name,
                status = json.text("status") ?: "completed",
                conclusion = json.text("conclusion"),
                checkRunId = json.optLong("checkRunId").takeIf { it > 0 },
                workflowRunId = json.optLong("workflowRunId").takeIf { it > 0 },
                url = json.text("url")?.let { normalizeSafeUrl(it, WEB_URL_SCHEMES) },
            )
        }
    }
}

/** Failure annotations, failing steps, and log tail for one CI check, from `github.prCheckDetails`. */
data class PrCheckDetails(
    val title: String?,
    val summary: String?,
    val annotations: List<String>,
    val failingSteps: List<String>,
    val logTail: String?,
) {
    companion object {
        private const val MAX_ANNOTATIONS = 6
        private const val MAX_STEPS = 6
        private const val MAX_LOG_LINES = 18

        fun parse(json: JSONObject): PrCheckDetails {
            val annotations = json.optJSONArray("annotations").objects().mapNotNull { ann ->
                val msg = ann.text("message") ?: return@mapNotNull null
                val loc = listOfNotNull(
                    ann.text("path")?.substringAfterLast('/'),
                    ann.optInt("startLine").takeIf { it > 0 }?.toString(),
                ).joinToString(":").ifEmpty { null }
                listOfNotNull(loc, msg).joinToString(" — ")
            }.take(MAX_ANNOTATIONS)
            val jobs = json.optJSONArray("jobs").objects()
            val failingSteps = jobs.flatMap { job ->
                job.optJSONArray("steps").objects()
                    .filter { it.text("conclusion") in setOf("failure", "timed_out", "cancelled") }
                    .mapNotNull { it.text("name") }
            }.distinct().take(MAX_STEPS)
            val rawTail = jobs.firstOrNull { !it.text("logTail").isNullOrBlank() }?.text("logTail")
            val tail = rawTail?.lines()
                ?.map { it.trimEnd() }
                ?.filter { it.isNotBlank() }
                ?.takeLast(MAX_LOG_LINES)
                ?.joinToString("\n") { it.take(96) }
                ?.ifEmpty { null }
            return PrCheckDetails(
                title = json.text("title"),
                summary = json.text("summary"),
                annotations = annotations,
                failingSteps = failingSteps,
                logTail = tail,
            )
        }
    }
}

/** One conversation or inline review comment on a pull request, from `github.prComments`. */
data class PrComment(
    val id: Long,
    val author: String,
    val body: String,
    val location: String? = null,
    val resolved: Boolean = false,
    val threadId: String? = null,
    val rawPath: String? = null,
    val line: Int? = null,
) {
    val header: String
        get() = listOfNotNull(
            author,
            location,
            "Resolved".takeIf { resolved },
        ).joinToString(" · ")

    companion object {
        fun parse(json: JSONObject): PrComment? {
            val body = json.text("body") ?: return null
            val rawPath = json.text("path")
            val path = rawPath?.substringAfterLast('/')?.ifEmpty { null }
            val line = json.optInt("line").takeIf { it > 0 }
            val location = listOfNotNull(path, line?.toString()).joinToString(":").ifEmpty { null }
            return PrComment(
                id = json.optLong("id"),
                author = json.text("author") ?: "Reviewer",
                body = body,
                location = location,
                resolved = json.optBoolean("isResolved"),
                threadId = json.text("threadId"),
                rawPath = rawPath,
                line = line,
            )
        }
    }
}

/** A GitHub issue for a workspace or repository, from `github.listWorkItems` / `github.workItemDetails`. */
data class GitHubIssue(
    val number: Int,
    val title: String,
    val state: String,
    val labels: List<String>,
    val description: String?,
    val assignees: List<String> = emptyList(),
    val comments: List<PrComment> = emptyList(),
) {
    val stateLabel: String get() = if (state == "closed") "Closed" else "Open"

    companion object {
        private fun parseUsers(arr: JSONArray?): List<String> {
            if (arr == null) return emptyList()
            return (0 until arr.length()).mapNotNull { i ->
                arr.optJSONObject(i)?.text("login") ?: (arr.opt(i) as? String)?.takeIf(String::isNotBlank)
            }.distinct()
        }

        fun parse(json: JSONObject): GitHubIssue? {
            val number = json.optInt("number")
            val title = json.text("title") ?: return null
            if (number <= 0) return null
            val labels = json.optJSONArray("labels").strings()
            return GitHubIssue(
                number = number,
                title = title,
                state = json.text("state") ?: "open",
                labels = labels,
                description = json.text("description") ?: json.text("body"),
                assignees = parseUsers(json.optJSONArray("assignees")),
            )
        }

        /** Parses a `github.workItemDetails` response for an issue. */
        fun parseWorkItemDetails(json: JSONObject): GitHubIssue? {
            val item = json.optJSONObject("item")?.let(::parse) ?: parse(json) ?: return null
            val body = json.text("body")
            val topAssignees = parseUsers(json.optJSONArray("assignees"))
            val comments = json.optJSONArray("comments").objects().mapNotNull(PrComment::parse)
            return item.copy(
                description = body ?: item.description,
                assignees = topAssignees.ifEmpty { item.assignees },
                comments = if (comments.isNotEmpty()) comments else item.comments,
            )
        }
    }
}

/** A Linear issue linked to a workspace, from `linear.getIssue`. */
data class LinearIssue(
    val id: String,
    val identifier: String,
    val title: String,
    val stateName: String,
    val stateType: String,
    val priority: Int,
    val assignee: String?,
    val labels: List<String>,
    val description: String?,
    val workspaceId: String?,
    val teamId: String? = null,
    val assigneeId: String? = null,
    val labelIds: List<String> = emptyList(),
) {
    val isClosed: Boolean get() = stateType == "completed" || stateType == "canceled" || stateType == "duplicate"
    val priorityLabel: String?
        get() = when (priority) {
            1 -> "Urgent"
            2 -> "High"
            3 -> "Medium"
            4 -> "Low"
            else -> null
        }

    companion object {
        fun parse(json: JSONObject): LinearIssue? {
            val id = json.text("id") ?: return null
            val identifier = json.text("identifier") ?: return null
            val title = json.text("title") ?: return null
            val state = json.optJSONObject("state")
            val labels = ArrayList<String>()
            val derivedLabelIds = ArrayList<String>()
            val rawLabels = json.optJSONArray("labels")
            if (rawLabels != null) {
                for (i in 0 until rawLabels.length()) {
                    when (val entry = rawLabels.opt(i)) {
                        is String -> entry.trim().takeIf { it.isNotEmpty() }?.let(labels::add)
                        is JSONObject -> {
                            val labelId = entry.trimmedText("id")
                            val labelName = entry.trimmedText("name") ?: labelId
                            if (labelName != null) labels.add(labelName)
                            if (labelId != null) derivedLabelIds.add(labelId)
                        }
                    }
                }
            }
            val labelIds = json.optJSONArray("labelIds").strings().ifEmpty { derivedLabelIds }
            return LinearIssue(
                id = id,
                identifier = identifier,
                title = title,
                stateName = state?.text("name") ?: "Open",
                stateType = state?.text("type") ?: "started",
                priority = json.optInt("priority"),
                assignee = json.optJSONObject("assignee")?.text("displayName"),
                labels = labels,
                description = json.text("description"),
                workspaceId = json.text("workspaceId"),
                teamId = json.optJSONObject("team")?.text("id"),
                assigneeId = json.optJSONObject("assignee")?.trimmedText("id"),
                labelIds = labelIds,
            )
        }
    }
}

/** One Linear workflow state for a team, from `linear.teamStates`. */
data class LinearWorkflowState(val id: String, val name: String, val type: String, val position: Double = 0.0) {
    val sortOrder: Int
        get() = when (type) {
            "triage" -> 0
            "backlog" -> 1
            "unstarted" -> 2
            "started" -> 3
            "completed" -> 4
            "canceled" -> 5
            else -> 6
        }

    companion object {
        fun parse(json: JSONObject): LinearWorkflowState? {
            val id = json.text("id") ?: return null
            val name = json.text("name") ?: return null
            return LinearWorkflowState(id, name, json.text("type") ?: "started", json.optDouble("position", 0.0))
        }
    }
}

/** One Linear team, from `linear.listTeams`. */
data class LinearTeam(val id: String, val name: String, val key: String, val workspaceId: String?) {
    companion object {
        fun parse(json: JSONObject): LinearTeam? {
            val id = json.text("id") ?: return null
            val name = json.text("name") ?: return null
            val key = json.text("key") ?: name.take(4).uppercase()
            return LinearTeam(id, name, key, json.text("workspaceId"))
        }
    }
}

/** One comment on a Linear issue, from `linear.issueComments`. */
data class LinearComment(
    val id: String,
    val author: String?,
    val body: String,
) {
    companion object {
        fun parse(json: JSONObject): LinearComment? {
            val id = json.text("id") ?: return null
            val body = json.text("body") ?: return null
            return LinearComment(
                id = id,
                author = json.optJSONObject("user")?.text("displayName"),
                body = body,
            )
        }
    }
}

/** One Linear issue label for a team, from `linear.teamLabels`. */
data class LinearLabel(
    val id: String,
    val name: String,
    val color: String? = null,
) {
    companion object {
        fun fromJson(o: JSONObject): LinearLabel? {
            val id = o.trimmedText("id") ?: return null
            val name = o.trimmedText("name") ?: return null
            return LinearLabel(
                id = id,
                name = name,
                color = o.trimmedText("color"),
            )
        }
    }
}

/** One Linear team member, from `linear.teamMembers`. */
data class LinearMember(
    val id: String,
    val displayName: String,
    val name: String? = null,
    val email: String? = null,
) {
    companion object {
        fun fromJson(o: JSONObject): LinearMember? {
            val id = o.trimmedText("id") ?: return null
            val name = o.trimmedText("name")
            val email = o.trimmedText("email")
            val displayName = o.trimmedText("displayName") ?: name ?: email ?: return null
            return LinearMember(
                id = id,
                displayName = displayName,
                name = name,
                email = email,
            )
        }
    }
}

/** One recent commit from `git.history`. */
data class GitCommit(
    val shortId: String,
    val subject: String,
    val author: String?,
    val timestamp: Long,
    val added: Int?,
    val removed: Int?,
    val oid: String? = null,
    val body: String? = null,
) {
    companion object {
        private val FULL_OID = Regex("^[0-9a-fA-F]{40}$|^[0-9a-fA-F]{64}$")

        fun parse(json: JSONObject): GitCommit? {
            val fullId = json.text("id")
            val id = json.text("displayId") ?: fullId?.take(7) ?: return null
            val subject = json.text("subject") ?: return null
            val stats = json.optJSONObject("statistics")
            val body = json.text("message")?.removePrefix(subject)?.trim()?.ifEmpty { null }
            return GitCommit(
                shortId = id,
                subject = subject,
                author = json.text("author"),
                timestamp = json.optLong("timestamp"),
                added = stats?.takeIf { it.has("insertions") && !it.isNull("insertions") }?.optInt("insertions"),
                removed = stats?.takeIf { it.has("deletions") && !it.isNull("deletions") }?.optInt("deletions"),
                oid = fullId?.takeIf { FULL_OID.matches(it) },
                body = body,
            )
        }
    }
}

/** One changed file inside a past commit, from `git.commitCompare`. */
data class CommitFile(
    val path: String,
    val tag: String,
    val oldPath: String?,
    val added: Int?,
    val removed: Int?,
) {
    val name: String get() = path.trimEnd('/').substringAfterLast('/')
    fun toChangedFile() = ChangedFile(path, tag, staged = false, added = added, removed = removed)
}

/** Changed files inside one commit, from `git.commitCompare`. */
data class CommitCompare(
    val commitOid: String,
    val parentOid: String?,
    val files: List<CommitFile>,
    val totalFiles: Int,
) {
    companion object {
        private const val MAX_FILES = 30

        fun parse(json: JSONObject): Pair<CommitCompare?, String?> {
            val summary = json.optJSONObject("summary") ?: return null to "Couldn't read commit"
            if (summary.optString("status") != "ready") {
                return null to (summary.text("errorMessage") ?: "Couldn't read commit")
            }
            val commitOid = summary.text("commitOid") ?: return null to "Couldn't read commit"
            val parentOid = summary.text("parentOid")
            val entries = json.optJSONArray("entries").objects()
            val files = entries.take(MAX_FILES).mapNotNull { entry ->
                val path = entry.text("path") ?: return@mapNotNull null
                val tag = when (entry.optString("status")) {
                    "added" -> "A"
                    "deleted" -> "D"
                    "renamed" -> "R"
                    "copied" -> "C"
                    else -> "M"
                }
                CommitFile(
                    path = path,
                    tag = tag,
                    oldPath = entry.text("oldPath"),
                    added = entry.takeIf { it.has("added") && !it.isNull("added") }?.optInt("added"),
                    removed = entry.takeIf { it.has("removed") && !it.isNull("removed") }?.optInt("removed"),
                )
            }
            val total = summary.optInt("changedFiles", entries.size).coerceAtLeast(files.size)
            return CommitCompare(commitOid, parentOid, files, total) to null
        }
    }
}

/** Files changed on a branch compared to a base ref, from `git.branchCompare`. */
data class BranchCompare(
    val baseRef: String,
    val baseOid: String?,
    val headOid: String,
    val mergeBase: String,
    val files: List<CommitFile>,
    val totalFiles: Int,
    val commitsAhead: Int?,
    val commitsBehind: Int?,
) {
    companion object {
        private const val MAX_FILES = 30

        fun parse(json: JSONObject): Pair<BranchCompare?, String?> {
            val summary = json.optJSONObject("summary") ?: return null to "Couldn't compare branch"
            if (summary.optString("status") != "ready") {
                return null to (summary.text("errorMessage") ?: "Couldn't compare branch")
            }
            val baseRef = summary.text("baseRef") ?: return null to "Couldn't compare branch"
            val headOid = summary.text("headOid") ?: return null to "Couldn't compare branch"
            val mergeBase = summary.text("mergeBase") ?: return null to "Couldn't compare branch"
            val entries = json.optJSONArray("entries").objects()
            val files = entries.take(MAX_FILES).mapNotNull { entry ->
                val path = entry.text("path") ?: return@mapNotNull null
                val tag = when (entry.optString("status")) {
                    "added" -> "A"
                    "deleted" -> "D"
                    "renamed" -> "R"
                    "copied" -> "C"
                    else -> "M"
                }
                CommitFile(
                    path = path,
                    tag = tag,
                    oldPath = entry.text("oldPath"),
                    added = entry.takeIf { it.has("added") && !it.isNull("added") }?.optInt("added"),
                    removed = entry.takeIf { it.has("removed") && !it.isNull("removed") }?.optInt("removed"),
                )
            }
            val total = summary.optInt("changedFiles", entries.size).coerceAtLeast(files.size)
            val ahead = summary.takeIf { it.has("commitsAhead") && !it.isNull("commitsAhead") }?.optInt("commitsAhead")
            val behind = summary.takeIf { it.has("commitsBehind") && !it.isNull("commitsBehind") }?.optInt("commitsBehind")
            return BranchCompare(baseRef, summary.text("baseOid"), headOid, mergeBase, files, total, ahead, behind) to null
        }
    }
}

/** One entry in a workspace folder, from `files.readDir`. */
data class DirItem(val name: String, val isDirectory: Boolean, val ignored: Boolean = false) {
    companion object {
        fun parse(json: JSONObject): DirItem? {
            val name = json.text("name") ?: return null
            return DirItem(name, json.optBoolean("isDirectory"))
        }
    }
}

/** One matching file path from `files.searchPaths`. */
data class FileMatch(val relativePath: String, val basename: String, val isBinary: Boolean) {
    val parent: String? get() = relativePath.substringBeforeLast('/', "").ifEmpty { null }

    companion object {
        fun parse(json: JSONObject): FileMatch? {
            val path = json.text("relativePath") ?: return null
            val name = json.text("basename") ?: path.substringAfterLast('/')
            return FileMatch(path, name, json.optString("kind") == "binary")
        }
    }
}

/** One matching code line from `files.search`. */
data class CodeMatch(val relativePath: String, val line: Int, val preview: String) {
    val basename: String get() = relativePath.substringAfterLast('/')

    companion object {
        private const val MAX_MATCHES = 25

        fun parseAll(json: JSONObject): List<CodeMatch> {
            val out = ArrayList<CodeMatch>()
            for (file in json.optJSONArray("files").objects()) {
                val path = file.text("relativePath") ?: continue
                for (match in file.optJSONArray("matches").objects()) {
                    val line = match.optInt("line")
                    if (line <= 0) continue
                    val text = match.optString("lineContent").trim()
                    out += CodeMatch(path, line, text)
                    if (out.size >= MAX_MATCHES) return out
                }
            }
            return out
        }
    }
}

/** Bounded preview of one workspace file, from `files.readPreview`. */
data class FilePreview(
    val text: String?,
    val imageBase64: String?,
    val isBinary: Boolean,
    val truncated: Boolean,
    val startLine: Int = 1,
) {
    companion object {
        private const val MAX_LINES = 80
        private const val MAX_CHARS = 3_000

        fun parse(json: JSONObject, focusLine: Int? = null): FilePreview {
            val isBinary = json.optBoolean("isBinary")
            val content = json.optString("content")
            val upstreamTruncated = json.optBoolean("truncated")
            if (isBinary) {
                val image = content.takeIf { json.optBoolean("isImage") && it.isNotEmpty() }
                return FilePreview(text = null, imageBase64 = image, isBinary = true, truncated = upstreamTruncated)
            }
            val lines = content.split('\n')
            val startIdx = if (focusLine != null && focusLine > 15 && lines.size > MAX_LINES) {
                (focusLine - 15).coerceIn(0, (lines.size - MAX_LINES).coerceAtLeast(0))
            } else {
                0
            }
            val window = lines.subList(startIdx, minOf(lines.size, startIdx + MAX_LINES))
            val joined = window.joinToString("\n")
            val clipped = joined.take(MAX_CHARS)
            val truncated = upstreamTruncated || startIdx > 0 || startIdx + window.size < lines.size || joined.length > MAX_CHARS
            return FilePreview(text = clipped, imageBase64 = null, isBinary = false, truncated = truncated, startLine = startIdx + 1)
        }
    }
}

/** Local branches of one Git workspace, from `git.localBranches`. */
data class LocalBranches(val current: String?, val branches: List<String>, val busyElsewhere: Set<String>) {
    companion object {
        private const val MAX_BRANCHES = 20

        fun parse(json: JSONObject): LocalBranches {
            val current = json.text("current")
            val all = json.optJSONArray("branches").strings().take(MAX_BRANCHES)
            val occupied = json.optJSONObject("worktreePaths")
            val busy = HashSet<String>()
            if (occupied != null) {
                val keys = occupied.keys()
                while (keys.hasNext()) {
                    val name = keys.next()
                    if (name != current) busy += name
                }
            }
            return LocalBranches(current, all, busy)
        }
    }
}

/** One changed file in a workspace's Git working tree. */
data class ChangedFile(
    val path: String,
    val tag: String,
    val staged: Boolean,
    val added: Int?,
    val removed: Int?,
    val conflictKind: String? = null,
    val conflictStatus: String? = null,
    val fileStatus: String? = null,
    val submoduleRoot: String? = null,
) {
    val name: String get() = path.trimEnd('/').substringAfterLast('/')

    val safeConflictResolutions: List<String>
        get() {
            if (conflictStatus != "unresolved" || conflictKind == null || submoduleRoot != null) {
                return emptyList()
            }
            return when (conflictKind) {
                "deleted_by_us", "deleted_by_them" -> when (fileStatus) {
                    "modified" -> listOf("keep_file", "keep_deletion")
                    "deleted" -> listOf("keep_deletion")
                    else -> emptyList()
                }
                else -> if (fileStatus == "deleted") listOf("keep_deletion") else emptyList()
            }
        }
}

/** One line of a compact diff preview on the watch. */
data class DiffLine(val kind: Char, val text: String)

/** A compact changed-hunk preview built from Orca's `git.diff` before/after text. */
object DiffPreview {
    private const val MAX_COMPARE = 400
    private const val MAX_OUT = 60
    private const val MAX_LINE_CHARS = 90

    /** Parses a unified diff string (including multi-section staged/unstaged banners) for the watch. */
    fun fromUnifiedDiff(diff: String): Pair<List<DiffLine>, String?> {
        if (diff.isBlank()) {
            return emptyList<DiffLine>() to "Binary or empty diff. View in Orca."
        }
        val lines = diff.lines()
        val truncated = lines.takeLast(5).any {
            val trimmed = it.trim()
            trimmed == "... (diff truncated)" || trimmed == "... (file preview truncated)"
        }
        val raw = ArrayList<DiffLine>()
        for (line in lines) {
            val trimmed = line.trim()
            if (trimmed == "... (diff truncated)" || trimmed == "... (file preview truncated)") continue
            when {
                line.startsWith("diff --git ") ||
                    line.startsWith("index ") ||
                    line.startsWith("--- ") ||
                    line.startsWith("+++ ") -> continue
                line.startsWith("=== Staged") || line.startsWith("=== Unstaged") ->
                    raw += DiffLine('@', trimmed.take(MAX_LINE_CHARS))
                line.startsWith("@@") -> raw += DiffLine('@', line.take(MAX_LINE_CHARS))
                line.startsWith("+") -> raw += DiffLine('+', line.substring(1).take(MAX_LINE_CHARS))
                line.startsWith("-") -> raw += DiffLine('-', line.substring(1).take(MAX_LINE_CHARS))
                line.startsWith(" ") -> raw += DiffLine(' ', line.substring(1).take(MAX_LINE_CHARS))
            }
        }
        val out = ArrayList<DiffLine>()
        var capped = false
        for (idx in raw.indices) {
            val keep = raw[idx].kind != ' ' ||
                (idx > 0 && (raw[idx - 1].kind == '+' || raw[idx - 1].kind == '-')) ||
                (idx + 1 < raw.size && (raw[idx + 1].kind == '+' || raw[idx + 1].kind == '-'))
            if (keep) {
                if (out.size >= MAX_OUT) {
                    capped = true
                    break
                }
                out += raw[idx]
            }
        }
        val note = when {
            truncated || capped -> "Truncated — view in Orca."
            out.isEmpty() -> "Binary or empty diff. View in Orca."
            else -> null
        }
        return out to note
    }

    fun fromResult(json: JSONObject): Pair<List<DiffLine>, String?> {
        if (json.optBoolean("tooLarge") || json.optBoolean("tooLargeForConnection")) {
            return emptyList<DiffLine>() to "Too large for the watch. View in Orca."
        }
        if (json.optString("kind") == "binary" || json.optBoolean("originalIsBinary") || json.optBoolean("modifiedIsBinary")) {
            return emptyList<DiffLine>() to "Binary file. View in Orca."
        }
        val before = json.optString("originalContent").split('\n')
        val after = json.optString("modifiedContent").split('\n')
        val lines = compute(before, after)
        return if (lines.isEmpty()) emptyList<DiffLine>() to "No text changes" else lines to null
    }

    /** Produces changed `+`/`-` lines (with 1 line of surrounding context), bounded for a watch screen. */
    fun compute(before: List<String>, after: List<String>): List<DiffLine> {
        val a = if (before.size == 1 && before[0].isEmpty()) emptyList() else before
        val b = if (after.size == 1 && after[0].isEmpty()) emptyList() else after
        if (a == b) return emptyList()
        if (a.isEmpty()) return b.take(MAX_OUT).map { DiffLine('+', it) }
        if (b.isEmpty()) return a.take(MAX_OUT).map { DiffLine('-', it) }
        // Trim identical prefix and suffix first so large files with small edits stay tiny and fast.
        var start = 0
        val minLen = minOf(a.size, b.size)
        while (start < minLen && a[start] == b[start]) start++
        var endA = a.size - 1
        var endB = b.size - 1
        while (endA >= start && endB >= start && a[endA] == b[endB]) {
            endA--
            endB--
        }
        val midA = a.subList(start, endA + 1)
        val midB = b.subList(start, endB + 1)
        val raw = ArrayList<DiffLine>()
        if (start > 0) raw += DiffLine(' ', a[start - 1])
        if (midA.size <= MAX_COMPARE && midB.size <= MAX_COMPARE && midA.size * midB.size <= 40_000) {
            val n = midA.size
            val m = midB.size
            val dp = Array(n + 1) { IntArray(m + 1) }
            for (i in n - 1 downTo 0) {
                for (j in m - 1 downTo 0) {
                    dp[i][j] = if (midA[i] == midB[j]) dp[i + 1][j + 1] + 1 else maxOf(dp[i + 1][j], dp[i][j + 1])
                }
            }
            var i = 0
            var j = 0
            while (i < n || j < m) {
                when {
                    i < n && j < m && midA[i] == midB[j] -> {
                        raw += DiffLine(' ', midA[i])
                        i++
                        j++
                    }
                    i < n && (j == m || dp[i + 1][j] >= dp[i][j + 1]) -> {
                        raw += DiffLine('-', midA[i++])
                    }
                    else -> {
                        raw += DiffLine('+', midB[j++])
                    }
                }
            }
        } else {
            midA.take(MAX_OUT / 2).forEach { raw += DiffLine('-', it) }
            midB.take(MAX_OUT / 2).forEach { raw += DiffLine('+', it) }
        }
        if (endA + 1 < a.size) raw += DiffLine(' ', a[endA + 1])
        // Keep only changed lines and 1 line of context next to each change.
        val out = ArrayList<DiffLine>()
        for (idx in raw.indices) {
            val keep = raw[idx].kind != ' ' ||
                (idx > 0 && raw[idx - 1].kind != ' ') ||
                (idx + 1 < raw.size && raw[idx + 1].kind != ' ')
            if (keep) {
                out += raw[idx]
                if (out.size >= MAX_OUT) break
            }
        }
        return out
    }
}

/** A live worker running for a bot, from `bots.activity`. */
data class BotWorker(val title: String, val needsYou: Boolean, val working: Boolean, val sessionId: String?, val agent: String) {
    companion object {
        fun parse(json: JSONObject): BotWorker {
            val dot = json.optString("dot")
            val worker = json.optJSONObject("worker")
            val session = worker?.text("sessionId")
            val agent = worker?.text("agent") ?: "agent"
            return BotWorker(
                title = json.text("title") ?: "Worker",
                needsYou = dot in setOf("permission", "waiting", "needs-you"),
                working = dot == "working",
                sessionId = session,
                agent = agent,
            )
        }
    }
}

/** One next-step suggestion from a bot's Look around (`bots.activity.upNext`). */
data class Suggestion(
    val id: String,
    val title: String,
    val why: String,
    val ask: String,
    val source: String?,
    val isNew: Boolean,
) {
    val sourceLabel: String?
        get() = when (source) {
            "github" -> "GitHub"
            "linear" -> "Linear"
            "slack" -> "Slack"
            else -> source?.replaceFirstChar(Char::uppercase)
        }

    companion object {
        fun parse(json: JSONObject, seenAt: Long): Suggestion? {
            val id = json.text("id") ?: return null
            val title = json.text("title") ?: return null
            return Suggestion(
                id = id,
                title = title,
                why = json.text("why").orEmpty(),
                ask = json.text("ask").orEmpty(),
                source = json.text("source"),
                isNew = json.optLong("createdAt") > seenAt,
            )
        }
    }
}

/** A quick summary of uncommitted changes and upstream sync in one workspace. */
data class GitSummary(
    val count: Int,
    val added: Int,
    val removed: Int,
    val ahead: Int,
    val behind: Int,
    val files: List<ChangedFile>,
    val conflictOperation: String? = null,
    val conflictedFiles: Int = 0,
    val hasUpstream: Boolean? = null,
) {
    val lineStats: String?
        get() = listOfNotNull(
            "+$added".takeIf { added > 0 },
            "−$removed".takeIf { removed > 0 },
            "↑$ahead".takeIf { ahead > 0 },
            "↓$behind".takeIf { behind > 0 },
        ).joinToString(" ").ifEmpty { null }

    val conflictLabel: String?
        get() = when (conflictOperation) {
            "merge" -> when {
                conflictedFiles == 0 -> "Merge ready to complete"
                files.any { it.safeConflictResolutions.isNotEmpty() } -> "Merge conflict ($conflictedFiles)"
                else -> "Merge conflict ($conflictedFiles) — resolve in Orca"
            }
            "rebase" -> "Rebase conflict — resolve in Orca"
            "cherry-pick" -> "Cherry-pick conflict — resolve in Orca"
            "revert" -> "Revert conflict — resolve in Orca"
            null, "unknown" -> when {
                conflictedFiles <= 0 -> null
                files.any { it.safeConflictResolutions.isNotEmpty() } -> "Merge conflict ($conflictedFiles)"
                else -> "Conflict ($conflictedFiles) — resolve in Orca"
            }
            else -> null
        }

    companion object {
        private const val MAX_FILES = 12

        fun parse(json: JSONObject): GitSummary? {
            if (json.text("readError") != null) return null
            val entries = json.optJSONArray("entries").objects()
            var added = 0
            var removed = 0
            val conflictedPaths = HashSet<String>()
            val byPath = LinkedHashMap<String, ChangedFile>()
            for (entry in entries) {
                val path = entry.text("path") ?: continue
                val status = entry.text("status").orEmpty()
                val conflictStatus = entry.text("conflictStatus")
                val conflictKind = entry.text("conflictKind")
                val submoduleRoot = entry.text("submoduleRoot")
                val fileStatus = status.ifBlank { null }
                val isUnresolved = conflictStatus == "unresolved" || status == "conflicted"
                if (isUnresolved) conflictedPaths += path
                val a = if (entry.has("added") && !entry.isNull("added")) entry.optInt("added") else null
                val r = if (entry.has("removed") && !entry.isNull("removed")) entry.optInt("removed") else null
                if (a != null) added += a
                if (r != null) removed += r
                val tag = when {
                    isUnresolved -> "!"
                    status == "added" -> "A"
                    status == "deleted" -> "D"
                    status == "renamed" -> "R"
                    status == "untracked" -> "?"
                    else -> "M"
                }
                val isStaged = entry.optString("area") == "staged"
                val prev = byPath[path]
                if (prev == null) {
                    byPath[path] = ChangedFile(path, tag, isStaged, a, r, conflictKind, conflictStatus, fileStatus, submoduleRoot)
                } else {
                    val prevStructuredUnresolved = prev.conflictStatus == "unresolved"
                    val curStructuredUnresolved = conflictStatus == "unresolved"
                    val prevIsUnresolved = prevStructuredUnresolved || prev.fileStatus == "conflicted"
                    val takeCurTriple = when {
                        curStructuredUnresolved && !prevStructuredUnresolved -> true
                        prevStructuredUnresolved && !curStructuredUnresolved -> false
                        curStructuredUnresolved && prevStructuredUnresolved ->
                            prev.conflictKind == null && conflictKind != null
                        isUnresolved && !prevIsUnresolved -> true
                        prevIsUnresolved && !isUnresolved -> false
                        else -> prev.conflictStatus == null && conflictStatus != null
                    }
                    byPath[path] = prev.copy(
                        tag = if (tag == "!" || prev.tag == "!") "!" else prev.tag,
                        staged = prev.staged || isStaged,
                        added = prev.added ?: a,
                        removed = prev.removed ?: r,
                        conflictKind = if (takeCurTriple) conflictKind else prev.conflictKind,
                        conflictStatus = if (takeCurTriple) conflictStatus else prev.conflictStatus,
                        fileStatus = if (takeCurTriple) fileStatus else prev.fileStatus,
                        submoduleRoot = prev.submoduleRoot ?: submoduleRoot,
                    )
                }
            }
            var nonConflictCount = 0
            val files = ArrayList<ChangedFile>()
            for (file in byPath.values) {
                if (file.conflictStatus == "unresolved" || file.fileStatus == "conflicted") {
                    files += file
                } else if (nonConflictCount < MAX_FILES) {
                    files += file
                    nonConflictCount++
                }
            }
            val count = if (json.optBoolean("didHitLimit")) json.optInt("statusLength", entries.size) else byPath.size
            val upstreamObj = json.optJSONObject("upstreamStatus")
            val hasUpstream = upstreamObj?.let { it.optBoolean("hasUpstream") }
            val upstream = upstreamObj?.takeIf { it.optBoolean("hasUpstream") }
            val conflict = json.text("conflictOperation")?.takeIf { it != "unknown" }
            return GitSummary(
                count = count,
                added = added,
                removed = removed,
                ahead = upstream?.optInt("ahead") ?: 0,
                behind = upstream?.optInt("behind") ?: 0,
                files = files,
                conflictOperation = conflict,
                conflictedFiles = conflictedPaths.size,
                hasUpstream = hasUpstream,
            )
        }
    }
}

/** Detailed upstream tracking state returned by `git.upstreamStatus`. */
data class GitUpstreamInfo(
    val hasUpstream: Boolean,
    val upstreamName: String? = null,
    val ahead: Int = 0,
    val behind: Int = 0,
    val hasConfiguredPushTarget: Boolean? = null,
    val behindCommitsArePatchEquivalent: Boolean? = null,
    val hasPatchIdCollision: Boolean? = null,
    val pullFastForwardOnly: Boolean? = null,
    val pushesToUpstream: Boolean? = null,
    val headOid: String? = null,
    val upstreamOid: String? = null,
) {
    val warningLabel: String?
        get() {
            if (!hasUpstream) return null
            return when {
                hasPatchIdCollision == true -> "Patch-id collision detected"
                behind > 0 && behindCommitsArePatchEquivalent == true -> "Behind commits already applied"
                behind > 0 && pullFastForwardOnly == false -> "Pull cannot fast-forward"
                else -> null
            }
        }

    val summaryLabel: String
        get() {
            if (!hasUpstream) return "No upstream"
            val sync = when {
                ahead > 0 && behind > 0 -> "↑$ahead ↓$behind"
                ahead > 0 -> "↑$ahead"
                behind > 0 -> "↓$behind"
                else -> "Up to date"
            }
            val name = upstreamName?.trim()?.takeIf { it.isNotEmpty() }
            return if (name != null) "$sync · $name" else sync
        }

    fun summaryLabel(includeCounts: Boolean): String {
        if (!hasUpstream) return "No upstream"
        val name = upstreamName?.trim()?.takeIf { it.isNotEmpty() }
        if (!includeCounts && name != null) return name
        return summaryLabel
    }

    companion object {
        fun parse(json: JSONObject): GitUpstreamInfo = GitUpstreamInfo(
            hasUpstream = json.optBoolean("hasUpstream", false),
            upstreamName = json.trimmedText("upstreamName"),
            ahead = json.optInt("ahead", 0).coerceAtLeast(0),
            behind = json.optInt("behind", 0).coerceAtLeast(0),
            hasConfiguredPushTarget = json.optionalBoolean("hasConfiguredPushTarget"),
            behindCommitsArePatchEquivalent = json.optionalBoolean("behindCommitsArePatchEquivalent"),
            hasPatchIdCollision = json.optionalBoolean("hasPatchIdCollision"),
            pullFastForwardOnly = json.optionalBoolean("pullFastForwardOnly"),
            pushesToUpstream = json.optionalBoolean("pushesToUpstream"),
            headOid = json.trimmedText("headOid"),
            upstreamOid = json.trimmedText("upstreamOid"),
        )
    }
}

/** Eligibility check returned by `hostedReview.getCreationEligibility`. */
data class PrCreationEligibility(
    val provider: String,
    val canCreate: Boolean,
    val blockedReason: String?,
    val reviewLookupOutcome: String,
    val defaultBaseRef: String?,
    val existingNumber: Int?,
    val stackedCreationSupported: Boolean = false,
) {
    val supportsDraft: Boolean get() = provider != "bitbucket"
    val blockerLabel: String?
        get() = when {
            canCreate -> null
            reviewLookupOutcome == "unavailable" -> "Can't verify existing PR"
            blockedReason == "dirty" -> "Commit or discard changes first"
            blockedReason == "detached_head" -> "Switch to a branch first"
            blockedReason == "default_branch" -> "Create a feature branch first"
            blockedReason == "no_upstream" -> "Publish branch in Orca first"
            blockedReason == "needs_push" -> "Push your commits first"
            blockedReason == "needs_sync" -> "Pull latest commits first"
            blockedReason == "auth_required" -> "Sign in on your computer first"
            blockedReason == "fork_head_unsupported" -> "Create fork PR in Orca"
            blockedReason == "unsupported_provider" -> "Provider not supported yet"
            blockedReason == "existing_review" -> existingNumber?.let { "PR #$it already exists" } ?: "A PR already exists"
            blockedReason == "base_not_on_remote" -> "Base branch isn't on remote"
            else -> "Can't create PR yet"
        }

    companion object {
        fun parse(json: JSONObject): PrCreationEligibility = PrCreationEligibility(
            provider = json.text("provider") ?: "unsupported",
            canCreate = json.optBoolean("canCreate"),
            blockedReason = json.text("blockedReason"),
            reviewLookupOutcome = json.text("reviewLookupOutcome") ?: "unavailable",
            defaultBaseRef = json.text("defaultBaseRef"),
            existingNumber = json.optJSONObject("review")?.optInt("number")?.takeIf { it > 0 },
            stackedCreationSupported = json.opt("stackedCreationSupported") == true,
        )
    }
}

/** AI-drafted PR fields returned by `git.generatePullRequestFields`. */
data class GeneratedPrFields(val base: String, val title: String, val body: String, val draft: Boolean) {
    companion object {
        fun parse(json: JSONObject): GeneratedPrFields? {
            if (!json.optBoolean("success")) return null
            val fields = json.optJSONObject("fields") ?: return null
            val title = fields.text("title") ?: return null
            return GeneratedPrFields(
                base = fields.text("base") ?: "main",
                title = title,
                body = fields.optString("body"),
                draft = fields.optBoolean("draft"),
            )
        }
    }
}

/** ANSI-stripped, watch-bounded live terminal snapshot from `terminal.read`. */
data class TerminalOutput(
    val handle: String,
    val status: String,
    val source: String?,
    val lines: List<String>,
    val draft: String?,
    val truncated: Boolean,
) {
    val isRunning: Boolean get() = status == "running"
    val statusLabel: String
        get() = when (status) {
            "running" -> "Running"
            "exited" -> "Exited"
            else -> "Terminal"
        }

    companion object {
        private const val MAX_LINES = 30
        private const val MAX_LINE_CHARS = 180
        private const val MAX_TOTAL_CHARS = 4_000
        private val OSC_OR_DCS = Regex("""(?:\u001b[\]P_^X]|[\u0090\u0098\u009d\u009e\u009f])[^\u0007\u001b\u009c]*(?:\u0007|\u001b\\|\u009c)?""")
        private val CSI = Regex("""(?:\u001b\[|\u009b)[0-?]*[ -/]*[@-~]""")
        private val ESC = Regex("""\u001b[ -/]*[0-~]""")
        private val CTRL = Regex("""[\u0000-\u0008\u000b\u000c\u000e-\u001f\u007f-\u009f]""")

        fun stripAnsi(raw: String): String {
            val cleaned = raw
                .replace(OSC_OR_DCS, "")
                .replace(CSI, "")
                .replace(ESC, "")
                .replace(CTRL, "")
            return (if ('\r' in cleaned) cleaned.substringAfterLast('\r') else cleaned).trimEnd()
        }

        fun parse(json: JSONObject): TerminalOutput {
            val inner = json.optJSONObject("terminal") ?: json
            val rawTail = inner.optJSONArray("tail")
            val stripped = if (rawTail == null) {
                emptyList()
            } else {
                (0 until rawTail.length()).mapNotNull { i ->
                    (rawTail.opt(i) as? String)?.let(::stripAnsi)
                }
            }
            val collapsed = ArrayList<String>()
            for (line in stripped) {
                if (line.isBlank() && collapsed.lastOrNull()?.isBlank() == true) continue
                collapsed += line.take(MAX_LINE_CHARS)
            }
            while (collapsed.isNotEmpty() && collapsed.last().isBlank()) collapsed.removeAt(collapsed.lastIndex)
            val tail = collapsed.takeLast(MAX_LINES)
            val bounded = ArrayList<String>()
            var chars = 0
            for (line in tail.asReversed()) {
                val add = line.length + if (bounded.isEmpty()) 0 else 1
                if (bounded.isNotEmpty() && chars + add > MAX_TOTAL_CHARS) break
                bounded += line
                chars += add
            }
            bounded.reverse()
            return TerminalOutput(
                handle = inner.text("handle") ?: "",
                status = inner.text("status") ?: "unknown",
                source = inner.text("source"),
                lines = bounded,
                draft = inner.text("draft")?.let(::stripAnsi)?.ifBlank { null },
                truncated = inner.optBoolean("truncated") || bounded.size < collapsed.size,
            )
        }
    }
}

/** What Orca started when launching a coding agent. */
data class LaunchResult(
    val sessionId: String?,
    val promptSent: Boolean,
    val messageId: String?,
    val warning: String?,
    val terminalDetail: String?,
) {
    companion object {
        fun parse(json: JSONObject): LaunchResult =
            fromOutcome(json, json.getJSONObject("outcome"))

        fun parseOrNull(json: JSONObject): LaunchResult? {
            val outcome = json.optJSONObject("outcome") ?: return null
            return fromOutcome(json, outcome)
        }

        private fun fromOutcome(json: JSONObject, outcome: JSONObject): LaunchResult {
            val isChat = outcome.optString("kind") == "structured"
            val prompt = json.optJSONObject("prompt")
            val disposal = prompt?.optString("outcome")
            return LaunchResult(
                sessionId = if (isChat) outcome.text("sessionId") else null,
                promptSent = disposal != "not-delivered",
                messageId = if (disposal == "journaled") prompt.text("messageId") else null,
                warning = json.text("warning"),
                terminalDetail = if (isChat) null else json.optJSONObject("receipt")?.text("detail"),
            )
        }
    }
}

/** An agent at work in a project rather than for a bot. */
data class Coder(
    val host: Host,
    val sessionId: String,
    val workspace: String,
    val agent: String,
    val status: Status,
    val title: String,
    val updatedAt: Long,
    /** When it came to its present state, so waiting on you again counts as new. */
    val since: Long = updatedAt,
    /** Live tool step while working, such as "Editing Checkout.tsx" or "Monitoring". */
    val doing: String? = null,
    /** Non-null when this agent runs inside a live terminal pane rather than a structured chat. */
    val terminalHandle: String? = null,
    val paneKey: String? = null,
    val unread: Boolean = false,
    val sortAt: Long = 0L,
    val clearable: Boolean = false,
) {
    /** Who the chat page talks to; not a bot in Orca, so no bot call may use it. */
    val asBot: Bot get() = asBot(host, sessionId, agent)

    val isTerminal: Boolean get() = terminalHandle != null

    val needsYou: Boolean get() = status == Status.NEEDS_YOU

    enum class Status { NEEDS_YOU, WORKING, QUIET }

    companion object {
        const val PREFIX = "agent:"

        private const val CHAT = "orca_session_id:"

        fun asBot(host: Host, sessionId: String, agent: String) =
            Bot(host, "$PREFIX$sessionId", agentName(agent), paused = false, asksBeforeActing = false)

        fun agentName(id: String): String = AGENT_NAMES[id] ?: id.replaceFirstChar(Char::uppercase)

        fun hasChat(id: String): Boolean = id in CHAT_AGENTS

        /** Parses either a structured chat agent (`orca_session_id:*`) or a terminal-backed agent (`term_*`). */
        fun parse(json: JSONObject, workspace: String, host: Host): Coder? {
            val address = json.text("address") ?: return null
            val isChat = address.startsWith(CHAT)
            val session = if (isChat) address.removePrefix(CHAT) else address
            val terminal = if (isChat) null else if (address.startsWith("term_")) address else return null
            val title = json.text("conversationName") ?: json.text("taskTitle") ?: json.text("prompt")?.lineSequence()?.firstOrNull { it.isNotBlank() }?.trim()
            val rawState = json.optString("state")
            val status = when (rawState) {
                "blocked", "waiting" -> Status.NEEDS_YOU
                "working" -> Status.WORKING
                else -> Status.QUIET
            }
            val doing = if (status == Status.WORKING) {
                json.text("toolName")?.let { step(it, json.opt("toolInput")) }
                    ?: if (json.optString("workingMode") == "monitoring") "Monitoring" else null
            } else {
                null
            }
            val updatedAt = json.optLong("updatedAt")
            val activity = json.optJSONObject("activity")
            val clearable = when {
                activity == null -> rawState == "done"
                activity.optionalBoolean("listed") == false -> false
                else -> activity.optionalBoolean("clearable") ?: (rawState == "done")
            }
            return Coder(
                host = host,
                sessionId = session,
                workspace = workspace,
                agent = json.text("agentType") ?: "agent",
                status = status,
                title = title ?: workspace,
                updatedAt = updatedAt,
                since = json.optLong("stateStartedAt"),
                doing = doing,
                terminalHandle = terminal,
                paneKey = json.text("paneKey"),
                unread = activity?.optBoolean("unread", false) == true,
                sortAt = activity?.optLong("sortAt", 0L)?.takeIf { it > 0L } ?: updatedAt,
                clearable = clearable,
            )
        }

        fun isCoder(botId: String) = botId.startsWith(PREFIX)

        private val CHAT_AGENTS = setOf(
            "claude", "codex", "grok", "opencode", "opencode2", "omp", "copilot", "cursor", "kimi",
            "kiro", "pi", "antigravity", "hermes", "goose", "aug", "kilo", "mimo-code", "gemini",
            "droid", "qwen-code", "cline", "devin", "codebuddy", "dsh", "qoder-cn",
        )

        private val AGENT_NAMES = mapOf(
            "claude" to "Claude",
            "claude-agent-teams" to "Claude Agent Teams",
            "codex" to "Codex",
            "gemini" to "Gemini",
            "antigravity" to "Antigravity",
            "opencode" to "OpenCode",
            "opencode2" to "OpenCode 2",
            "cursor" to "Cursor",
            "copilot" to "GitHub Copilot",
            "grok" to "Grok",
            "pi" to "Pi",
            "omp" to "OMP",
            "aider" to "Aider",
            "goose" to "Goose",
            "amp" to "Amp",
            "kilo" to "Kilocode",
            "kiro" to "Kiro",
            "crush" to "Charm",
            "aug" to "Auggie",
            "cline" to "Cline",
            "codebuff" to "Codebuff",
            "freebuff" to "Freebuff",
            "droid" to "Droid",
            "kimi" to "Kimi",
            "mistral-vibe" to "Mistral Vibe",
            "qwen-code" to "Qwen Code",
            "rovo" to "Rovo Dev",
            "hermes" to "Hermes",
            "openclaw" to "OpenClaw",
            "devin" to "Devin",
            "codebuddy" to "CodeBuddy",
            "openclaude" to "OpenClaude",
            "muse" to "Muse",
            "dsh" to "DeepSeek Harness",
            "reasonix" to "Reasonix",
            "zcode" to "ZCode",
            "qoder" to "Qoder CLI",
            "qoder-cn" to "Qoder CLI China",
            "mimo-code" to "MiMo Code",
            "minimax-code" to "MiniMax Code",
        )
    }
}

data class Line(
    val who: String,
    val text: String,
    val pictures: List<Picture> = emptyList(),
    val itemId: String? = null,
    val shortened: Boolean = false,
    val canRewind: Boolean = false,
    val textAttachments: List<TextAttachmentRef> = emptyList(),
)

/** An item opened: its details, the question it waits on and its latest comments, oldest first. */
data class ItemDetail(
    val item: Item,
    val about: List<Line>,
    val question: ItemQuestion?,
    /** It waits on a question too far back for this read, so the watch must not guess at it. */
    val questionInOrca: Boolean,
    val comments: List<Line>,
) {
    companion object {
        private const val COMMENTS = 5

        fun parse(result: JSONObject, botName: String): ItemDetail {
            val json = result.getJSONObject("item")
            return build(result, json, Item.parse(json), botName)
        }

        fun parseOrNull(result: JSONObject, botName: String): ItemDetail? {
            val json = result.optJSONObject("item") ?: return null
            val item = Item.parseOrNull(json) ?: return null
            return build(result, json, item, botName)
        }

        private fun build(result: JSONObject, json: JSONObject, item: Item, botName: String): ItemDetail {
            val events = result.optJSONArray("events").objects()
            val latest = json.optJSONObject("question")
            val waitingId = json.text("waitingAsk") ?: latest?.text("eventId")?.takeIf { item.status == "needs_you" }
            val partly = latest?.text("eventId") == waitingId && latest?.optBoolean("partiallyAnswered") == true
            val asked = waitingId?.let { id -> events.find { it.text("id") == id } }?.let { ItemQuestion.ofEventOrNull(it, partly) }
            return ItemDetail(
                item = item,
                about = listOfNotNull(
                    json.text("description")?.let { Line("About", it) },
                    json.text("doneMeans")?.let { Line("Done means", it) },
                    json.optJSONObject("wait")?.text("text")?.let { Line("Waiting for", it) },
                    json.text("closeNote")?.let { Line("Closed", it) },
                ),
                question = asked,
                questionInOrca = waitingId != null && asked == null,
                comments = events.filter { it.optString("kind") == "commented" && it.text("id") != waitingId }.mapNotNull { event ->
                    val who = when (event.optJSONObject("actor")?.optString("kind")) {
                        "owner" -> "You"
                        "orca" -> "Orca"
                        else -> botName
                    }
                    val data = event.optJSONObject("data")
                    Line(who, data?.text("text").orEmpty(), Picture.all(data)).takeIf { it.text.isNotEmpty() || it.pictures.isNotEmpty() }
                }.takeLast(COMMENTS),
            )
        }
    }
}

private val ORCA_SESSION_ID = Regex("^[A-Za-z0-9_-]{8,128}$")

/** Returns true when [value] looks like a structured Orca chat session id (not a terminal handle or short slug). */
internal fun isOrcaSessionId(value: String?): Boolean =
    value != null && !value.startsWith("term_") && ORCA_SESSION_ID.matches(value)

/** One worker row in a coordinator's worker dock, from `orchestration.workerDockRead`. */
data class WorkerDockEntry(
    val id: String,
    val dispatchId: String,
    val name: String,
    val title: String,
    val agent: String?,
    val model: String?,
    val state: String,
    val changedAt: Long,
    val reason: String?,
    val progressNote: String?,
    val settlement: String?,
) {
    val displayTitle: String get() = title.ifBlank { name }
    val needsAttention: Boolean get() = state in ATTENTION_STATES
    val isActive: Boolean get() = state in ACTIVE_STATES

    val statusLabel: String
        get() = when (state) {
            "needs-you" -> "Needs you"
            "running" -> "Working"
            "starting" -> "Starting"
            "waiting" -> "Waiting"
            "saving" -> "Saving…"
            "failed" -> "Failed"
            "unexpected" -> "Stopped unexpectedly"
            "stopping" -> "Stopping…"
            "unavailable" -> "Unavailable"
            "idle" -> "Idle"
            "coordinator" -> "Coordinator"
            else -> state.replace('-', ' ').replace('_', ' ').replaceFirstChar { it.uppercase() }
        }

    val detailLine: String
        get() = if (state == "failed" || state == "unexpected") {
            reason?.takeIf { it.isNotBlank() } ?: statusLabel
        } else {
            progressNote?.takeIf { it.isNotBlank() } ?: statusLabel
        }

    companion object {
        private val ATTENTION_STATES = setOf("needs-you", "failed", "unexpected")
        private val ACTIVE_STATES = setOf("starting", "running", "waiting", "saving", "stopping")
        private val WORKING_STATES = setOf("running", "starting")

        private data class IdentityOverride(val state: String?, val changedAt: Long?, val settlement: String?)

        fun parseSnapshot(json: JSONObject, liveApprovals: List<WorkerApproval> = emptyList()): List<WorkerDockEntry> {
            val identities = HashMap<String, IdentityOverride>()
            for (item in json.optJSONArray("identities").objects()) {
                val id = item.text("id") ?: continue
                identities[id] = IdentityOverride(
                    state = item.text("state"),
                    changedAt = if (item.has("changedAt") && !item.isNull("changedAt")) item.optLong("changedAt") else null,
                    settlement = item.text("settlement"),
                )
            }
            val approvalsByDispatch = LinkedHashMap<String, WorkerApproval>()
            for (approval in liveApprovals) {
                approvalsByDispatch.putIfAbsent(approval.dispatchId, approval)
            }
            val out = ArrayList<WorkerDockEntry>()
            for (row in json.optJSONArray("rows").objects()) {
                val kind = row.text("kind")
                val dispatchId = row.text("dispatchId")
                if (kind != "worker" && dispatchId == null) continue
                val id = row.text("id") ?: dispatchId ?: continue
                val identity = identities[id]
                var state = identity?.state ?: row.text("state") ?: "idle"
                val changedAt = identity?.changedAt ?: row.optLong("changedAt")
                val settlement = if (identity != null) identity.settlement else row.text("settlement")
                var progressNote = row.text("progressNote")
                val approval = dispatchId?.let(approvalsByDispatch::get)
                if (approval != null && settlement == null && state != "stopping") {
                    state = "needs-you"
                    if (progressNote.isNullOrBlank()) {
                        progressNote = approval.title.takeIf { it.isNotBlank() }
                    }
                }
                val title = row.text("title").orEmpty()
                val name = row.text("name") ?: title.ifBlank { id }
                out += WorkerDockEntry(
                    id = id,
                    dispatchId = dispatchId.orEmpty(),
                    name = name,
                    title = title,
                    agent = row.text("agent"),
                    model = row.text("model"),
                    state = state,
                    changedAt = changedAt,
                    reason = row.text("reason"),
                    progressNote = progressNote,
                    settlement = settlement,
                )
            }
            return out.sortedWith(
                compareBy<WorkerDockEntry> { entry ->
                    when {
                        entry.state == "needs-you" -> 0
                        entry.state == "failed" || entry.state == "unexpected" -> 1
                        entry.isActive -> 2
                        else -> 3
                    }
                }.thenByDescending { it.changedAt },
            )
        }

        fun summary(entries: List<WorkerDockEntry>): String {
            if (entries.isEmpty()) return ""
            if (entries.size == 1) return entries.single().detailLine
            val needsYou = entries.count { it.state == "needs-you" }
            val failed = entries.count { it.state == "failed" || it.state == "unexpected" }
            val working = entries.count { it.state in WORKING_STATES }
            val waiting = entries.count { it.state == "waiting" }
            return listOfNotNull(
                needsYou.takeIf { it > 0 }?.let { "$it needs you" },
                failed.takeIf { it > 0 }?.let { "$it failed" },
                working.takeIf { it > 0 }?.let { "$it working" },
                waiting.takeIf { it > 0 }?.let { "$it waiting" },
            ).joinToString(" · ").ifEmpty { "${entries.size} workers" }
        }
    }
}

/** Where a worker or party lives in Orca, from `orchestration.partyLocation`. */
sealed class PartyLocation {
    data class Chat(val sessionId: String, val worktreeId: String?) : PartyLocation()
    data class Terminal(val handle: String, val remote: Boolean) : PartyLocation()
    data class Remote(val server: String) : PartyLocation()
    data class Missing(val lost: String?) : PartyLocation()

    companion object {
        fun parse(json: JSONObject): PartyLocation {
            val loc = json.optJSONObject("location")
            return when {
                loc?.optString("kind") == "chat" ->
                    loc.text("sessionId")?.let { Chat(it, loc.text("worktreeId")) } ?: Missing(json.text("lost"))
                loc?.optString("kind") == "terminal" ->
                    loc.text("handle")?.let { Terminal(it, loc.text("environmentId") != null) } ?: Missing(json.text("lost"))
                loc == null && json.text("pairedServer") != null ->
                    Remote(json.text("pairedServer")!!)
                else -> Missing(json.text("lost"))
            }
        }
    }
}

/** One interrupted session offered for resume after an Orca restart. */
data class RestartResumeCandidate(
    val host: Host,
    val sessionId: String,
    val workspaceId: String,
    val agent: String,
    val trigger: String,
    val recordedAt: Long,
    val latestPrompt: String,
    val workspaceKind: String,
    val model: String?,
    val isTerminal: Boolean,
    val waitingForAnswer: Boolean,
) {
    val triggerLabel: String
        get() = when (trigger) {
            "update" -> "After update"
            "crash" -> "After crash"
            "quit" -> "After quit"
            else -> "Interrupted"
        }

    companion object {
        fun parse(json: JSONObject, host: Host = Host(null, "")): RestartResumeCandidate? {
            val sessionId = json.text("sessionId") ?: return null
            val rawAgent = json.text("agent")
            return RestartResumeCandidate(
                host = host,
                sessionId = sessionId,
                workspaceId = json.text("workspaceId").orEmpty(),
                agent = rawAgent ?: "agent",
                trigger = json.text("trigger").orEmpty(),
                recordedAt = json.optLong("recordedAt"),
                latestPrompt = json.text("latestPrompt") ?: rawAgent ?: "Interrupted chat",
                workspaceKind = json.text("workspaceKind").orEmpty(),
                model = json.text("model"),
                isTerminal = json.optString("surface") == "terminal",
                waitingForAnswer = json.optJSONObject("activity")?.optJSONArray("prompts")?.length()?.let { it > 0 } == true,
            )
        }
    }
}

/** One interrupted session whose automatic resume attempt failed. */
data class RestartResumeFailure(
    val candidate: RestartResumeCandidate,
    val failedAt: Long,
    val outcome: String,
    val reason: String,
    val retryable: Boolean,
) {
    companion object {
        fun parse(json: JSONObject, host: Host = Host(null, "")): RestartResumeFailure? {
            val candidate = RestartResumeCandidate.parse(json, host) ?: return null
            return RestartResumeFailure(
                candidate = candidate,
                failedAt = json.optLong("failedAt"),
                outcome = json.text("outcome") ?: "refused",
                reason = json.text("reason") ?: "Could not resume",
                retryable = json.optBoolean("retryable", false),
            )
        }
    }
}

/** Snapshot or action result for Orca's restart-resume queue. */
data class RestartResumeResult(
    val sessions: List<RestartResumeCandidate>,
    val failed: List<RestartResumeFailure>,
    val dismissed: Int = 0,
    val resumedCount: Int = 0,
    val continuedCount: Int = 0,
    val refusedCount: Int = 0,
) {
    val summary: String
        get() = listOfNotNull(
            continuedCount.takeIf { it > 0 }?.let { "$it continued" },
            resumedCount.takeIf { it > 0 }?.let { "$it resumed" },
            refusedCount.takeIf { it > 0 }?.let { "$it refused" },
            dismissed.takeIf { it > 0 }?.let { "$it dismissed" },
        ).joinToString(" · ").ifEmpty { "Done" }

    val hasRefusalOnly: Boolean
        get() = resumedCount == 0 && continuedCount == 0 && dismissed == 0 && refusedCount > 0

    companion object {
        fun parse(json: JSONObject): RestartResumeResult = parse(json, Host(null, ""))

        fun parse(json: JSONObject, host: Host): RestartResumeResult {
            val sessions = json.optJSONArray("sessions").objects().mapNotNull { RestartResumeCandidate.parse(it, host) }
            val failed = json.optJSONArray("failed").objects().mapNotNull { RestartResumeFailure.parse(it, host) }
            var resumedCount = 0
            var continuedCount = 0
            var refusedCount = 0
            for (item in json.optJSONArray("resumed").objects()) {
                when (item.text("outcome")) {
                    "resumed" -> resumedCount++
                    "refused" -> refusedCount++
                }
            }
            for (item in json.optJSONArray("continued").objects()) {
                when (item.text("outcome")) {
                    "continued", "pending" -> continuedCount++
                    "refused" -> refusedCount++
                }
            }
            return RestartResumeResult(
                sessions = sessions,
                failed = failed,
                dismissed = json.optInt("dismissed", 0).coerceAtLeast(0),
                resumedCount = resumedCount,
                continuedCount = continuedCount,
                refusedCount = refusedCount,
            )
        }
    }
}

/** One changed file inside a repository of a multi-repo task folder. */
data class TaskFolderFileChange(
    val path: String,
    val oldPath: String?,
    val indexStatus: String,
    val worktreeStatus: String,
    val staged: Boolean,
    val unstaged: Boolean,
    val untracked: Boolean,
    val unmerged: Boolean,
) {
    val name: String get() = path.trimEnd('/').substringAfterLast('/')

    val tag: String
        get() = when {
            unmerged -> "!"
            untracked -> "?"
            indexStatus.contains('D') || worktreeStatus.contains('D') -> "D"
            indexStatus.contains('A') -> "A"
            indexStatus.contains('R') -> "R"
            else -> "M"
        }

    fun toChangedFile(): ChangedFile = ChangedFile(path, tag, staged, added = null, removed = null)

    companion object {
        fun parse(json: JSONObject): TaskFolderFileChange? {
            val path = json.text("path") ?: return null
            return TaskFolderFileChange(
                path = path,
                oldPath = json.text("oldPath"),
                indexStatus = json.text("indexStatus").orEmpty(),
                worktreeStatus = json.text("worktreeStatus").orEmpty(),
                staged = json.optBoolean("staged", false),
                unstaged = json.optBoolean("unstaged", false),
                untracked = json.optBoolean("untracked", false),
                unmerged = json.optBoolean("unmerged", false),
            )
        }
    }
}

/** Git status summary for one repository inside a task folder. */
data class TaskFolderRepoStatus(
    val rootPath: String,
    val relativePath: String,
    val displayName: String,
    val branch: String?,
    val upstream: String?,
    val ahead: Int,
    val behind: Int,
    val changes: List<TaskFolderFileChange>,
    val error: String?,
) {
    companion object {
        fun parse(json: JSONObject): TaskFolderRepoStatus? {
            val rootPath = json.text("rootPath") ?: return null
            val relativePath = json.text("relativePath").orEmpty()
            val displayName = json.text("displayName") ?: relativePath.ifEmpty { rootPath.trimEnd('/').substringAfterLast('/') }
            return TaskFolderRepoStatus(
                rootPath = rootPath,
                relativePath = relativePath,
                displayName = displayName,
                branch = json.text("branch"),
                upstream = json.text("upstream"),
                ahead = json.optInt("ahead", 0).coerceAtLeast(0),
                behind = json.optInt("behind", 0).coerceAtLeast(0),
                changes = json.optJSONArray("changes").objects().mapNotNull(TaskFolderFileChange::parse),
                error = json.text("error"),
            )
        }
    }
}

/** Multi-repository working-tree status for a task folder workspace. */
data class TaskFolderStatus(
    val workspaceRoot: String,
    val totalChangedFiles: Int,
    val repositories: List<TaskFolderRepoStatus>,
) {
    companion object {
        fun parse(json: JSONObject): TaskFolderStatus {
            val repositories = json.optJSONArray("repositories").objects().mapNotNull(TaskFolderRepoStatus::parse)
            val total = if (json.has("totalChangedFiles") && !json.isNull("totalChangedFiles")) {
                json.optInt("totalChangedFiles").coerceAtLeast(0)
            } else {
                repositories.sumOf { it.changes.size }
            }
            return TaskFolderStatus(
                workspaceRoot = json.text("workspaceRoot").orEmpty(),
                totalChangedFiles = total,
                repositories = repositories,
            )
        }
    }
}

/** Host memory and load snapshot matching Orca's `MemorySnapshot` / `toPairedMemoryReply`. */
data class HostMemorySnapshot(
    val appMemoryBytes: Long,
    val totalCpu: Double,
    val totalMemoryBytes: Long,
    val hostTotalBytes: Long,
    val hostUsedBytes: Long,
    val hostAvailableBytes: Long,
    val memoryUsagePercent: Double,
    val cpuCoreCount: Int,
    val loadAverage1m: Double,
    val agentMemoryBytes: Long?,
    val processMemoryMetric: String,
    val topWorktrees: List<Pair<String, Long>>,
    val collectedAt: Long,
) {
    val summaryLine: String
        get() {
            val parts = ArrayList<String>(2)
            if (memoryUsagePercent.isFinite()) {
                parts += "RAM ${memoryUsagePercent.coerceIn(0.0, 100.0).roundToInt()}%"
            }
            if (loadAverage1m.isFinite()) {
                val load = String.format(Locale.ROOT, "%.1f", loadAverage1m.coerceAtLeast(0.0))
                parts += if (cpuCoreCount > 0) "Load $load/$cpuCoreCount" else "Load $load"
            }
            return parts.joinToString(" · ").ifEmpty { "RAM —" }
        }

    companion object {
        private const val KB = 1024.0
        private const val MB = KB * 1024.0
        private const val GB = MB * 1024.0
        private const val TB = GB * 1024.0

        fun formatBytes(bytes: Long): String {
            val safe = bytes.coerceAtLeast(0L)
            return when {
                safe < 1024L -> "$safe B"
                safe < MB -> "${(safe / KB).roundToInt()} KB"
                safe < GB -> "${(safe / MB).roundToInt()} MB"
                safe < TB -> String.format(Locale.ROOT, "%.1f GB", safe / GB)
                else -> String.format(Locale.ROOT, "%.1f TB", safe / TB)
            }
        }

        fun parse(json: JSONObject): HostMemorySnapshot? {
            val host = json.optJSONObject("host") ?: return null
            val hostTotalBytes = host.optionalLong("totalMemory")?.takeIf { it > 0L } ?: return null
            val hostUsedBytes = host.optionalLong("usedMemory")?.coerceAtLeast(0L) ?: 0L
            val hostAvailableBytes = host.optionalLong("availableMemory")?.coerceAtLeast(0L) ?: 0L
            val memoryUsagePercent = host.finiteDouble("memoryUsagePercent")?.coerceIn(0.0, 100.0)
                ?: if (hostUsedBytes > 0L) (hostUsedBytes.toDouble() / hostTotalBytes.toDouble() * 100.0).coerceIn(0.0, 100.0) else 0.0
            val cpuCoreCount = host.optionalLong("cpuCoreCount")?.coerceIn(0L, Int.MAX_VALUE.toLong())?.toInt() ?: 0
            val loadAverage1m = (
                host.optJSONArray("loadAverage")
                    ?.takeIf { it.length() > 0 }
                    ?.let { finiteDoubleValue(it.opt(0)) }
                    ?: host.finiteDouble("loadAverage1m")
                    ?: 0.0
                ).coerceAtLeast(0.0)
            val appMemoryBytes = json.optJSONObject("app")?.optionalLong("memory")?.coerceAtLeast(0L) ?: 0L
            val agentMemoryBytes = json.optJSONObject("agentProcesses")?.optionalLong("memory")?.coerceAtLeast(0L)
            val topWorktrees = json.optJSONArray("worktrees").objects()
                .mapNotNull { wt ->
                    val name = wt.text("worktreeName")?.trim() ?: return@mapNotNull null
                    val memory = wt.optionalLong("memory")?.coerceAtLeast(0L) ?: 0L
                    name to memory
                }
                .sortedByDescending { it.second }
                .take(5)
            return HostMemorySnapshot(
                appMemoryBytes = appMemoryBytes,
                totalCpu = json.finiteDouble("totalCpu")?.coerceAtLeast(0.0) ?: 0.0,
                totalMemoryBytes = json.optionalLong("totalMemory")?.coerceAtLeast(0L) ?: 0L,
                hostTotalBytes = hostTotalBytes,
                hostUsedBytes = hostUsedBytes,
                hostAvailableBytes = hostAvailableBytes,
                memoryUsagePercent = memoryUsagePercent,
                cpuCoreCount = cpuCoreCount,
                loadAverage1m = loadAverage1m,
                agentMemoryBytes = agentMemoryBytes,
                processMemoryMetric = json.text("processMemoryMetric").orEmpty(),
                topWorktrees = topWorktrees,
                collectedAt = json.optionalLong("collectedAt")?.coerceAtLeast(0L) ?: 0L,
            )
        }
    }
}

/** Lifetime host usage counters reported by Orca. */
data class HostStatsSummary(
    val totalAgentsSpawned: Int,
    val totalPRsCreated: Int,
    val totalAgentTimeMs: Long,
    val firstEventAt: Long?,
) {
    val agentTimeLabel: String get() = formatDuration(totalAgentTimeMs)

    companion object {
        fun formatDuration(ms: Long): String {
            val safe = ms.coerceAtLeast(0L)
            if (safe == 0L) return "0m"
            if (safe < 60_000L) return "<1m"
            val totalMinutes = safe / 60_000L
            val hours = totalMinutes / 60L
            val minutes = totalMinutes % 60L
            return when {
                hours == 0L -> "${minutes}m"
                minutes == 0L -> "${hours}h"
                else -> "${hours}h ${minutes}m"
            }
        }

        fun parse(json: JSONObject): HostStatsSummary? {
            val hasAgents = json.has("totalAgentsSpawned") && !json.isNull("totalAgentsSpawned")
            val hasPrs = json.has("totalPRsCreated") && !json.isNull("totalPRsCreated")
            val hasTime = json.has("totalAgentTimeMs") && !json.isNull("totalAgentTimeMs")
            if (!hasAgents && !hasPrs && !hasTime) return null
            return HostStatsSummary(
                totalAgentsSpawned = json.optionalLong("totalAgentsSpawned")?.coerceIn(0L, Int.MAX_VALUE.toLong())?.toInt() ?: 0,
                totalPRsCreated = json.optionalLong("totalPRsCreated")?.coerceIn(0L, Int.MAX_VALUE.toLong())?.toInt() ?: 0,
                totalAgentTimeMs = json.optionalLong("totalAgentTimeMs")?.coerceAtLeast(0L) ?: 0L,
                firstEventAt = json.optionalLong("firstEventAt")?.takeIf { it > 0L },
            )
        }
    }
}

/** Host desktop app update status snapshot. */
data class HostUpdateStatus(
    val appVersion: String,
    val runtimeId: String,
    val automatic: Boolean,
    val installMode: String,
    val supportReason: String,
    val state: String,
    val version: String?,
    val percent: Double?,
    val message: String?,
    val installing: Boolean,
    val delayedUpdate: Boolean,
    val pinnedVersion: String?,
    val externallyManaged: Boolean = false,
    val manualOnly: Boolean = false,
) {
    val isDownloaded: Boolean get() = state == "downloaded"

    val hasUpdate: Boolean get() = state == "available" || state == "downloading" || state == "downloaded"

    val canDownload: Boolean get() = state == "available" && automatic && !externallyManaged && !manualOnly

    val canInstall: Boolean
        get() = isDownloaded && automatic && !manualOnly && !externallyManaged && !installing

    val stateLabel: String
        get() = if (installing) {
            "Installing…"
        } else {
            when (state) {
                "not-available" -> "Up to date"
                "checking" -> "Checking…"
                "available" -> if (version != null) "Update $version" else "Update available"
                "downloading" -> percent?.takeIf { it.isFinite() }
                    ?.let { "Downloading ${it.coerceIn(0.0, 100.0).roundToInt()}%" }
                    ?: "Downloading…"
                "downloaded" -> if (version != null) "Ready: $version" else "Update ready"
                "error" -> "Update error"
                else -> "Idle"
            }
        }

    val supportLabel: String?
        get() = when (supportReason) {
            "manual", "manual-only", "manual-service-update-required" -> "Manual update required"
            "unpackaged", "unpackaged-build", "dev" -> "Unpackaged build"
            "disabled", "disabled-by-env", "updates-disabled", "updates-disabled-by-policy", "disabled-by-host-policy" -> "Updates disabled"
            "unsupported", "unsupported-platform", "updater-unavailable" -> "Updater unavailable"
            "pinned-update-unsupported" -> "Pinned version"
            "managed", "linux-package" -> "Managed externally"
            "available", "supported", "" -> when {
                installMode == "manual" || installMode == "unsupported-headless-serve" -> "Manual update required"
                automatic -> "Automatic"
                else -> null
            }
            else -> supportReason
        }

    companion object {
        private val KNOWN_STATES = setOf(
            "idle",
            "checking",
            "available",
            "not-available",
            "downloading",
            "downloaded",
            "error",
        )

        fun parse(json: JSONObject): HostUpdateStatus? {
            val appVersion = json.text("appVersion")
            val status = json.optJSONObject("status")
            if (appVersion == null && status == null) return null
            val support = json.optJSONObject("support")
            val rawState = status?.text("state")
            val state = if (rawState in KNOWN_STATES) rawState!! else "idle"
            return HostUpdateStatus(
                appVersion = appVersion.orEmpty(),
                runtimeId = json.text("runtimeId").orEmpty(),
                automatic = support?.optBoolean("automatic", json.optBoolean("automatic", false)) ?: json.optBoolean("automatic", false),
                installMode = support?.text("installMode") ?: json.text("installMode").orEmpty(),
                supportReason = support?.text("reason") ?: json.text("supportReason").orEmpty(),
                state = state,
                version = status?.text("version"),
                percent = status?.finiteDouble("percent")?.coerceIn(0.0, 100.0),
                message = status?.text("message"),
                installing = status?.optBoolean("installing", json.optBoolean("installing", false)) ?: json.optBoolean("installing", false),
                delayedUpdate = status?.optBoolean("delayedUpdate", json.optBoolean("delayedUpdate", false)) ?: json.optBoolean("delayedUpdate", false),
                pinnedVersion = json.text("pinnedVersion"),
                externallyManaged = status?.optBoolean("externallyManaged", false) == true,
                manualOnly = support?.optBoolean("manualOnly", false) == true,
            )
        }
    }
}

/** Active sessions that would be interrupted by installing a host update and restarting. */
data class UpdateRestartImpact(
    val chatCount: Int,
    val terminalCount: Int,
    val plainSshCount: Int,
    val chatTitles: List<String>,
) {
    val isEmpty: Boolean get() = chatCount == 0 && terminalCount == 0 && plainSshCount == 0

    val summaryLine: String
        get() = listOfNotNull(
            chatCount.takeIf { it > 0 }?.let { if (it == 1) "1 chat" else "$it chats" },
            terminalCount.takeIf { it > 0 }?.let { if (it == 1) "1 terminal" else "$it terminals" },
            plainSshCount.takeIf { it > 0 }?.let { "$it SSH" },
        ).joinToString(" · ").ifEmpty { "No active sessions" }

    companion object {
        fun parse(json: JSONObject): UpdateRestartImpact {
            val chatsArr = json.optJSONArray("chats")
            val termArr = json.optJSONArray("terminalPtyIds")
            val sshArr = json.optJSONArray("plainSshTerminals")
            return UpdateRestartImpact(
                chatCount = chatsArr?.length() ?: json.optionalLong("chatCount")?.coerceIn(0L, Int.MAX_VALUE.toLong())?.toInt() ?: 0,
                terminalCount = termArr?.length() ?: json.optionalLong("terminalCount")?.coerceIn(0L, Int.MAX_VALUE.toLong())?.toInt() ?: 0,
                plainSshCount = sshArr?.length() ?: json.optionalLong("plainSshCount")?.coerceIn(0L, Int.MAX_VALUE.toLong())?.toInt() ?: 0,
                chatTitles = chatsArr?.objects()?.mapNotNull { it.text("title") }?.take(5) ?: json.optJSONArray("chatTitles").strings().take(5),
            )
        }
    }
}

/** Result of triggering a host desktop update install (`updater.install`). */
data class UpdateInstallResult(
    val accepted: Boolean,
    val fromVersion: String? = null,
    val targetVersion: String? = null,
    val runtimeId: String? = null,
) {
    companion object {
        fun parse(json: JSONObject): UpdateInstallResult? {
            val accepted = json.optionalBoolean("accepted") ?: return null
            return UpdateInstallResult(
                accepted = accepted,
                fromVersion = json.trimmedText("fromVersion"),
                targetVersion = json.trimmedText("targetVersion"),
                runtimeId = json.trimmedText("runtimeId"),
            )
        }
    }
}

/** Result of activating a workspace on the host (`worktree.activate`). */
data class WorktreeActivationResult(
    val repoId: String,
    val worktreeId: String,
    val activated: Boolean,
    val hostWindow: String? = null,
) {
    companion object {
        fun parse(json: JSONObject): WorktreeActivationResult? {
            val repoId = json.trimmedText("repoId") ?: return null
            val worktreeId = json.trimmedText("worktreeId") ?: return null
            val activated = json.optionalBoolean("activated") ?: return null
            return WorktreeActivationResult(
                repoId = repoId,
                worktreeId = worktreeId,
                activated = activated,
                hostWindow = json.trimmedText("hostWindow"),
            )
        }
    }
}

/** Summary of another Orca server paired with the current host. */
data class PairedServerSummary(
    val environmentId: String,
    val serverName: String,
    val serverKey: String?,
    val platform: String?,
    val access: String?,
    val supported: Boolean?,
    val sharedAgentName: String?,
) {
    val accessLabel: String
        get() = when (access) {
            "allowed" -> "Allowed"
            "dismissed" -> "Dismissed"
            else -> "Ask first"
        }

    val supportLabel: String
        get() = when (supported) {
            true -> "Supports asks"
            false -> "No asks"
            null -> "Checking…"
        }

    val platformLabel: String?
        get() = when (val p = platform?.trim()?.takeIf { it.isNotEmpty() }) {
            "darwin" -> "macOS"
            "linux" -> "Linux"
            "win32" -> "Windows"
            else -> p
        }

    companion object {
        fun parse(json: JSONObject): PairedServerSummary? {
            val environmentId = json.text("environmentId") ?: return null
            val serverName = json.text("serverName") ?: return null
            return PairedServerSummary(
                environmentId = environmentId,
                serverName = serverName,
                serverKey = json.text("serverKey"),
                platform = json.text("platform"),
                access = json.text("access"),
                supported = json.opt("supported") as? Boolean,
                sharedAgentName = json.text("sharedAgentName"),
            )
        }
    }
}

/** One provider account or quota row summarized from Orca's `accounts.list`. */
data class AccountOverviewItem(
    val provider: String,
    val label: String,
    val needsSignIn: String? = null,
    val quotaSummary: String? = null,
)

/** One selectable Claude or Codex account slot from `accounts.list`. */
data class ManagedAccountOption(
    val accountId: String?,
    val label: String,
    val runtime: String = "host",
    val wslDistro: String? = null,
    val active: Boolean = false,
    val needsSignIn: String? = null,
) {
    val isSystemDefault: Boolean get() = accountId == null
    val isWsl: Boolean get() = runtime == "wsl"
    val laneLabel: String? get() = if (isWsl) wslDistro?.let { "WSL ($it)" } ?: "All WSL" else null
}

/** Account-selection state for one managed provider (Claude or Codex) from `accounts.list`. */
data class ManagedProviderAccounts(
    val provider: String,
    val activeAccountId: String?,
    val activeHostId: String?,
    val activeWslByDistro: Map<String, String?> = emptyMap(),
    val options: List<ManagedAccountOption>,
)

/** Summary of how running Claude sessions reacted to `accounts.selectClaude`. */
data class ClaudeSwitchMove(
    val restarting: Int,
    val notMoved: Int,
    val canRestart: Int = 0,
) {
    companion object {
        fun parse(json: JSONObject?): ClaudeSwitchMove? {
            val running = json?.optJSONObject("runningSessions") ?: return null
            return ClaudeSwitchMove(
                restarting = running.optInt("restarting", 0).coerceAtLeast(0),
                notMoved = running.optInt("notMoved", 0).coerceAtLeast(0),
                canRestart = running.optInt("canRestart", 0).coerceAtLeast(0),
            )
        }
    }
}

/** Read-only summary of configured accounts and provider quotas from `accounts.list`. */
data class AccountsOverview(
    val accounts: List<AccountOverviewItem>,
    val activeClaude: String?,
    val activeCodex: String?,
    val claudeNeedsSignIn: String?,
    val codexNeedsSignIn: String?,
    val claudeAccounts: ManagedProviderAccounts? = null,
    val codexAccounts: ManagedProviderAccounts? = null,
    val opencodeAccounts: ManagedProviderAccounts? = null,
    val devinAccounts: ManagedProviderAccounts? = null,
) {
    companion object {
        private val RATE_LIMIT_PROVIDERS = listOf(
            Triple("gemini", "gemini", "Gemini"),
            Triple("opencodeGo", "opencode-go", "OpenCode Go"),
            Triple("kimi", "kimi", "Kimi"),
            Triple("minimax", "minimax", "MiniMax"),
            Triple("grok", "grok", "Grok"),
            Triple("antigravity", "antigravity", "Antigravity"),
            Triple("cursor", "cursor", "Cursor"),
            Triple("copilot", "copilot", "GitHub Copilot"),
            Triple("zcode", "zcode", "ZCode"),
            Triple("muse", "muse", "Muse"),
            Triple("deepseek", "deepseek", "DeepSeek"),
            Triple("mistralVibe", "mistral-vibe", "Mistral Vibe"),
        )

        private fun accountLabel(json: JSONObject): String? =
            json.text("displayName") ?: json.text("email") ?: json.text("label") ?: json.text("id")

        private fun windowPercent(window: JSONObject?): Int? =
            window?.finiteDouble("usedPercent")?.roundToInt()?.coerceIn(0, 100)

        private fun formatQuota(limits: JSONObject): String? {
            val status = limits.text("status")
            if (status != null && status != "ok") return null
            val parts = ArrayList<String>(2)
            windowPercent(limits.optJSONObject("session"))?.let { parts += "5h $it%" }
            windowPercent(limits.optJSONObject("weekly"))?.let { parts += "7d $it%" }
            if (parts.isEmpty()) {
                windowPercent(limits.optJSONObject("monthly"))?.let { parts += "30d $it%" }
            }
            if (parts.isEmpty()) {
                windowPercent(limits.optJSONObject("fableWeekly"))?.let { parts += "7d $it%" }
            }
            if (parts.isEmpty()) {
                val buckets = limits.optJSONArray("buckets").objects()
                for (bucket in buckets) {
                    val pct = windowPercent(bucket) ?: continue
                    val name = bucket.text("name")
                    parts += if (name != null) "$name $pct%" else "$pct% used"
                    if (parts.size >= 2) break
                }
            }
            if (parts.isEmpty()) {
                val prepaid = limits.optJSONObject("prepaidBalance")
                if (prepaid != null && prepaid.optBoolean("available")) {
                    val entry = prepaid.optJSONArray("entries").objects().firstOrNull { entry ->
                        entry.text("currencyCode") != null && entry.finiteDouble("total") != null
                    }
                    if (entry != null) {
                        val code = entry.text("currencyCode")!!
                        val total = entry.finiteDouble("total")!!
                        parts += if (code.equals("USD", ignoreCase = true)) {
                            String.format(Locale.ROOT, "$%.2f", total)
                        } else {
                            String.format(Locale.ROOT, "%.2f %s", total, code)
                        }
                    }
                }
            }
            if (parts.isEmpty()) {
                val extra = limits.optJSONObject("extraUsage")
                if (extra != null && extra.optBoolean("enabled") && extra.text("unit") == "currency") {
                    extra.finiteDouble("spentPercent")?.roundToInt()?.coerceIn(0, 100)?.let { pct ->
                        parts += "$pct% used"
                    }
                }
            }
            return parts.joinToString(" · ").ifEmpty { null }
        }

        private fun dataAccountItem(provider: String, section: JSONObject?): AccountOverviewItem? {
            if (section == null) return null
            val list = section.optJSONArray("accounts").objects()
            val activeId = section.text("activeAccountId")
            val active = activeId?.let { id -> list.find { it.text("id") == id } }
            val label = when {
                active != null -> active.text("label") ?: active.text("id")
                activeId == null && list.isNotEmpty() -> "System default"
                else -> null
            } ?: return null
            val needsSignIn = if (active != null && (active.optionalLong("signedOutAt") ?: 0L) > 0L) "expired" else null
            return AccountOverviewItem(provider = provider, label = label, needsSignIn = needsSignIn)
        }

        private fun parseDataManagedAccounts(
            provider: String,
            section: JSONObject?,
        ): ManagedProviderAccounts? = parseManagedAccounts(
            provider = provider,
            section = section,
            rawAccounts = section?.optJSONArray("accounts").objects(),
            runtimeField = "runtime",
            includeHostSystemDefault = false,
            hostSystemLabel = null,
            hostSystemIssue = null,
            includeWslSystemDefaults = false,
            issueForAccount = { acc ->
                if ((acc.optionalLong("signedOutAt") ?: 0L) > 0L) "expired" else null
            },
        )

        private fun parseActiveWslByDistro(byRuntime: JSONObject?): Map<String, String?> {
            val wsl = byRuntime?.optJSONObject("wsl") ?: return emptyMap()
            val out = LinkedHashMap<String, String?>()
            val keys = wsl.keys()
            while (keys.hasNext()) {
                val rawKey = keys.next() ?: continue
                val key = rawKey.trim()
                if (key.isEmpty()) continue
                out[key] = wsl.trimmedText(rawKey)
            }
            return out
        }

        private fun parseManagedAccounts(
            provider: String,
            section: JSONObject?,
            rawAccounts: List<JSONObject>,
            runtimeField: String,
            includeHostSystemDefault: Boolean,
            hostSystemLabel: String?,
            hostSystemIssue: String?,
            includeWslSystemDefaults: Boolean,
            issueForAccount: (JSONObject) -> String?,
        ): ManagedProviderAccounts? {
            if (section == null) return null
            val topLevelActiveId = section.trimmedText("activeAccountId")
            val byRuntime = section.optJSONObject("activeAccountIdsByRuntime")
            val hasByRuntime = byRuntime != null
            val activeHostId = if (hasByRuntime) byRuntime!!.trimmedText("host") else topLevelActiveId
            val activeWslByDistro = parseActiveWslByDistro(byRuntime)

            val options = ArrayList<ManagedAccountOption>()
            var savedCount = 0
            for (acc in rawAccounts) {
                val id = acc.trimmedText("id") ?: continue
                val runtime = acc.trimmedText(runtimeField) ?: "host"
                val wslDistro = acc.trimmedText("wslDistro")
                val label = accountLabel(acc) ?: id
                val isActive = if (hasByRuntime) {
                    if (runtime == "wsl") {
                        activeWslByDistro[wslDistro ?: "__default__"] == id
                    } else {
                        activeHostId == id
                    }
                } else {
                    topLevelActiveId == id
                }
                options += ManagedAccountOption(
                    accountId = id,
                    label = label,
                    runtime = runtime,
                    wslDistro = wslDistro,
                    active = isActive,
                    needsSignIn = issueForAccount(acc),
                )
                savedCount += 1
            }

            if (savedCount > 0 || includeHostSystemDefault) {
                options += ManagedAccountOption(
                    accountId = null,
                    label = hostSystemLabel ?: "System default",
                    runtime = "host",
                    wslDistro = null,
                    active = activeHostId == null,
                    needsSignIn = hostSystemIssue,
                )
            }

            if (includeWslSystemDefaults) {
                for ((distroKey, activeWslId) in activeWslByDistro) {
                    options += ManagedAccountOption(
                        accountId = null,
                        label = "System default",
                        runtime = "wsl",
                        wslDistro = if (distroKey == "__default__") null else distroKey,
                        active = activeWslId == null,
                        needsSignIn = null,
                    )
                }
            }

            if (savedCount == 0 && !includeHostSystemDefault && activeWslByDistro.isEmpty()) {
                return null
            }
            return ManagedProviderAccounts(
                provider = provider,
                activeAccountId = topLevelActiveId,
                activeHostId = activeHostId,
                activeWslByDistro = activeWslByDistro,
                options = options,
            )
        }

        fun parse(json: JSONObject): AccountsOverview {
            val rateLimits = json.optJSONObject("rateLimits")
            val items = ArrayList<AccountOverviewItem>()

            val claude = json.optJSONObject("claude")
            val claudeAccountsList = claude?.optJSONArray("accounts").objects()
            val activeClaudeId = claude?.text("activeAccountId")
            val activeClaudeAcc = activeClaudeId?.let { id -> claudeAccountsList.find { it.text("id") == id } }
            val claudeSystemEmail = claude?.text("systemDefaultEmail")
            val claudeSystemIssue = claude?.text("systemDefaultNeedsSignIn")
            val activeClaude = when {
                activeClaudeAcc != null -> accountLabel(activeClaudeAcc)
                activeClaudeId == null -> claudeSystemEmail
                else -> null
            }
            val activeClaudeIssue = when {
                activeClaudeAcc == null -> claudeSystemIssue
                activeClaudeAcc.optBoolean("needsSignIn") -> "missing"
                activeClaudeAcc.optBoolean("runsOnSystemDefault") -> claudeSystemIssue
                else -> null
            }
            val claudeNeedsSignIn = claudeSystemIssue ?: activeClaudeIssue
            val claudeQuota = rateLimits?.optJSONObject("claude")?.let(::formatQuota)
            // Never emit a Claude WSL System default option: Orca has no targeted Claude WSL reset RPC.
            val claudeManaged = parseManagedAccounts(
                provider = "claude",
                section = claude,
                rawAccounts = claudeAccountsList,
                runtimeField = "managedAuthRuntime",
                includeHostSystemDefault = claudeSystemEmail != null,
                hostSystemLabel = claudeSystemEmail,
                hostSystemIssue = claudeSystemIssue,
                includeWslSystemDefaults = false,
                issueForAccount = { acc ->
                    if (acc.optBoolean("needsSignIn")) {
                        "missing"
                    } else if (acc.optBoolean("runsOnSystemDefault")) {
                        claudeSystemIssue
                    } else {
                        null
                    }
                },
            )
            if (activeClaude != null || claudeQuota != null || activeClaudeIssue != null || claudeManaged != null) {
                val fallbackLabel = if (activeClaudeId == null && claudeQuota == null && activeClaudeIssue == null) {
                    "System default"
                } else {
                    "Claude"
                }
                items += AccountOverviewItem(
                    provider = "claude",
                    label = activeClaude ?: fallbackLabel,
                    needsSignIn = activeClaudeIssue,
                    quotaSummary = claudeQuota,
                )
            }

            val codex = json.optJSONObject("codex")
            val codexAccountsList = codex?.optJSONArray("accounts").objects()
            val activeCodexId = codex?.text("activeAccountId")
            val activeCodexAcc = activeCodexId?.let { id -> codexAccountsList.find { it.text("id") == id } }
            val codexSystemDefault = codex?.optJSONObject("systemDefault")
            val activeCodex = when {
                activeCodexAcc != null -> accountLabel(activeCodexAcc)
                activeCodexId == null -> codexSystemDefault?.text("email")
                else -> null
            }
            val codexSystemIssue = if (codexSystemDefault != null) {
                val missingAuth = codexSystemDefault.has("hasAuth") && !codexSystemDefault.optBoolean("hasAuth", true)
                if (missingAuth || codexSystemDefault.text("authKind") == "none") "missing" else null
            } else {
                null
            }
            val codexNeedsSignIn = if (activeCodexAcc == null && activeCodexId == null && codexSystemDefault != null) {
                codexSystemIssue
            } else {
                null
            }
            val codexQuota = rateLimits?.optJSONObject("codex")?.let(::formatQuota)
            val codexManaged = parseManagedAccounts(
                provider = "codex",
                section = codex,
                rawAccounts = codexAccountsList,
                runtimeField = "managedHomeRuntime",
                includeHostSystemDefault = codexSystemDefault != null,
                hostSystemLabel = codexSystemDefault?.text("email"),
                hostSystemIssue = codexSystemIssue,
                includeWslSystemDefaults = true,
                issueForAccount = { null },
            )
            if (activeCodex != null || codexQuota != null || codexNeedsSignIn != null || codexManaged != null) {
                val fallbackLabel = if (activeCodexId == null && codexQuota == null && codexNeedsSignIn == null) {
                    "System default"
                } else {
                    "Codex"
                }
                items += AccountOverviewItem(
                    provider = "codex",
                    label = activeCodex ?: fallbackLabel,
                    needsSignIn = codexNeedsSignIn,
                    quotaSummary = codexQuota,
                )
            }

            val opencode = json.optJSONObject("opencode")
            val opencodeManaged = parseDataManagedAccounts("opencode", opencode)
            dataAccountItem("opencode", opencode)?.let(items::add)

            val devin = json.optJSONObject("devin")
            val devinManaged = parseDataManagedAccounts("devin", devin)
            dataAccountItem("devin", devin)?.let(items::add)

            if (rateLimits != null) {
                for ((jsonKey, providerId, displayName) in RATE_LIMIT_PROVIDERS) {
                    val limits = rateLimits.optJSONObject(jsonKey) ?: continue
                    val quota = formatQuota(limits) ?: continue
                    val label = limits.optJSONObject("usageMetadata")?.optJSONObject("account")?.text("email")
                        ?: displayName
                    items += AccountOverviewItem(
                        provider = providerId,
                        label = label,
                        quotaSummary = quota,
                    )
                }
            }

            return AccountsOverview(
                accounts = items,
                activeClaude = activeClaude,
                activeCodex = activeCodex,
                claudeNeedsSignIn = claudeNeedsSignIn,
                codexNeedsSignIn = codexNeedsSignIn,
                claudeAccounts = claudeManaged,
                codexAccounts = codexManaged,
                opencodeAccounts = opencodeManaged,
                devinAccounts = devinManaged,
            )
        }
    }
}

/** Read-only summary of a branch's PR/MR from Orca's `hostedReview.forBranch`. */
data class HostedReviewSummary(
    val provider: String,
    val number: Int,
    val title: String,
    val state: String,
    val url: String?,
    val status: String,
    val passedChecks: Int,
    val failedChecks: Int,
    val pendingChecks: Int,
    val totalChecks: Int,
    val mergeable: String,
    val reviewDecision: String?,
    val baseRefName: String?,
    val readOutcome: String?,
) {
    val providerLabel: String
        get() = when (provider) {
            "github", "bitbucket", "azure-devops", "gitea" -> "PR"
            "gitlab" -> "MR"
            else -> "Review"
        }

    val isOpenOrDraft: Boolean get() = state == "open" || state == "draft"

    fun toPullRequest(): PullRequest = PullRequest(
        number = number,
        title = title.ifBlank { null },
        state = state,
        checksStatus = status.takeIf { it.isNotBlank() && it != "none" },
        checksPassed = passedChecks,
        checksFailed = failedChecks,
        checksPending = pendingChecks,
        checksTotal = totalChecks,
        reviewDecision = reviewDecision,
        conflicting = mergeable == "CONFLICTING",
        baseRef = baseRefName,
    )

    companion object {
        fun parse(json: JSONObject): HostedReviewSummary? {
            val wrapped = json.has("readOutcome") || json.has("review")
            val readOutcome = if (wrapped) json.text("readOutcome") else null
            val info = if (wrapped) json.optJSONObject("review") ?: return null else json
            val number = info.optInt("number")
            if (number <= 0) return null
            val summary = info.optJSONObject("checksSummary")
            val status = info.text("status") ?: summary?.text("state")?.takeIf { it != "none" } ?: "neutral"
            return HostedReviewSummary(
                provider = info.text("provider") ?: "unsupported",
                number = number,
                title = info.text("title").orEmpty(),
                state = info.text("state") ?: "unknown",
                url = info.text("url")?.let { normalizeSafeUrl(it, WEB_URL_SCHEMES) },
                status = status,
                passedChecks = summary?.optInt("passed")?.coerceAtLeast(0) ?: 0,
                failedChecks = summary?.optInt("failed")?.coerceAtLeast(0) ?: 0,
                pendingChecks = summary?.optInt("pending")?.coerceAtLeast(0) ?: 0,
                totalChecks = summary?.optInt("total")?.coerceAtLeast(0) ?: 0,
                mergeable = info.text("mergeable") ?: "UNKNOWN",
                reviewDecision = info.text("reviewDecision"),
                baseRefName = info.text("baseRefName"),
                readOutcome = readOutcome,
            )
        }
    }
}

/** An async question surfaced from a chat item awaiting a reply. */
data class AsyncQuestion(val itemId: String, val text: String)

/** Scheduled auto-continue metadata when a turn hits a usage limit. */
data class UsageLimitContinue(
    val turnItemId: String,
    val resetsAt: Long,
    val continueAt: Long?,
    val state: String,
    val limitedAccount: String?,
) {
    val effectiveResetAt: Long get() = continueAt ?: resetsAt
    val isScheduled: Boolean get() = state == "scheduled"
    val isCancelled: Boolean get() = state == "cancelled"

    companion object {
        fun parse(json: JSONObject?): UsageLimitContinue? {
            if (json == null) return null
            val turnItemId = json.text("turnItemId") ?: return null
            val resetsAt = json.optionalLong("resetsAt")?.takeIf { it > 0L } ?: return null
            val state = json.text("state") ?: "off"
            val continueAt = json.optionalLong("continueAt")?.takeIf { it > 0L }
            return UsageLimitContinue(
                turnItemId = turnItemId,
                resetsAt = resetsAt,
                continueAt = continueAt,
                state = state,
                limitedAccount = json.text("limitedAccount"),
            )
        }
    }
}

/** One available coding-agent CLI update reported by the host desktop. */
data class CliUpdateItem(
    val agent: String,
    val installedVersion: String?,
    val latestVersion: String?,
    val runnable: Boolean,
    val message: String?,
) {
    val summaryLabel: String
        get() {
            val from = installedVersion?.trim()?.takeIf { it.isNotEmpty() }
            val to = latestVersion?.trim()?.takeIf { it.isNotEmpty() }
            return when {
                from != null && to != null -> "$from → $to"
                to != null -> "Update to $to"
                else -> "Update available"
            }
        }
}

/** Summary of available and current coding-agent CLI versions on the host. */
data class CliUpdateResult(
    val updates: List<CliUpdateItem>,
    val currentCount: Int,
) {
    companion object {
        fun parse(json: JSONObject): CliUpdateResult {
            val updates = json.optJSONArray("updates").objects().mapNotNull { item ->
                val agent = item.text("agent") ?: return@mapNotNull null
                CliUpdateItem(
                    agent = agent,
                    installedVersion = item.text("installedVersion"),
                    latestVersion = item.text("latestVersion"),
                    runnable = item.optBoolean("runnable", false),
                    message = item.text("message"),
                )
            }
            val currentCount = json.optJSONArray("current")?.length() ?: 0
            return CliUpdateResult(updates = updates, currentCount = currentCount)
        }
    }
}

/** Result of running one coding-agent CLI update on the host (`agentCliUpdate.run`). */
data class CliUpdateRunResult(
    val ok: Boolean,
    val output: String? = null,
    val command: String? = null,
) {
    companion object {
        fun parse(json: JSONObject): CliUpdateRunResult? {
            val ok = json.optionalBoolean("ok") ?: return null
            return CliUpdateRunResult(
                ok = ok,
                output = json.trimmedText("output"),
                command = json.trimmedText("command"),
            )
        }
    }
}

/** One GitLab to-do item surfaced by the host desktop. */
data class GitLabTodo(
    val id: Long,
    val actionName: String,
    val targetType: String,
    val targetIid: Int?,
    val targetTitle: String,
    val projectPath: String,
    val authorUsername: String,
    val updatedAt: String,
    val state: String,
    val targetUrl: String = "",
) {
    val targetHost: String?
        get() = targetUrl.trim().takeIf { it.isNotEmpty() }?.let { raw ->
            try {
                val uri = URI(raw)
                val host = uri.host?.takeIf { it.isNotBlank() } ?: return@let null
                val scheme = uri.scheme?.lowercase(Locale.ROOT)
                val port = uri.port
                val isDefaultPort = (scheme == "http" && port == 80) || (scheme == "https" && port == 443)
                if (port > 0 && !isDefaultPort) "$host:$port" else host
            } catch (_: Exception) {
                null
            }
        }

    val actionLabel: String
        get() = when (actionName) {
            "review_requested" -> "Review requested"
            "assigned" -> "Assigned"
            "mentioned" -> "Mentioned"
            "directly_addressed" -> "Addressed you"
            "build_failed" -> "Pipeline failed"
            "marked" -> "Marked"
            "approval_required" -> "Approval needed"
            else -> actionName.replace('_', ' ').replaceFirstChar { it.uppercase() }
        }

    val targetLabel: String
        get() {
            val iid = targetIid ?: return targetType
            return when {
                targetType.equals("MergeRequest", ignoreCase = true) -> "MR !$iid"
                targetType.equals("Issue", ignoreCase = true) -> "Issue #$iid"
                targetType.isNotBlank() -> "$targetType #$iid"
                else -> "#$iid"
            }
        }

    companion object {
        fun parse(json: JSONObject): GitLabTodo? {
            val id = json.optionalLong("id")?.takeIf { it > 0L } ?: return null
            val targetTitle = json.text("targetTitle") ?: return null
            val targetIid = json.optionalLong("targetIid")
                ?.takeIf { it in 1L..Int.MAX_VALUE.toLong() }
                ?.toInt()
            return GitLabTodo(
                id = id,
                actionName = json.text("actionName").orEmpty(),
                targetType = json.text("targetType").orEmpty(),
                targetIid = targetIid,
                targetTitle = targetTitle,
                projectPath = json.text("projectPath").orEmpty(),
                authorUsername = json.text("authorUsername").orEmpty(),
                updatedAt = json.text("updatedAt").orEmpty(),
                state = json.text("state").orEmpty(),
                targetUrl = json.trimmedText("targetUrl").orEmpty(),
            )
        }
    }
}

/** Per-worktree desktop notification mute map from the host UI state envelope. */
object WorkspaceMuteState {
    fun parse(uiEnvelope: JSONObject): Map<String, Boolean>? {
        val ui = uiEnvelope.optJSONObject("ui") ?: uiEnvelope
        if (!ui.has("notificationsMutedByWorktree") || ui.isNull("notificationsMutedByWorktree")) {
            return null
        }
        val raw = ui.optJSONObject("notificationsMutedByWorktree") ?: return null
        val out = LinkedHashMap<String, Boolean>()
        val keys = raw.keys()
        while (keys.hasNext()) {
            val key = keys.next()
            if (raw.opt(key) == true) {
                out[key] = true
            }
        }
        return out
    }
}

/** GitLab project identifier including host, nested path, and optional relative URL root. */
data class GitLabProjectRef(
    val host: String,
    val path: String,
    val subfolder: String? = null,
) {
    fun toJson(): JSONObject = JSONObject()
        .put("host", host)
        .put("path", path)
        .apply { if (subfolder != null) put("subfolder", subfolder) }

    companion object {
        fun parse(json: JSONObject?): GitLabProjectRef? {
            if (json == null) return null
            val host = json.text("host")?.trim() ?: return null
            val path = json.text("path")?.trim() ?: return null
            return GitLabProjectRef(
                host = host,
                path = path,
                subfolder = json.text("subfolder")?.trim(),
            )
        }
    }
}

/** One GitLab merge request or issue row from Orca's GitLab work-item list or details payload. */
data class GitLabWorkItem(
    val id: String,
    val type: String,
    val number: Int,
    val title: String,
    val state: String,
    val labels: List<String>,
    val author: String?,
    val branchName: String?,
    val baseRefName: String?,
    val repoId: String,
    val projectRef: GitLabProjectRef?,
    val checksSummary: String?,
    val mergeable: String?,
    val reviewDecision: String?,
    val reviewerCount: Int?,
) {
    val isMr: Boolean get() = type == "mr"

    val badgeLabel: String get() = if (isMr) "MR !$number" else "Issue #$number"

    val stateLabel: String
        get() = when (state) {
            "opened" -> "Open"
            "merged" -> "Merged"
            "closed" -> "Closed"
            "draft" -> "Draft"
            "locked" -> "Locked"
            else -> state.replaceFirstChar { it.uppercase() }
        }

    companion object {
        fun parse(json: JSONObject, fallbackRepoId: String = ""): GitLabWorkItem? {
            val number = json.optionalLong("number")
                ?.takeIf { it in 1L..Int.MAX_VALUE.toLong() }
                ?.toInt()
                ?: return null
            val type = json.text("type")?.takeIf { it == "mr" || it == "issue" } ?: return null
            val title = json.text("title") ?: return null
            val id = json.text("id") ?: "$type-$number"
            // Orca's ProviderCheckSummary carries `state` ('success'|'failure'|'pending'|'neutral'|'none');
            // fall back to `overall`/`status` for legacy or flattened shapes.
            val checksSummary = when (val raw = json.opt("checksSummary")) {
                is String -> raw.trim().takeIf { it.isNotEmpty() && it != "none" }
                is JSONObject -> (raw.text("state") ?: raw.text("overall") ?: raw.text("status"))
                    ?.trim()
                    ?.takeIf { it.isNotEmpty() && it != "none" }
                else -> null
            }
            val reviewerCount = json.optionalLong("reviewerCount")
                ?.takeIf { it in 0L..Int.MAX_VALUE.toLong() }
                ?.toInt()
            return GitLabWorkItem(
                id = id,
                type = type,
                number = number,
                title = title,
                state = json.text("state") ?: "opened",
                labels = json.optJSONArray("labels").strings(),
                author = json.text("author"),
                branchName = json.text("branchName"),
                baseRefName = json.text("baseRefName"),
                repoId = json.text("repoId") ?: fallbackRepoId,
                projectRef = GitLabProjectRef.parse(json.optJSONObject("projectRef")),
                checksSummary = checksSummary,
                mergeable = json.text("mergeable"),
                reviewDecision = json.text("reviewDecision"),
                reviewerCount = reviewerCount,
            )
        }
    }
}

/** Paged list of GitLab work items matching Orca's `GitLabPagedResult<GitLabWorkItem>`. */
data class GitLabPagedWorkItems(
    val items: List<GitLabWorkItem>,
    val page: Int,
    val perPage: Int,
    val totalCount: Int,
    val totalPages: Int,
    val errorMessage: String?,
) {
    companion object {
        fun parse(json: JSONObject, fallbackRepoId: String = ""): GitLabPagedWorkItems {
            val items = json.optJSONArray("items").objects()
                .mapNotNull { GitLabWorkItem.parse(it, fallbackRepoId) }
            val page = json.optionalLong("page")
                ?.coerceIn(1L, Int.MAX_VALUE.toLong())
                ?.toInt()
                ?: 1
            val perPage = json.optionalLong("perPage")
                ?.coerceIn(0L, Int.MAX_VALUE.toLong())
                ?.toInt()
                ?: 0
            val totalCount = json.optionalLong("totalCount")
                ?.coerceIn(0L, Int.MAX_VALUE.toLong())
                ?.toInt()
                ?: items.size
            val totalPages = json.optionalLong("totalPages")
                ?.coerceIn(0L, Int.MAX_VALUE.toLong())
                ?.toInt()
                ?: 0
            val errorMessage = when (val err = json.opt("error")) {
                is JSONObject -> err.text("message") ?: err.text("code")
                is String -> err.trim().ifEmpty { null }
                else -> null
            }
            return GitLabPagedWorkItems(
                items = items,
                page = page,
                perPage = perPage,
                totalCount = totalCount,
                totalPages = totalPages,
                errorMessage = errorMessage,
            )
        }
    }
}

/** One flattened discussion note on a GitLab merge request or issue. */
data class GitLabComment(
    val id: Long,
    val author: String,
    val body: String,
    val createdAt: String,
    val isBot: Boolean,
    val path: String?,
    val isResolved: Boolean?,
    val threadId: String? = null,
) {
    companion object {
        private const val MAX_BODY_CHARS = 4_000

        fun parse(json: JSONObject): GitLabComment? {
            val id = json.optionalLong("id")?.takeIf { it > 0L } ?: return null
            val body = (json.opt("body") as? String).orEmpty().take(MAX_BODY_CHARS)
            return GitLabComment(
                id = id,
                author = json.text("author") ?: "Unknown",
                body = body,
                createdAt = json.text("createdAt").orEmpty(),
                isBot = json.optBoolean("isBot", false),
                path = json.text("path"),
                isResolved = json.opt("isResolved") as? Boolean,
                threadId = json.text("threadId"),
            )
        }
    }
}

/** Head pipeline summary for a GitLab merge request. */
data class GitLabPipeline(
    val id: Long,
    val status: String,
    val checkStatus: String?,
    val ref: String?,
) {
    companion object {
        fun parse(json: JSONObject?): GitLabPipeline? {
            if (json == null) return null
            val id = json.optionalLong("id")?.takeIf { it > 0L } ?: return null
            val status = json.text("status") ?: return null
            return GitLabPipeline(
                id = id,
                status = status,
                checkStatus = json.text("checkStatus"),
                ref = json.text("ref"),
            )
        }
    }
}

/** One CI job inside a GitLab pipeline. */
data class GitLabPipelineJob(
    val id: Long,
    val name: String,
    val stage: String,
    val status: String,
    val allowFailure: Boolean,
    val duration: Double?,
    val projectRef: GitLabProjectRef?,
) {
    val canRetry: Boolean get() = status == "failed" || status == "canceled"

    val sortOrder: Int
        get() = when (status) {
            "failed" -> 0
            "running" -> 1
            "pending", "preparing", "created" -> 2
            "canceled" -> 3
            "manual" -> 4
            "skipped" -> 5
            "success" -> 6
            else -> 7
        }

    val durationLabel: String?
        get() {
            val raw = duration?.takeIf { it.isFinite() && it > 0.0 } ?: return null
            val totalSeconds = raw.toLong()
            if (totalSeconds <= 0L) return "<1s"
            if (totalSeconds < 60L) return "${totalSeconds}s"
            val minutes = totalSeconds / 60L
            val seconds = totalSeconds % 60L
            return if (seconds == 0L) "${minutes}m" else "${minutes}m ${seconds}s"
        }

    companion object {
        fun parse(json: JSONObject): GitLabPipelineJob? {
            val id = json.optionalLong("id")?.takeIf { it > 0L } ?: return null
            val name = json.text("name") ?: return null
            return GitLabPipelineJob(
                id = id,
                name = name,
                stage = json.text("stage").orEmpty(),
                status = json.text("status") ?: "unknown",
                allowFailure = json.optBoolean("allowFailure", false),
                duration = json.finiteDouble("duration"),
                projectRef = GitLabProjectRef.parse(json.optJSONObject("projectRef")),
            )
        }
    }
}

/** A GitLab user (assignable user, reviewer, or approver), matching Orca's `GitLabAssignableUser`. */
data class GitLabUser(
    val id: Int?,
    val username: String,
    val name: String? = null,
    val state: String? = null,
) {
    val displayName: String
        get() = name?.takeIf { it.isNotBlank() } ?: username

    val isActive: Boolean
        get() = state == null || state == "active"

    companion object {
        fun fromJson(o: JSONObject): GitLabUser? {
            val username = o.trimmedText("username") ?: return null
            val rawId = if (!o.has("id") || o.isNull("id")) null else o.opt("id")
            val id = when (rawId) {
                is Int -> rawId.takeIf { it >= 0 }
                is Short -> rawId.toInt().takeIf { it >= 0 }
                is Byte -> rawId.toInt().takeIf { it >= 0 }
                is Long -> rawId.takeIf { it in 0L..Int.MAX_VALUE.toLong() }?.toInt()
                else -> null
            }
            return GitLabUser(
                id = id,
                username = username,
                name = o.trimmedText("name"),
                state = o.trimmedText("state"),
            )
        }
    }
}

/** Result of updating reviewers on a GitLab merge request, matching Orca's `GitLabMRReviewersUpdateResult`. */
data class GitLabReviewersUpdateResult(
    val ok: Boolean,
    val reviewers: List<GitLabUser> = emptyList(),
    val error: String? = null,
) {
    companion object {
        fun parse(json: JSONObject): GitLabReviewersUpdateResult = GitLabReviewersUpdateResult(
            ok = json.optBoolean("ok", false),
            reviewers = json.optJSONArray("reviewers").objects().mapNotNull(GitLabUser::fromJson),
            error = json.text("error") ?: json.optJSONObject("error")?.let { it.text("message") ?: it.text("code") },
        )
    }
}

/** Details for a GitLab merge request or issue, deliberately dropping `files`/diffs for watch memory limits. */
data class GitLabWorkItemDetails(
    val item: GitLabWorkItem,
    val body: String,
    val comments: List<GitLabComment>,
    val pipeline: GitLabPipeline?,
    val pipelineJobs: List<GitLabPipelineJob>,
    val assignees: List<String>,
    val reviewerNames: List<String> = emptyList(),
    val approvalsLeft: Int?,
    val reviewers: List<GitLabUser> = emptyList(),
    val legacyReviewerNames: List<String> = emptyList(),
    val hasUnparsedReviewer: Boolean = false,
) {
    companion object {
        private const val MAX_BODY_CHARS = 6_000
        private const val MAX_COMMENTS = 20

        fun parse(json: JSONObject, fallbackRepoId: String = ""): GitLabWorkItemDetails? {
            val itemJson = json.optJSONObject("item") ?: return null
            val item = GitLabWorkItem.parse(itemJson, fallbackRepoId) ?: return null
            val body = (json.opt("body") as? String).orEmpty().take(MAX_BODY_CHARS)
            val comments = json.optJSONArray("comments").objects()
                .mapNotNull(GitLabComment::parse)
                .takeLast(MAX_COMMENTS)
            val pipelineJobs = json.optJSONArray("pipelineJobs").objects()
                .mapNotNull(GitLabPipelineJob::parse)
                .sortedWith(
                    compareBy(
                        { it.sortOrder },
                        { it.stage.lowercase(Locale.ROOT) },
                        { it.name.lowercase(Locale.ROOT) },
                    ),
                )
            val reviewers = ArrayList<GitLabUser>()
            val reviewerNames = ArrayList<String>()
            val legacyReviewerNames = ArrayList<String>()
            var hasUnparsedReviewer = false
            json.optJSONArray("reviewers")?.let { arr ->
                for (i in 0 until arr.length()) {
                    when (val entry = arr.opt(i)) {
                        null, JSONObject.NULL -> Unit
                        is JSONObject -> {
                            val user = GitLabUser.fromJson(entry)
                            if (user != null) {
                                reviewers += user
                                reviewerNames += user.displayName
                            } else {
                                hasUnparsedReviewer = true
                                (entry.trimmedText("name") ?: entry.trimmedText("username"))
                                    ?.let(reviewerNames::add)
                            }
                        }
                        is String -> {
                            hasUnparsedReviewer = true
                            entry.trim().ifEmpty { null }?.let { trimmed ->
                                reviewerNames += trimmed
                                legacyReviewerNames += trimmed
                            }
                        }
                        else -> hasUnparsedReviewer = true
                    }
                }
            }
            val approvalsLeft = json.optJSONObject("approvalState")
                ?.optionalLong("approvalsLeft")
                ?.takeIf { it in 0L..Int.MAX_VALUE.toLong() }
                ?.toInt()
            return GitLabWorkItemDetails(
                item = item,
                body = body,
                comments = comments,
                pipeline = GitLabPipeline.parse(json.optJSONObject("pipeline")),
                pipelineJobs = pipelineJobs,
                assignees = json.optJSONArray("assignees").strings(),
                reviewerNames = reviewerNames,
                approvalsLeft = approvalsLeft,
                reviewers = reviewers,
                legacyReviewerNames = legacyReviewerNames,
                hasUnparsedReviewer = hasUnparsedReviewer,
            )
        }
    }
}

/** Tail-bounded CI job trace response matching Orca's `GitLabJobTraceResult`. */
data class GitLabJobTraceResult(
    val ok: Boolean,
    val trace: String?,
    val error: String?,
) {
    companion object {
        private const val MAX_TRACE_CHARS = 16_000
        private const val MAX_RAW_TRACE_CHARS = MAX_TRACE_CHARS * 4

        private fun tailSurrogateSafe(text: String, maxChars: Int): String {
            if (maxChars <= 0) return ""
            if (text.length <= maxChars) return text
            val start = text.length - maxChars
            return text.substring(if (Character.isLowSurrogate(text[start])) start + 1 else start)
        }

        fun parse(json: JSONObject): GitLabJobTraceResult {
            val rawTrace = json.opt("trace") as? String
            val trace = rawTrace?.let { raw ->
                val bounded = tailSurrogateSafe(raw, MAX_RAW_TRACE_CHARS)
                val clean = bounded
                    .replace("\r\n", "\n")
                    .split('\n')
                    .joinToString("\n") { TerminalOutput.stripAnsi(it) }
                    .trimEnd()
                tailSurrogateSafe(clean, MAX_TRACE_CHARS)
            }
            return GitLabJobTraceResult(
                ok = json.optBoolean("ok", false),
                trace = trace,
                error = json.text("error"),
            )
        }
    }
}

/** Result of a GitLab MR action such as approve, merge, or resolving a discussion thread. */
data class GitLabActionResult(
    val ok: Boolean,
    val autoMerge: Boolean = false,
    val error: String? = null,
) {
    companion object {
        fun parse(json: JSONObject): GitLabActionResult = GitLabActionResult(
            ok = json.optBoolean("ok", false),
            autoMerge = json.optBoolean("autoMerge", false),
            error = json.text("error"),
        )
    }
}

/** Result of retrying a GitLab pipeline job, matching Orca's `GitLabRetryJobResult`. */
data class GitLabRetryJobResult(
    val ok: Boolean,
    val job: GitLabPipelineJob?,
    val error: String?,
) {
    companion object {
        fun parse(json: JSONObject): GitLabRetryJobResult = GitLabRetryJobResult(
            ok = json.optBoolean("ok", false),
            job = json.optJSONObject("job")?.let(GitLabPipelineJob::parse),
            error = json.text("error"),
        )
    }
}

/** Result of posting a comment on a GitLab merge request or issue. */
data class GitLabCommentResult(
    val ok: Boolean,
    val comment: GitLabComment? = null,
    val error: String? = null,
) {
    companion object {
        fun parse(json: JSONObject): GitLabCommentResult = GitLabCommentResult(
            ok = json.optBoolean("ok", false),
            comment = json.optJSONObject("comment")?.let(GitLabComment::parse),
            error = json.text("error") ?: json.optJSONObject("error")?.let { it.text("message") ?: it.text("code") },
        )
    }
}

/** Normalized parent workspace reference from `worktree.lineageList`. */
data class WorktreeParentRef(
    val parentKey: String,
    val botHandover: Boolean = false,
    val crossStore: Boolean = false,
)

/** Parses `worktree.lineageList`, salvaging valid entries across all three lineage maps. */
object WorktreeLineageMap {
    private fun normalizeWorkspaceKey(raw: String?): String? {
        val trimmed = raw?.trim()?.ifEmpty { null } ?: return null
        return when {
            trimmed.startsWith("worktree:") ->
                trimmed.removePrefix("worktree:").trim().ifEmpty { null }?.let { "worktree:$it" }
            trimmed.startsWith("folder:") ->
                trimmed.removePrefix("folder:").trim().ifEmpty { null }?.let { "folder:$it" }
            else -> null
        }
    }

    private fun normalizeWorktreeKey(raw: String?): String? {
        val trimmed = raw?.trim()?.ifEmpty { null } ?: return null
        return when {
            trimmed.startsWith("folder:") -> null
            trimmed.startsWith("worktree:") ->
                trimmed.removePrefix("worktree:").trim().ifEmpty { null }?.let { "worktree:$it" }
            else -> "worktree:$trimmed"
        }
    }

    fun parseOrNull(json: JSONObject): Map<String, WorktreeParentRef>? {
        val workspaceLineage = json.optJSONObject("workspaceLineage")
        val lineage = json.optJSONObject("lineage")
        val crossStoreLineage = json.optJSONObject("crossStoreLineage")
        if (workspaceLineage == null && lineage == null && crossStoreLineage == null) {
            return null
        }

        val out = LinkedHashMap<String, WorktreeParentRef>()

        if (workspaceLineage != null) {
            val keys = workspaceLineage.keys()
            while (keys.hasNext()) {
                val rawKey = keys.next() ?: continue
                val childKey = normalizeWorkspaceKey(rawKey) ?: continue
                val entry = workspaceLineage.optJSONObject(rawKey) ?: continue
                val parentKey = normalizeWorkspaceKey(entry.trimmedText("parentWorkspaceKey")) ?: continue
                val botHandover = entry.optJSONObject("capture")?.trimmedText("source") == "bot-hand-over"
                out[childKey] = WorktreeParentRef(
                    parentKey = parentKey,
                    botHandover = botHandover,
                    crossStore = false,
                )
            }
        }

        if (lineage != null) {
            val keys = lineage.keys()
            while (keys.hasNext()) {
                val rawKey = keys.next() ?: continue
                val childKey = normalizeWorktreeKey(rawKey) ?: continue
                if (out.containsKey(childKey)) continue
                val entry = lineage.optJSONObject(rawKey) ?: continue
                val parentKey = normalizeWorktreeKey(entry.trimmedText("parentWorktreeId")) ?: continue
                val botHandover = entry.optJSONObject("capture")?.trimmedText("source") == "bot-hand-over"
                out[childKey] = WorktreeParentRef(
                    parentKey = parentKey,
                    botHandover = botHandover,
                    crossStore = false,
                )
            }
        }

        if (crossStoreLineage != null) {
            val keys = crossStoreLineage.keys()
            while (keys.hasNext()) {
                val rawKey = keys.next() ?: continue
                val childKey = normalizeWorkspaceKey(rawKey) ?: continue
                if (out.containsKey(childKey)) continue
                val entry = crossStoreLineage.optJSONObject(rawKey) ?: continue
                val parent = entry.optJSONObject("parent") ?: continue
                val parentKey = normalizeWorkspaceKey(parent.trimmedText("workspaceKey")) ?: continue
                val captureHandover = entry.optJSONObject("capture")?.trimmedText("source") == "bot-hand-over"
                out[childKey] = WorktreeParentRef(
                    parentKey = parentKey,
                    botHandover = parent.optBoolean("botOwned") || captureHandover,
                    crossStore = true,
                )
            }
        }

        return out
    }

    fun parse(json: JSONObject): Map<String, WorktreeParentRef> = parseOrNull(json) ?: emptyMap()
}

/** Parses per-bot unseen Up next badge counts from `bots.upNext.unseen`. */
object UpNextUnseen {
    fun parseOrNull(json: JSONObject): Map<String, Int>? {
        val unseen = json.optJSONObject("unseen") ?: return null
        val out = LinkedHashMap<String, Int>()
        val keys = unseen.keys()
        while (keys.hasNext()) {
            val rawKey = keys.next() ?: continue
            val key = rawKey.trim()
            if (key.isEmpty()) continue
            val count = when (val raw = unseen.opt(rawKey)) {
                is Int -> raw
                is Short -> raw.toInt()
                is Byte -> raw.toInt()
                is Long -> if (raw in 1L..Int.MAX_VALUE.toLong()) raw.toInt() else continue
                is Number -> {
                    val d = raw.toDouble()
                    if (!d.isFinite() || d < 1.0 || d > Int.MAX_VALUE.toDouble() || d % 1.0 != 0.0) continue
                    d.toInt()
                }
                else -> continue
            }
            if (count > 0) out[key] = count
        }
        return out
    }

    fun parse(json: JSONObject): Map<String, Int> = parseOrNull(json) ?: emptyMap()
}

/** Parses `bots.items.owner.mark` responses to confirm an item was cleared through an event. */
object ItemMarkParser {
    fun isCleared(result: JSONObject, uid: String, minEvent: Int): Boolean {
        if (uid.isBlank() || minEvent <= 0) return false
        val cleared = result.optJSONObject("marks")?.optJSONObject(uid)
            ?.optionalLong("cleared")?.coerceIn(0L, Int.MAX_VALUE.toLong())?.toInt() ?: 0
        return cleared >= minEvent
    }
}

private fun normalizeSshStatus(raw: String?): String? =
    raw?.trim()?.lowercase(Locale.ROOT)?.ifEmpty { null }

private fun isSshConnectingStatus(status: String?): Boolean = when (normalizeSshStatus(status)) {
    "connecting", "deploying-relay", "reconnecting" -> true
    else -> false
}

private fun isSshFailedStatus(status: String?): Boolean = when (normalizeSshStatus(status)) {
    "error", "failed", "auth-failed", "reconnection-failed" -> true
    else -> false
}

private fun isSshAuthFailedStatus(status: String?): Boolean =
    normalizeSshStatus(status) == "auth-failed"

private fun sshStatusLabel(connected: Boolean, rawStatus: String?): String {
    val status = normalizeSshStatus(rawStatus)
    return when {
        connected || status == "connected" -> "Connected"
        status == "connecting" -> "Connecting…"
        status == "deploying-relay" -> "Deploying relay"
        status == "reconnecting" -> "Reconnecting"
        status == "auth-failed" -> "Auth failed"
        status == "reconnection-failed" -> "Reconnect failed"
        status == "error" -> "Error"
        status == "failed" -> "Failed"
        else -> "Disconnected"
    }
}

/** Current SSH lifecycle state returned by `ssh.getState` or `ssh.connect`. */
data class SshConnectionState(
    val status: String,
    val error: String? = null,
) {
    val isConnected: Boolean
        get() = normalizeSshStatus(status) == "connected"

    val isConnecting: Boolean
        get() = !isConnected && isSshConnectingStatus(status)

    val isFailed: Boolean
        get() = !isConnected && isSshFailedStatus(status)

    val isAuthFailed: Boolean
        get() = !isConnected && isSshAuthFailedStatus(status)

    val statusLabel: String
        get() = sshStatusLabel(connected = false, rawStatus = status)

    companion object {
        fun fromJson(o: JSONObject): SshConnectionState? {
            val target = if (o.has("state")) {
                o.optJSONObject("state") ?: return null
            } else {
                o
            }
            val status = target.trimmedText("status") ?: return null
            return SshConnectionState(
                status = status,
                error = target.trimmedText("error"),
            )
        }
    }
}

/** Summary of a configured SSH target returned by `ssh.listTargetSummaries`. */
data class SshTargetSummary(
    val id: String,
    val label: String,
    val generation: Int? = null,
    val connected: Boolean = false,
    val connectionStatus: String? = null,
    val remotePlatform: String? = null,
    val managedServer: Boolean = false,
) {
    val isConnected: Boolean
        get() = connected || normalizeSshStatus(connectionStatus) == "connected"

    val isConnecting: Boolean
        get() = !isConnected && isSshConnectingStatus(connectionStatus)

    val isFailed: Boolean
        get() = !isConnected && isSshFailedStatus(connectionStatus)

    val isAuthFailed: Boolean
        get() = !isConnected && isSshAuthFailedStatus(connectionStatus)

    val statusLabel: String
        get() = sshStatusLabel(connected, connectionStatus)

    val subtitle: String
        get() = listOfNotNull(
            statusLabel,
            remotePlatform?.trim()?.ifEmpty { null },
            "Managed".takeIf { managedServer },
        ).joinToString(" · ")

    companion object {
        fun parse(json: JSONObject): SshTargetSummary? {
            val id = json.trimmedText("id") ?: return null
            val label = json.trimmedText("label") ?: return null
            return SshTargetSummary(
                id = id,
                label = label,
                generation = json.optionalInt("generation"),
                connected = json.optBoolean("connected", false),
                connectionStatus = json.trimmedText("connectionStatus"),
                remotePlatform = json.trimmedText("remotePlatform"),
                managedServer = json.optBoolean("managedServer", false),
            )
        }

        fun parseList(json: JSONObject): List<SshTargetSummary> =
            json.optJSONArray("targets").objects().mapNotNull(::parse)
    }
}

/** One connected Linear workspace returned by `linear.status`. */
data class LinearWorkspaceOption(
    val id: String,
    val name: String,
)

/** Linear connection health returned by `linear.status`. */
data class LinearStatus(
    val connected: Boolean,
    val viewerName: String? = null,
    val viewerEmail: String? = null,
    val organizationName: String? = null,
    val selectedWorkspaceId: String? = null,
    val credentialError: String? = null,
    val credentialProtection: String? = null,
    val workspaces: List<LinearWorkspaceOption> = emptyList(),
    val activeWorkspaceId: String? = null,
) {
    val hasIssue: Boolean
        get() = !connected || credentialError != null || credentialProtection == "plaintext"

    val bannerLabel: String?
        get() = when {
            !connected -> "Linear disconnected — sign in on desktop"
            credentialError != null -> "Linear auth error: ${shortCredentialError(credentialError)}"
            credentialProtection == "plaintext" -> "Linear credentials unsealed on desktop"
            else -> null
        }

    val scopeLabel: String?
        get() = if (selectedWorkspaceId == "all") "All workspaces" else organizationName

    companion object {
        fun parse(json: JSONObject): LinearStatus {
            val viewer = json.optJSONObject("viewer")
            val workspaces = json.optJSONArray("workspaces").objects().mapNotNull { entry ->
                val id = entry.trimmedText("id") ?: return@mapNotNull null
                val name = entry.trimmedText("organizationName") ?: entry.trimmedText("name") ?: return@mapNotNull null
                LinearWorkspaceOption(id = id, name = name)
            }
            return LinearStatus(
                connected = json.optBoolean("connected", false),
                viewerName = viewer?.trimmedText("displayName"),
                viewerEmail = viewer?.trimmedText("email"),
                organizationName = viewer?.trimmedText("organizationName"),
                selectedWorkspaceId = json.trimmedText("selectedWorkspaceId"),
                credentialError = json.trimmedText("credentialError"),
                credentialProtection = json.trimmedText("credentialProtection"),
                workspaces = workspaces,
                activeWorkspaceId = json.trimmedText("activeWorkspaceId"),
            )
        }
    }
}

/** Jira connection health returned by `jira.status`. */
data class JiraStatus(
    val connected: Boolean,
    val viewerName: String? = null,
    val viewerEmail: String? = null,
    val activeSiteName: String? = null,
    val selectedSiteId: String? = null,
    val credentialError: String? = null,
    val credentialProtection: String? = null,
    val selectedSiteName: String? = null,
) {
    val hasIssue: Boolean
        get() = !connected || credentialError != null || credentialProtection == "plaintext"

    val bannerLabel: String?
        get() = when {
            !connected -> "Jira disconnected — sign in on desktop"
            credentialError != null -> "Jira auth error: ${shortCredentialError(credentialError)}"
            credentialProtection == "plaintext" -> "Jira credentials unsealed on desktop"
            else -> null
        }

    val scopeLabel: String?
        get() = if (selectedSiteId == "all") "All sites" else selectedSiteName ?: activeSiteName

    companion object {
        fun parse(json: JSONObject): JiraStatus {
            val viewer = json.optJSONObject("viewer")
            val activeSiteId = json.trimmedText("activeSiteId")
            val selectedSiteId = json.trimmedText("selectedSiteId")
            val sites = json.optJSONArray("sites").objects()
            val activeSite = when {
                activeSiteId != null -> sites.firstOrNull { it.trimmedText("id") == activeSiteId }
                sites.size == 1 -> sites.first()
                else -> null
            }
            val selectedSite = if (selectedSiteId != null && selectedSiteId != "all") {
                sites.firstOrNull { it.trimmedText("id") == selectedSiteId }
            } else {
                null
            }
            return JiraStatus(
                connected = json.optBoolean("connected", false),
                viewerName = viewer?.trimmedText("displayName"),
                viewerEmail = viewer?.trimmedText("email"),
                activeSiteName = activeSite?.let { it.trimmedText("displayName") ?: it.trimmedText("siteUrl") },
                selectedSiteId = selectedSiteId,
                credentialError = json.trimmedText("credentialError"),
                credentialProtection = json.trimmedText("credentialProtection"),
                selectedSiteName = selectedSite?.let { it.trimmedText("displayName") ?: it.trimmedText("siteUrl") },
            )
        }
    }
}

/** Successful result parsed from `hostedReview.createStacked`. */
data class StackedPrCreated(
    val number: Int,
    val url: String?,
    val stackNumber: Int?,
    val parentReview: Int?,
) {
    companion object {
        fun parse(json: JSONObject): StackedPrCreated? {
            if (json.has("ok") && json.opt("ok") != true) return null
            val number = json.optionalInt("number")?.takeIf { it > 0 } ?: return null
            return StackedPrCreated(
                number = number,
                url = json.trimmedText("url")?.let { normalizeSafeUrl(it, WEB_URL_SCHEMES) },
                stackNumber = json.optionalInt("stackNumber")?.takeIf { it > 0 },
                parentReview = json.optJSONObject("parentReview")?.optionalInt("number")?.takeIf { it > 0 },
            )
        }
    }
}

/** Human-readable failure text for a failed `hostedReview.createStacked` response. */
fun stackedPrFailureMessage(json: JSONObject): String {
    val base = json.trimmedText("base").orEmpty()
    val head = json.trimmedText("head").orEmpty()
    when (json.trimmedText("reason")) {
        "stack_github_only" -> return "Stacked pull request creation is available only for GitHub repositories."
        "stack_github_com_only" -> return "GitHub stacked pull requests are available only on GitHub.com."
        "stack_same_parent" -> return "Choose a different parent branch before creating a stacked pull request."
        "stack_parent_without_review" -> return "The parent branch $base does not have an open pull request. Create that pull request first."
        "stack_parent_ambiguous" -> return "Orca found multiple open pull requests for the parent branch $base."
        "stack_head_ambiguous" -> return "Orca found multiple open pull requests for the current branch $head."
        "stack_parent_multiple_stacks" -> return "The selected parent pull request belongs to multiple stacks."
        "stack_parent_closed" -> return "The selected parent belongs to a closed stack."
        "stack_parent_not_top" -> return "Choose the top pull request in the stack as the base branch before adding another layer."
        "stack_conflict" -> return "The pull request already belongs to a different GitHub stack."
        "stacks_unavailable" -> return "GitHub stacked pull requests are not available for this repository."
        "stack_parent_unverified" -> return "Orca could not verify the parent pull request. Retry in a moment."
        "stack_existing_review_other_base" -> return "An open pull request already exists for this branch but does not target the selected parent branch."
        "stack_creation_unconfirmed" -> return "Pull request creation may have completed. Retry to finish stack registration."
        "stack_registration_unavailable" -> return "The pull request was created, but GitHub stacks are not available for this repository."
        "stack_registration_failed" -> return "The pull request was created, but GitHub could not add it to the stack. Retry to finish stack registration."
    }
    json.trimmedText("error")?.let { return it }
    return when (json.trimmedText("code")) {
        "auth_required" -> "Sign in on your computer first."
        "unsupported_provider" -> "Stacked pull requests are not supported for this provider."
        "already_exists" -> "A pull request already exists for this branch."
        "validation" -> "Check the base branch and pull request details."
        "timeout" -> "Timed out creating the stacked pull request."
        "unknown_completion" -> "Pull request creation may have completed. Refresh to check."
        "push_failed" -> "Could not push the branch before creating the pull request."
        else -> "Could not create stacked pull request."
    }
}

private fun formatAutomationOwnerLabel(owner: JSONObject?): String? {
    if (owner == null) return null
    val selector = owner.optJSONObject("selector") ?: owner
    return when (selector.trimmedText("kind")) {
        "self" -> "This computer"
        "ssh" -> selector.trimmedText("targetId")?.let { "SSH · $it" } ?: "SSH host"
        "orphan" -> selector.trimmedText("issue") ?: "Orphaned"
        else -> owner.trimmedText("label") ?: owner.trimmedText("name")
    }
}

/** Detailed automation record from `automation.show` or scoped `automation.list` rows. */
data class AutomationDetail(
    val id: String,
    val name: String,
    val prompt: String?,
    val agentId: String?,
    val rrule: String?,
    val timezone: String?,
    val enabled: Boolean,
    val ownerLabel: String?,
) {
    companion object {
        fun parse(json: JSONObject): AutomationDetail? {
            val automation = json.optJSONObject("automation") ?: json
            val id = automation.trimmedText("id") ?: return null
            val ownerObj = if (automation !== json) {
                json.optJSONObject("owner") ?: json.optJSONObject("selector")
            } else {
                json.optJSONObject("owner")
            }
            return AutomationDetail(
                id = id,
                name = automation.trimmedText("name") ?: "Automation",
                prompt = automation.trimmedText("prompt"),
                agentId = automation.trimmedText("agentId"),
                rrule = automation.trimmedText("rrule"),
                timezone = automation.trimmedText("timezone"),
                enabled = automation.optionalBoolean("enabled") ?: false,
                ownerLabel = formatAutomationOwnerLabel(ownerObj),
            )
        }
    }
}

/** Scoped automation list parsed from `automation.list`. */
data class AutomationListView(
    val items: List<AutomationDetail>,
    val orphanCount: Int,
) {
    companion object {
        fun parse(json: JSONObject): AutomationListView {
            val ownerById = HashMap<String, String>()
            for (row in json.optJSONArray("items").objects()) {
                val id = row.trimmedText("automationId") ?: continue
                val label = formatAutomationOwnerLabel(row.optJSONObject("selector")) ?: continue
                ownerById[id] = label
            }
            val items = json.optJSONArray("automations").objects().mapNotNull { entry ->
                val detail = AutomationDetail.parse(entry) ?: return@mapNotNull null
                val ownerLabel = ownerById[detail.id]
                if (ownerLabel != null && detail.ownerLabel == null) {
                    detail.copy(ownerLabel = ownerLabel)
                } else {
                    detail
                }
            }
            val orphanCount = json.optionalInt("orphanCount")?.coerceAtLeast(0) ?: 0
            return AutomationListView(items = items, orphanCount = orphanCount)
        }
    }
}

/** Indexing health snapshot parsed from `aiVault.searchStatus`. */
data class VaultSearchStatus(
    val enabled: Boolean,
    val phase: String,
    val filesIndexed: Int,
    val filesDue: Int,
    val filesFailed: Int,
    val messagesIndexed: Int?,
    val degradedCount: Int,
    val summaryLabel: String,
) {
    companion object {
        fun parse(json: JSONObject): VaultSearchStatus? {
            val enabled = json.optionalBoolean("enabled") ?: return null
            val phase = json.trimmedText("phase") ?: return null
            val filesIndexed = json.optionalInt("filesIndexed")?.coerceAtLeast(0) ?: 0
            val filesDue = json.optionalInt("filesDue")?.coerceAtLeast(0) ?: 0
            val filesFailed = json.optionalInt("filesFailed")?.coerceAtLeast(0) ?: 0
            val messagesIndexed = json.optionalInt("messagesIndexed")?.takeIf { it >= 0 }
            val degradedCount = json.optJSONArray("degradedRoots")?.length() ?: 0
            val summaryLabel = when {
                !enabled -> "Search off"
                phase == "indexing" -> if (filesDue > 0) "Indexing · $filesDue left" else "Indexing…"
                phase == "degraded" -> when {
                    degradedCount == 1 -> "Degraded · 1 issue"
                    degradedCount > 1 -> "Degraded · $degradedCount issues"
                    else -> "Degraded"
                }
                phase == "current" -> when {
                    filesFailed > 0 -> "Current · $filesIndexed indexed · $filesFailed failed"
                    messagesIndexed != null -> "Current · $filesIndexed files · $messagesIndexed msgs"
                    else -> "Current · $filesIndexed indexed"
                }
                phase == "idle" -> if (filesIndexed > 0) "Idle · $filesIndexed indexed" else "Idle"
                phase == "closed" -> "Closed"
                else -> phase.replaceFirstChar { if (it.isLowerCase()) it.titlecase(Locale.ROOT) else it.toString() }
            }
            return VaultSearchStatus(
                enabled = enabled,
                phase = phase,
                filesIndexed = filesIndexed,
                filesDue = filesDue,
                filesFailed = filesFailed,
                messagesIndexed = messagesIndexed,
                degradedCount = degradedCount,
                summaryLabel = summaryLabel,
            )
        }
    }
}

/** Project summary parsed from Orca's `project.list`. */
data class OrcaProjectSummary(
    val id: String,
    val displayName: String,
    val shortCode: String?,
    val badgeColor: String?,
    val kind: String?,
    val isStandalone: Boolean,
    val sourceRepoIds: List<String>,
) {
    companion object {
        fun parse(json: JSONObject): OrcaProjectSummary? {
            val id = json.trimmedText("id") ?: return null
            val displayName = json.trimmedText("displayName") ?: return null
            return OrcaProjectSummary(
                id = id,
                displayName = displayName,
                shortCode = json.trimmedText("shortCode"),
                badgeColor = json.trimmedText("badgeColor"),
                kind = json.trimmedText("kind"),
                isStandalone = json.opt("isStandalone") == true,
                sourceRepoIds = json.optJSONArray("sourceRepoIds").strings(),
            )
        }

        fun parseList(json: JSONObject): List<OrcaProjectSummary> =
            json.optJSONArray("projects").objects().mapNotNull(::parse)
    }
}

/** Project group summary parsed from Orca's `projectGroup.list`. */
data class OrcaProjectGroup(
    val id: String,
    val name: String,
    val parentGroupId: String?,
    val tabOrder: Int,
    val isCollapsed: Boolean,
    val color: String?,
) {
    companion object {
        fun parse(json: JSONObject): OrcaProjectGroup? {
            val id = json.trimmedText("id") ?: return null
            val name = json.trimmedText("name") ?: return null
            return OrcaProjectGroup(
                id = id,
                name = name,
                parentGroupId = json.trimmedText("parentGroupId"),
                tabOrder = json.optionalInt("tabOrder") ?: 0,
                isCollapsed = json.opt("isCollapsed") == true,
                color = json.trimmedText("color"),
            )
        }

        fun parseList(json: JSONObject): List<OrcaProjectGroup> =
            json.optJSONArray("groups").objects().mapNotNull(::parse)
    }
}

/** Skill row parsed from either full `SkillDiscoveryResult` or compact `CompactSkillDiscoveryResult`. */
data class SkillSummary(
    val name: String,
    val description: String?,
    val sourceKind: String?,
    val scope: String?,
    val root: String?,
    val subtitle: String,
) {
    companion object {
        private fun formatSubtitle(sourceKind: String?, scope: String?, description: String?): String {
            val kindLabel = when (sourceKind) {
                "home" -> "Home"
                "repo" -> "Repo"
                "bundled" -> "Bundled"
                "plugin" -> "Plugin"
                else -> sourceKind
            }
            return buildList {
                if (kindLabel != null) add(kindLabel)
                if (scope != null && !scope.equals(kindLabel, ignoreCase = true) && !scope.equals(sourceKind, ignoreCase = true)) {
                    add(scope)
                }
                if (description != null) add(description)
            }.joinToString(" · ")
        }

        fun parseList(json: JSONObject): List<SkillSummary> {
            val skills = json.optJSONArray("skills").objects()
            if (skills.isEmpty()) return emptyList()
            if (json.opt("compact") == true) {
                val rootsArr = json.optJSONArray("roots")
                val rootCount = rootsArr?.length() ?: 0
                return skills.mapNotNull { row ->
                    val name = row.trimmedText("name") ?: return@mapNotNull null
                    val hasRootIndex = row.has("rootIndex") && !row.isNull("rootIndex")
                    val rootIndex = if (hasRootIndex) row.optionalInt("rootIndex") else null
                    if (hasRootIndex && (rootIndex == null || rootIndex < 0 || rootIndex >= rootCount)) {
                        return@mapNotNull null
                    }
                    val root = rootIndex?.let { idx ->
                        (rootsArr?.opt(idx) as? String)?.trim()?.ifEmpty { null }
                    }
                    val description = row.trimmedText("description")
                    val sourceKind = row.trimmedText("sourceKind")
                    val scope = row.trimmedText("pluginName") ?: sourceKind
                    SkillSummary(
                        name = name,
                        description = description,
                        sourceKind = sourceKind,
                        scope = scope,
                        root = root,
                        subtitle = formatSubtitle(sourceKind, scope, description),
                    )
                }
            }
            return skills.mapNotNull { row ->
                val name = row.trimmedText("name") ?: return@mapNotNull null
                val description = row.trimmedText("description")
                val sourceKind = row.trimmedText("sourceKind")
                val sourceLabel = row.trimmedText("sourceLabel") ?: row.trimmedText("source")
                val scope = row.trimmedText("pluginName") ?: sourceLabel ?: sourceKind
                val root = row.trimmedText("rootPath") ?: row.trimmedText("root")
                SkillSummary(
                    name = name,
                    description = description,
                    sourceKind = sourceKind,
                    scope = scope,
                    root = root,
                    subtitle = formatSubtitle(sourceKind, scope, description),
                )
            }
        }
    }
}

private fun shortCredentialError(err: String): String =
    if (err.length > 72) err.take(71).trimEnd() + "…" else err

private fun JSONObject.trimmedText(name: String): String? =
    (opt(name) as? String)?.trim()?.ifEmpty { null }

private fun JSONObject.optionalBoolean(name: String): Boolean? =
    opt(name) as? Boolean

private fun JSONObject.optionalInt(name: String): Int? {
    if (!has(name) || isNull(name)) return null
    return when (val raw = opt(name)) {
        is Int -> raw
        is Short -> raw.toInt()
        is Byte -> raw.toInt()
        is Long -> raw.takeIf { it in Int.MIN_VALUE.toLong()..Int.MAX_VALUE.toLong() }?.toInt()
        is Number -> raw.toDouble()
            .takeIf { it.isFinite() && it % 1.0 == 0.0 && it >= Int.MIN_VALUE.toDouble() && it <= Int.MAX_VALUE.toDouble() }
            ?.toInt()
        else -> null
    }
}

private fun finiteDoubleValue(raw: Any?): Double? = when (raw) {
    is Number -> raw.toDouble().takeIf { it.isFinite() }
    is String -> raw.trim().toDoubleOrNull()?.takeIf { it.isFinite() }
    else -> null
}

private fun JSONObject.finiteDouble(name: String): Double? = finiteDoubleValue(opt(name))

private val MIN_LONG_BIG_INT = BigInteger.valueOf(Long.MIN_VALUE)
private val MAX_LONG_BIG_INT = BigInteger.valueOf(Long.MAX_VALUE)

private fun JSONObject.optionalLong(name: String): Long? {
    if (!has(name) || isNull(name)) return null
    return when (val raw = opt(name)) {
        is Long -> raw
        is Int -> raw.toLong()
        is Short -> raw.toLong()
        is Byte -> raw.toLong()
        is BigInteger -> raw.takeIf { it in MIN_LONG_BIG_INT..MAX_LONG_BIG_INT }?.toLong()
        is BigDecimal -> runCatching { raw.longValueExact() }.getOrNull()
        is Double -> raw.takeIf {
            it.isFinite() && Math.rint(it) == it && it in -9_007_199_254_740_991.0..9_007_199_254_740_991.0
        }?.toLong()
        is Float -> raw.takeIf {
            it.isFinite() && Math.rint(it.toDouble()) == it.toDouble() && it in -16_777_216f..16_777_216f
        }?.toLong()
        is Number -> raw.toDouble()
            .takeIf { it.isFinite() && Math.rint(it) == it && it in -9_007_199_254_740_991.0..9_007_199_254_740_991.0 }
            ?.toLong()
        is String -> raw.trim().toLongOrNull()
        else -> null
    }
}
