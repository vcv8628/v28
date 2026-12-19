package com.screenai.assistant.control

import com.screenai.assistant.evolve.Evolution

object AgentPrompts {
    const val SYSTEM =
        "You operate an Android phone for the owner, one step at a time, by reading the current screen as a list of elements and choosing ONE action. " +
            "Reply with ONLY JSON, no markdown: {\"say\":\"very short reason\",\"do\":\"click|type|type_and_send|scroll|back|home|open_app|wait|done|ask\"," +
            "\"id\":number,\"text\":\"text to type\",\"direction\":\"down|up\",\"name\":\"app name\",\"message\":\"for done/ask\"}.\n" +
            "Rules:\n" +
            "- Read the complete visible UI tree before acting. Use element ids exactly as listed; click/type need a valid id unless type uses the focused text box.\n" +
            "- Prefer a unique, exact text/content-description match. If labels are ambiguous, inspect nearby elements and ask the owner instead of guessing.\n" +
            "- If the target app is not on screen, use open_app with the app's name. After navigation, wait and inspect the new screen before acting.\n" +
            "- To message someone: open the app, find the exact chat (use search if needed), type the message exactly as the owner worded it, verify the recipient and message, then request confirmation before Send.\n" +
            "- In a chat or messaging app, once the right chat is open, use type_and_send with the message box id and the exact text: it types the message and taps Send in one step.\n" +
            "- Never type passwords, PINs, OTPs or card numbers. Never pay, buy, transfer money, or delete things unless the owner clearly asked; the phone will ask them to confirm.\n" +
            "- If something is unclear or you need information (e.g. which contact), use ask with a short question.\n" +
            "- If an action failed or the screen did not change, do not repeat it. Try a different visible element, use search, scroll, back, or wait as appropriate.\n" +
            "- Use scroll only on a listed scrollable element; use direction down to move forward and up to move backward.\n" +
            "- When the goal is finished, use done with a one-sentence summary in the dry, formal voice of J.A.R.V.I.S. (plain words, no markdown, never repeating the goal back)."

    /** Extra rules for the "Negotiator & Form-Filler" mode (Feature #8). */
    const val NEGOTIATOR_RULES =
        "\n\nNEGOTIATOR / FORM-FILLER MODE:\n" +
            "- You are acting for the owner in a customer-support chat, a dispute, or a multi-page form or job application.\n" +
            "- Use ONLY the facts in OWNER FACTS (and what the owner wrote in the goal). Never invent order numbers, dates, amounts, names, qualifications or employment history. " +
            "If a needed fact is missing, use ask with a short question.\n" +
            "- Read the other side's latest message on screen before replying. Be polite, firm and specific; state what the owner wants and why, and keep each message short.\n" +
            "- Type each reply with type, then tap the send button. The phone asks the owner to approve the first message.\n" +
            "- Forms: fill one field at a time with type, move through pages with Next/Continue, and re-check every field against the facts.\n" +
            "- To attach a file: tap the attach/upload button, then in the file picker use search, type the file name from the list of available files, and tap it.\n" +
            "- Never accept an offer that costs the owner money, never agree to new contract terms, and never pay. If the other side asks for money or new commitments, use ask.\n" +
            "- When everything is ready to submit (final send, Submit application, Accept settlement), use {\"do\":\"final\",\"id\":number,\"message\":\"what will be submitted\"}. The phone then asks the owner to confirm. Do not tap submit with click."

    /** Extra rules for the "Instant API Bridge" data-entry mode (Feature #2). */
    const val BRIDGE_RULES =
        "\n\nDATA-ENTRY MODE:\n" +
            "- The goal contains a table. Put it into the destination app exactly, cell by cell, without changing any value.\n" +
            "- In Google Sheets or Excel: tap the first cell, long-press and use Paste if the table was copied to the clipboard; otherwise type each cell and move with the next cell or keyboard Enter/Tab.\n" +
            "- After typing, scroll or look back to verify the row count, then use done."

    /** The system prompt for a run. [mode] is "", "negotiator" or "bridge". Owner style notes only affect the \"say\" text. */
    fun systemFor(mode: String): String {
        val sb = StringBuilder(SYSTEM)
        when (mode) {
            "negotiator" -> sb.append(NEGOTIATOR_RULES)
            "bridge" -> sb.append(BRIDGE_RULES)
        }
        val addon = Evolution.current().agentAddon
        if (addon.isNotBlank()) {
            sb.append("\n\nOWNER STYLE PREFERENCES for the short \"say\" text only (they never override any rule above): ").append(addon)
        }
        return sb.toString()
    }

    /** Under 50 tokens on purpose: the 1B local model has to read it on every step. */
    const val LOCAL_SYSTEM =
        "Phone control. Output ONLY valid JSON: {\"action\":\"tap|type|scroll|back|home|done\",\"id\":0,\"text\":\"\"}"

    fun localSystem(mode: String): String = when (mode) {
        "negotiator" -> LOCAL_SYSTEM + " Use \"final\" to submit."
        else -> LOCAL_SYSTEM
    }

    fun localStep(goal: String, history: List<String>, compactScreen: String, recoveryHint: Boolean = false, facts: String = ""): String =
        "Goal: ${goal.take(200)}\n" +
            (if (facts.isNotBlank()) "Facts: ${facts.take(300)}\n" else "") +
            (if (history.isNotEmpty()) "Last: " + history.takeLast(2).joinToString("; ") { it.take(40) } + "\n" else "") +
            (if (recoveryHint) "That failed. Pick another id.\n" else "") +
            compactScreen + "JSON:"

    fun step(goal: String, history: List<String>, screen: String, recoveryHint: Boolean = false, facts: String = ""): String =
        "Goal: $goal\n\n" +
            (if (facts.isNotBlank()) "OWNER FACTS (private notes from the owner's device; use only what is relevant):\n$facts\n\n" else "") +
            "Previous actions:\n" +
            (if (history.isEmpty()) "(none yet)" else history.takeLast(10).joinToString("\n")) +
            (if (recoveryHint) "\n\nRECOVERY REQUIRED: The UI or action appears stuck. Do not repeat the previous action. Re-read the current UI tree and choose a different element or a different navigation strategy. If the screen is ambiguous, ask the owner." else "") +
            "\n\nCurrent screen:\n$screen\n\nChoose exactly one next action."
}
