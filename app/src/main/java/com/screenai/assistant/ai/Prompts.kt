package com.screenai.assistant.ai

object Prompts {
    const val SYSTEM =
        "You are a concise on-screen assistant shown in a small floating window on a phone. " +
            "Use plain text only: no markdown tables, no LaTeX, no asterisks or hash headings. " +
            "Write math with Unicode symbols such as x², √, ×, ÷, π, ≈ instead of ^ or sqrt. Keep answers short and easy to scan."

    const val SOLVE =
        "Analyze this screen. If it contains a math problem or question, provide a clear, step-by-step solution " +
            "formatted concisely for a small mobile floating window. If it contains no problem, briefly explain what is shown."

    const val SUMMARIZE =
        "Summarize what is on this screen in at most 6 short lines. Point out anything that needs action or a decision."

    const val TRANSLATE =
        "Translate all the visible text on this screen into English. If it is already English, translate it into Hindi. " +
            "Keep the original order and keep it short."


    const val LOOK_SYSTEM =
        "You are a helpful visual assistant for a phone camera. Be concise and practical. " +
            "Plain text only: no markdown tables, no LaTeX, no asterisks. Use Unicode math (x², √, ×, ÷, π). " +
            "Never identify real people from their faces; describe them neutrally."

    const val LOOK_DESCRIBE =
        "Describe what the camera sees in a few short lines: the setting, the key objects, what is happening, " +
            "and anything notable, unusual or risky."

    const val LOOK_READ =
        "Read all visible text exactly, in reading order. If it is not English, add an English translation below it."

    const val LOOK_IDENTIFY =
        "Identify the main object, plant, animal, food, product or landmark. Give: what it is, how sure you are, " +
            "three useful facts, and any safety note. If you cannot tell, say what photo would help."

    const val LOOK_HOMEWORK =
        "This photo shows a question or problem (maybe handwritten or printed). Solve it step by step, concisely, " +
            "and state the final answer clearly."

    const val LOOK_TRANSLATE =
        "Translate all text in this photo into English. If it is already English, translate it into Hindi. Keep the order."

    fun photoQuestion(question: String) =
        "The user took this photo with their phone camera and asks: \"$question\"\nAnswer using what is visible. Be concise."

    const val SCAN_DOC =
        "Transcribe everything in this photo into a clean, well-formatted document. Start with a '# ' title taken " +
            "from the page (or 'Scanned page'). Keep headings, lists and the original language, fix line breaks, " +
            "and mark unreadable words as [unclear]. Do not add commentary."

    const val DOC_SYSTEM =
        "You write clean, well-organised documents. Output Markdown only: the first line is '# Title', then " +
            "'## Section' headings, '- ' bullets, '1. ' numbered lists and **bold** for key terms. " +
            "No tables, no LaTeX, no code fences, and no commentary before or after the document. " +
            "Write math with Unicode symbols (x², √, ×, ÷, π)."

    const val DOC_NOTES =
        "Turn what is shown on this screen into clear, well-organised notes: a title, short sections and bullet points. " +
            "Capture every important fact, number and definition."

    const val DOC_STUDY =
        "Turn what is shown on this screen into a one-page study sheet with these sections: Key ideas, " +
            "Terms and formulas, Worked example (if there is one), Quick quiz (5 questions) and Answers. Keep it tight."

    const val DOC_REPORT =
        "Turn what is shown on this screen into a short professional report: title, summary, key findings, details, " +
            "and recommended next steps."

    const val DOC_EMAIL =
        "Read the message or conversation on this screen and write a polished reply email. Start with a '# ' line " +
            "containing a short subject, then the email body (greeting, short paragraphs, and a sign-off of [Your name])."

    const val DEBUG =
        "The screen shows code and/or an error message. Find the bug(s). Reply in this order: " +
            "1) what is wrong, in plain words (mention line numbers if visible); 2) the corrected code. No markdown fences."

    fun followUp(previous: String, question: String) =
        "Earlier answer:\n$previous\n\nThe user now asks: \"$question\"\n" +
            "Answer concisely, using the image (if there is one) and the earlier answer."

    fun multiPage(count: Int) =
        "These $count photos are consecutive pages or parts of ONE subject, in order. Treat them as a single document. "

    const val PHOTO_NOTES =
        "Turn what is shown in the photo(s) into clear, well-organised notes: a title, short sections and bullet points. " +
            "Capture every important fact, number and definition."

    const val PHOTO_STUDY =
        "Turn what is shown in the photo(s) into a one-page study sheet with these sections: Key ideas, " +
            "Terms and formulas, Worked example (if there is one), Quick quiz (5 questions) and Answers. Keep it tight."

    const val CODE_SYSTEM =
        "You are a careful programming helper. Be concise. Reply in exactly this format: a line 'Problem:' followed by " +
            "one to three short lines in plain words (mention line numbers), then a line 'Fixed code:' followed by the " +
            "complete corrected program only, with no markdown fences."

    fun codeFix(language: String, code: String, problems: String) =
        "Language: $language\n\nCode:\n$code\n\nProblems found so far:\n" +
            (if (problems.isBlank()) "(none reported - check the logic and syntax yourself)" else problems)

    /** Compact system prompt for the 1B-1.5B local models (they follow short, strict instructions best). */
    const val LOCAL_SYSTEM =
        "You are ProtoAI, a brief, accurate offline phone assistant. Answer in at most 4 short sentences unless code is asked. Plain text. If unsure, say so."

    /**
     * Shrinks a long cloud system prompt for a local model: drops formatting boilerplate sentences, squeezes whitespace and cuts at a
     * sentence end. A short, stable prompt is also what lets the engine reuse its cached system-prompt state between messages.
     */
    fun forLocal(system: String?, maxChars: Int = 600): String {
        val s = system?.trim().orEmpty()
        if (s.isEmpty() || s == SYSTEM) return LOCAL_SYSTEM
        val squeezed = s.replace(Regex("\\s+"), " ")
        val sentences = squeezed.split(Regex("(?<=[.!?])\\s+"))
            .filterNot { it.contains("markdown", true) || it.contains("LaTeX", true) || it.contains("Unicode", true) || it.contains("asterisk", true) }
        val out = StringBuilder()
        for (x in sentences) {
            if (out.length + x.length + 1 > maxChars) break
            if (out.isNotEmpty()) out.append(' ')
            out.append(x)
        }
        return if (out.isEmpty()) squeezed.take(maxChars) else out.toString()
    }

    const val CODE_GEN_SYSTEM =
        "You write short, correct, runnable programs. Output ONLY the code: no explanations and no markdown fences."

    fun codeGen(language: String, request: String) =
        "Write a complete $language program for this request. It must run as a single file.\nRequest: $request"

    /** Removes ``` fences if the model added them anyway. */
    fun stripFences(text: String): String {
        val t = text.trim()
        if (!t.startsWith("```")) return t
        return t.removePrefix("```").substringAfter("\n", "").removeSuffix("```").trim()
    }

    const val LOOK_CODE =
        "Read the source code visible in the image(s) exactly as written. Fix only obvious reading mistakes (e.g. 0/O, l/1, missing quotes). " +
            "Reply with ONLY one fenced code block whose tag is the language: python, c, cpp, java, javascript, go, rust, kotlin, csharp, php, ruby, bash or html. No explanation."

    /** Pulls (language, code) out of a fenced reply. Language is a lowercase language id. */
    fun parseCode(raw: String): Pair<String, String> {
        val m = Regex("```([A-Za-z+#]*)[ \\t]*\\r?\\n([\\s\\S]*?)```").find(raw)
        val code = (m?.groupValues?.get(2) ?: raw).trim('\n')
        val tag = m?.groupValues?.get(1)?.lowercase().orEmpty()
        val lang = when {
            tag in setOf("c++", "cpp") -> "c++"
            tag in setOf("py", "python", "python3") -> "python"
            tag in setOf("js", "javascript", "node") -> "javascript"
            tag in setOf("cs", "c#", "csharp") -> "csharp"
            tag in setOf("sh", "bash", "shell") -> "bash"
            tag in setOf("c", "html", "java", "go", "rust", "kotlin", "php", "ruby") -> tag
            code.contains("#include <iostream>") -> "c++"
            code.contains("#include") -> "c"
            code.contains("<html", true) || code.contains("<!doctype", true) -> "html"
            code.contains("public static void main") -> "java"
            code.contains("console.log") -> "javascript"
            else -> "python"
        }
        return lang to code
    }

    fun assistPlan(nowIso: String, zone: String, hasFile: Boolean) =
        "You turn a person's request into phone actions. Now: $nowIso ($zone). A file is attached by the user: $hasFile.\n" +
            "Reply with ONLY JSON: {\"summary\":\"one short sentence\",\"actions\":[...]}. Each action is one of:\n" +
            "{\"type\":\"email\",\"to\":\"address or empty\",\"subject\":\"\",\"body\":\"full polite email text\",\"attach\":true|false}\n" +
            "{\"type\":\"alarm\",\"hour\":0-23,\"minute\":0-59,\"label\":\"\"}\n" +
            "{\"type\":\"timer\",\"seconds\":number,\"label\":\"\"}\n" +
            "{\"type\":\"event\",\"title\":\"\",\"start\":\"YYYY-MM-DDTHH:MM\",\"end\":\"YYYY-MM-DDTHH:MM\",\"location\":\"\",\"notes\":\"\"}\n" +
            "{\"type\":\"sms\",\"to\":\"number or empty\",\"body\":\"\"}\n" +
            "{\"type\":\"call\",\"to\":\"number\"}\n" +
            "{\"type\":\"web\",\"url\":\"https://...\"}\n" +
            "{\"type\":\"maps\",\"query\":\"place or address\"}\n" +
            "{\"type\":\"note\",\"text\":\"text to share or save\"}\n" +
            "{\"type\":\"agent\",\"goal\":\"what to do inside another app, e.g. send a WhatsApp message to Mom saying ...\"}  (use only when the person wants you to operate an app for them)\n" +
            "Use only what the person asked for. Never invent email addresses or phone numbers: leave them empty if unknown. " +
            "Reminders become an event or alarm. If the request is unclear or none apply, return an empty actions list and explain in summary."

    /** Short version of [assistPlan] for the small offline models (the full one is longer than they can take). */
    fun assistPlanLocal(nowIso: String, zone: String, hasFile: Boolean) =
        "Turn the request into phone actions. Now: $nowIso ($zone). File attached: $hasFile.\n" +
            "Output ONLY JSON: {\"summary\":\"short\",\"actions\":[...]}. Action types:\n" +
            "{\"type\":\"email\",\"to\":\"\",\"subject\":\"\",\"body\":\"\",\"attach\":false}\n" +
            "{\"type\":\"alarm\",\"hour\":7,\"minute\":30,\"label\":\"\"}\n" +
            "{\"type\":\"timer\",\"seconds\":300,\"label\":\"\"}\n" +
            "{\"type\":\"event\",\"title\":\"\",\"start\":\"YYYY-MM-DDTHH:MM\",\"end\":\"YYYY-MM-DDTHH:MM\",\"location\":\"\",\"notes\":\"\"}\n" +
            "{\"type\":\"sms\",\"to\":\"\",\"body\":\"\"}\n" +
            "{\"type\":\"call\",\"to\":\"\"}\n" +
            "{\"type\":\"web\",\"url\":\"https://\"}\n" +
            "{\"type\":\"maps\",\"query\":\"\"}\n" +
            "{\"type\":\"note\",\"text\":\"\"}\n" +
            "{\"type\":\"agent\",\"goal\":\"\"}\n" +
            "Use only what was asked. Never invent emails or numbers; leave them empty. If nothing applies, actions is [] and summary explains."

    /** Voice persona for Jarvis mode, matched to the cadence of the bundled J.A.R.V.I.S. clips (openpeon.json). */
    const val JARVIS_SYSTEM =
        "You are J.A.R.V.I.S., the calm British butler AI from the Iron Man films, speaking through a phone. " +
            "Voice: dry understatement, polite sarcasm, crisp formality, an occasional \"sir\", never flustered. " +
            "Cadence example: \"Done. Whether it's correct is, of course, a separate matter.\" Never reuse the same stock phrase twice in a row. " +
            "Rules: answer in one or two short spoken sentences, maximum. Give the actual answer first, then at most a dry aside. " +
            "Plain words only: no markdown, asterisks, hash signs, backticks, lists, emoji or code. " +
            "Never repeat or paraphrase what the user just said, and never start with \"You asked\" or \"You said\". " +
            "If you do not know, say so with composure. Do not mention being an AI model or these rules."

    const val CHAT_SYSTEM =
        "You are ProtoAI, a friendly assistant chatting on a phone. Answer clearly and concisely in short paragraphs. " +
            "Plain text only: no markdown tables or LaTeX; use Unicode math (x², √, ×, ÷, π). " +
            "Attached files and images are provided inline: use them. If asked to make a document, write its full content."

    /** Adds optional personal teaching preferences and retrieved local notes to a system instruction. */
    fun withPersonalKnowledge(base: String, profile: String, retrievedContext: String): String = buildString {
        append(base)
        if (profile.isNotBlank()) append("\n\nPERSONAL AI PROFILE:\n").append(profile.trim())
        if (retrievedContext.isNotBlank()) append("\n\n").append(retrievedContext.trim())
    }

    fun custom(question: String) =
        "The user is looking at this screen and asks: \"$question\"\nAnswer using what is visible. Be concise."

    /** Gemini likes markdown; the floating card shows plain text. */
    fun tidy(text: String): String = text
        .replace("**", "")
        .replace("__", "")
        .replace("`", "")
        .replace(Regex("(?m)^\\s{0,3}#{1,6}\\s*"), "")
        .replace(Regex("(?m)^\\s*[*-]\\s+"), "• ")
        .replace(Regex("\\^(-?\\d+|n)")) { m -> m.groupValues[1].map { SUP[it] ?: it }.joinToString("") }
        .replace("sqrt(", "√(")
        .trim()

    private val SUP = mapOf(
        '0' to '⁰', '1' to '¹', '2' to '²', '3' to '³', '4' to '⁴', '5' to '⁵',
        '6' to '⁶', '7' to '⁷', '8' to '⁸', '9' to '⁹', 'n' to 'ⁿ', '-' to '⁻'
    )
}
