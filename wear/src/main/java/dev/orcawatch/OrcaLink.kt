package dev.orcawatch

import android.content.Context
import android.content.SharedPreferences
import android.content.pm.ApplicationInfo
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import dev.orcawatch.orca.Bot
import dev.orcawatch.orca.BotChat
import dev.orcawatch.orca.BotDirectory
import dev.orcawatch.orca.BotState
import dev.orcawatch.orca.CoderList
import dev.orcawatch.orca.Finder
import dev.orcawatch.orca.Host
import dev.orcawatch.orca.News
import dev.orcawatch.orca.OrcaClient
import dev.orcawatch.orca.OrcaProtocolException
import dev.orcawatch.orca.PairingOffer
import dev.orcawatch.orca.RelayMemory
import dev.orcawatch.orca.RelayPass
import dev.orcawatch.orca.RelaySetup
import java.io.File
import java.io.IOException
import java.net.Inet4Address
import java.net.URI
import java.net.URISyntaxException
import java.util.Locale
import kotlin.concurrent.thread
import org.json.JSONArray
import org.json.JSONException

/**
 * The watch's connection to Orca: over the home Wi-Fi, or through Orca's relay once the person has
 * turned that on. Use it, and hear from it, on the main thread.
 */
class OrcaLink(context: Context, private val onReady: () -> Unit, private val onChange: () -> Unit) {
    private val main = Handler(Looper.getMainLooper())
    private val connectivity = context.getSystemService(ConnectivityManager::class.java)
    private val settings = context.getSharedPreferences("orca", Context.MODE_PRIVATE)

    /** Holds the pairing link, put there over ADB with `run-as`. App-private and never backed up. */
    private val offerFile = File(context.filesDir, "pairing-link")
    private var cachedOfferEndpoint: String? = null
    private var offerEndpointLoaded = false

    /** Holds the pass to the relay, a secret like the pairing link. */
    private val relayFile = File(context.filesDir, "relay-pass")

    /** Only a test build may use a stand-in relay without TLS. */
    private val plain = context.applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE != 0
    private var relay = readRelay()
    private var relayVersion = 0
    private var relaySetupClient: OrcaClient? = null
    private var relaySetupVersion = -1
    private var cachedRelaySetup: RelaySetup? = null
    private var wifi: ConnectivityManager.NetworkCallback? = null
    private var activeNetwork: Network? = null
    private val availableWifi = LinkedHashSet<Network>()
    private val triedWifi = HashSet<Network>()
    private var client: OrcaClient? = null

    /** Changes on every close, so a late event from an old connection is dropped. */
    @Volatile
    private var generation = 0

    /** Null until connected. */
    var directory: BotDirectory? = null
        private set

    /** Kept between runs, so the bots are there the moment the app opens. */
    private var known: List<BotState> = readBots()
    private var lastSavedBotsJson: String? = null

    /** Kept between connections, so that each one asks only for what changed. */
    private val coderLists = HashMap<String?, CoderList>()

    /** Why there is no connection, when it failed. */
    var problem: String? = null
        private set

    val isPaired: Boolean get() = offerFile.exists()

    val bots: List<BotState> get() = directory?.bots ?: known
    /** Whether the watch may use the relay when home is out of reach. */
    val reachesFromAway: Boolean get() = relay.pass != null

    /** Connected through the relay now. */
    var isAway = false
        private set
    private var awayCellRetries = 0
    private var awayRetryPending = false

    /** Looking for the computer at a new address. */
    var searching = false
        private set
    private var searchedAtElapsed = 0L
    private var emptyScans = 0

    /** When Orca was last read cleanly, or 0 if not yet on this run. */
    var lastSyncedAt = 0L
        private set
    val connecting: Boolean get() = directory == null && problem == null

    /** Host and port of the paired computer at home (no secret token). */
    val homeAddress: String?
        get() {
            val paired = if (offerEndpointLoaded) cachedOfferEndpoint else readOfferEndpoint()
            val raw = paired?.let(::savedHome) ?: paired
            val uri = raw?.let { try { URI(it) } catch (_: URISyntaxException) { null } } ?: return null
            val host = uri.host ?: return null
            return if (uri.port > 0) "$host:${uri.port}" else host
        }

    /** The bot last looked at, shown first. */
    var lastBot: String?
        get() = safeStringPref(settings, LAST_BOT)
        set(value) = settings.edit().putString(LAST_BOT, value).apply()

    /** Sends what was heard by itself, and listens again after each reply. */
    var handsFree: Boolean
        get() = safeBooleanPref(settings, HANDS_FREE, false)
        set(value) = settings.edit().putBoolean(HANDS_FREE, value).apply()

    /** Stays connected with the screen off, to alert the moment something waits. */
    var instant: Boolean
        get() = safeBooleanPref(settings, INSTANT, false)
        set(value) = settings.edit().putBoolean(INSTANT, value).apply()

    /** Speaks replies and questions automatically; tapping the small character always reads on demand. */
    var speakReplies: Boolean
        get() = safeBooleanPref(settings, SPEAK_REPLIES, true)
        set(value) = settings.edit().putBoolean(SPEAK_REPLIES, value).apply()

    /** Drops any current connection and searches fresh for Orca. */
    fun reconnect() {
        close()
        open(searchAgain = true)
    }

    /** [searchAgain] looks for a computer that moved even if that was tried only just now. */
    fun open(searchAgain: Boolean = false) {
        if (wifi != null || client != null || awayRetryPending) return
        problem = null
        awayCellRetries = 0
        triedWifi.clear()
        if (searchAgain) {
            searchedAtElapsed = 0L
            emptyScans = 0
        }
        if (!offerFile.exists()) {
            cachedOfferEndpoint = null
            offerEndpointLoaded = true
            return stop("Not paired with Orca yet")
        }
        val offer = try {
            PairingOffer.parse(offerFile.readText())
        } catch (e: OrcaProtocolException) {
            cachedOfferEndpoint = null
            offerEndpointLoaded = true
            return stop(e.message.orEmpty())
        } catch (_: IOException) {
            cachedOfferEndpoint = null
            offerEndpointLoaded = true
            return stop("Could not read pairing link")
        }
        cachedOfferEndpoint = offer.endpoint
        offerEndpointLoaded = true
        val callback = object : ConnectivityManager.NetworkCallback() {
            private fun onCallbackMain(work: () -> Unit) {
                val self = this
                main.post { if (wifi === self) work() }
            }

            override fun onAvailable(network: Network) = onCallbackMain {
                availableWifi.add(network)
                if (client == null) connectHome(offer, network, forGeneration(generation))
            }

            override fun onUnavailable() = onCallbackMain {
                // Android automatically unregisters a timed requestNetwork callback when it expires.
                wifi = null
                activeNetwork = null
                availableWifi.clear()
                triedWifi.clear()
                relay.pass?.let { connectAway(offer, it, forGeneration(generation)) } ?: stop("No Wi-Fi. Turn on Wi-Fi on the watch.")
            }

            override fun onLost(network: Network) = onCallbackMain {
                availableWifi.remove(network)
                triedWifi.remove(network)
                if (isAway) return@onCallbackMain
                if (activeNetwork == null || network != activeNetwork) return@onCallbackMain
                activeNetwork = null
                val next = availableWifi.firstOrNull { it !in triedWifi }
                val pass = relay.pass
                if (next == null && pass == null) {
                    Log.i(TAG, "home Wi-Fi lost")
                    client?.close(abrupt = true)
                    client = null
                    stop("Lost Wi-Fi connection")
                    return@onCallbackMain
                }
                Log.i(TAG, if (next != null) "home Wi-Fi lost; failing over to next Wi-Fi" else "home Wi-Fi lost")
                generation++
                client?.close(abrupt = true)
                client = null
                clearRelaySetup()
                known = bots
                directory = null
                searching = false
                val nextMain = forGeneration(generation)
                if (next != null) {
                    searchedAtElapsed = 0L
                    connectHome(offer, next, nextMain)
                } else if (pass != null) {
                    connectAway(offer, pass, nextMain)
                }
                onChange()
            }
        }
        wifi = callback
        val request = NetworkRequest.Builder()
            .addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
            .removeCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
            .build()
        try {
            connectivity.requestNetwork(request, callback, if (relay.pass == null) WIFI_TIMEOUT_MS else QUICK_WIFI_MS)
        } catch (e: RuntimeException) {
            Log.w(TAG, "wifi request failed: ${e.javaClass.simpleName}")
            wifi = null
            availableWifi.clear()
            triedWifi.clear()
            activeNetwork = null
            relay.pass?.let { connectAway(offer, it, forGeneration(generation)) } ?: stop("Could not request Wi-Fi")
        }
    }

    private fun forGeneration(gen: Int): (() -> Unit) -> Unit = { work ->
        main.post { if (gen == generation) work() }
    }

    private fun connectHome(offer: PairingOffer, network: Network, onMain: (() -> Unit) -> Unit) {
        activeNetwork = network
        triedWifi.add(network)
        // Where it was last found, if the router has moved it since pairing.
        dialHome(offer, savedHome(offer.endpoint) ?: offer.endpoint, network, emptySet(), retried = false, onMain)
    }

    private fun savedHome(offerEndpoint: String): String? =
        safeStringPref(settings, HOME_AT)?.takeIf { safeStringPref(settings, HOME_FOR) == offerEndpoint }

    /** [tried] are addresses that turned out not to be it; while searching, one that fails leads to the next. */
    private fun dialHome(
        offer: PairingOffer,
        endpoint: String,
        network: Network,
        tried: Set<String>,
        retried: Boolean,
        onMain: (() -> Unit) -> Unit,
    ) {
        val pass = relay.pass
        val current = generation
        val onFailure: (String) -> Unit = { why ->
            when {
                directory != null -> stop(why)
                !shouldRetryHomeOrScan(why) -> stop(why)
                // Waking Wear OS Wi-Fi from doze can fail the first socket transiently; retry the saved host once before scanning.
                !searching && tried.isEmpty() && !retried -> {
                    Log.i(TAG, "retrying saved home address")
                    main.postDelayed({ if (current == generation) dialHome(offer, endpoint, network, tried, retried = true, onMain) }, RETRY_HOME_MS)
                }
                searching || searchedAtElapsed == 0L || SystemClock.elapsedRealtime() - searchedAtElapsed >= searchBackoffMs(emptyScans - 1) ->
                    search(offer, endpoint, network, tried, why, onMain)
                else -> notHome(offer, why, onMain)
            }
        }
        connect(OrcaClient(offer.at(endpoint), onMain, onFailure, network.socketFactory, connectMs = if (pass == null) HOME_MS else QUICK_HOME_MS), away = false) {
            searching = false
            emptyScans = 0
            searchedAtElapsed = 0L
            triedWifi.clear()
            triedWifi.add(network)
            settings.edit().putString(HOME_AT, endpoint).putString(HOME_FOR, offer.endpoint).apply()
        }
    }

    private fun notHome(offer: PairingOffer, why: String, onMain: (() -> Unit) -> Unit) {
        val next = availableWifi.firstOrNull { it != activeNetwork && it !in triedWifi }
        if (next != null) {
            Log.i(TAG, "home not found on Wi-Fi; failing over to next Wi-Fi")
            generation++
            client?.close(abrupt = true)
            client = null
            clearRelaySetup()
            known = bots
            directory = null
            searching = false
            searchedAtElapsed = 0L
            connectHome(offer, next, forGeneration(generation))
            onChange()
            return
        }
        searching = false
        relay.pass?.let { connectAway(offer, it, onMain) } ?: stop(why)
    }

    private fun search(offer: PairingOffer, last: String, network: Network, tried: Set<String>, why: String, onMain: (() -> Unit) -> Unit) {
        val old = try {
            URI(last)
        } catch (_: URISyntaxException) {
            return notHome(offer, why, onMain)
        }
        val host = old.host ?: return notHome(offer, why, onMain)
        val scheme = old.scheme?.lowercase() ?: return notHome(offer, why, onMain)
        val port = when {
            old.port in 1..65535 -> old.port
            old.port == -1 && scheme == "wss" -> 443
            old.port == -1 && scheme == "ws" -> 80
            else -> return notHome(offer, why, onMain)
        }
        val here = connectivity.getLinkProperties(network)?.linkAddresses?.find { it.address is Inet4Address }
        val done = tried + host
        val places = here?.let { Finder.places(it.address.hostAddress.orEmpty(), it.prefixLength, host) }.orEmpty() - done
        if (places.isEmpty() || done.size > MOST_TRIED) return notHome(offer, why, onMain)
        searching = true
        searchedAtElapsed = SystemClock.elapsedRealtime().coerceAtLeast(1L)
        val current = generation
        Log.i(TAG, "looking for the computer")
        onChange()
        thread {
            val found = Finder.find(places, port, network.socketFactory, cancelled = { current != generation })
            onMain {
                if (found == null) {
                    emptyScans = (emptyScans + 1).coerceAtMost(MAX_EMPTY_SCANS)
                    notHome(offer, why, onMain)
                } else {
                    emptyScans = 0
                    dialHome(offer, "$scheme://$found:$port", network, done, retried = true, onMain)
                }
            }
        }
    }

    /** Over whatever reaches the internet: any Wi-Fi, or the phone's connection over Bluetooth. */
    private fun connectAway(offer: PairingOffer, pass: RelayPass, onMain: (() -> Unit) -> Unit) {
        // Wi-Fi was only held for the computer at home.
        clearWifi()
        val failGen = generation
        val onFailure: (String) -> Unit = { why ->
            if (failGen == generation) {
                when (val action = awayFailureAction(why, awayAllowed = relay.pass != null, cellRetries = awayCellRetries)) {
                    is AwayFailureAction.Stop -> stop(action.reason)
                    is AwayFailureAction.RetryCell -> {
                        Log.i(TAG, "relay moved host; re-resolving cell (attempt ${action.nextAttempt}/$MAX_AWAY_CELL_RETRIES)")
                        val nextGen = ++generation
                        awayCellRetries = action.nextAttempt
                        awayRetryPending = true
                        client?.close(abrupt = true)
                        client = null
                        clearRelaySetup()
                        known = bots
                        directory = null
                        searching = false
                        isAway = true
                        onChange()
                        if (nextGen == generation) {
                            main.postDelayed(
                                {
                                    if (nextGen != generation) return@postDelayed
                                    awayRetryPending = false
                                    val freshPass = relay.pass
                                    if (freshPass == null) {
                                        stop("Away access is off")
                                        return@postDelayed
                                    }
                                    connectAway(offer, freshPass, forGeneration(nextGen))
                                },
                                action.delayMs,
                            )
                        }
                    }
                }
            }
        }
        connect(OrcaClient(offer, onMain, onFailure, pass = pass), away = true)
    }

    private fun connect(next: OrcaClient, away: Boolean, onDone: () -> Unit = {}) {
        val prev = client
        if (prev != null && prev !== next) {
            prev.close(abrupt = true)
            clearRelaySetup()
        }
        client = next
        isAway = away
        next.connect {
            awayCellRetries = 0
            onDone()
            directory = BotDirectory(next, known, coderLists) {
                known = bots
                val currentDir = directory
                if (currentDir?.loading == false) {
                    if (currentDir.problems.isEmpty()) lastSyncedAt = System.currentTimeMillis()
                    saveBots()
                }
                onChange()
            }
            Log.i(TAG, if (away) "connected through the relay" else "connected")
            relaySetup(next).renew(direct = !away, now = System.currentTimeMillis())
            onReady()
        }
    }

    fun news(
        initialEpoch: String? = null,
        initialSeq: Long? = null,
        onCursor: (String?, Long?) -> Unit = { _, _ -> },
        onNews: () -> Unit,
    ): News? = client?.let {
        News(it, onNews, initialEpoch, initialSeq, onCursor)
    }

    fun chat(bot: Bot, onChange: (BotChat) -> Unit): BotChat? = client?.let { BotChat(it, bot, onChange) }

    /** Lets the watch reach this Orca from anywhere. Orca must be near for this, on the same Wi-Fi. */
    fun allowAway(onError: (String) -> Unit, onDone: () -> Unit) {
        val near = client?.takeIf { directory != null && !isAway } ?: return onError("Do this at home, connected to Orca")
        relaySetup(near).turnOn(onError, onDone)
    }

    /** Throws the pass away. Nothing else has it, so the relay lets nobody in with it any more. */
    fun forbidAway() {
        relayVersion++
        val saved = remember(RelayMemory(lastHash = relay.pass?.hash ?: relay.lastHash))
        if (!saved) {
            Log.w(TAG, "could not clear away access pass")
            if (isAway) stop("Could not turn off away access")
            return
        }
        if (isAway) stop("Away access is off")
    }

    private fun relaySetup(client: OrcaClient): RelaySetup {
        val current = cachedRelaySetup
        if (current != null && relaySetupClient === client && relaySetupVersion == relayVersion) return current
        val version = relayVersion
        return RelaySetup(
            client = client,
            memoryProvider = { relay },
            plain = plain,
            save = { nextMemory ->
                if (relayVersion == version) remember(nextMemory)
            },
            canCommit = { version == relayVersion },
            onSave = { nextMemory ->
                if (relayVersion == version) remember(nextMemory) else false
            },
        ).also {
            relaySetupClient = client
            relaySetupVersion = version
            cachedRelaySetup = it
        }
    }

    private fun clearRelaySetup() {
        relaySetupClient = null
        relaySetupVersion = -1
        cachedRelaySetup = null
    }

    private fun remember(memory: RelayMemory): Boolean {
        // Written whole and then moved, so a crash can't leave half a pass.
        val next = File(relayFile.path + ".new")
        return try {
            next.writeText(memory.toJson().toString())
            if (!next.renameTo(relayFile)) {
                next.delete()
                Log.w(TAG, "could not save relay state")
                false
            } else {
                relay = memory
                true
            }
        } catch (e: IOException) {
            next.delete()
            Log.w(TAG, "could not save relay state: ${e.javaClass.simpleName}")
            false
        }
    }

    private fun clearWifi() {
        activeNetwork = null
        availableWifi.clear()
        triedWifi.clear()
        val cb = wifi ?: return
        wifi = null
        try {
            connectivity.unregisterNetworkCallback(cb)
        } catch (_: IllegalArgumentException) {
            // Already unregistered by Android (e.g. timed request expiry).
        }
    }

    private fun readOfferEndpoint(): String? {
        val endpoint = if (offerFile.exists()) {
            try {
                PairingOffer.parse(offerFile.readText()).endpoint
            } catch (_: OrcaProtocolException) {
                null
            } catch (_: IOException) {
                null
            }
        } else {
            null
        }
        cachedOfferEndpoint = endpoint
        offerEndpointLoaded = true
        return endpoint
    }

    private fun readRelay(): RelayMemory = if (!relayFile.exists()) {
        RelayMemory()
    } else {
        try {
            RelayMemory.parse(relayFile.readText(), plain)
        } catch (e: Exception) {
            Log.w(TAG, "saved relay unreadable: ${e.javaClass.simpleName}")
            RelayMemory()
        }
    }

    fun close() {
        generation++
        main.removeCallbacksAndMessages(null)
        client?.close()
        client = null
        clearRelaySetup()
        isAway = false
        awayCellRetries = 0
        awayRetryPending = false
        searching = false
        known = bots
        directory = null
        clearWifi()
    }

    private fun saveBots() {
        val encoded = JSONArray(known.map { (bot) ->
            bot.toJson().put("host", bot.host.id).put("hostName", bot.host.name).put("hostCan", JSONArray(bot.host.capabilities))
        }).toString()
        val previous = lastSavedBotsJson ?: safeStringPref(settings, BOTS).also { lastSavedBotsJson = it }
        if (encoded == previous) return
        lastSavedBotsJson = encoded
        settings.edit().putString(BOTS, encoded).apply()
    }

    private fun readBots(): List<BotState> {
        val list = try {
            JSONArray(safeStringPref(settings, BOTS, "[]") ?: "[]")
        } catch (e: JSONException) {
            Log.w(TAG, "saved bots unreadable: ${e.javaClass.simpleName}")
            return emptyList()
        }
        return (0 until list.length()).mapNotNull { i ->
            try {
                val json = list.getJSONObject(i)
                val can = json.getJSONArray("hostCan")
                val host = Host(if (json.isNull("host")) null else json.getString("host"), json.getString("hostName"), (0 until can.length()).map(can::getString).toSet())
                BotState(Bot.parse(json, host))
            } catch (e: JSONException) {
                Log.w(TAG, "saved bot[$i] unreadable: ${e.javaClass.simpleName}")
                null
            }
        }
    }

    private fun stop(why: String) {
        Log.w(TAG, "stopped: $why")
        close()
        problem = why
        onChange()
    }

    private companion object {
        const val TAG = "OrcaWatch"
        const val LAST_BOT = "lastBot"
        const val BOTS = "bots"
        const val HANDS_FREE = "handsFree"
        const val INSTANT = "instant"
        const val SPEAK_REPLIES = "speakReplies"
        const val HOME_AT = "homeAt"
        const val HOME_FOR = "homeFor"
        const val MOST_TRIED = 5
        const val WIFI_TIMEOUT_MS = 15_000
        const val HOME_MS = 10_000L
        const val RETRY_HOME_MS = 1_200L

        /** With the relay to fall back on, there is no need to wait long for home. */
        const val QUICK_WIFI_MS = 6_000
        const val QUICK_HOME_MS = 2_500L
    }
}

private const val SEARCH_AGAIN_MS = 5 * 60_000L
private const val MAX_BACKOFF_SHIFT = 3
private const val MAX_EMPTY_SCANS = 4

/** Reads a boolean preference, returning [default] if the stored value has an unexpected type. */
internal fun safeBooleanPref(prefs: SharedPreferences, key: String, default: Boolean): Boolean = try {
    prefs.getBoolean(key, default)
} catch (_: ClassCastException) {
    default
}

/** Returns false when a disconnect message reflects auth, sign-out, or protocol refusal that retrying/scanning cannot fix. */
internal fun shouldRetryHomeOrScan(why: String): Boolean {
    val lower = why.lowercase(Locale.ROOT)
    return "no longer accepts" !in lower &&
        "signed out" !in lower &&
        "update orca" !in lower &&
        "away access has ended" !in lower
}

internal const val MAX_AWAY_CELL_RETRIES = 2
internal const val AWAY_CELL_RETRY_MS = 500L
internal const val RELAY_MOVED_EXHAUSTED = "Orca moved to another relay. Try again."

internal sealed class AwayFailureAction {
    data class RetryCell(val nextAttempt: Int, val delayMs: Long) : AwayFailureAction()
    data class Stop(val reason: String) : AwayFailureAction()
}

/** Decides whether a relay disconnect triggers a bounded cell re-resolve or terminates the connection. */
internal fun awayFailureAction(
    why: String,
    awayAllowed: Boolean,
    cellRetries: Int,
): AwayFailureAction {
    if (why != OrcaClient.RELAY_MOVED) return AwayFailureAction.Stop(why)
    if (!awayAllowed) return AwayFailureAction.Stop("Away access is off")
    if (cellRetries >= MAX_AWAY_CELL_RETRIES) return AwayFailureAction.Stop(RELAY_MOVED_EXHAUSTED)
    val nextAttempt = cellRetries + 1
    val delayMs = if (nextAttempt == 1) AWAY_CELL_RETRY_MS else AWAY_CELL_RETRY_MS * 3
    return AwayFailureAction.RetryCell(nextAttempt = nextAttempt, delayMs = delayMs)
}

/** Exponential backoff between empty LAN scans: 5m, 10m, 20m, 40m (capped). */
internal fun searchBackoffMs(step: Int): Long =
    SEARCH_AGAIN_MS shl step.coerceIn(0, MAX_BACKOFF_SHIFT)
