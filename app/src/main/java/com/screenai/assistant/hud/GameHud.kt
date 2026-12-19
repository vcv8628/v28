package com.screenai.assistant.hud

import com.screenai.assistant.ai.AiRouter

import android.content.Context
import android.graphics.PointF
import android.graphics.RectF
import com.screenai.assistant.Prefs
import com.screenai.assistant.ai.GeminiClient
import com.screenai.assistant.ai.JsonUtil
import com.screenai.assistant.overlay.HighlightLayer

/**
 * Feature #6 "Game & Puzzle" HUD. One tap analyses the board on screen (chess, Sudoku, Wordle, crosswords, strategy games)
 * and draws ghost arrows, suggested moves and probability cells over it. Suggestions come from a general AI model, not a game
 * engine, so check them. Don't use it where a game's rules forbid outside help (for example rated online matches).
 */
object GameHud {
    class Arrow(val from: PointF, val to: PointF, val label: String, val kind: String)
    class Cell(val box: RectF, val label: String, val p: Float)
    class Report(val game: String, val summary: String, val arrows: List<Arrow>, val cells: List<Cell>)

    private const val SYSTEM =
        "You are a game and puzzle coach looking at a screenshot of a mobile game. Work out which game it is and the exact state of the board or screen, " +
            "then suggest the best next move or answer. Be accurate about square and cell positions; if you cannot read the board reliably, say so in the summary and return no arrows."

    suspend fun analyze(context: Context, jpeg: ByteArray, mime: String, hint: String): Result<Report> {
        val key = AiRouter.keyOrLocal(context)
        if (key.isBlank()) return Result.failure(IllegalStateException("Add your Gemini key in Settings first."))
        val prompt = "Analyse this game screen." + (if (hint.isNotBlank()) " Owner note: ${hint.take(200)}." else "") +
            " Return ONLY JSON: {\"game\":\"name\",\"summary\":\"best move or answer in at most 25 words, with the reason\"," +
            "\"arrows\":[{\"from\":[y,x],\"to\":[y,x],\"label\":\"short\",\"kind\":\"best|alt|threat\"}]," +
            "\"cells\":[{\"box\":[ymin,xmin,ymax,xmax],\"label\":\"short text such as 7 or 12%\",\"p\":0.0-1.0}]}. " +
            "All coordinates are integers 0-1000 relative to the image (y first). Use cells for Sudoku/Wordle candidates, mine probabilities, item stats or highlighted squares. Arrows: at most 3. Cells: at most 24."
        val raw = AiRouter.client(context, AiRouter.Origin.GENERAL)
            .generate(prompt = prompt, system = SYSTEM, image = jpeg, mimeType = mime, thinkingLevel = "medium", maxOutputTokens = 2500)
            .getOrElse { return Result.failure(it) }
        val o = JsonUtil.obj(raw) ?: return Result.failure(IllegalStateException("I couldn't read the board. Try again with the whole board visible."))
        val arrows = ArrayList<Arrow>()
        o.optJSONArray("arrows")?.let { arr ->
            for (i in 0 until minOf(arr.length(), 3)) {
                val a = arr.optJSONObject(i) ?: continue
                val f = a.optJSONArray("from") ?: continue
                val t = a.optJSONArray("to") ?: continue
                if (f.length() < 2 || t.length() < 2) continue
                arrows.add(
                    Arrow(
                        PointF((f.optDouble(1) / 1000.0).toFloat(), (f.optDouble(0) / 1000.0).toFloat()),
                        PointF((t.optDouble(1) / 1000.0).toFloat(), (t.optDouble(0) / 1000.0).toFloat()),
                        a.optString("label", "").take(24), a.optString("kind", "best")
                    )
                )
            }
        }
        val cells = ArrayList<Cell>()
        o.optJSONArray("cells")?.let { arr ->
            for (i in 0 until minOf(arr.length(), 24)) {
                val c = arr.optJSONObject(i) ?: continue
                val b = c.optJSONArray("box") ?: continue
                if (b.length() < 4) continue
                cells.add(
                    Cell(
                        RectF(
                            (b.optDouble(1) / 1000.0).toFloat(), (b.optDouble(0) / 1000.0).toFloat(),
                            (b.optDouble(3) / 1000.0).toFloat(), (b.optDouble(2) / 1000.0).toFloat()
                        ),
                        c.optString("label", "").take(10), c.optDouble("p", 0.5).toFloat().coerceIn(0f, 1f)
                    )
                )
            }
        }
        return Result.success(Report(o.optString("game", "Game"), o.optString("summary", "").take(220), arrows, cells))
    }

    /** Scales the 0..1 coordinates to real screen pixels. */
    fun marks(report: Report, screenW: Int, screenH: Int): List<HighlightLayer.Mark> {
        val out = ArrayList<HighlightLayer.Mark>()
        for (c in report.cells) {
            val colour = when {
                c.p >= 0.66f -> 0xFF2EE6A6.toInt()
                c.p >= 0.33f -> 0xFFFFB800.toInt()
                else -> 0xFF5B8DEF.toInt()
            }
            out.add(
                HighlightLayer.Mark(
                    HighlightLayer.HEAT,
                    rect = RectF(c.box.left * screenW, c.box.top * screenH, c.box.right * screenW, c.box.bottom * screenH),
                    label = c.label, color = colour, alpha = 0.25f + 0.5f * c.p
                )
            )
        }
        for (a in report.arrows) {
            val colour = when (a.kind) {
                "threat" -> 0xFFFF3B30.toInt()
                "alt" -> 0xFFFFB800.toInt()
                else -> 0xFF2EE6A6.toInt()
            }
            out.add(
                HighlightLayer.Mark(
                    HighlightLayer.ARROW,
                    from = PointF(a.from.x * screenW, a.from.y * screenH), to = PointF(a.to.x * screenW, a.to.y * screenH),
                    label = a.label, color = colour
                )
            )
        }
        return out
    }
}
