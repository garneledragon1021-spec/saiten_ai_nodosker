package jp.ebina.scorecamera

import java.text.Normalizer

internal class VoiceScoreSession {
    enum class Result { STARTED, NEXT, RESET, ADDED, TOTAL, UNDONE, FINISHED, NEED_START, NEED_SCORE, NEED_OPERAND, INVALID }

    private val scores = mutableListOf<Int>()
    private var awaitingOperand = false
    var started = false
        private set
    val expression: String get() = scores.joinToString(" + ") + (if (awaitingOperand) " + …" else "")
    var total: Long? = null
        private set

    fun submit(transcript: String): Result {
        var text = normalize(transcript).trimSeparators()
        if (text == "終了" || text == "しゅうりょう") return Result.FINISHED

        val command = leadingCommands.entries.firstOrNull { text.startsWith(it.key) }
        val undo = command?.value == Result.UNDONE
        val reset = command != null && !undo
        if (undo && scores.isEmpty()) return Result.NEED_SCORE
        if (command != null) {
            text = text.removePrefix(command.key).trimSeparators()
            if (text.isEmpty()) {
                if (undo) undoLastScore() else start()
                return command.value
            }
        }
        if (!started && !reset) return Result.NEED_START

        val previousScoreCount = when {
            reset -> 0
            undo -> scores.size - 1
            else -> scores.size
        }
        val needsOperand = command == null && awaitingOperand

        val totalCommand = totalSuffix.find(text)
        if (totalCommand != null) text = text.substring(0, totalCommand.range.first).trimSeparators()
        var formula = text.replace(scoreUnitSpacing, "").replace("足す", "+").replace("たす", "+")
        if (formula.startsWith('+')) {
            if (previousScoreCount == 0 || needsOperand) return Result.INVALID
            formula = formula.removePrefix("+").trimSeparators()
            if (formula.isEmpty()) return Result.INVALID
        }
        val continues = formula.endsWith('+')
        val terms = formula.removeSuffix("+")
        val additions = if (formula.isEmpty()) {
            if (totalCommand == null) return Result.INVALID
            emptyList()
        } else {
            terms.split('+')
                .flatMap { scoreSeparator.split(it.trimSeparators()) }
                .map { parseScore(it) ?: return Result.INVALID }
        }

        if (totalCommand != null) {
            if (continues || (additions.isEmpty() && needsOperand)) {
                return Result.NEED_OPERAND
            }
            if (additions.isEmpty() && previousScoreCount == 0) return Result.NEED_SCORE
        }

        if (reset) start()
        if (undo) undoLastScore()
        scores.addAll(additions)
        awaitingOperand = continues
        total = if (totalCommand != null) scores.sumOf { it.toLong() } else null
        return if (totalCommand != null) Result.TOTAL else Result.ADDED
    }

    private fun start() {
        scores.clear()
        started = true
        awaitingOperand = false
        total = null
    }

    private fun undoLastScore() {
        scores.removeAt(scores.lastIndex)
        awaitingOperand = false
        total = null
    }

    private companion object {
        val leadingCommands = mapOf(
            "開始" to Result.STARTED, "かいし" to Result.STARTED,
            "次の答案" to Result.NEXT, "つぎのとうあん" to Result.NEXT, "次" to Result.NEXT, "つぎ" to Result.NEXT,
            "やり直し" to Result.RESET, "やりなおし" to Result.RESET,
            "取り消し" to Result.UNDONE, "取消し" to Result.UNDONE, "取消" to Result.UNDONE, "とりけし" to Result.UNDONE,
        )
        val totalSuffix = Regex("(?:合計|ごうけい|5\\s*系|はい)$")
        val scoreSeparator = Regex("(?:[\\s、。]|,(?=\\s))+")
        val scoreUnitSpacing = Regex("\\s+(?=点|てん)")
        val readings = mapOf(
            "ぜろ" to "〇", "れい" to "〇", "いち" to "一", "に" to "二", "さん" to "三",
            "よん" to "四", "し" to "四", "ご" to "五", "ろく" to "六", "なな" to "七",
            "しち" to "七", "はち" to "八", "きゅう" to "九", "く" to "九", "じゅう" to "十",
            "ひゃく" to "百", "びゃく" to "百", "ぴゃく" to "百", "せん" to "千", "ぜん" to "千",
            "ろっぴゃく" to "六百", "はっぴゃく" to "八百", "はっせん" to "八千",
        )
        val readingPattern = Regex(readings.keys.sortedByDescending { it.length }.joinToString("|"))
        val decimal = Regex("[0-9]{1,4}")
        val kanjiNumber = Regex("(?:([一二三四五六七八九]?)千)?(?:([一二三四五六七八九]?)百)?(?:([一二三四五六七八九]?)十)?([一二三四五六七八九]?)")

        fun normalize(text: String): String = Normalizer.normalize(text, Normalizer.Form.NFKC).map { char ->
            if (char in 'ァ'..'ヶ') char - 0x60 else char
        }.joinToString("")

        fun String.trimSeparators() = trim { it.isWhitespace() || it in "、。，,.!！?？" }

        fun parseScore(term: String): Int? {
            val number = (if (term.endsWith("点")) term.removeSuffix("点") else term.removeSuffix("てん")).trim()
            if (decimal.matches(number)) return number.toInt()
            val kanji = readingPattern.replace(number) { readings.getValue(it.value) }
            if (kanji == "〇" || kanji == "零") return 0
            if (kanji.isEmpty()) return null
            val match = kanjiNumber.matchEntire(kanji) ?: return null
            val units = listOf(1000, 100, 10, 1)
            return units.zip(match.groups.drop(1)).sumOf { (unit, group) ->
                when {
                    group == null -> 0
                    group.value.isEmpty() -> if (unit == 1) 0 else unit
                    else -> unit * "〇一二三四五六七八九".indexOf(group.value.single())
                }
            }
        }
    }
}
