package dev.orcawatch

import android.Manifest
import android.app.ForegroundServiceStartNotAllowedException
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.app.job.JobService
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.app.RemoteInput
import androidx.wear.ongoing.OngoingActivity
import androidx.wear.ongoing.Status
import dev.orcawatch.orca.Approval
import dev.orcawatch.orca.BotChat
import dev.orcawatch.orca.WorkerApproval
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong

/** What a tapped alert opens. [said] is the key of the alert itself. */
data class Target(
    val botKey: String,
    val title: String,
    val session: String?,
    val uid: String?,
    val number: Int,
    val said: String? = null,
    val pairedAskId: String? = null,
) {
    fun into(intent: Intent): Intent = intent.putExtra("botKey", botKey).putExtra("title", title)
        .putExtra("session", session).putExtra("uid", uid).putExtra("number", number).putExtra("said", said)
        .putExtra("pairedAskId", pairedAskId)

    companion object {
        fun from(intent: Intent): Target? = intent.getStringExtra("botKey")?.let {
            Target(
                it,
                intent.getStringExtra("title").orEmpty(),
                intent.getStringExtra("session"),
                intent.getStringExtra("uid"),
                intent.getIntExtra("number", 0),
                intent.getStringExtra("said"),
                intent.getStringExtra("pairedAskId"),
            )
        }
    }
}

/** Taps on the wrist: a buzz and a card that opens the right chat or item. */
class Alerts(private val context: Context) {
    private val manager = context.getSystemService(NotificationManager::class.java)

    /** The last words shown for each chat, so one question buzzes once. */
    private val shown = object : LinkedHashMap<String, String>(32, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, String>?) = size > MAX_SHOWN
    }

    /** Active "Not sent" notifications (tag -> target.said), capped to avoid unbounded stacking. */
    private val notSentTags = LinkedHashMap<String, String?>()

    /** Tracked child notification tags currently believed active, reconciled on successful snapshots. */
    private val activeTags = HashSet<String>()

    /** Whether this instance posted the group summary without yet cancelling it. */
    private var summaryPosted = false

    /** Whether [snapshotActiveNews] has succeeded at least once in this process. */
    private var snapshotted = false

    /** Result of the most recent [snapshotActiveNews] attempt. */
    private var lastSnapshotSucceeded = false
    private var lastHasManyTag = false

    init {
        manager.createNotificationChannel(
            NotificationChannel(NEWS, "Replies and questions", NotificationManager.IMPORTANCE_HIGH).apply { enableVibration(true) },
        )
        manager.createNotificationChannel(NotificationChannel(WORKING, "Bot at work", NotificationManager.IMPORTANCE_LOW))
    }

    /** With [approval] or [workerApproval] it can be approved there; a reply can be answered. */
    fun chat(
        chat: BotChat,
        title: String,
        asked: String?,
        what: String,
        words: String,
        approval: Approval? = null,
        workerApproval: WorkerApproval? = null,
        canReply: Boolean = false,
    ) {
        val key = "${chat.bot.key}/${chat.sessionId}"
        val sig = "$what $words"
        if (shown[key] == sig) return
        val openSession = if (approval != null || workerApproval != null || (!canReply && what != "Replied")) chat.sessionId ?: asked else asked
        val target = Target(chat.bot.key, title, openSession, null, 0)
        val here = target.copy(session = chat.sessionId, said = key)
        val answers = when {
            approval != null -> listOf(
                answer("Approve once", Deed(here, approvalId = approval.itemId, revision = approval.revision, allow = true)),
                answer("Deny", Deed(here, approvalId = approval.itemId, revision = approval.revision)),
            )
            workerApproval != null -> listOfNotNull(
                answer("Approve once", Deed(here, approvalId = workerApproval.approvalId, dispatchId = workerApproval.dispatchId, allow = true)).takeIf { workerApproval.canAllow },
                answer("Deny", Deed(here, approvalId = workerApproval.approvalId, dispatchId = workerApproval.dispatchId, allow = false)).takeIf { workerApproval.canDeny },
            )
            canReply -> listOf(answer("Reply", Deed(here), speak = true))
            else -> emptyList()
        }
        if (post(key, "${chat.bot.name} · $what", words, target, answers)) {
            shown[key] = sig
        }
    }

    fun waiting(
        new: List<Hub.Waiting>,
        totalWaiting: Int = new.size,
        manyActive: Boolean = false,
        allBotNames: List<String> = new.map { it.bot.name },
    ): Set<String> {
        if (new.isEmpty() || !hasPostPermission()) return emptySet()
        val snapshot = snapshotActiveNews()
        if (shouldPostManyAlert(newCount = new.size, totalWaiting = totalWaiting, manyActive = manyActive)) {
            val count = maxOf(new.size, totalWaiting)
            val names = allBotNames.ifEmpty { new.map { it.bot.name } }.distinct().joinToString()
            if (!post(MANY_KEY, "$count new questions", names, null, sync = false)) return emptySet()
            syncSummary((snapshot.childTags + MANY_KEY).size, snapshot.hasSummary, snapshot.failed)
            return new.mapTo(HashSet()) { it.key }
        }
        val postedKeys = HashSet<String>()
        val childTags = HashSet(snapshot.childTags)
        new.forEach {
            val pairedAsk = it.pairedAsk
            if (pairedAsk != null) {
                val target = Target(it.bot.key, pairedAsk.serverName, null, null, 0, said = it.key, pairedAskId = pairedAsk.messageId)
                val answers = listOf(
                    answer("Allow once", Deed(target, pairedAskDecision = "once")),
                    answer("Not now", Deed(target, pairedAskDecision = "not_now")),
                )
                if (post(it.key, "${it.bot.name} · Paired server", it.text, target, answers, sync = false)) {
                    postedKeys.add(it.key)
                    childTags.add(it.key)
                }
                return@forEach
            }
            val target = it.item?.let { item -> Target(it.bot.key, "", null, item.uid, item.number, said = it.key) }
                ?: Target(it.bot.key, it.text.lineSequence().first(), it.session, null, 0, said = it.key)
            val answers = if (it.item?.simple != true) emptyList() else {
                val deed = Deed(target, eventId = it.item.askedIn)
                it.item.choices.take(MAX_CHOICES).mapIndexed { index, choice ->
                    answer(choice, deed.copy(text = choice), choiceIndex = index)
                } + answer("Answer", deed, speak = true)
            }
            if (post(it.key, "${it.bot.name} asks", it.text, target, answers, sync = false)) {
                postedKeys.add(it.key)
                childTags.add(it.key)
            }
        }
        if (postedKeys.isNotEmpty()) {
            syncSummary(childTags.size, snapshot.hasSummary, snapshot.failed)
        }
        return postedKeys
    }

    /** An answer given on an alert that did not get through; tapping opens what it was for. */
    fun notSent(deed: Deed, why: String) {
        ensureSnapshotted()
        val tag = "deed ${deed.requestId}"
        if (!post(tag, "Not sent", listOfNotNull(why, deed.text?.let { "You said: $it" }).joinToString("\n"), deed.target, sync = false, isNotSent = true)) return
        val evicted = recordNotSent(notSentTags, tag, deed.target.said, MAX_NOT_SENT)
        evicted.forEach { manager.cancel(it, NEWS_ID) }
        val snapshot = snapshotActiveNews(protectTag = tag)
        // Keep the just-posted entry tracked even if activeNotifications lagged or target.said is null.
        val extraEvicted = recordNotSent(notSentTags, tag, deed.target.said, MAX_NOT_SENT)
        extraEvicted.forEach { manager.cancel(it, NEWS_ID) }
        val allEvicted = evicted.toSet() + extraEvicted
        activeTags.add(tag)
        activeTags.removeAll(allEvicted)
        syncSummary((snapshot.childTags + tag - allEvicted).size, snapshot.hasSummary, snapshot.failed)
    }

    /** What [chat] asked was answered somewhere else, so its alert goes. */
    fun settled(chat: BotChat) {
        val key = "${chat.bot.key}/${chat.sessionId}"
        shown.remove(key)
        manager.cancel(key, NEWS_ID)
        val snapshot = snapshotActiveNews()
        activeTags.remove(key)
        syncSummary((snapshot.childTags - key).size, snapshot.hasSummary, snapshot.failed)
    }

    /** Takes away alerts about what no longer waits. */
    fun gone(keys: Set<String>, all: Boolean) {
        if (keys.isEmpty() && !all) return
        keys.forEach { manager.cancel(it, NEWS_ID) }
        if (all) manager.cancel(MANY_KEY, NEWS_ID)
        val removed = if (all) keys + MANY_KEY else keys
        val snapshot = snapshotActiveNews()
        activeTags.removeAll(removed)
        if (MANY_KEY in removed && !snapshot.failed) lastHasManyTag = false
        syncSummary((snapshot.childTags - removed).size, snapshot.hasSummary, snapshot.failed)
    }

    /** The alert [deed] was given on has done its work. */
    fun answered(deed: Deed) {
        val key = deed.target.said ?: return
        ensureSnapshotted()
        shown.remove(key)
        manager.cancel(key, NEWS_ID)
        val removed = HashSet<String>()
        removed.add(key)
        val staleNotSent = takeNotSentForSaid(notSentTags, key, excludeTag = "deed ${deed.requestId}")
        staleNotSent.forEach { tag ->
            manager.cancel(tag, NEWS_ID)
            removed.add(tag)
        }
        val snapshot = snapshotActiveNews()
        activeTags.removeAll(removed)
        syncSummary((snapshot.childTags - removed).size, snapshot.hasSummary, snapshot.failed)
    }

    private fun answer(
        label: String,
        deed: Deed,
        speak: Boolean = false,
        choiceIndex: Int? = null,
    ): NotificationCompat.Action {
        val code = answerRequestCode(deed, label, choiceIndex)
        // What is spoken is added to the intent by Android, which needs a changeable one.
        val change = if (speak) PendingIntent.FLAG_MUTABLE else PendingIntent.FLAG_IMMUTABLE
        val intent = answerIntent(context, deed, label, choiceIndex)
        val action = NotificationCompat.Action.Builder(R.drawable.ic_small, label, PendingIntent.getForegroundService(context, code, intent, change or PendingIntent.FLAG_UPDATE_CURRENT))
        if (speak) action.addRemoteInput(RemoteInput.Builder(WORDS).setLabel(label).build())
        return action.build()
    }

    private fun hasPostPermission(): Boolean =
        context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED

    private fun post(
        key: String,
        title: String,
        words: String,
        target: Target?,
        answers: List<NotificationCompat.Action> = emptyList(),
        sync: Boolean = true,
        isNotSent: Boolean = false,
    ): Boolean {
        if (!hasPostPermission()) return false
        val snapshot = if (sync) snapshotActiveNews() else null
        val plain = words.plain().shorten(MAX_WORDS)
        val extras = if (target?.said != null || isNotSent) {
            Bundle().apply {
                if (target?.said != null) putString(EXTRA_SAID, target.said)
                if (isNotSent) putBoolean(EXTRA_NOT_SENT, true)
            }
        } else {
            null
        }
        val card = NotificationCompat.Builder(context, NEWS)
            .setSmallIcon(R.drawable.ic_small)
            .setContentTitle(title)
            .setContentText(plain)
            .setStyle(NotificationCompat.BigTextStyle().bigText(plain))
            .setCategory(NotificationCompat.CATEGORY_MESSAGE)
            .setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
            .setGroup(NEWS_GROUP)
            .setGroupAlertBehavior(NotificationCompat.GROUP_ALERT_CHILDREN)
            .setAutoCancel(true)
            .setContentIntent(opening(context, key.hashCode(), target, key = key))
            .apply {
                if (extras != null) addExtras(extras)
                answers.forEach(::addAction)
            }
            .build()
        manager.notify(key, NEWS_ID, card)
        activeTags.add(key)
        if (key == MANY_KEY && lastSnapshotSucceeded) lastHasManyTag = true
        if (snapshot != null) {
            syncSummary((snapshot.childTags + key).size, snapshot.hasSummary, snapshot.failed)
        }
        return true
    }

    private class ActiveNews(
        val childTags: Set<String>,
        val hasSummary: Boolean,
        val hasMany: Boolean = false,
        val failed: Boolean = false,
    )

    private fun ensureSnapshotted() {
        if (!snapshotted) snapshotActiveNews()
    }

    internal fun hasManyActive(): Boolean? = if (lastSnapshotSucceeded) lastHasManyTag else null

    internal fun effectiveManyActive(cachedManyPosted: Boolean, refresh: Boolean = true): Boolean {
        val snapshotSucceeded: Boolean
        val hasManyTag: Boolean
        if (refresh) {
            val snapshot = snapshotActiveNews()
            snapshotSucceeded = !snapshot.failed
            hasManyTag = snapshot.hasMany
        } else {
            snapshotSucceeded = lastSnapshotSucceeded
            hasManyTag = lastHasManyTag
        }
        return effectiveManyActive(
            cachedManyPosted = cachedManyPosted,
            snapshotSucceeded = snapshotSucceeded,
            hasManyTag = hasManyTag,
        )
    }

    private fun snapshotActiveNews(protectTag: String? = null): ActiveNews = try {
        val childTags = HashSet<String>()
        val records = ArrayList<ActiveAlertRecord>()
        var hasSummary = false
        var hasMany = false
        for (sbn in manager.activeNotifications.orEmpty()) {
            val tag = sbn.tag
            val notification = sbn.notification
            when {
                sbn.id == SUMMARY_ID && tag == SUMMARY_KEY -> hasSummary = true
                sbn.id == NEWS_ID && tag != null && notification?.group == NEWS_GROUP -> {
                    childTags.add(tag)
                    if (tag == MANY_KEY) hasMany = true
                    val extras = notification.extras
                    val said = extras?.getString(EXTRA_SAID)
                    val isNotSent = extras?.getBoolean(EXTRA_NOT_SENT, false) == true
                    records.add(ActiveAlertRecord(tag = tag, said = said, postTime = sbn.postTime, isNotSent = isNotSent))
                }
            }
        }
        val rebuilt = rebuildNotSentTags(records, MAX_NOT_SENT)
        val cancelledEvicted = if (protectTag != null) {
            rebuilt.evictedTags.filterNot { it == protectTag }
        } else {
            rebuilt.evictedTags
        }
        if (cancelledEvicted.isNotEmpty()) {
            childTags.removeAll(cancelledEvicted.toSet())
        }
        activeTags.clear()
        activeTags.addAll(childTags)
        notSentTags.clear()
        notSentTags.putAll(rebuilt.tracked)
        summaryPosted = hasSummary
        snapshotted = true
        lastSnapshotSucceeded = true
        lastHasManyTag = hasMany
        cancelledEvicted.forEach { manager.cancel(it, NEWS_ID) }
        ActiveNews(childTags, hasSummary, hasMany = hasMany)
    } catch (_: RuntimeException) {
        lastSnapshotSucceeded = false
        ActiveNews(emptySet(), hasSummary = summaryPosted, hasMany = lastHasManyTag, failed = true)
    }

    private fun syncSummary(childCount: Int, hasSummary: Boolean, snapshotFailed: Boolean = false) {
        if (shouldShowGroupSummary(childCount)) {
            if (!hasPostPermission()) return
            val summary = NotificationCompat.Builder(context, NEWS)
                .setSmallIcon(R.drawable.ic_small)
                .setContentTitle("Orca")
                .setContentText("$childCount updates")
                .setCategory(NotificationCompat.CATEGORY_MESSAGE)
                .setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
                .setGroup(NEWS_GROUP)
                .setGroupSummary(true)
                .setGroupAlertBehavior(NotificationCompat.GROUP_ALERT_CHILDREN)
                .setSilent(true)
                .setAutoCancel(true)
                .setContentIntent(opening(context, SUMMARY_ID, null, key = SUMMARY_KEY))
                .build()
            manager.notify(SUMMARY_KEY, SUMMARY_ID, summary)
            summaryPosted = true
        } else if (shouldCancelGroupSummary(childCount, hasSummary, summaryPosted, snapshotFailed, activeTags.size)) {
            manager.cancel(SUMMARY_KEY, SUMMARY_ID)
            summaryPosted = false
        }
    }

    companion object {
        private const val NEWS = "news"
        const val WORKING = "working"
        internal const val NEWS_GROUP = "orca_news"
        private const val NEWS_ID = 2
        private const val SUMMARY_ID = 3
        private const val SUMMARY_KEY = "summary"
        internal const val MANY = 3
        private const val MANY_KEY = "many"
        private const val MAX_WORDS = 600
        private const val MAX_CHOICES = 3
        private const val MAX_SHOWN = 200
        internal const val MAX_NOT_SENT = 10
        internal const val EXTRA_SAID = "orcawatch.said"
        internal const val EXTRA_NOT_SENT = "orcawatch.notSent"
        private const val DATA_SCHEME = "orcawatch"
        const val WORDS = "words"

        internal fun answerRequestCode(deed: Deed, label: String, choiceIndex: Int? = null): Int =
            if (choiceIndex == null) {
                "${deed.target.said ?: deed.requestId} $label".hashCode()
            } else {
                "${deed.target.said ?: deed.requestId} $choiceIndex $label".hashCode()
            }

        internal fun answerDataKey(deed: Deed, label: String, choiceIndex: Int? = null): String {
            val id = deed.target.said ?: deed.requestId
            return if (choiceIndex == null) {
                "answer:${id.length}:$id:$label"
            } else {
                "answer-choice:${id.length}:$id:$choiceIndex:$label"
            }
        }

        internal fun openingDataKey(code: Int, target: Target?, key: String? = null): String = when {
            key != null -> "open:key:$key"
            target?.said != null -> "open:said:${target.said}"
            else -> "open:code:$code"
        }

        internal fun answerIntent(
            context: Context,
            deed: Deed,
            label: String,
            choiceIndex: Int? = null,
        ): Intent =
            deed.into(Intent(context, WorkService::class.java).setAction(WorkService.ANSWER))
                .setData(Uri.fromParts(DATA_SCHEME, answerDataKey(deed, label, choiceIndex), null))

        internal fun openingIntent(context: Context, code: Int, target: Target?, key: String? = null): Intent {
            val intent = Intent(context, MainActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP)
                .setData(Uri.fromParts(DATA_SCHEME, openingDataKey(code, target, key), null))
            return target?.into(intent) ?: intent
        }

        fun opening(context: Context, code: Int, target: Target?, key: String? = null): PendingIntent {
            val intent = openingIntent(context, code, target, key)
            return PendingIntent.getActivity(context, code, intent, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        }
    }
}

/** Keeps the watch awake and connected while a bot works on something asked from here. */
class WorkService : Service() {
    private val main = Handler(Looper.getMainLooper())
    private var awake: PowerManager.WakeLock? = null
    private var awakeStartedAt = 0L
    private var newsWake: PowerManager.WakeLock? = null
    private var destroyed = false
    private val longEnough = Runnable {
        Log.i(TAG, "handing over to the regular check")
        finish()
        (application as OrcaApp).hub.stopWaiting()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        intent?.getLongExtra(START_GEN, 0L)?.takeIf { it > 0L }?.let { pendingGens.remove(it) }
        val hub = (application as OrcaApp).hub
        val deed = if (intent?.action == ANSWER) {
            Deed.from(intent, RemoteInput.getResultsFromIntent(intent)?.getCharSequence(Alerts.WORDS)?.toString())
        } else {
            null
        }
        if (deed == null && hub.idle) {
            if (hub.standing) return if (stand(startId)) START_STICKY else START_NOT_STICKY
            if (!foreground(card("All caught up", busy = false), startId)) {
                if (pendingGens.isEmpty()) hub.onServiceStopped()
                return START_NOT_STICKY
            }
            stopSelf(startId)
            return START_NOT_STICKY
        }
        val distinctNames = hub.working.map { it.bot.name }.distinct()
        val names = distinctNames.joinToString()
        if (!foreground(card(if (names.isEmpty()) "Sending your answer" else "$names ${if (distinctNames.size > 1) "are" else "is"} working"), startId)) {
            if (deed != null) hub.alertNotSent(deed, "Couldn't send in the background")
            if (pendingGens.isEmpty()) hub.onServiceStopped()
            return START_NOT_STICKY
        }
        deed?.let(hub::perform)
        // Android insists on the line above even when the reply beat it.
        if (hub.idle) {
            if (hub.standing) return if (stand(startId)) START_STICKY else START_NOT_STICKY
            stopSelf(startId)
            return START_NOT_STICKY
        }
        hub.onServiceFollowing()
        synchronized(newsWakeLock) {
            if (!destroyed) running = this
        }
        val now = SystemClock.elapsedRealtime()
        val lock = awake ?: getSystemService(PowerManager::class.java)
            .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "OrcaWatch:reply")
            .apply { setReferenceCounted(false) }
            .also { awake = it }
        if (awakeStartedAt == 0L || !lock.isHeld) {
            awakeStartedAt = now
        }
        val remaining = awakeStartedAt + MAX_CONTINUOUS_AWAKE_MS - now
        main.removeCallbacks(longEnough)
        if (remaining <= 0L) {
            if (deed != null) {
                lock.acquire(DEED_GRACE_MS)
                main.postDelayed(longEnough, DEED_GRACE_MS)
            } else {
                lock.releaseQuietly()
                awakeStartedAt = 0L
                main.post(longEnough)
            }
        } else {
            lock.acquire(remaining)
            main.postDelayed(longEnough, remaining)
        }
        if (hub.link.directory == null) hub.standBy()
        return if (hub.standing) START_STICKY else START_NOT_STICKY
    }

    /** Only keeps the connection; the watch may sleep and is woken by what arrives. */
    private fun stand(startId: Int? = null): Boolean {
        main.removeCallbacks(longEnough)
        awake.releaseQuietly()
        awakeStartedAt = 0L
        if (!foreground(card("Ready for questions", busy = false), startId)) {
            if (pendingGens.isEmpty()) {
                (application as OrcaApp).hub.onServiceStopped()
            }
            return false
        }
        synchronized(newsWakeLock) {
            if (!destroyed) running = this
        }
        (application as OrcaApp).hub.standBy()
        return true
    }

    private fun foreground(notification: Notification, startId: Int? = null): Boolean = try {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            startForeground(ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_REMOTE_MESSAGING)
        } else {
            startForeground(ID, notification)
        }
        true
    } catch (e: ForegroundServiceStartNotAllowedException) {
        Log.w(TAG, "foreground service start not allowed", e)
        if (startId != null) stopSelf(startId) else stopSelf()
        false
    } catch (e: SecurityException) {
        Log.w(TAG, "foreground service start denied", e)
        if (startId != null) stopSelf(startId) else stopSelf()
        false
    }

    private fun finish() {
        if ((application as OrcaApp).hub.standing) stand() else stopSelf()
    }

    private fun card(words: String, busy: Boolean = true): Notification {
        val touch = Alerts.opening(this, ID, null)
        val builder = NotificationCompat.Builder(this, Alerts.WORKING)
            .setSmallIcon(R.drawable.ic_small)
            .setContentTitle(words)
            .setCategory(NotificationCompat.CATEGORY_SERVICE)
            .setOngoing(true)
            .setContentIntent(touch)
        // A sign on the watch face is for work under way, not for all day.
        if (busy) OngoingActivity.Builder(this, ID, builder)
            .setStaticIcon(R.drawable.ic_small)
            .setTouchIntent(touch)
            .setStatus(Status.Builder().addTemplate(words).build())
            .build().apply(this)
        return builder.build()
    }

    override fun onDestroy() {
        main.removeCallbacks(longEnough)
        awake.releaseQuietly()
        awakeStartedAt = 0L
        synchronized(newsWakeLock) {
            destroyed = true
            newsWake.releaseQuietly()
            newsWake = null
            if (running === this) running = null
        }
        // Preserve any handoff queued after teardown started; only clear following when none are pending.
        if (pendingGens.isEmpty()) {
            (application as OrcaApp).hub.onServiceStopped()
        }
        super.onDestroy()
    }

    companion object {
        const val ANSWER = "dev.orcawatch.ANSWER"
        private const val TAG = "OrcaWatch"
        private const val ID = 1
        private const val START_GEN = "startGen"
        private const val MAX_CONTINUOUS_AWAKE_MS = 10 * 60_000L
        private const val DEED_GRACE_MS = 30_000L
        private const val MIN_NEWS_AWAKE_MS = 1L
        private const val MAX_NEWS_AWAKE_MS = 60_000L

        private val newsWakeLock = Any()
        private val startGen = AtomicLong(0L)
        private val pendingGens = ConcurrentHashMap.newKeySet<Long>()

        /** False when Android does not allow it now; the reply is then found by the next [CheckJob]. */
        fun start(context: Context): Boolean = runTrackedStart(
            gen = startGen.incrementAndGet(),
            pending = pendingGens,
            launch = { gen ->
                context.startForegroundService(Intent(context, WorkService::class.java).putExtra(START_GEN, gen))
            },
            onFailure = { e ->
                if (e is ForegroundServiceStartNotAllowedException) {
                    Log.w(TAG, "can't follow in the background")
                } else {
                    Log.w(TAG, "can't follow in the background", e)
                }
            },
        )

        fun stop() {
            running?.finish()
        }

        /** Long enough to read what is new and buzz. */
        fun stayAwake(ms: Long) {
            val timeoutMs = clampNewsAwakeMs(ms)
            synchronized(newsWakeLock) {
                val service = running ?: return
                if (service.destroyed || running !== service) return
                val lock = service.newsWake ?: service.getSystemService(PowerManager::class.java)
                    .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "OrcaWatch:news")
                    .apply { setReferenceCounted(false) }
                    .also { service.newsWake = it }
                if (running === service && !service.destroyed) {
                    lock.acquire(timeoutMs)
                }
            }
        }

        fun relaxNews() {
            synchronized(newsWakeLock) {
                running?.newsWake.releaseQuietly()
            }
        }

        internal fun clampNewsAwakeMs(ms: Long): Long = ms.coerceIn(MIN_NEWS_AWAKE_MS, MAX_NEWS_AWAKE_MS)

        private fun PowerManager.WakeLock?.releaseQuietly() {
            if (this == null) return
            try {
                if (isHeld) release()
            } catch (_: RuntimeException) {
                // Wake lock may have timed out between isHeld and release.
            }
        }

        @Volatile
        private var running: WorkService? = null
    }
}

/** Snapshot record extracted from an active grouped alert notification. */
internal data class ActiveAlertRecord(
    val tag: String,
    val said: String?,
    val postTime: Long,
    val isNotSent: Boolean,
)

/** Result of rebuilding tracked "Not sent" notifications, separating retained entries from overflow tags to cancel. */
internal data class NotSentRebuildResult(
    val tracked: LinkedHashMap<String, String?>,
    val evictedTags: List<String>,
)

/** Rebuilds active "Not sent" notification tags (including null [ActiveAlertRecord.said]) ordered oldest [ActiveAlertRecord.postTime] first and bounded to [maxTracked]. */
internal fun rebuildNotSentTags(
    records: List<ActiveAlertRecord>,
    maxTracked: Int = Alerts.MAX_NOT_SENT,
): NotSentRebuildResult {
    val tracked = LinkedHashMap<String, String?>()
    val byTag = LinkedHashMap<String, ActiveAlertRecord>()
    for (record in records) {
        if (!record.isNotSent) continue
        val prev = byTag[record.tag]
        if (prev == null || record.postTime >= prev.postTime) {
            byTag[record.tag] = record
        }
    }
    val ordered = byTag.values.sortedBy { it.postTime }
    val cap = maxTracked.coerceAtLeast(0)
    val overflow = (ordered.size - cap).coerceAtLeast(0)
    val evictedTags = if (overflow > 0) ordered.take(overflow).map { it.tag } else emptyList()
    val kept = if (overflow > 0) ordered.drop(overflow) else ordered
    for (record in kept) {
        tracked[record.tag] = record.said
    }
    return NotSentRebuildResult(tracked = tracked, evictedTags = evictedTags)
}

/** Reconciles cached [Alerts.MANY_KEY] state against the latest [android.app.NotificationManager.getActiveNotifications] snapshot. */
internal fun effectiveManyActive(
    cachedManyPosted: Boolean,
    snapshotSucceeded: Boolean,
    hasManyTag: Boolean,
): Boolean = if (snapshotSucceeded) hasManyTag else cachedManyPosted

/** Returns true when waiting alerts should collapse into or refresh [Alerts.MANY_KEY]. */
internal fun shouldPostManyAlert(
    newCount: Int,
    totalWaiting: Int,
    manyActive: Boolean,
    maxIndividual: Int = Alerts.MANY,
): Boolean = newCount > maxIndividual || (manyActive && totalWaiting > maxIndividual)

/** Shows the silent group summary only when more than one grouped news alert is active. */
internal fun shouldShowGroupSummary(activeChildCount: Int): Boolean = activeChildCount > 1

/** Cancels the group summary when at most one child remains and a summary exists, was posted, or snapshotting failed without multiple tracked children. */
internal fun shouldCancelGroupSummary(
    activeChildCount: Int,
    hasSummary: Boolean,
    summaryPosted: Boolean,
    snapshotFailed: Boolean,
    trackedChildCount: Int = activeChildCount,
): Boolean {
    if (activeChildCount > 1) return false
    if (snapshotFailed) return trackedChildCount <= 1 && summaryPosted
    return hasSummary || summaryPosted
}

/** Records a "Not sent" notification tag and returns any oldest tags evicted past [maxTracked]. */
internal fun recordNotSent(
    tracked: LinkedHashMap<String, String?>,
    tag: String,
    said: String?,
    maxTracked: Int,
): List<String> {
    tracked.remove(tag)
    tracked[tag] = said
    val evicted = ArrayList<String>()
    val it = tracked.entries.iterator()
    while (tracked.size > maxTracked && it.hasNext()) {
        evicted.add(it.next().key)
        it.remove()
    }
    return evicted
}

/** Removes and returns tracked "Not sent" tags matching [said], except [excludeTag]. */
internal fun takeNotSentForSaid(
    tracked: MutableMap<String, String?>,
    said: String,
    excludeTag: String? = null,
): List<String> {
    val removed = ArrayList<String>()
    val it = tracked.entries.iterator()
    while (it.hasNext()) {
        val (tag, tagSaid) = it.next()
        if (tagSaid == said && tag != excludeTag) {
            removed.add(tag)
            it.remove()
        }
    }
    return removed
}

/** Tracks [gen] in [pending] while invoking [launch], always removing [gen] if a [RuntimeException] is thrown. */
internal fun runTrackedStart(
    gen: Long,
    pending: MutableSet<Long>,
    launch: (Long) -> Unit,
    onFailure: (RuntimeException) -> Unit = {},
): Boolean {
    pending.add(gen)
    return try {
        launch(gen)
        true
    } catch (e: RuntimeException) {
        pending.remove(gen)
        onFailure(e)
        false
    }
}

/** Stands by again after the watch restarts or the app is updated. */
class Restart : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != Intent.ACTION_BOOT_COMPLETED && intent.action != Intent.ACTION_MY_PACKAGE_REPLACED) return
        if ((context.applicationContext as OrcaApp).hub.standing) WorkService.start(context)
    }
}

/** Looks in on Orca every quarter of an hour, the shortest wait Android allows. */
class CheckJob : JobService() {
    override fun onStartJob(params: JobParameters): Boolean =
        (application as OrcaApp).hub.check { jobFinished(params, false) }

    override fun onStopJob(params: JobParameters): Boolean {
        (application as OrcaApp).hub.cancelCheck()
        return false
    }

    companion object {
        private const val ID = 1
        private const val EVERY_MS = 15 * 60_000L

        /** Only in the last minutes of each quarter, or two looks could be half an hour apart. */
        private const val FLEX_MS = 5 * 60_000L

        fun schedule(context: Context) {
            val jobs = context.getSystemService(JobScheduler::class.java)
            val existing = jobs.getPendingJob(ID)
            val hasExpectedNetwork = existing?.requiredNetwork?.let { net ->
                matchesCheckJobNetwork(
                    hasInternet = net.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET),
                    hasValidated = net.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED),
                    hasNotMetered = net.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED),
                    hasNotRoaming = net.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_ROAMING),
                    hasNotCongested = net.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_CONGESTED),
                )
            } == true
            if (existing != null &&
                existing.isPeriodic &&
                existing.intervalMillis == EVERY_MS &&
                existing.flexMillis == FLEX_MS &&
                existing.isRequireBatteryNotLow &&
                hasExpectedNetwork
            ) {
                return
            }
            jobs.schedule(
                JobInfo.Builder(ID, ComponentName(context, CheckJob::class.java))
                    .setPeriodic(EVERY_MS, FLEX_MS)
                    .setPersisted(true)
                    .setRequiresBatteryNotLow(true)
                    .setRequiredNetwork(
                        NetworkRequest.Builder()
                            .addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
                            .build(),
                    )
                    .build(),
            )
        }
    }
}

internal fun matchesCheckJobNetwork(
    hasInternet: Boolean,
    hasValidated: Boolean,
    hasNotMetered: Boolean,
    hasNotRoaming: Boolean,
    hasNotCongested: Boolean,
): Boolean = hasInternet && !hasValidated && !hasNotMetered && !hasNotRoaming && !hasNotCongested
