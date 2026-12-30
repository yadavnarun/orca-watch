package dev.orcawatch.orca

import java.lang.reflect.Proxy
import java.security.MessageDigest
import java.util.Base64
import okhttp3.WebSocket
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class RelayTest {
    private val hostId = "AbCdEfGh_12345-6"
    private val httpsRoute = RelayRoute("https://director.example.com", "https://cell.example.com:8443", hostId)
    private val httpRoute = RelayRoute("http://127.0.0.1:8080", "http://[::1]:9090", hostId)

    @Test
    fun isOriginAcceptsValidHttpsAndConditionalHttpOrigins() {
        val validHttps = listOf(
            "https://relay.example.com",
            "https://relay.example.com:8443",
            "https://127.0.0.1:8443",
            "https://[::1]",
            "https://[::1]:8443",
        )
        for (url in validHttps) {
            assertTrue(url, RelayRoute.isOrigin(url, plain = false))
            assertTrue(url, RelayRoute.isOrigin(url, plain = true))
        }

        val validHttp = listOf(
            "http://relay.example.com",
            "http://127.0.0.1:8080",
            "http://[::1]:8080",
        )
        for (url in validHttp) {
            assertFalse(url, RelayRoute.isOrigin(url, plain = false))
            assertTrue(url, RelayRoute.isOrigin(url, plain = true))
        }
    }

    @Test
    fun isOriginRejectsUppercaseSchemesUserInfoPathsQueriesAndFragments() {
        val invalid = listOf(
            "HTTPS://relay.example.com",
            "HTTP://127.0.0.1:8080",
            "wss://relay.example.com",
            "https://user@relay.example.com",
            "https://user:pass@relay.example.com",
            "https://@relay.example.com",
            "https://relay.example.com/",
            "https://relay.example.com/path",
            "https://relay.example.com?q=1",
            "https://relay.example.com#frag",
        )
        for (url in invalid) {
            assertFalse(url, RelayRoute.isOrigin(url, plain = false))
            assertFalse(url, RelayRoute.isOrigin(url, plain = true))
        }
    }

    @Test
    fun isOriginRejectsInvalidPortsAndScopedIpv6() {
        val invalid = listOf(
            "https://relay.example.com:443",
            "https://relay.example.com:0",
            "https://relay.example.com:65536",
            "https://relay.example.com:2147483647",
            "https://relay.example.com:",
            "https://relay.example.com:080",
            "https://[::1%25eth0]:8443",
            "https://[::1%eth0]:8443",
            "",
            "not a url",
        )
        for (url in invalid) {
            assertFalse(url, RelayRoute.isOrigin(url, plain = false))
            assertFalse(url, RelayRoute.isOrigin(url, plain = true))
        }
    }

    @Test
    fun routeRoundTripsJson() {
        assertEquals(httpsRoute, RelayRoute.parse(httpsRoute.toJson(), plain = false))
        assertEquals(httpRoute, RelayRoute.parse(httpRoute.toJson(), plain = true))
        assertThrows(OrcaProtocolException::class.java) {
            RelayRoute.parse(httpRoute.toJson(), plain = false)
        }
    }

    @Test
    fun routeRejectsBadHostIdsAndUrls() {
        val badHostIds = listOf(
            "a".repeat(15),
            "a".repeat(17),
            "AbCdEfGh.12345-6",
            "AbCdEfGh 12345-6",
        )
        for (badId in badHostIds) {
            val json = JSONObject()
                .put("directorUrl", "https://director.example.com")
                .put("cellUrl", "https://cell.example.com")
                .put("relayHostId", badId)
            assertThrows(badId, OrcaProtocolException::class.java) { RelayRoute.parse(json, plain = false) }
        }

        val badUrls = listOf(
            "https://director.example.com/api",
            "https://director.example.com:0",
            "https://[::1%25eth0]:8443",
        )
        for (badUrl in badUrls) {
            val badDirector = JSONObject()
                .put("directorUrl", badUrl)
                .put("cellUrl", "https://cell.example.com")
                .put("relayHostId", hostId)
            assertThrows(badUrl, OrcaProtocolException::class.java) { RelayRoute.parse(badDirector, plain = false) }

            val badCell = JSONObject()
                .put("directorUrl", "https://director.example.com")
                .put("cellUrl", badUrl)
                .put("relayHostId", hostId)
            assertThrows(badUrl, OrcaProtocolException::class.java) { RelayRoute.parse(badCell, plain = false) }
        }
    }

    @Test
    fun relayPassHidesTokenHashesAndUpdatesWithCopy() {
        val secret = "super-secret-relay-token"
        val pass = RelayPass(httpsRoute, secret, 1_700_000_000_000L)
        assertFalse(pass.toString().contains(secret))

        val expectedHash = Base64.getUrlEncoder().withoutPadding()
            .encodeToString(MessageDigest.getInstance("SHA-256").digest(secret.toByteArray()))
        assertEquals(43, expectedHash.length)
        assertEquals(expectedHash, RelayPass.hashOf(secret))
        assertEquals(expectedHash, pass.hash)

        val updatedRoute = RelayRoute("https://director2.example.com", "https://cell2.example.com", hostId)
        val updated = pass.with(route = updatedRoute, expiresAt = 1_800_000_000_000L)
        assertEquals(updatedRoute, updated.route)
        assertEquals(1_800_000_000_000L, updated.expiresAt)
        assertEquals(secret, updated.token)
        assertEquals(expectedHash, updated.hash)

        val unchanged = pass.with()
        assertEquals(httpsRoute, unchanged.route)
        assertEquals(1_700_000_000_000L, unchanged.expiresAt)
        assertEquals(secret, unchanged.token)
    }

    @Test
    fun memoryRoundTripsFullAndEmptyState() {
        val pass = RelayPass(httpsRoute, "tok-123", 1_750_000_000_000L)
        val pending = RelayMemory.Pending("pend-tok", "watch-123")
        val prevHash = "prev-hash".padEnd(43, 'A')
        val original = RelayMemory(pass = pass, pending = pending, lastHash = prevHash)

        val parsed = RelayMemory.parse(original.toJson().toString(), plain = false)
        assertNotNull(parsed.pass)
        assertEquals(httpsRoute, parsed.pass?.route)
        assertEquals("tok-123", parsed.pass?.token)
        assertEquals(1_750_000_000_000L, parsed.pass?.expiresAt)
        assertNotNull(parsed.pending)
        assertEquals("pend-tok", parsed.pending?.token)
        assertEquals("watch-123", parsed.pending?.requestId)
        assertEquals(prevHash, parsed.lastHash)

        val empty = RelayMemory.parse(RelayMemory().toJson().toString(), plain = false)
        assertNull(empty.pass)
        assertNull(empty.pending)
        assertNull(empty.lastHash)
    }

    @Test
    fun memoryReturnsEmptyForEmptyOrCorruptJson() {
        for (raw in listOf("", "not json", "[]", "{bad")) {
            val parsed = RelayMemory.parse(raw, plain = true)
            assertNull(raw, parsed.pass)
            assertNull(raw, parsed.pending)
            assertNull(raw, parsed.lastHash)
        }
    }

    @Test
    fun memoryRejectsHttpPassWhenPlainIsFalse() {
        val savedHash = "saved-hash".padEnd(43, 'B')
        val memory = RelayMemory(
            pass = RelayPass(httpRoute, "tok-http", 1_750_000_000_000L),
            pending = RelayMemory.Pending("pend-tok", "watch-1"),
            lastHash = savedHash,
        )
        val raw = memory.toJson().toString()

        val strict = RelayMemory.parse(raw, plain = false)
        assertNull(strict.pass)
        assertEquals("pend-tok", strict.pending?.token)
        assertEquals("watch-1", strict.pending?.requestId)
        assertEquals(savedHash, strict.lastHash)

        val lenient = RelayMemory.parse(raw, plain = true)
        assertNotNull(lenient.pass)
        assertEquals(httpRoute, lenient.pass?.route)
    }

    @Test
    fun memoryDropsOnlyPendingWhenPendingIdIsMissingOrBlank() {
        val savedHash = "saved-hash".padEnd(43, 'B')
        val base = RelayMemory(
            pass = RelayPass(httpsRoute, "tok-ok", 1_750_000_000_000L),
            lastHash = savedHash,
        )
        val cases = listOf(
            base.toJson().put("pendingToken", "pend-tok"),
            base.toJson().put("pendingToken", "pend-tok").put("pendingId", ""),
            base.toJson().put("pendingToken", "pend-tok").put("pendingId", "   "),
        )
        for (json in cases) {
            val parsed = RelayMemory.parse(json.toString(), plain = false)
            assertNotNull(parsed.pass)
            assertEquals("tok-ok", parsed.pass?.token)
            assertNull(parsed.pending)
            assertEquals(savedHash, parsed.lastHash)
        }
    }

    @Test
    fun memoryPreservesLastHashAndPendingWhenPassIsCorrupt() {
        val keepHash = "keep-me".padEnd(43, 'C')
        val corruptCases = listOf(
            JSONObject()
                .put("token", "tok-bad-route")
                .put("expiresAt", 1_750_000_000_000L)
                .put("pendingToken", "pend-tok")
                .put("pendingId", "watch-9")
                .put("lastHash", keepHash),
            JSONObject()
                .put("route", httpsRoute.toJson().put("relayHostId", "short"))
                .put("token", "tok-bad-host")
                .put("expiresAt", 1_750_000_000_000L)
                .put("pendingToken", "pend-tok")
                .put("pendingId", "watch-9")
                .put("lastHash", keepHash),
            JSONObject()
                .put("route", httpsRoute.toJson())
                .put("token", "tok-bad-expiry")
                .put("expiresAt", "not-a-number")
                .put("pendingToken", "pend-tok")
                .put("pendingId", "watch-9")
                .put("lastHash", keepHash),
        )
        for (json in corruptCases) {
            val parsed = RelayMemory.parse(json.toString(), plain = false)
            assertNull(parsed.pass)
            assertEquals("pend-tok", parsed.pending?.token)
            assertEquals("watch-9", parsed.pending?.requestId)
            assertEquals(keepHash, parsed.lastHash)
        }
    }

    @Test
    fun isTransientRelayErrorMatchesTransportAndTimeoutMessages() {
        val transient = listOf(
            "Lost the connection",
            "Orca took too long to answer",
            "Request TIMEOUT while connecting",
            "Host is not reachable",
            "That computer isn't reachable right now",
            "Connection timed out",
        )
        for (why in transient) {
            assertTrue(why, isTransientRelayError(why))
        }

        val definitive = listOf(
            "Orca refused the request",
            "method_not_found",
            "Update Orca on this computer to use this",
            "Orca no longer accepts this watch",
            "unauthorized",
            "forbidden",
            "",
        )
        for (why in definitive) {
            assertFalse(why, isTransientRelayError(why))
        }
    }

    @Test
    fun relaySetupReadsFreshMemoryFromProviderAndDeduplicatesInFlightInstalls() {
        val posted = ArrayDeque<() -> Unit>()
        val client = OrcaClient(
            PairingOffer("ws://127.0.0.1:1", "tok", ByteArray(32) { 1 }),
            post = { posted.addLast(it) },
            onFailure = {},
        )
        val saved = ArrayList<RelayMemory>()
        var current = RelayMemory(lastHash = "initial-hash")
        val setup = RelaySetup(
            client = client,
            memoryProvider = { current },
            plain = true,
            save = { next ->
                saved += next
                current = next
            },
        )

        val firstErrors = ArrayList<String>()
        val secondErrors = ArrayList<String>()
        setup.turnOn(onError = { firstErrors += it }, onDone = {})
        assertEquals(1, saved.size)
        assertEquals(1, posted.size)
        val pendingToken = saved.single().pending?.token
        assertNotNull(pendingToken)

        // Second concurrent turnOn attaches to the in-flight install instead of overwriting pending.
        setup.turnOn(onError = { secondErrors += it }, onDone = {})
        assertEquals(1, saved.size)
        assertEquals(1, posted.size)

        while (posted.isNotEmpty()) posted.removeFirst().invoke()
        assertEquals(listOf("Lost the connection to Orca"), firstErrors)
        assertEquals(listOf("Lost the connection to Orca"), secondErrors)

        // External memory updates are observed on the next call via memoryProvider.
        val replacementPass = RelayPass(httpsRoute, "fresh-token", 1_900_000_000_000L)
        current = RelayMemory(pass = replacementPass, pending = null, lastHash = "updated-hash")
        val thirdErrors = ArrayList<String>()
        setup.turnOn(onError = { thirdErrors += it }, onDone = {})
        assertEquals(2, saved.size)
        assertEquals(replacementPass.token, saved.last().pass?.token)
        assertEquals("updated-hash", saved.last().lastHash)
        assertNotNull(saved.last().pending)
        while (posted.isNotEmpty()) posted.removeFirst().invoke()
        assertEquals(listOf("Lost the connection to Orca"), thirdErrors)
    }

    @Test
    fun relaySetupPreventsTurnOnWhileAwayRenewIsInFlightAndKeepsSnapshotConstructorWorking() {
        val posted = ArrayDeque<() -> Unit>()
        val client = OrcaClient(
            PairingOffer("ws://127.0.0.1:1", "tok", ByteArray(32) { 2 }),
            post = { posted.addLast(it) },
            onFailure = {},
        )
        val pass = RelayPass(httpsRoute, "tok-away", 1_900_000_000_000L)
        val saved = ArrayList<RelayMemory>()
        val setup = RelaySetup(client, RelayMemory(pass = pass, lastHash = "snap-hash"), plain = true) { saved += it }

        setup.renew(direct = false, now = 0L)
        assertEquals(1, posted.size)
        setup.renew(direct = false, now = 0L)
        assertEquals(1, posted.size)

        val blockedErrors = ArrayList<String>()
        setup.turnOn(onError = { blockedErrors += it }, onDone = {})
        assertEquals(1, blockedErrors.size)
        assertTrue(saved.isEmpty())

        while (posted.isNotEmpty()) posted.removeFirst().invoke()
        val afterErrors = ArrayList<String>()
        setup.turnOn(onError = { afterErrors += it }, onDone = {})
        assertEquals(1, saved.size)
        assertEquals("snap-hash", saved.single().lastHash)
        while (posted.isNotEmpty()) posted.removeFirst().invoke()
        assertEquals(listOf("Lost the connection to Orca"), afterErrors)
    }

    @Test
    fun provisionRefusalOnlyRetriesWithoutHashOnStaleHashErrors() {
        val client = OrcaClient(
            PairingOffer("ws://127.0.0.1:1", "tok", ByteArray(32) { 3 }),
            post = {},
            onFailure = {},
        )
        val pass = RelayPass(httpsRoute, "tok-current", 1_900_000_000_000L)
        val pending = RelayMemory.Pending("pend-tok", "watch-1")
        val initial = RelayMemory(pass = pass, pending = pending, lastHash = "old-hash")
        val saved = ArrayList<RelayMemory>()
        var current = initial
        val setup = RelaySetup(
            client = client,
            memoryProvider = { current },
            plain = true,
            save = { next ->
                saved += next
                current = next
            },
        )

        val nonHashRefusals = listOf(
            "unauthorized",
            "This action isn't allowed from the watch",
            "Rate limit exceeded",
            "Update Orca on this computer to use this",
            "Internal server error",
        )
        for (why in nonHashRefusals) {
            val errors = ArrayList<String>()
            var retried = false
            setup.handleProvisionRefused(
                replaces = "old-hash",
                why = why,
                onError = { errors += it },
                onRetryWithoutHash = { retried = true },
            )
            assertFalse(why, retried)
            assertEquals(why, listOf(why), errors)
            assertTrue(why, saved.isEmpty())
        }

        val staleHashErrors = listOf(
            "Credential conflict",
            "expectedCurrentHash mismatch",
            "Stale pass",
            "Token was ALREADY REPLACED",
        )
        for (why in staleHashErrors) {
            assertTrue(why, isStaleRelayHashError(why))
        }
        val conflictErrors = ArrayList<String>()
        var retriedOnConflict = false
        setup.handleProvisionRefused(
            replaces = "old-hash",
            why = "Credential conflict",
            onError = { conflictErrors += it },
            onRetryWithoutHash = { retriedOnConflict = true },
        )
        assertTrue(retriedOnConflict)
        assertTrue(conflictErrors.isEmpty())
        assertEquals(1, saved.size)
        assertNull(saved.single().pending)
        assertEquals(pass.token, saved.single().pass?.token)
        assertEquals("old-hash", saved.single().lastHash)

        // Transient refusal keeps pending and does not retry without hash.
        saved.clear()
        current = initial
        val transientErrors = ArrayList<String>()
        var retriedOnTransient = false
        setup.handleProvisionRefused(
            replaces = "old-hash",
            why = "Lost the connection",
            onError = { transientErrors += it },
            onRetryWithoutHash = { retriedOnTransient = true },
        )
        assertFalse(retriedOnTransient)
        assertEquals(listOf("Lost the connection"), transientErrors)
        assertTrue(saved.isEmpty())

        // Without replaces, non-transient refusal clears pending without retrying.
        val noReplaceErrors = ArrayList<String>()
        var retriedWithoutReplace = false
        setup.handleProvisionRefused(
            replaces = null,
            why = "Orca refused the request",
            onError = { noReplaceErrors += it },
            onRetryWithoutHash = { retriedWithoutReplace = true },
        )
        assertFalse(retriedWithoutReplace)
        assertEquals(listOf("Orca refused the request"), noReplaceErrors)
        assertEquals(1, saved.size)
        assertNull(saved.single().pending)
    }

    @Test
    fun finishSkipsSaveAndOnDoneWhenCanCommitIsFalse() {
        val client = OrcaClient(
            PairingOffer("ws://127.0.0.1:1", "tok", ByteArray(32) { 4 }),
            post = {},
            onFailure = {},
        )
        val pending = RelayMemory.Pending("pend-tok", "watch-2")
        val saved = ArrayList<RelayMemory>()
        var allowCommit = false
        val setup = RelaySetup(
            client = client,
            memoryProvider = { RelayMemory(pending = pending) },
            plain = true,
            save = { saved += it },
            canCommit = { allowCommit },
        )

        var done = false
        val errors = ArrayList<String>()
        setup.finish(
            httpsRoute,
            pending,
            1_900_000_000_000L,
            onError = { errors += it },
            onDone = { done = true },
        )
        assertFalse(done)
        assertEquals(listOf("Away access is off"), errors)
        assertTrue(saved.isEmpty())

        errors.clear()
        allowCommit = true
        setup.finish(
            httpsRoute,
            pending,
            1_900_000_000_000L,
            onError = { errors += it },
            onDone = { done = true },
        )
        assertTrue(done)
        assertTrue(errors.isEmpty())
        assertEquals(1, saved.size)
        assertEquals(pending.token, saved.single().pass?.token)
    }

    private fun createReadyFakeClient(post: (() -> Unit) -> Unit): Pair<OrcaClient, MutableMap<Any?, Any?>> {
        val hostKey = ClientKey.generate()
        val offer = PairingOffer("ws://127.0.0.1:1", "tok", hostKey.publicKey)
        val client = OrcaClient(offer, post = post, onFailure = {})
        val session = OrcaClient::class.java.getDeclaredField("session").apply { isAccessible = true }.get(client) as E2eeSession
        val hello = JSONObject(session.hello())
        val ready = JSONObject()
            .put("type", "e2ee_ready")
            .put("v", 2)
            .put("desktopPublicKeyB64", E2eeSession.b64(hostKey.publicKey))
            .put("clientNonceB64", hello.getString("clientNonceB64"))
            .put("desktopNonceB64", E2eeSession.b64(ByteArray(32) { 9 }))
            .put(
                "selection",
                JSONObject()
                    .put("framing", 2)
                    .put("payloadKinds", JSONArray(listOf("text", "binary")))
                    .put("cipher", E2eeSession.CIPHER),
            )
            .put(
                "context",
                JSONObject()
                    .put("protocol", "orca-mobile-e2ee")
                    .put("initiator", "mobile")
                    .put("responder", "desktop")
                    .put("transport", "direct"),
            )
        session.acceptReady(ready.toString())
        val ws = Proxy.newProxyInstance(
            WebSocket::class.java.classLoader,
            arrayOf(WebSocket::class.java),
        ) { _, method, _ ->
            when (method.name) {
                "send", "close" -> true
                "queueSize" -> 0L
                else -> null
            }
        } as WebSocket
        val stageClass = OrcaClient::class.java.declaredClasses.first { it.simpleName == "Stage" }
        val readyStage = checkNotNull(stageClass.enumConstants).first { (it as Enum<*>).name == "READY" }
        OrcaClient::class.java.getDeclaredField("socket").apply { isAccessible = true }.set(client, ws)
        OrcaClient::class.java.getDeclaredField("stage").apply { isAccessible = true }.set(client, readyStage)
        @Suppress("UNCHECKED_CAST")
        val replies = OrcaClient::class.java.getDeclaredField("replies").apply { isAccessible = true }.get(client) as MutableMap<Any?, Any?>
        return client to replies
    }

    @Test
    fun canCommitFlippingFalseMidInstallDrainsWaitersAndResetsFlags() {
        val posted = ArrayDeque<() -> Unit>()
        val (client, replies) = createReadyFakeClient(post = { posted.addLast(it) })
        try {
            var current = RelayMemory(lastHash = "initial-hash")
            val saved = ArrayList<RelayMemory>()
            var allowCommit = true
            val setup = RelaySetup(
                client = client,
                memoryProvider = { current },
                plain = true,
                save = { next ->
                    saved += next
                    current = next
                },
                canCommit = { allowCommit },
            )
            val installingField = RelaySetup::class.java.getDeclaredField("installing").apply { isAccessible = true }
            val inFlightField = RelaySetup::class.java.getDeclaredField("inFlight").apply { isAccessible = true }

            val firstErrors = ArrayList<String>()
            val secondErrors = ArrayList<String>()
            var firstDone = false
            var secondDone = false
            setup.turnOn(onError = { firstErrors += it }, onDone = { firstDone = true })
            setup.turnOn(onError = { secondErrors += it }, onDone = { secondDone = true })
            assertEquals(1, replies.size)
            assertTrue(installingField.getBoolean(setup))
            assertTrue(inFlightField.getBoolean(setup))

            // Flip canCommit to false while pairing.getEndpoints is in flight, then reply.
            allowCommit = false
            val firstReqId = checkNotNull(current.pending?.requestId)
            val firstReply = checkNotNull(replies.remove("watch-0"))
            val onResultField = firstReply.javaClass.getDeclaredField("onResult").apply { isAccessible = true }
            @Suppress("UNCHECKED_CAST")
            (onResultField.get(firstReply) as (JSONObject) -> Unit)(
                JSONObject()
                    .put("relay", httpsRoute.toJson())
                    .put(
                        "installStatus",
                        JSONObject()
                            .put("reqId", firstReqId)
                            .put("state", "committed")
                            .put("result", JSONObject().put("resumeExpiresAt", 1_900_000_000_000L)),
                    ),
            )
            while (posted.isNotEmpty()) posted.removeFirst().invoke()

            assertEquals(listOf("Away access is off"), firstErrors)
            assertEquals(listOf("Away access is off"), secondErrors)
            assertFalse(firstDone)
            assertFalse(secondDone)
            assertFalse(installingField.getBoolean(setup))
            assertFalse(inFlightField.getBoolean(setup))

            // Subsequent turnOn is not wedged and completes normally once canCommit is restored.
            allowCommit = true
            val thirdErrors = ArrayList<String>()
            var thirdDone = false
            setup.turnOn(onError = { thirdErrors += it }, onDone = { thirdDone = true })
            assertEquals(1, replies.size)
            val retryReqId = checkNotNull(current.pending?.requestId)
            val retryReply = checkNotNull(replies.remove("watch-1"))
            @Suppress("UNCHECKED_CAST")
            (onResultField.get(retryReply) as (JSONObject) -> Unit)(
                JSONObject()
                    .put("relay", httpsRoute.toJson())
                    .put(
                        "installStatus",
                        JSONObject()
                            .put("reqId", retryReqId)
                            .put("state", "committed")
                            .put("result", JSONObject().put("resumeExpiresAt", 1_900_000_000_000L)),
                    ),
            )
            while (posted.isNotEmpty()) posted.removeFirst().invoke()

            assertTrue(thirdErrors.isEmpty())
            assertTrue(thirdDone)
            assertNotNull(current.pass)
            assertFalse(installingField.getBoolean(setup))
            assertFalse(inFlightField.getBoolean(setup))
        } finally {
            client.close()
        }
    }

    @Test
    fun finishReportsErrorAndResetsFlagsWhenOnSaveReturnsFalse() {
        val posted = ArrayDeque<() -> Unit>()
        val (client, replies) = createReadyFakeClient(post = { posted.addLast(it) })
        try {
            var current = RelayMemory(lastHash = "initial-hash")
            var allowCommitSave = false
            val setup = RelaySetup(
                client = client,
                memoryProvider = { current },
                plain = true,
                save = { current = it },
                onSave = { next ->
                    if (next.pass != null && !allowCommitSave) {
                        false
                    } else {
                        current = next
                        true
                    }
                },
            )
            val installingField = RelaySetup::class.java.getDeclaredField("installing").apply { isAccessible = true }
            val inFlightField = RelaySetup::class.java.getDeclaredField("inFlight").apply { isAccessible = true }

            // Direct finish() failure resets flags and reports error without invoking onDone.
            val directPending = RelayMemory.Pending("direct-tok", "watch-direct")
            installingField.setBoolean(setup, true)
            inFlightField.setBoolean(setup, true)
            val directErrors = ArrayList<String>()
            var directDone = false
            setup.finish(
                httpsRoute,
                directPending,
                1_900_000_000_000L,
                onError = { directErrors += it },
                onDone = { directDone = true },
            )
            assertFalse(directDone)
            assertEquals(listOf("Could not save away access pass"), directErrors)
            assertNull(current.pass)
            assertFalse(installingField.getBoolean(setup))
            assertFalse(inFlightField.getBoolean(setup))

            // Concurrent turnOn waiters receive the save failure and flags reset so a retry succeeds.
            val firstErrors = ArrayList<String>()
            val secondErrors = ArrayList<String>()
            var firstDone = false
            var secondDone = false
            setup.turnOn(onError = { firstErrors += it }, onDone = { firstDone = true })
            setup.turnOn(onError = { secondErrors += it }, onDone = { secondDone = true })
            assertEquals(1, replies.size)
            val firstReqId = checkNotNull(current.pending?.requestId)
            val firstReply = checkNotNull(replies.remove("watch-0"))
            val onResultField = firstReply.javaClass.getDeclaredField("onResult").apply { isAccessible = true }
            fun committedFor(reqId: String): JSONObject = JSONObject()
                .put("relay", httpsRoute.toJson())
                .put(
                    "installStatus",
                    JSONObject()
                        .put("reqId", reqId)
                        .put("state", "committed")
                        .put("result", JSONObject().put("resumeExpiresAt", 1_900_000_000_000L)),
                )
            @Suppress("UNCHECKED_CAST")
            (onResultField.get(firstReply) as (JSONObject) -> Unit)(committedFor(firstReqId))
            while (posted.isNotEmpty()) posted.removeFirst().invoke()

            assertFalse(firstDone)
            assertFalse(secondDone)
            assertEquals(listOf("Could not save away access pass"), firstErrors)
            assertEquals(listOf("Could not save away access pass"), secondErrors)
            assertNull(current.pass)
            assertFalse(installingField.getBoolean(setup))
            assertFalse(inFlightField.getBoolean(setup))

            // Subsequent turnOn succeeds once onSave returns true.
            allowCommitSave = true
            val retryErrors = ArrayList<String>()
            var retryDone = false
            setup.turnOn(onError = { retryErrors += it }, onDone = { retryDone = true })
            assertEquals(1, replies.size)
            val retryReqId = checkNotNull(current.pending?.requestId)
            val retryReply = checkNotNull(replies.remove("watch-1"))
            @Suppress("UNCHECKED_CAST")
            (onResultField.get(retryReply) as (JSONObject) -> Unit)(committedFor(retryReqId))
            while (posted.isNotEmpty()) posted.removeFirst().invoke()

            assertTrue(retryErrors.isEmpty())
            assertTrue(retryDone)
            assertNotNull(current.pass)
            assertFalse(installingField.getBoolean(setup))
            assertFalse(inFlightField.getBoolean(setup))
        } finally {
            client.close()
        }
    }
}
