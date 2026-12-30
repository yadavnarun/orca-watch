package dev.orcawatch.orca

import java.math.BigDecimal
import java.math.BigInteger
import org.json.JSONObject

/**
 * Hears from Orca the moment something begins or stops waiting on its owner. It does not say what: read the
 * bots again for that. Bots on other computers are not heard here.
 */
class News(
    private val client: OrcaClient,
    private val onNews: () -> Unit,
    initialEpoch: String? = null,
    initialSeq: Long? = null,
    private val onCursor: (String?, Long?) -> Unit = { _, _ -> },
) {
    private val filter = NewsFilter(initialEpoch, initialSeq)
    private var clientEventsCall: String? = null
    private var clientEventsSub: String? = null
    private var notificationsCall: String? = null
    private var notificationsSub: String? = null
    private var missedCall: String? = null
    private var started = false
    private var startGen = 0

    internal var lastEpoch: String?
        get() = filter.lastEpoch
        set(value) {
            filter.lastEpoch = value
        }

    internal var lastSeenSeq: Long?
        get() = filter.lastSeenSeq
        set(value) {
            filter.lastSeenSeq = value
        }

    /** An older Orca without these streams simply stays silent. */
    fun start() {
        if (started) return
        started = true
        val gen = ++startGen
        filter.resetLiveEpoch()
        val catchUpParams = NewsFilter.missedSinceParams(lastEpoch, lastSeenSeq)
        var eventsCallId: String? = null
        var eventsEndedEarly = false
        val issuedEvents = client.call(
            "runtime.clientEvents.subscribe",
            JSONObject(),
            onError = {
                if (startGen == gen) {
                    val id = eventsCallId
                    if (id == null) {
                        eventsEndedEarly = true
                        clientEventsCall = null
                        clientEventsSub = null
                    } else if (clientEventsCall == id) {
                        clientEventsCall = null
                        clientEventsSub = null
                    }
                }
            },
        ) {
            if (startGen != gen) return@call
            val id = eventsCallId
            if (id != null && clientEventsCall != id) return@call
            if (it.optString("type") == "ready") {
                if (id == null && eventsEndedEarly) return@call
                clientEventsSub = (it.opt("subscriptionId") as? String)?.trim()?.ifEmpty { null }
            } else if (it.optString("type") == "end") {
                if (id == null) {
                    eventsEndedEarly = true
                    clientEventsCall = null
                    clientEventsSub = null
                } else if (clientEventsCall == id) {
                    clientEventsCall = null
                    clientEventsSub = null
                }
                return@call
            }
            if (id == null && eventsEndedEarly) return@call
            if (concernsItems(it) && started && startGen == gen) onNews()
        }
        if (!started || startGen != gen) {
            if (!eventsEndedEarly) client.forget(issuedEvents)
            return
        }
        if (!eventsEndedEarly) {
            eventsCallId = issuedEvents
            clientEventsCall = issuedEvents
        }
        // Chats, also ones whose alert the computer keeps to itself because someone sits there.
        var notesCallId: String? = null
        var notesEndedEarly = false
        val issuedNotes = client.call(
            "notifications.subscribe",
            JSONObject().put("includeDesktopSuppressed", true),
            onError = {
                if (startGen == gen) {
                    val id = notesCallId
                    if (id == null) {
                        notesEndedEarly = true
                        notificationsCall = null
                        notificationsSub = null
                    } else if (notificationsCall == id) {
                        notificationsCall = null
                        notificationsSub = null
                    }
                }
            },
        ) {
            if (startGen != gen) return@call
            val id = notesCallId
            if (id != null && notificationsCall != id) return@call
            if (it.optString("type") == "ready") {
                if (id == null && notesEndedEarly) return@call
                notificationsSub = (it.opt("subscriptionId") as? String)?.trim()?.ifEmpty { null }
            } else if (it.optString("type") == "end") {
                if (id == null) {
                    notesEndedEarly = true
                    notificationsCall = null
                    notificationsSub = null
                } else if (notificationsCall == id) {
                    notificationsCall = null
                    notificationsSub = null
                }
                return@call
            }
            if (id == null && notesEndedEarly) return@call
            val prevEpoch = filter.lastEpoch
            val prevSeq = filter.lastSeenSeq
            filter.recordNotification(it)
            notifyCursorIfChanged(prevEpoch, prevSeq)
            if (concernsChats(it) && started && startGen == gen) onNews()
        }
        if (!started || startGen != gen) {
            if (!notesEndedEarly) client.forget(issuedNotes)
            return
        }
        if (!notesEndedEarly) {
            notesCallId = issuedNotes
            notificationsCall = issuedNotes
        }
        if (catchUpParams != null) {
            if (!started || startGen != gen) return
            var missedCallId: String? = null
            var missedEndedEarly = false
            val issuedMissed = client.call(
                "notifications.getMissedSince",
                catchUpParams,
                onError = {
                    if (startGen == gen) {
                        val id = missedCallId
                        if (id == null) {
                            missedEndedEarly = true
                            missedCall = null
                        } else if (missedCall == id) {
                            missedCall = null
                        }
                    }
                },
            ) {
                if (startGen != gen) return@call
                val id = missedCallId
                if (id == null) {
                    missedEndedEarly = true
                    missedCall = null
                } else if (missedCall == id) {
                    missedCall = null
                } else {
                    return@call
                }
                val prevEpoch = filter.lastEpoch
                val prevSeq = filter.lastSeenSeq
                val relevant = filter.handleMissedNotifications(it)
                notifyCursorIfChanged(prevEpoch, prevSeq)
                if (relevant && started && startGen == gen) onNews()
            }
            if (!started || startGen != gen) {
                if (!missedEndedEarly) client.forget(issuedMissed)
            } else if (!missedEndedEarly) {
                missedCallId = issuedMissed
                missedCall = issuedMissed
            }
        }
    }

    private fun notifyCursorIfChanged(prevEpoch: String?, prevSeq: Long?) {
        if (filter.lastEpoch != prevEpoch || filter.lastSeenSeq != prevSeq) {
            onCursor(filter.lastEpoch, filter.lastSeenSeq)
        }
    }

    /** Stops listening to the streams; safe to call when not started or on an older Orca. */
    fun stop() {
        if (!started) return
        started = false
        startGen++
        val eventsCall = clientEventsCall
        clientEventsCall = null
        val eventsSub = clientEventsSub
        clientEventsSub = null
        val notesCall = notificationsCall
        notificationsCall = null
        val notesSub = notificationsSub
        notificationsSub = null
        missedCall?.let(client::forget)
        missedCall = null
        stopSubscription(eventsCall, eventsSub, "runtime.clientEvents.unsubscribe")
        stopSubscription(notesCall, notesSub, "notifications.unsubscribe")
    }

    private fun stopSubscription(callId: String?, subId: String?, method: String) {
        if (subId != null) {
            callId?.let(client::forget)
            client.call(method, JSONObject().put("subscriptionId", subId), onError = {}) {}
        } else if (callId != null) {
            client.cancelPendingSubscription(callId) { frame ->
                val id = (frame.opt("subscriptionId") as? String)?.trim()?.ifEmpty { null }
                    ?: return@cancelPendingSubscription
                client.call(method, JSONObject().put("subscriptionId", id), onError = {}) {}
            }
        }
    }

    /** Busy bots change all the time; only a different number of things waiting is worth a look. */
    internal fun concernsItems(event: JSONObject): Boolean = filter.concernsItems(event)

    internal fun concernsChats(event: JSONObject): Boolean = filter.concernsChats(event)
}

/** Pure-JVM event filter used by [News] so unit tests do not need a socket-backed [OrcaClient]. */
internal class NewsFilter(initialEpoch: String? = null, initialSeq: Long? = null) {
    private var counts: String? = null
    internal var sawLiveEpoch = false
        private set
    var lastEpoch: String? = initialEpoch?.takeIf(String::isNotBlank)
    var lastSeenSeq: Long? = initialSeq?.takeIf { it >= 0L }

    internal fun resetLiveEpoch() {
        sawLiveEpoch = false
    }

    /** Advances the notification cursor for [epoch] and [seq], resetting the sequence if the epoch changes. */
    fun recordCursor(epoch: String?, seq: Long?) {
        val cleanEpoch = epoch?.takeIf(String::isNotBlank)
        if (cleanEpoch != null && cleanEpoch != lastEpoch) {
            lastEpoch = cleanEpoch
            lastSeenSeq = null
        }
        val cleanSeq = seq?.takeIf { it >= 0L } ?: return
        val current = lastSeenSeq
        if (current == null || cleanSeq > current) lastSeenSeq = cleanSeq
    }

    /** Records cursor metadata from live `notifications.subscribe` events. */
    fun recordNotification(event: JSONObject) {
        val epoch = when (event.optString("type")) {
            "ready" -> event.text("epoch")
            "notification", "dismiss" -> event.text("notificationEpoch") ?: event.text("epoch")
            else -> return
        }
        if (epoch != null) sawLiveEpoch = true
        recordCursor(epoch, event.optNotificationSeq())
    }

    /** Updates the cursor for every missed notification and returns true if any entry concerns chats. */
    fun handleMissedNotifications(result: JSONObject): Boolean {
        val responseEpoch = result.text("epoch")
        val staleEpoch = sawLiveEpoch && lastEpoch != null && responseEpoch != null && responseEpoch != lastEpoch
        if (responseEpoch != null && !staleEpoch) recordCursor(responseEpoch, null)
        val notifications = result.optJSONArray("notifications") ?: return false
        var relevant = false
        for (i in 0 until notifications.length()) {
            val entry = notifications.optJSONObject(i) ?: continue
            val entryEpoch = when (entry.optString("type")) {
                "notification", "dismiss" -> entry.text("notificationEpoch") ?: entry.text("epoch")
                else -> entry.text("epoch")
            } ?: responseEpoch
            if (!sawLiveEpoch || lastEpoch == null || entryEpoch == lastEpoch) {
                recordCursor(entryEpoch, entry.optNotificationSeq())
            }
            if (concernsChats(entry)) relevant = true
        }
        return relevant
    }

    /** Busy bots change all the time; only a different number of things waiting is worth a look. */
    fun concernsItems(event: JSONObject): Boolean {
        if (event.optString("type") != "botsChanged") return false
        val kinds = event.optJSONArray("kinds")
        var hasAlertKind = false
        if (kinds != null && kinds.length() > 0) {
            var hasItems = false
            for (i in 0 until kinds.length()) {
                when (kinds.opt(i)) {
                    "items" -> hasItems = true
                    "bot", "access" -> hasAlertKind = true
                }
            }
            if (!hasItems && !hasAlertKind) return false
        }
        val needs = event.optJSONObject("needsYou") ?: return true
        // The newest event is in there too, so one question in place of another still counts.
        val now = Mutations.canonical(JSONObject().put("counts", needs.opt("counts")).put("last", needs.opt("othersLast")))
        val changed = now != counts
        if (changed) counts = now
        return hasAlertKind || changed
    }

    fun concernsChats(event: JSONObject): Boolean = when (event.optString("type")) {
        "notification" -> event.optString("agentState") in setOf("blocked", "waiting")
        "dismiss" -> true
        else -> false
    }

    companion object {
        fun missedSinceParams(epoch: String?, seq: Long?): JSONObject? {
            val cleanEpoch = epoch?.takeIf(String::isNotBlank) ?: return null
            val cleanSeq = seq?.takeIf { it >= 0L } ?: return null
            return JSONObject()
                .put("lastSeenSeq", cleanSeq)
                .put("epoch", cleanEpoch)
                .put("includeDesktopSuppressed", true)
        }
    }
}

private const val MAX_SAFE_LONG = 9_007_199_254_740_991L
private const val MAX_SAFE_LONG_IN_DOUBLE = 9_007_199_254_740_991.0
private const val MAX_EXACT_FLOAT = 16_777_216f

private fun JSONObject.optNotificationSeq(): Long? = when (val raw = opt("notificationSeq")) {
    is Long -> raw.takeIf { it in 0L..MAX_SAFE_LONG }
    is Int -> raw.takeIf { it >= 0 }?.toLong()
    is Short -> raw.takeIf { it >= 0 }?.toLong()
    is Byte -> raw.takeIf { it >= 0 }?.toLong()
    is BigInteger -> try {
        raw.longValueExact().takeIf { it in 0L..MAX_SAFE_LONG }
    } catch (_: ArithmeticException) {
        null
    }
    is BigDecimal -> try {
        raw.longValueExact().takeIf { it in 0L..MAX_SAFE_LONG }
    } catch (_: ArithmeticException) {
        null
    }
    is Double -> raw.takeIf {
        it.isFinite() && it >= 0.0 && Math.rint(it) == it && it <= MAX_SAFE_LONG_IN_DOUBLE
    }?.toLong()
    is Float -> raw.takeIf {
        it.isFinite() && it >= 0f && Math.rint(it.toDouble()) == it.toDouble() && it <= MAX_EXACT_FLOAT
    }?.toLong()
    else -> null
}
