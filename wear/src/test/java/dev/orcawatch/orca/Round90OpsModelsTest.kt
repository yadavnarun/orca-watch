package dev.orcawatch.orca

import org.json.JSONArray
import org.json.JSONObject
import java.time.Instant
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class Round90OpsModelsTest {
    private fun keysOf(json: JSONObject): Set<String> = json.keys().asSequence().toSet()

    @Test
    fun managedServerMobileCapabilityMatchesOrcaContract() {
        assertEquals("managedServer.mobile.v1", MANAGED_SERVER_MOBILE)
        assertEquals("orchestration.worker-keep-open.v1", WORKER_KEEP_OPEN)
    }

    @Test
    fun managedServerHostParsesValidEntriesAndRejectsInvalidOnes() {
        val available = ManagedServerHost.parse(
            JSONObject(
                """{"hostId":"runtime:env-1","label":" Prod Box ","managedOverSsh":true,"health":"available","relay":"unavailable"}""",
            ),
        )
        assertEquals(
            ManagedServerHost(environmentId = "env-1", hostId = "runtime:env-1", label = "Prod Box", available = true),
            available,
        )

        val relayReadyNoHealth = ManagedServerHost.parse(
            JSONObject(
                """{"hostId":"runtime: env-2 ","managedOverSsh":true,"relay":"ready"}""",
            ),
        )
        assertEquals(
            ManagedServerHost(environmentId = "env-2", hostId = "runtime: env-2", label = "env-2", available = true),
            relayReadyNoHealth,
        )

        val unavailableHealthWinsOverReadyRelay = ManagedServerHost.parse(
            JSONObject(
                """{"hostId":"runtime:env-3","label":"Staging","managedOverSsh":true,"health":"unavailable","relay":"ready"}""",
            ),
        )
        assertEquals(
            ManagedServerHost(environmentId = "env-3", hostId = "runtime:env-3", label = "Staging", available = false),
            unavailableHealthWinsOverReadyRelay,
        )

        val missingHealthAndRelay = ManagedServerHost.parse(
            JSONObject("""{"hostId":"runtime:env-4","managedOverSsh":true}"""),
        )
        assertEquals(false, missingHealthAndRelay?.available)

        assertNull(ManagedServerHost.parse(JSONObject("""{"hostId":"runtime:env-1","managedOverSsh":false,"health":"available"}""")))
        assertNull(ManagedServerHost.parse(JSONObject("""{"hostId":"runtime:env-1","health":"available"}""")))
        assertNull(ManagedServerHost.parse(JSONObject("""{"hostId":"runtime:env-1","managedOverSsh":"true","health":"available"}""")))
        assertNull(ManagedServerHost.parse(JSONObject("""{"hostId":"local:env-1","managedOverSsh":true,"health":"available"}""")))
        assertNull(ManagedServerHost.parse(JSONObject("""{"hostId":"runtime:   ","managedOverSsh":true,"health":"available"}""")))
        assertNull(ManagedServerHost.parse(JSONObject("""{"managedOverSsh":true,"health":"available"}""")))
    }

    @Test
    fun managedServerStatusParsesReadyUpdateAndSubtractsLiveRelays() {
        val status = ManagedServerStatus.parse(
            JSONObject(
                """
                {
                  "environmentId": "env-prod",
                  "sshTargetId": "ssh-1",
                  "activeVersion": "0.1.0+abc",
                  "previousVersion": "0.0.9+prev",
                  "rollbackAvailable": true,
                  "recovery": null,
                  "migration": null,
                  "terminals": {
                    "liveSessions": 5,
                    "startedSinceActivation": 2,
                    "daemonProtocolVersion": 3,
                    "liveRelays": 2
                  },
                  "deferredUpdate": null,
                  "activeAppVersion": "1.4.0",
                  "availableUpdate": "1.5.0"
                }
                """.trimIndent(),
            ),
        )

        assertNotNull(status)
        status!!
        assertEquals("env-prod", status.environmentId)
        assertEquals("ssh-1", status.sshTargetId)
        assertEquals("0.1.0+abc", status.activeVersion)
        assertEquals("0.0.9+prev", status.previousVersion)
        assertTrue(status.rollbackAvailable)
        assertFalse(status.hasRecovery)
        assertFalse(status.hasMigration)
        assertEquals(3, status.terminalCount)
        assertEquals("1.4.0", status.activeAppVersion)
        assertEquals("1.5.0", status.availableUpdateVersion)
        assertNull(status.deferredReason)
        assertTrue(status.offersUpdate)
        assertEquals("Update 1.5.0", status.summaryLabel)
    }

    @Test
    fun managedServerStatusBlocksOffersUpdateForRecoveryMigrationOrMissingVersion() {
        val withRecovery = ManagedServerStatus.parse(
            JSONObject(
                """
                {
                  "environmentId": "env-1",
                  "recovery": { "operation": "activate", "phase": "prepared", "version": "1.5.0", "startedAt": "2026-12-30T00:00:00Z" },
                  "migration": null,
                  "availableUpdate": "1.5.0"
                }
                """.trimIndent(),
            ),
        )!!
        assertTrue(withRecovery.hasRecovery)
        assertFalse(withRecovery.hasMigration)
        assertFalse(withRecovery.offersUpdate)
        assertEquals("Recovery pending", withRecovery.summaryLabel)

        val withMigration = ManagedServerStatus.parse(
            JSONObject(
                """
                {
                  "environmentId": "env-1",
                  "recovery": null,
                  "migration": { "migrationId": "mig-1", "phase": "copying", "startedAt": "2026-12-30T00:00:00Z" },
                  "availableUpdate": "1.5.0"
                }
                """.trimIndent(),
            ),
        )!!
        assertFalse(withMigration.hasRecovery)
        assertTrue(withMigration.hasMigration)
        assertFalse(withMigration.offersUpdate)
        assertEquals("Migration pending", withMigration.summaryLabel)

        val deferredOnly = ManagedServerStatus.parse(
            JSONObject(
                """
                {
                  "environmentId": "env-1",
                  "recovery": null,
                  "migration": null,
                  "availableUpdate": null,
                  "deferredUpdate": {
                    "outcome": "deferred",
                    "candidateVersion": "1.5.0",
                    "code": "orcad_update_terminals_running",
                    "reason": "2 live terminals running",
                    "deferredAt": "2026-12-30T00:00:00Z"
                  }
                }
                """.trimIndent(),
            ),
        )!!
        assertNull(deferredOnly.availableUpdateVersion)
        assertEquals("2 live terminals running", deferredOnly.deferredReason)
        assertTrue(deferredOnly.offersUpdate)
        assertEquals("Update deferred", deferredOnly.summaryLabel)

        val deferredWithRecovery = ManagedServerStatus.parse(
            JSONObject(
                """
                {
                  "environmentId": "env-1",
                  "recovery": "pending",
                  "deferredUpdate": { "reason": "2 live terminals running" }
                }
                """.trimIndent(),
            ),
        )!!
        assertFalse(deferredWithRecovery.offersUpdate)
        assertEquals("Recovery pending", deferredWithRecovery.summaryLabel)

        val failClosedString = ManagedServerStatus.parse(
            JSONObject(
                """{"environmentId":"env-1","recovery":"pending","migration":false,"availableUpdate":"1.5.0"}""",
            ),
        )!!
        assertTrue(failClosedString.hasRecovery)
        assertFalse(failClosedString.hasMigration)
        assertFalse(failClosedString.offersUpdate)

        val blankRecoveryAndMigration = ManagedServerStatus.parse(
            JSONObject(
                """{"environmentId":"env-1","recovery":"   ","migration":"","availableUpdate":"1.5.0"}""",
            ),
        )!!
        assertFalse(blankRecoveryAndMigration.hasRecovery)
        assertFalse(blankRecoveryAndMigration.hasMigration)
        assertTrue(blankRecoveryAndMigration.offersUpdate)
    }

    @Test
    fun managedServerStatusHandlesTerminalCensusEdgeCasesAndSummaryFallbacks() {
        val unverifiable = ManagedServerStatus.parse(
            JSONObject(
                """
                {
                  "environmentId": "env-1",
                  "activeAppVersion": "1.4.0",
                  "activeVersion": "0.1.0+abc",
                  "rollbackAvailable": "yes",
                  "terminals": { "liveSessions": null, "startedSinceActivation": null, "daemonProtocolVersion": null }
                }
                """.trimIndent(),
            ),
        )!!
        assertNull(unverifiable.terminalCount)
        assertFalse(unverifiable.rollbackAvailable)
        assertEquals("Up to date · 1.4.0", unverifiable.summaryLabel)

        val clamped = ManagedServerStatus.parse(
            JSONObject(
                """
                {
                  "environmentId": "env-2",
                  "activeVersion": "0.1.0+xyz",
                  "terminals": { "liveSessions": 1, "liveRelays": 4 }
                }
                """.trimIndent(),
            ),
        )!!
        assertEquals(0, clamped.terminalCount)
        assertEquals("Up to date · 0.1.0+xyz", clamped.summaryLabel)

        val negativeSessions = ManagedServerStatus.parse(
            JSONObject("""{"environmentId":"env-3","terminals":{"liveSessions":-1,"liveRelays":-2}}"""),
        )!!
        assertNull(negativeSessions.terminalCount)
        assertEquals("Status unknown", negativeSessions.summaryLabel)

        val negativeRelays = ManagedServerStatus.parse(
            JSONObject("""{"environmentId":"env-4","terminals":{"liveSessions":3,"liveRelays":-2}}"""),
        )!!
        assertEquals(3, negativeRelays.terminalCount)

        assertNull(ManagedServerStatus.parse(JSONObject("{}")))
        assertNull(ManagedServerStatus.parse(JSONObject("""{"environmentId":"   "}""")))
    }

    @Test
    fun managedServerUpdateOutcomeParsesAppliedDeferredAndRejectsUnknown() {
        for (kind in listOf("created", "updated", "already-current")) {
            val parsed = ManagedServerUpdateOutcome.parse(
                JSONObject("""{"outcome":"$kind","activeVersion":"0.2.0+build"}"""),
            )
            assertEquals(ManagedServerUpdateOutcome.Applied(kind, "0.2.0+build"), parsed)
        }

        val deferred = ManagedServerUpdateOutcome.parse(
            JSONObject(
                """
                {
                  "outcome": "deferred",
                  "candidateVersion": "0.3.0+cand",
                  "code": "orcad_update_terminals_running",
                  "reason": "2 live terminals",
                  "forceable": true,
                  "liveTerminals": 2
                }
                """.trimIndent(),
            ),
        )
        assertEquals(
            ManagedServerUpdateOutcome.Deferred(
                candidateVersion = "0.3.0+cand",
                code = "orcad_update_terminals_running",
                reason = "2 live terminals",
                forceable = true,
                liveTerminalCount = 2,
            ),
            deferred,
        )

        val minimalDeferred = ManagedServerUpdateOutcome.parse(
            JSONObject("""{"outcome":"deferred","liveTerminals":-3}"""),
        )
        assertEquals(
            ManagedServerUpdateOutcome.Deferred(
                candidateVersion = null,
                code = null,
                reason = null,
                forceable = false,
                liveTerminalCount = null,
            ),
            minimalDeferred,
        )

        assertNull(ManagedServerUpdateOutcome.parse(JSONObject("{}")))
        assertNull(ManagedServerUpdateOutcome.parse(JSONObject("""{"outcome":"rolled-back"}""")))
        assertNull(ManagedServerUpdateOutcome.parse(JSONObject("""{"outcome":"   "}""")))
    }

    @Test
    fun deferredAnywayConfirmationMatchesOrcaContract() {
        fun deferred(code: String?, forceable: Boolean) = ManagedServerUpdateOutcome.Deferred(
            candidateVersion = "1.5.0",
            code = code,
            reason = "blocked",
            forceable = forceable,
            liveTerminalCount = 2,
        )

        assertEquals(
            ManagedServerDeferralConfirm.COUNTED,
            deferred("orcad_update_terminals_running", forceable = true).anywayConfirmation(),
        )
        assertEquals(
            ManagedServerDeferralConfirm.UNCOUNTED,
            deferred("orcad_update_terminal_census_unavailable", forceable = true).anywayConfirmation(),
        )
        assertEquals(
            ManagedServerDeferralConfirm.UNCOUNTED,
            deferred("orcad_update_daemon_protocol_unverifiable", forceable = true).anywayConfirmation(),
        )
        assertNull(deferred("orcad_update_chats_running", forceable = true).anywayConfirmation())
        assertNull(deferred("orcad_update_chats_uncounted", forceable = true).anywayConfirmation())
        assertNull(deferred("orcad_update_terminals_running", forceable = false).anywayConfirmation())
        assertNull(deferred("orcad_update_terminal_census_unavailable", forceable = false).anywayConfirmation())
        assertNull(deferred("orcad_update_daemon_protocol_unverifiable", forceable = false).anywayConfirmation())
        assertNull(deferred("some_other_code", forceable = true).anywayConfirmation())
        assertNull(deferred(null, forceable = true).anywayConfirmation())
    }

    @Test
    fun managedServerUpdateParamsNeverSetsForceOrEndInProcessTerminals() {
        val plain = managedServerUpdateParams(
            selector = "  env-prod  ",
            pastLiveTerminals = false,
            incumbentVersion = "0.1.0+a",
            uncounted = true,
        )
        assertEquals(setOf("selector"), keysOf(plain))
        assertEquals("env-prod", plain.getString("selector"))
        assertFalse(plain.has("force"))
        assertFalse(plain.has("endInProcessTerminals"))
        assertFalse(plain.has("pastLiveTerminals"))

        val counted = managedServerUpdateParams(
            selector = "env-prod",
            pastLiveTerminals = true,
            incumbentVersion = "0.1.0+a",
            uncounted = false,
        )
        assertEquals(setOf("selector", "pastLiveTerminals"), keysOf(counted))
        val countedPast = counted.getJSONObject("pastLiveTerminals")
        assertEquals(setOf("incumbentVersion"), keysOf(countedPast))
        assertEquals("0.1.0+a", countedPast.getString("incumbentVersion"))
        assertFalse(countedPast.has("uncounted"))
        assertFalse(counted.has("force"))
        assertFalse(counted.has("endInProcessTerminals"))

        val uncounted = managedServerUpdateParams(
            selector = "env-prod",
            pastLiveTerminals = true,
            incumbentVersion = null,
            uncounted = true,
        )
        val uncountedPast = uncounted.getJSONObject("pastLiveTerminals")
        assertEquals(setOf("incumbentVersion", "uncounted"), keysOf(uncountedPast))
        assertTrue(uncountedPast.has("incumbentVersion"))
        assertTrue(uncountedPast.isNull("incumbentVersion"))
        assertTrue(uncountedPast.getBoolean("uncounted"))
        assertFalse(uncounted.has("force"))
        assertFalse(uncounted.has("endInProcessTerminals"))

        val blankIncumbent = managedServerUpdateParams(
            selector = "env-prod",
            pastLiveTerminals = true,
            incumbentVersion = "   ",
        )
        assertTrue(blankIncumbent.getJSONObject("pastLiveTerminals").isNull("incumbentVersion"))
    }

    @Test(expected = IllegalArgumentException::class)
    fun managedServerUpdateParamsRejectsBlankSelector() {
        managedServerUpdateParams("   ")
    }

    @Test
    fun workerAutoCloseStateParsesRealOrcaShapes() {
        assertNull(WorkerAutoCloseState.parse(JSONObject("{}")))
        assertNull(WorkerAutoCloseState.parse(JSONObject("""{"autoClose":null}""")))
        assertNull(WorkerAutoCloseState.parse(JSONObject("""{"autoClose":"bad"}""")))
        assertNull(WorkerAutoCloseState.parse(JSONObject("""{"autoClose":{}}""")))
        assertNull(WorkerAutoCloseState.parse(JSONObject("""{"autoClose":{"kept":"yes"}}""")))

        val kept = WorkerAutoCloseState.parse(JSONObject("""{"autoClose":{"kept":true}}"""))
        assertEquals(WorkerAutoCloseState(keepOpen = true, active = false, label = "Kept open"), kept)
        assertEquals("Kept open", kept!!.labelAt(1_000L))

        val closesAtIso = "2026-12-30T01:00:00.000Z"
        val closesAtMs = Instant.parse(closesAtIso).toEpochMilli()
        val closing = WorkerAutoCloseState.parse(
            JSONObject(
                """
                {
                  "autoClose": {
                    "kept": false,
                    "closesAt": "$closesAtIso",
                    "boundTo": { "paneKey": "p-1", "worktreeId": "w-1", "name": "worker", "agent": "claude" }
                  }
                }
                """.trimIndent(),
            ),
        )
        assertEquals(
            WorkerAutoCloseState(
                keepOpen = false,
                active = true,
                label = "Auto-closing",
                closesAtMs = closesAtMs,
            ),
            closing,
        )
        assertEquals("Auto-closing in 2m 5s", closing!!.labelAt(closesAtMs - 125_000L))
        assertEquals("Auto-closing in 45s", closing.labelAt(closesAtMs - 45_000L))
        assertEquals("Auto-closing soon", closing.labelAt(closesAtMs))
        assertEquals("Auto-closing soon", closing.labelAt(closesAtMs + 5_000L))

        val malformedClosesAt = WorkerAutoCloseState.parse(
            JSONObject("""{"autoClose":{"kept":false,"closesAt":"not-a-timestamp"}}"""),
        )!!
        assertNull(malformedClosesAt.closesAtMs)
        assertEquals("Auto-closing", malformedClosesAt.labelAt(closesAtMs))

        val running = WorkerAutoCloseState.parse(
            JSONObject("""{"autoClose":{"kept":false,"closesAt":null}}"""),
        )
        assertEquals(
            WorkerAutoCloseState(keepOpen = false, active = true, label = "Auto-close on"),
            running,
        )
        assertEquals("Auto-close on", running!!.labelAt(closesAtMs))
    }

    @Test
    fun terminalProcessInfoParsesRealOrcaProcessEnvelope() {
        assertNull(TerminalProcessInfo.parse(JSONObject("{}")))
        assertNull(TerminalProcessInfo.parse(JSONObject("""{"process":null}""")))
        assertNull(TerminalProcessInfo.parse(JSONObject("""{"process":"claude"}""")))

        val posix = TerminalProcessInfo.parse(
            JSONObject(
                """
                {
                  "process": {
                    "foregroundProcess": "claude",
                    "hasChildProcesses": true,
                    "childProcessEvidence": "children",
                    "foregroundCommandLines": ["claude --resume", "  ", 42, "node mcp.js"],
                    "foregroundProcessEvidence": {
                      "verdict": "live",
                      "processName": "claude",
                      "fence": {
                        "platform": "posix",
                        "shellPid": 1200,
                        "foregroundPgid": 4321,
                        "process": { "pid": 4321, "startTime": "12345" }
                      }
                    }
                  }
                }
                """.trimIndent(),
            ),
        )!!
        assertEquals("claude", posix.command)
        assertEquals(4321, posix.pid)
        assertEquals(4321, posix.pgid)
        assertEquals(2, posix.childCount)
        assertEquals(listOf("claude --resume", "node mcp.js"), posix.children)
        assertEquals("claude · 2 children", posix.summaryLabel)

        val posixShellOnly = TerminalProcessInfo.parse(
            JSONObject(
                """
                {
                  "process": {
                    "foregroundProcess": "zsh",
                    "hasChildProcesses": false,
                    "foregroundCommandLines": ["zsh -l"],
                    "foregroundProcessEvidence": {
                      "verdict": "live",
                      "processName": "zsh",
                      "fence": { "platform": "posix", "shellPid": 900, "foregroundPgid": 900 }
                    }
                  }
                }
                """.trimIndent(),
            ),
        )!!
        assertEquals(900, posixShellOnly.pid)
        assertEquals(1, posixShellOnly.childCount)
        assertEquals("zsh · 1 child", posixShellOnly.summaryLabel)

        val windows = TerminalProcessInfo.parse(
            JSONObject(
                """
                {
                  "process": {
                    "foregroundProcess": "node.exe",
                    "hasChildProcesses": true,
                    "foregroundProcessEvidence": {
                      "verdict": "live",
                      "fence": { "platform": "windows", "rootProcessId": 7777 }
                    }
                  }
                }
                """.trimIndent(),
            ),
        )!!
        assertEquals("node.exe", windows.command)
        assertEquals(7777, windows.pid)
        assertEquals(0, windows.childCount)
        assertEquals(emptyList<String>(), windows.children)
        assertEquals("node.exe · has children", windows.summaryLabel)

        val observationFallback = TerminalProcessInfo.parse(
            JSONObject(
                """
                {
                  "process": {
                    "foregroundProcess": null,
                    "hasChildProcesses": false,
                    "foregroundObservation": {
                      "verdict": "observed",
                      "processName": "vim",
                      "foregroundPgid": 555
                    }
                  }
                }
                """.trimIndent(),
            ),
        )!!
        assertEquals("vim", observationFallback.command)
        assertNull(observationFallback.pid)
        assertEquals(555, observationFallback.pgid)
        assertEquals("vim · PGID 555", observationFallback.summaryLabel)

        val pidTakesPrecedenceOverPgid = TerminalProcessInfo.parse(
            JSONObject(
                """
                {
                  "process": {
                    "foregroundProcess": "node",
                    "hasChildProcesses": false,
                    "foregroundObservation": { "foregroundPgid": 888 },
                    "foregroundProcessEvidence": { "fence": { "shellPid": 123 } }
                  }
                }
                """.trimIndent(),
            ),
        )!!
        assertEquals(123, pidTakesPrecedenceOverPgid.pid)
        assertEquals(888, pidTakesPrecedenceOverPgid.pgid)
        assertEquals("node · PID 123", pidTakesPrecedenceOverPgid.summaryLabel)

        val fencePgidFallback = TerminalProcessInfo.parse(
            JSONObject(
                """
                {
                  "process": {
                    "foregroundProcess": "python",
                    "hasChildProcesses": false,
                    "foregroundProcessEvidence": {
                      "fence": { "platform": "posix", "foregroundPgid": 741 }
                    }
                  }
                }
                """.trimIndent(),
            ),
        )!!
        assertNull(fencePgidFallback.pid)
        assertEquals(741, fencePgidFallback.pgid)
        assertEquals("python · PGID 741", fencePgidFallback.summaryLabel)

        val observationPgidWinsOverFence = TerminalProcessInfo.parse(
            JSONObject(
                """
                {
                  "process": {
                    "foregroundProcess": "ruby",
                    "hasChildProcesses": false,
                    "foregroundObservation": { "foregroundPgid": 321 },
                    "foregroundProcessEvidence": { "fence": { "foregroundPgid": 654 } }
                  }
                }
                """.trimIndent(),
            ),
        )!!
        assertEquals(321, observationPgidWinsOverFence.pgid)

        val nonPositiveFencePgidIgnored = TerminalProcessInfo.parse(
            JSONObject(
                """
                {
                  "process": {
                    "foregroundProcess": "bash",
                    "hasChildProcesses": false,
                    "foregroundProcessEvidence": { "fence": { "foregroundPgid": 0 } }
                  }
                }
                """.trimIndent(),
            ),
        )!!
        assertNull(nonPositiveFencePgidIgnored.pgid)
        assertEquals("bash", nonPositiveFencePgidIgnored.summaryLabel)

        val unverifiable = TerminalProcessInfo.parse(
            JSONObject(
                """
                {
                  "process": {
                    "foregroundProcess": null,
                    "hasChildProcesses": false,
                    "verdict": "unverifiable",
                    "reason": "timeout"
                  }
                }
                """.trimIndent(),
            ),
        )!!
        assertNull(unverifiable.command)
        assertNull(unverifiable.pid)
        assertEquals("Unverifiable", unverifiable.summaryLabel)

        val idle = TerminalProcessInfo.parse(
            JSONObject(
                """{"process":{"foregroundProcess":null,"hasChildProcesses":false,"idleShellProven":true}}""",
            ),
        )!!
        assertEquals("Idle", idle.summaryLabel)

        val unknownAndBadPid = TerminalProcessInfo.parse(
            JSONObject()
                .put(
                    "process",
                    JSONObject()
                        .put("foregroundCommandLines", JSONArray())
                        .put(
                            "foregroundObservation",
                            JSONObject().put("foregroundPgid", 0),
                        ),
                ),
        )!!
        assertNull(unknownAndBadPid.command)
        assertNull(unknownAndBadPid.pid)
        assertNull(unknownAndBadPid.pgid)
        assertEquals(0, unknownAndBadPid.childCount)
        assertEquals("Unknown process", unknownAndBadPid.summaryLabel)
    }
}
