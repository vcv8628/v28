package com.screenai.assistant.code

import android.content.Context
import com.screenai.assistant.ai.AiClient
import com.screenai.assistant.ai.Prompts
import com.screenai.assistant.ai.friendly
import kotlinx.coroutines.CancellationException

/**
 * Autonomous coding loop: Plan -> Generate -> Lint ([Linter]) -> Execute ([CodeRunner]) -> Debug and retry.
 * Lint errors and run errors (stderr / compiler output) are fed back to Gemini. Up to [maxRetries] repair rounds.
 * The final attempt is always executed, even if the linter still complains, so the real compiler gets the last word.
 * HTML has no runner, so it succeeds when the linter finds no errors.
 */
object AgentCoder {
    class Outcome(
        val ok: Boolean,
        val code: String,
        val plan: String,
        val output: CodeRunner.RunOutput?,
        val attempts: Int,
        val log: List<String>,
        val error: String
    )

    private const val PLAN_SYSTEM =
        "You are a careful senior engineer. Reply with a numbered plan of at most 6 short steps: the approach, the data structures, the edge cases, " +
            "and what the program prints. No code."

    suspend fun run(
        context: Context,
        client: AiClient,
        lang: Lang,
        request: String,
        stdin: String,
        maxRetries: Int = 3,
        onStep: (String) -> Unit = {}
    ): Outcome {
        val log = ArrayList<String>()
        fun say(line: String) {
            log.add(line)
            onStep(line)
        }

        // 1. Plan
        say("1/5 Planning…")
        val plan = client.generate(
            prompt = "Language: ${lang.label}\nTask: $request\nStdin available: ${if (stdin.isBlank()) "none" else "yes"}",
            system = PLAN_SYSTEM,
            maxOutputTokens = 600
        ).getOrElse {
            return Outcome(false, "", "", null, 0, log, it.friendly())
        }.trim()
        say("Plan ready.")

        // 2. Generate
        say("2/5 Writing the code…")
        var code = Prompts.stripFences(
            client.generate(
                prompt = Prompts.codeGen(lang.label, request) + "\n\nFollow this plan:\n" + plan,
                system = Prompts.CODE_GEN_SYSTEM,
                thinkingLevel = "medium",
                maxOutputTokens = 8192
            ).getOrElse { return Outcome(false, "", plan, null, 0, log, it.friendly()) }
        )
        if (code.isBlank()) return Outcome(false, "", plan, null, 0, log, "The model returned no code.")

        var attempts = 0
        var lastOut: CodeRunner.RunOutput? = null
        while (true) {
            attempts++
            val lastAttempt = attempts > maxRetries
            // 3. Lint
            say("3/5 Lint check (attempt $attempts)…")
            val errors = Linter.check(lang, code).filter { it.level == Linter.Level.ERROR }
            if (errors.isNotEmpty() && !lastAttempt) {
                val text = errors.joinToString("\n") { "Line ${it.line}: ${it.message}" }
                say("Lint found ${errors.size} error(s). Asking the AI to fix them.")
                code = repair(client, lang, code, "Lint errors:\n$text") ?: return Outcome(false, code, plan, lastOut, attempts, log, "The AI couldn't repair the code.")
                continue
            }
            if (lang == Lang.HTML) {
                say(if (errors.isEmpty()) "HTML looks valid." else "HTML still has ${errors.size} lint error(s).")
                return Outcome(errors.isEmpty(), code, plan, null, attempts, log, if (errors.isEmpty()) "" else errors.joinToString("\n") { "Line ${it.line}: ${it.message}" })
            }

            // 4. Execute
            say("4/5 Running it…")
            val result = CodeRunner.run(context, lang, code, stdin)
            val out = result.getOrNull()
            if (out == null) {
                val msg = result.exceptionOrNull()?.friendly() ?: "The runner is unavailable."
                say("Runner problem: $msg")
                return Outcome(false, code, plan, lastOut, attempts, log, msg)
            }
            lastOut = out
            if (out.ok) {
                say("✅ Ran successfully (attempt $attempts).")
                return Outcome(true, code, plan, out, attempts, log, "")
            }

            // 5. Auto-debug
            val problem = buildString {
                if (out.compile.isNotBlank()) append("Compiler output:\n").append(out.compile.take(1800)).append('\n')
                if (out.stderr.isNotBlank()) append("stderr:\n").append(out.stderr.take(1800)).append('\n')
                if (out.stdout.isNotBlank()) append("stdout so far:\n").append(out.stdout.take(600)).append('\n')
                append("Status: ").append(out.status)
            }
            if (lastAttempt) {
                say("❌ Still failing after $maxRetries repair round(s).")
                return Outcome(false, code, plan, out, attempts, log, problem)
            }
            say("5/5 It failed (${out.status}). Debugging, round $attempts of $maxRetries…")
            code = repair(client, lang, code, problem) ?: return Outcome(false, code, plan, out, attempts, log, "The AI couldn't repair the code.")
        }
    }

    private suspend fun repair(client: AiClient, lang: Lang, code: String, problems: String): String? {
        return try {
            val fixed = client.generate(
                prompt = Prompts.codeFix(lang.label, code, problems) +
                    "\n\nFix every problem. Return the complete corrected program only, with no explanation and no fences.",
                system = Prompts.CODE_GEN_SYSTEM,
                thinkingLevel = "medium",
                maxOutputTokens = 8192
            ).getOrNull()
            fixed?.let { Prompts.stripFences(it) }?.takeIf { it.isNotBlank() }
        } catch (e: CancellationException) {
            throw e
        } catch (t: Throwable) {
            null
        }
    }
}
