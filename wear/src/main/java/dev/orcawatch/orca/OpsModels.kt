package dev.orcawatch.orca

import org.json.JSONObject
import java.time.Instant

/** Capability advertised by desktop hosts allowing mobile clients to read/update SSH-managed servers. */
const val MANAGED_SERVER_MOBILE = "managedServer.mobile.v1"

/** Capability advertised by desktop hosts allowing mobile clients to keep orchestration workers open. */
const val WORKER_KEEP_OPEN = "orchestration.worker-keep-open.v1"

/** SSH-managed runtime host entry parsed from Orca's `mobileRelay.hosts.list`. */
data class ManagedServerHost(
    val environmentId: String,
    val hostId: String,
    val label: String,
    val available: Boolean,
) {
    companion object {
        private const val RUNTIME_HOST_PREFIX = "runtime:"

        fun parse(json: JSONObject): ManagedServerHost? {
            if (json.optionalBoolean("managedOverSsh") != true) return null
            val hostId = json.trimmedText("hostId") ?: return null
            if (!hostId.startsWith(RUNTIME_HOST_PREFIX)) return null
            val environmentId = hostId.removePrefix(RUNTIME_HOST_PREFIX).trim()
            if (environmentId.isEmpty()) return null
            val label = json.trimmedText("label") ?: environmentId
            val health = json.trimmedText("health")
            val relay = json.trimmedText("relay")
            val available = health == "available" || (health == null && relay == "ready")
            return ManagedServerHost(
                environmentId = environmentId,
                hostId = hostId,
                label = label,
                available = available,
            )
        }
    }
}

/** Status snapshot parsed from Orca's `managedServer.status` (`OrcadManagedRuntimeStatus`). */
data class ManagedServerStatus(
    val environmentId: String,
    val sshTargetId: String? = null,
    val activeVersion: String? = null,
    val previousVersion: String? = null,
    val rollbackAvailable: Boolean = false,
    val hasRecovery: Boolean = false,
    val hasMigration: Boolean = false,
    val terminalCount: Int? = null,
    val activeAppVersion: String? = null,
    val availableUpdateVersion: String? = null,
    val deferredReason: String? = null,
) {
    /** True when no recovery/migration is pending and either an available update version or deferred update exists. */
    val offersUpdate: Boolean
        get() = !hasRecovery && !hasMigration && (availableUpdateVersion != null || deferredReason != null)

    val summaryLabel: String
        get() = when {
            hasRecovery -> "Recovery pending"
            hasMigration -> "Migration pending"
            availableUpdateVersion != null -> "Update $availableUpdateVersion"
            deferredReason != null -> "Update deferred"
            activeAppVersion != null -> "Up to date · $activeAppVersion"
            activeVersion != null -> "Up to date · $activeVersion"
            else -> "Status unknown"
        }

    companion object {
        fun parse(json: JSONObject): ManagedServerStatus? {
            val environmentId = json.trimmedText("environmentId") ?: return null
            val terminals = json.optJSONObject("terminals")
            val liveSessions = terminals?.optionalInt("liveSessions")?.takeIf { it >= 0 }
            val liveRelays = terminals?.optionalInt("liveRelays")?.takeIf { it >= 0 } ?: 0
            val terminalCount = liveSessions?.let { (it - liveRelays).coerceAtLeast(0) }
            val deferredUpdate = json.optJSONObject("deferredUpdate")
            return ManagedServerStatus(
                environmentId = environmentId,
                sshTargetId = json.trimmedText("sshTargetId"),
                activeVersion = json.trimmedText("activeVersion"),
                previousVersion = json.trimmedText("previousVersion"),
                rollbackAvailable = json.optionalBoolean("rollbackAvailable") ?: false,
                hasRecovery = json.hasActiveState("recovery"),
                hasMigration = json.hasActiveState("migration"),
                terminalCount = terminalCount,
                activeAppVersion = json.trimmedText("activeAppVersion"),
                availableUpdateVersion = json.trimmedText("availableUpdate"),
                deferredReason = deferredUpdate?.trimmedText("reason"),
            )
        }
    }
}

/** Confirmation kind required before retrying a deferred `managedServer.update` with `pastLiveTerminals`. */
enum class ManagedServerDeferralConfirm { COUNTED, UNCOUNTED }

/** Result parsed from Orca's `managedServer.update` (`OrcadManagedDeployResult`). */
sealed interface ManagedServerUpdateOutcome {
    data class Applied(
        val outcome: String,
        val activeVersion: String?,
    ) : ManagedServerUpdateOutcome

    data class Deferred(
        val candidateVersion: String?,
        val code: String?,
        val reason: String?,
        val forceable: Boolean,
        val liveTerminalCount: Int?,
    ) : ManagedServerUpdateOutcome {
        /** Returns the confirmation kind for "Update anyway", or null when force cannot pass this deferral. */
        fun anywayConfirmation(): ManagedServerDeferralConfirm? {
            if (!forceable) return null
            return when (code) {
                "orcad_update_terminals_running" -> ManagedServerDeferralConfirm.COUNTED
                "orcad_update_terminal_census_unavailable",
                "orcad_update_daemon_protocol_unverifiable",
                -> ManagedServerDeferralConfirm.UNCOUNTED
                else -> null
            }
        }
    }

    companion object {
        private val APPLIED_OUTCOMES = setOf("created", "updated", "already-current")

        fun parse(json: JSONObject): ManagedServerUpdateOutcome? {
            val outcome = json.trimmedText("outcome") ?: return null
            return when {
                outcome in APPLIED_OUTCOMES -> Applied(
                    outcome = outcome,
                    activeVersion = json.trimmedText("activeVersion"),
                )
                outcome == "deferred" -> Deferred(
                    candidateVersion = json.trimmedText("candidateVersion"),
                    code = json.trimmedText("code"),
                    reason = json.trimmedText("reason"),
                    forceable = json.optionalBoolean("forceable") ?: false,
                    liveTerminalCount = json.optionalInt("liveTerminals")?.takeIf { it >= 0 },
                )
                else -> null
            }
        }
    }
}

/**
 * Builds mobile-safe params for `managedServer.update`.
 * Never emits `force` or `endInProcessTerminals`, which Orca refuses from mobile callers.
 */
fun managedServerUpdateParams(
    selector: String,
    pastLiveTerminals: Boolean = false,
    incumbentVersion: String? = null,
    uncounted: Boolean = false,
): JSONObject {
    val cleanSelector = selector.trim()
    require(cleanSelector.isNotEmpty()) { "Managed server selector cannot be empty" }
    val params = JSONObject().put("selector", cleanSelector)
    if (pastLiveTerminals) {
        val past = JSONObject().put(
            "incumbentVersion",
            incumbentVersion?.trim()?.ifEmpty { null } ?: JSONObject.NULL,
        )
        if (uncounted) past.put("uncounted", true)
        params.put("pastLiveTerminals", past)
    }
    return params
}

/** Auto-close state parsed from Orca's `orchestration.workerAutoClose` / `workerKeepOpen` (`{ autoClose }`). */
data class WorkerAutoCloseState(
    val keepOpen: Boolean,
    val active: Boolean,
    val label: String,
    val closesAtMs: Long? = null,
) {
    /** Returns a live countdown label relative to [nowMs] when `closesAtMs` is known. */
    fun labelAt(nowMs: Long): String {
        if (keepOpen) return "Kept open"
        val target = closesAtMs ?: return label
        val remainingSec = (target - nowMs) / 1000L
        if (remainingSec <= 0L) return "Auto-closing soon"
        val mins = remainingSec / 60L
        val secs = remainingSec % 60L
        return if (mins > 0L) "Auto-closing in ${mins}m ${secs}s" else "Auto-closing in ${secs}s"
    }

    companion object {
        fun parse(json: JSONObject): WorkerAutoCloseState? {
            val autoClose = json.optJSONObject("autoClose") ?: return null
            val kept = autoClose.optionalBoolean("kept") ?: return null
            if (kept) {
                return WorkerAutoCloseState(
                    keepOpen = true,
                    active = false,
                    label = "Kept open",
                )
            }
            val closesAt = autoClose.trimmedText("closesAt")
            val closesAtMs = closesAt?.let {
                runCatching { Instant.parse(it).toEpochMilli() }.getOrNull()
            }
            return WorkerAutoCloseState(
                keepOpen = false,
                active = true,
                label = if (closesAt != null) "Auto-closing" else "Auto-close on",
                closesAtMs = closesAtMs,
            )
        }
    }
}

/** Foreground process snapshot parsed from Orca's `terminal.inspectProcess` (`{ process: { ... } }`). */
data class TerminalProcessInfo(
    val command: String?,
    val pid: Int?,
    val childCount: Int,
    val children: List<String>,
    val summaryLabel: String,
    val pgid: Int? = null,
) {
    companion object {
        fun parse(json: JSONObject): TerminalProcessInfo? {
            val process = json.optJSONObject("process") ?: return null
            val observation = process.optJSONObject("foregroundObservation")
            val evidence = process.optJSONObject("foregroundProcessEvidence")
            val fence = evidence?.optJSONObject("fence")

            val command = process.trimmedText("foregroundProcess")
                ?: observation?.trimmedText("processName")
                ?: evidence?.trimmedText("processName")

            val pid = fence?.optJSONObject("process")?.optionalInt("pid")?.takeIf { it > 0 }
                ?: fence?.optionalInt("shellPid")?.takeIf { it > 0 }
                ?: fence?.optionalInt("rootProcessId")?.takeIf { it > 0 }
            val pgid = observation?.optionalInt("foregroundPgid")?.takeIf { it > 0 }
                ?: fence?.optionalInt("foregroundPgid")?.takeIf { it > 0 }

            val rawChildren = process.optJSONArray("foregroundCommandLines")
            val children = buildList {
                if (rawChildren != null) {
                    for (i in 0 until rawChildren.length()) {
                        val line = (rawChildren.opt(i) as? String)?.trim()?.ifEmpty { null }
                        if (line != null) add(line)
                    }
                }
            }
            val childCount = children.size
            val hasChildren = process.trimmedText("childProcessEvidence") == "children" ||
                process.optionalBoolean("hasChildProcesses") == true
            val unverifiable = process.trimmedText("verdict") == "unverifiable"
            val idle = process.optionalBoolean("idleShellProven") == true ||
                process.trimmedText("runningWork") == "idle"

            val summaryLabel = when {
                unverifiable -> "Unverifiable"
                command != null && childCount == 1 -> "$command · 1 child"
                command != null && childCount > 1 -> "$command · $childCount children"
                command != null && hasChildren -> "$command · has children"
                command != null && pid != null -> "$command · PID $pid"
                command != null && pgid != null -> "$command · PGID $pgid"
                command != null -> command
                idle -> "Idle"
                else -> "Unknown process"
            }

            return TerminalProcessInfo(
                command = command,
                pid = pid,
                childCount = childCount,
                children = children,
                summaryLabel = summaryLabel,
                pgid = pgid,
            )
        }
    }
}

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

private fun JSONObject.hasActiveState(name: String): Boolean {
    val raw = opt(name) ?: return false
    return when {
        raw === JSONObject.NULL -> false
        raw is Boolean -> raw
        raw is String -> raw.isNotBlank()
        else -> true
    }
}
