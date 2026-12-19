package com.screenai.assistant.sched

import android.accessibilityservice.AccessibilityService
import android.content.Context
import android.content.Intent
import android.os.PowerManager
import com.screenai.assistant.Prefs
import com.screenai.assistant.Speaker
import com.screenai.assistant.ai.AiRouter
import com.screenai.assistant.ai.NetState
import com.screenai.assistant.control.ControlService
import com.screenai.assistant.control.FastPath
import com.screenai.assistant.control.closeAppsViaRecents
import com.screenai.assistant.control.isLocked
import com.screenai.assistant.control.sendPromptToApp
import com.screenai.assistant.control.unlockIfNeeded
import com.screenai.assistant.control.waitForResponseComplete
import com.screenai.assistant.local.LocalEngine
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/**
 * The unattended 7-step lifecycle. Steps 1-4 run in the `try`; steps 5-7 ALWAYS run in `finally { withContext(NonCancellable) }`,
 * even after a failure, a timeout or a cancellation:
 *
 *  1 Wake the screen          2 Unlock (swipe, PIN or password)      3 Mobile data ON (only when Wi-Fi isn't already working)
 *  4 Cloud Gemini + the task, inside a 120 s data-safety watchdog
 *  5 Close the opened app(s)  6 Mobile data OFF (3 verified tries)    7 Log the run, hide overlays, lock the phone
 */
object ScheduledRunner {
    /** Hard cap on step 4, so mobile data can never stay on for long. */
    private const val DATA_WATCHDOG_MS = 120_000L

    private class Outcome(val status: String, val summary: String)

    suspend fun run(ctx: Context, cfg: ScheduledAgentManager.Config, status: (String) -> Unit): String {
        val app = ctx.applicationContext
        val startedAt = System.currentTimeMillis()
        val steps = ArrayList<String>()
        fun note(s: String) { steps.add(s); status(s) }

        if (cfg.prompt.isBlank()) return "No prompt is set."
        if (ControlService.isBlockedPackage(cfg.pkg)) return "Refused: ${cfg.pkg} looks like a banking or payment app."
        val svc0 = ControlService.instance
            ?: return "ProtoAI control (Accessibility) is off, so I can't operate the phone. Turn it on in Settings > Accessibility."

        var runStatus = "ERROR"
        var summary = "Did not finish."
        var wasDataTurnedOnByAgent = false
        var dataStatus = "untouched"
        var lockedOut = false
        var aiLoaded = false
        val closed = ArrayList<String>()
        val pm = app.getSystemService(Context.POWER_SERVICE) as PowerManager
        @Suppress("DEPRECATION")
        val cpuLock: PowerManager.WakeLock? = try {
            val l = try {
                pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK or PowerManager.ACQUIRE_CAUSES_WAKEUP, "ProtoAI:sched7")
            } catch (t: Throwable) {
                pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "ProtoAI:sched7")
            }
            l.acquire(10 * 60_000L)
            l
        } catch (t: Throwable) {
            null
        }
        ControlService.openedPackages.clear()

        try {
            // ---------------------------------------------------------------- 1. turn the screen on
            note("1/7 Waking the screen…")
            repeat(2) { attempt ->
                if (!pm.isInteractive) {
                    try {
                        app.startActivity(Intent(app, WakeActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                    } catch (t: Throwable) {
                        // blocked background launch: the full-screen notification of the service covers it
                    }
                    withTimeoutOrNull(if (attempt == 0) 6000L else 4000L) { while (!pm.isInteractive) delay(200L) }
                }
            }
            if (!pm.isInteractive) {
                summary = "The screen would not turn on."
                return steps.joinToString(" > ") + "\nStopped: $summary"
            }
            delay(700L) // WakeActivity closes itself after 400 ms; the unlock swipe then waits another 500 ms

            // ---------------------------------------------------------------- 2. unlock (PIN keypad or alphanumeric password)
            if (cfg.unlock && svc0.isLocked()) {
                note("2/7 Unlocking…")
                var ok = svc0.unlockIfNeeded()
                if (!ok) {
                    delay(1500L)
                    // one retry only, so a wrong credential can't lock the phone out
                    ok = if (svc0.isLocked()) svc0.unlockIfNeeded() else true
                }
                if (!ok || svc0.isLocked()) {
                    lockedOut = true
                    summary = "Couldn't unlock. Use a Swipe lock, or save your PIN/password in Settings (Lock screen credential) and run Calibrate & test. Patterns and fingerprints can't be automated."
                    return steps.joinToString(" > ") + "\nStopped: $summary"
                }
            }
            val svc = ControlService.instance ?: return steps.joinToString(" > ") + "\nAccessibility was switched off mid-run."

            // ---------------------------------------------------------------- 3. mobile data ON (FastPath + local-AI fallback)
            if (cfg.toggleData) {
                if (NetState.hasValidatedInternet(app)) {
                    wasDataTurnedOnByAgent = false
                    dataStatus = "Wi-Fi used, data untouched"
                    note("3/7 Wi-Fi already works, leaving mobile data alone.")
                } else if (NetState.isMobileDataEnabled(app) == true) {
                    wasDataTurnedOnByAgent = false
                    dataStatus = "was already on, left on"
                    note("3/7 Mobile data was already on.")
                } else {
                    note("3/7 Turning mobile data on…")
                    val ok = FastPath.setMobileData(svc, true)
                    wasDataTurnedOnByAgent = true // even if unconfirmed: step 6 must switch it off again
                    dataStatus = if (ok) "on during run" else "on (unconfirmed)"
                    note(if (ok) "Data is on." else "Couldn't confirm data (continuing).")
                }
            }

            // ---------------------------------------------------------------- 4. real internet check, cloud Gemini, run the task
            note("4/7 Checking the internet…")
            val ready = NetState.waitForInternetReady(app, 15_000L)
            var cloud = false
            if (ready && Prefs.apiKey(app).isNotBlank()) {
                AiRouter.forceCloudForScheduledTask = true // overrides a manual "Local only" setting for this run only
                cloud = true
                note("Gemini connected.")
            } else {
                note(if (!ready) "Internet isn't validated yet, using the selected model." else "No Gemini key set, using the selected model.")
            }

            if (!cloud && cfg.loadAi && AiRouter.willUseLocal(app, AiRouter.Origin.CONTROL)) {
                val slot = AiRouter.localSlotFor(app, AiRouter.mode(app), AiRouter.Origin.CONTROL)
                note("Loading the local AI…")
                LocalEngine.ensureLoaded(app, slot).onSuccess { aiLoaded = true }.onFailure { note("Local AI not loaded: ${it.message}") }
            }

            ControlService.unattended = true // nobody is there to tap Allow: send-taps are pre-approved, payment/delete taps are refused
            val outcome = withTimeoutOrNull(DATA_WATCHDOG_MS) { executeTask(svc, cfg) { m -> note(m) } }
            if (outcome == null) {
                ControlService.instance?.stopAgent()
                runStatus = "TIMEOUT"
                summary = "Still running after ${DATA_WATCHDOG_MS / 1000} s, so the data safety watchdog stopped it."
                return steps.joinToString(" > ") + "\n" + summary
            }
            runStatus = outcome.status
            summary = outcome.summary
            return steps.joinToString(" > ") + "\n" + summary
        } finally {
            withContext(NonCancellable) {
                // the user's normal Local / Global choice is back from this moment
                AiRouter.forceCloudForScheduledTask = false
                var s = ControlService.instance

                // ------------------------------------------------------------ 5. close the app(s) the task opened
                if (s != null && !lockedOut && cfg.closeApp && Prefs.autoCloseRecents(app)) {
                    try {
                        status("5/7 Closing the app…")
                        val pkgs = LinkedHashSet<String>()
                        pkgs.addAll(ControlService.openedPackages)
                        if (cfg.pkg.isNotBlank()) pkgs.add(cfg.pkg)
                        if (cfg.target.isNotBlank()) pkgs.add(cfg.target)
                        pkgs.remove(app.packageName)
                        if (pkgs.isNotEmpty()) {
                            // HOME, then Recents: clear all, or fling the app card away; ends on HOME
                            val clearAll = Prefs.getText(app, "sched_clearall", "0") == "1"
                            s.closeAppsViaRecents(pkgs, clearAll)
                            closed.addAll(pkgs)
                        }
                    } catch (t: Throwable) {
                    }
                }

                // ------------------------------------------------------------ 6. mobile data OFF, guaranteed (3 verified tries)
                if (s != null && cfg.toggleData && wasDataTurnedOnByAgent && Prefs.autoCutDataLock(app)) {
                    status("6/7 Turning mobile data off…")
                    var off = false
                    for (attempt in 0 until 3) {
                        try { FastPath.setMobileData(s!!, false) } catch (t: Throwable) { }
                        delay(1500L)
                        off = NetState.isMobileDataEnabled(app)?.let { it == false } ?: !NetState.cellularActive(app)
                        if (off) break
                        s = ControlService.instance ?: s
                    }
                    dataStatus = if (off) "OFF (verified)" else "STILL ON"
                    if (!off) {
                        RunAlerts.warn(app, "Mobile data is still ON", "The scheduled task finished but I couldn't switch mobile data off after 3 tries. Please turn it off yourself.")
                    }
                }
                try { if (aiLoaded || LocalEngine.isLoaded()) LocalEngine.unload() } catch (t: Throwable) { }

                // ------------------------------------------------------------ 7. save the run log, hide overlays, lock the phone
                try {
                    RunLog.add(
                        app,
                        RunLog.Entry(System.currentTimeMillis(), cfg.prompt, runStatus, System.currentTimeMillis() - startedAt, closed.toList(), dataStatus, summary)
                    )
                } catch (t: Throwable) {
                }
                ControlService.unattended = false
                if (runStatus == "ERROR") {
                    // an error is the one thing that may speak during an unattended run
                    try { Speaker.speak(app, "The scheduled task ran into trouble, sir.") } catch (t: Throwable) { }
                }
                if (s != null && cfg.lockAtEnd && Prefs.autoCutDataLock(app)) {
                    status("7/7 Locking the phone…")
                    s.hideOverlays()
                    com.screenai.assistant.overlay.FloatingService.hideForLock()
                    delay(800L)
                    try { s.performGlobalAction(AccessibilityService.GLOBAL_ACTION_LOCK_SCREEN) } catch (t: Throwable) { }
                }
                try { if (cpuLock?.isHeld == true) cpuLock.release() } catch (t: Throwable) { }
            }
        }
    }

    /** Step 4's body: either type into an app and press Send, or hand the instruction to the agent. */
    private suspend fun executeTask(svc: ControlService, cfg: ScheduledAgentManager.Config, note: (String) -> Unit): Outcome {
        var service = svc
        if (cfg.kind == "type" && cfg.pkg.isNotBlank()) {
            note("Opening ${cfg.pkg}…")
            var sent = service.sendPromptToApp(cfg.pkg, cfg.prompt)
            if (!sent && ControlService.instance != null) {
                note("Using the agent to find the input box…")
                service.startAgent("In the app that is open, type this message into the message box and press send: ${cfg.prompt}", false)
                delay(1500L)
                while (ControlService.running.value) delay(500L)
                sent = !Regex("(?i)couldn't|stopped").containsMatchIn(ControlService.message.value)
            }
            if (!sent) return Outcome("ERROR", "Couldn't type or send the text in ${cfg.pkg}.")
            note("Sent. Waiting for the answer…")
        } else {
            // a target app from voice scheduling is opened directly: no launcher steps are wasted finding it
            val hint = cfg.target.takeIf { it.isNotBlank() && !ControlService.isBlockedPackage(it) }
            if (hint != null) {
                try {
                    val launch = service.packageManager.getLaunchIntentForPackage(hint)
                    if (launch != null) {
                        service.startActivity(launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                        ControlService.openedPackages.add(hint)
                        note("Opened $hint directly.")
                        delay(1800L)
                    }
                } catch (t: Throwable) {
                    note("Couldn't open $hint directly; the agent will find it.")
                }
            }
            val goal = when {
                hint != null -> "${cfg.prompt} (The app with package $hint is already open.)"
                cfg.pkg.isNotBlank() && cfg.kind != "type" -> "${cfg.prompt} (Use the app with package ${cfg.pkg}.)"
                else -> cfg.prompt
            }
            note("Running the instruction…")
            service.startAgent(goal, true)
            delay(1500L)
            while (ControlService.running.value) delay(500L)
            val msg = ControlService.message.value
            note("Agent: " + msg.take(120))
            if (Regex("(?i)(stopped|couldn't|can't|failed)").containsMatchIn(msg.trim().take(60))) return Outcome("ERROR", "The agent reported: $msg")
            if (cfg.pkg.isBlank()) return Outcome("SUCCESS", "Done.")
        }
        service = ControlService.instance ?: return Outcome("ERROR", "Accessibility was switched off mid-run.")
        val result = service.waitForResponseComplete(DATA_WATCHDOG_MS)
        note(if (result == "done") "Answer finished." else "Timed out waiting; closing anyway.")
        return if (result == "done") Outcome("SUCCESS", "Done.") else Outcome("TIMEOUT", "The answer was still streaming, so I closed it.")
    }
}
