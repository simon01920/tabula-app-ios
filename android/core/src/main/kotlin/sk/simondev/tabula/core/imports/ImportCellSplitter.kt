package sk.simondev.tabula.core.imports

import sk.simondev.tabula.core.model.LessonField
import sk.simondev.tabula.core.model.LessonType
import sk.simondev.tabula.core.support.characterCount
import sk.simondev.tabula.core.support.parts
import sk.simondev.tabula.core.support.trimSpaces

object ImportCellSplitter {
    data class Part(
        val weeks: Set<Int>? = null,
        val subject: String = "",
        val room: String? = null,
        val teacher: String? = null,
        val lessonType: LessonType? = null,
        val notes: List<String> = emptyList(),
        val reasons: Set<ImportConfidenceReason> = emptySet(),
        val alternatives: List<ImportAlternative> = emptyList(),
    )

    fun split(text: String, options: ImportParserOptions, languages: List<String>): List<Part> =
        weekGroups(text).mapNotNull { (weeks, lines) ->
            fields(lines, options, languages).copy(weeks = weeks).takeIf { it.subject.isNotEmpty() }
        }

    // Week markers

    private val prefixMarker = Regex("""^$WS*[(\[]?$WS*([ABab])$WS*[)\]:]$WS*(.*)$""")

    private class WeekGroup(val weeks: Set<Int>?, val lines: MutableList<String>) {
        operator fun component1() = weeks
        operator fun component2() = lines
    }

    private fun weekGroups(text: String): List<WeekGroup> {
        val lines = text.parts('\n').flatMap { line ->
            val halves = line.parts('/').map { it.trimSpaces() }
            if (halves.size == 2 && halves.all { marker(it) != null }) halves else listOf(line)
        }
        if (lines.none { marker(it) != null }) return listOf(WeekGroup(null, lines.toMutableList()))
        // "A: MAT" opens a group that the following lines join; a bare "(A)" closes the unmarked lines before it.
        val groups = ArrayList<WeekGroup>()
        var open: WeekGroup? = null
        var pending = ArrayList<String>()
        for (line in lines) {
            val marked = marker(line)
            if (marked != null) {
                val (week, rest) = marked
                val closes = rest.isEmpty() && pending.isNotEmpty()
                if (rest.isNotEmpty()) pending += rest
                val group = WeekGroup(setOf(week), pending)
                groups += group
                open = if (closes) null else group
                pending = ArrayList()
            } else {
                (open?.lines ?: pending) += line
            }
        }
        groups.last().lines += pending
        return groups
    }

    private fun marker(line: String): Pair<Int, String>? {
        prefixMarker.matchEntire(line)?.let { match ->
            return (if (match.groupValues[1] in "Aa") 1 else 2) to match.groupValues[2].trimSpaces()
        }
        // "MAT 204 (A)": checked by hand, a lazy-prefix regex is quadratic on long text.
        val trimmed = line.trimSpaces()
        val chars = trimmed.takeLast(3)
        if (chars.length == 3 && chars[0] in "([" && chars[2] in ")]" && chars[1] in "ABab") {
            return (if (chars[1] in "Aa") 1 else 2) to trimmed.dropLast(3).trimSpaces()
        }
        return null
    }

    // Fields

    private val bracketed = Regex("""[(\[]([^)\]]{1,12})[)\]]""")
    private val roomToken = Regex("""[A-Za-zÀ-ž]{0,2}[-.]?[0-9][A-Za-z0-9./-]{0,6}""")
    private val ordinalToken = Regex("""$DIGIT{1,2}\.""")
    private val personName =
        Regex("""\p{Lu}\p{Ll}+($WS\p{Lu}\p{Ll}+){1,2}|\p{Lu}\.$WS?\p{Lu}\p{Ll}+|\p{Lu}\p{Ll}+,?$WS\p{L}\.?""")
    private val teacherCode = Regex("""\p{Lu}\p{Ll}+""")
    private val suffixTitles = setOf("phd", "csc", "msc", "mba", "dis", "bsc", "drsc")

    fun isRoomToken(token: String): Boolean = token.characterCount >= 2 && roomToken.matches(token) && !ordinalToken.matches(token)

    private fun isRoomWord(token: String): Boolean = ImportText.fold(token).trim { it in ".,:" } in ImportVocabulary.roomWords

    private fun isRoomPhrase(line: String): Boolean {
        val tokens = line.parts(' ')
        if (tokens.size == 1) return isRoomToken(tokens[0]) || isRoomWord(tokens[0])
        return tokens.size in 2..3 && isRoomWord(tokens[0]) // "Lab 2", "Sala de sport"
    }

    private fun pieces(line: String): List<String> {
        val parts = separators.replace(line, "\n").parts('\n').map { it.trimSpaces() }.filter { it.isNotEmpty() }
        val hasDetail = parts.any { isRoomPhrase(it) || ImportVocabulary.lessonType(it, bracketed = false, languages = emptyList()) != null }
        return if (parts.size > 1 && hasDetail) parts else listOf(line)
    }

    private val separators = Regex("""$WS*[•·|]$WS*|$WS+[-–]$WS*|[-–]$WS+""")

    private fun fields(cellLines: List<String>, options: ImportParserOptions, languages: List<String>): Part {
        var room: String? = null
        var teacher: String? = null
        var type: LessonType? = null
        var typeText: String? = null
        val subjectParts = ArrayList<String>()
        val lines = cellLines.flatMap(::pieces)
        val isRoom = lines.map(::isRoomPhrase)
        val lastRoom = isRoom.lastIndexOf(true)
        val lastOther = isRoom.lastIndexOf(false)
        for ((index, raw) in lines.withIndex()) {
            var line = raw.trimSpaces()
            for (match in bracketed.findAll(line).toList().asReversed()) {
                if (type != null) break
                type = ImportVocabulary.lessonType(match.groupValues[1], bracketed = true, languages) ?: continue
                typeText = match.value
                line = line.removeRange(match.range)
            }
            line = line.parts(' ').joinToString(" ")
            if (line.isEmpty()) continue
            // "(M4)", "(Studio)" on its own line under the subject.
            val isBracketed = line.length > 2 && line.first() in "([" && line.last() in ")]"
            if (isBracketed) line = line.substring(1, line.length - 1)
            line = fixInitials(line)
            if (teacher == null) {
                teacherSpan(line)?.let { (before, name) ->
                    teacher = name
                    line = before
                }
                if (line.isEmpty()) continue
            }
            val firstContent = subjectParts.isEmpty()
            if (isBracketed && !firstContent && room == null) {
                room = line
                continue
            }
            // "204" above "M": the room comes first when something other than a room follows.
            if (firstContent && room == null && lastOther > index && isRoomToken(line)) {
                room = line
                continue
            }
            // "Angličtina B2" over "J21": the last word is only a room when no other line is.
            val roomElsewhere = room != null || lastRoom > index
            if (!firstContent && type == null && ' ' !in line) {
                type = ImportVocabulary.lessonType(line, bracketed = false, languages)
                if (type != null) {
                    typeText = line
                    continue
                }
            }
            if (!firstContent && room == null && isRoomPhrase(line)) {
                room = line
                continue
            }
            val tokens = line.parts(' ').toMutableList()
            while (tokens.size > 1) {
                val last = tokens.last()
                if (room == null && tokens.size > 2 && isRoomWord(tokens[tokens.size - 2]) && last.characterCount <= 6) {
                    room = tokens.takeLast(2).joinToString(" ") // "sala 12"
                    repeat(2) { tokens.removeAt(tokens.lastIndex) }
                } else if (!roomElsewhere && room == null && (isRoomToken(last) || isRoomWord(last))) {
                    room = last
                    tokens.removeAt(tokens.lastIndex)
                } else {
                    if (type != null || last.characterCount > 5) break
                    type = ImportVocabulary.lessonType(last, bracketed = false, languages) ?: break
                    typeText = last
                    tokens.removeAt(tokens.lastIndex)
                }
            }
            subjectParts += tokens.joinToString(" ")
        }

        var subject = subjectParts.firstOrNull().orEmpty()
        val extras = subjectParts.drop(1)
        val notes = ArrayList<String>()
        val reasons = LinkedHashSet<ImportConfidenceReason>()
        val alternatives = ArrayList<ImportAlternative>()
        for (extra in extras) {
            // "Nov" or "Lacková" beside a room, or beside another code ("LF"), is a teacher.
            if (teacher == null && teacherCode.matches(extra) &&
                (room != null || extras.any { it != extra && ' ' !in it && it.characterCount <= 6 })
            ) {
                teacher = extra
            } else if (room == null && ' ' !in extra && extra.characterCount <= 6) {
                room = extra // aSc puts the room on the line under the subject
            } else if (teacher == null && personName.matches(extra)) {
                teacher = extra
            } else {
                notes += extra
                reasons += ImportConfidenceReason.ambiguousSplit
                alternatives += ImportAlternative(ImportField.subject, ImportAlternativeKind.split, listOf(subject, "$subject $extra"))
            }
        }
        if (subject.isEmpty() && room != null) {
            subject = room // a cell with only a room-like text: keep it, but ask
            room = null
            reasons += ImportConfidenceReason.ambiguousSplit
        }
        room?.let { read ->
            val fixed = fixLookAlikes(read)
            if (fixed != read) {
                room = fixed
                reasons += ImportConfidenceReason.ocrConfusion
                alternatives += ImportAlternative(ImportField.room, ImportAlternativeKind.ocrReading, listOf(fixed, read))
            }
        }
        // Hidden fields go to notes, never lost.
        if (LessonField.room !in options.enabledFields) { room?.let { notes += it }; room = null }
        if (LessonField.teacher !in options.enabledFields) { teacher?.let { notes += it }; teacher = null }
        if (LessonField.lessonType !in options.enabledFields) { type?.let { notes += typeText ?: it.rawValue }; type = null }
        return abbreviation(Part(null, subject, room, teacher, type, notes, reasons, alternatives), options.knownSubjects)
    }

    /** The text before a titled teacher and the teacher, when the line holds one. */
    private fun teacherSpan(line: String): Pair<String, String>? {
        if (listOf("先生", "老师", "老師").any { line.endsWith(it) && line.length > it.length }) return "" to line
        val tokens = line.parts(' ')
        for ((index, token) in tokens.withIndex()) {
            val word = ImportText.fold(token).trim { it in ".," }
            if (word in suffixTitles && index > 0) {
                return tokens.take(index - 1).joinToString(" ") to tokens.drop(index - 1).joinToString(" ")
            }
            if (word !in ImportVocabulary.teacherTitles || tokens.getOrNull(index + 1)?.first()?.isUpperCase() != true) continue
            val teacher = tokens.drop(index).toMutableList()
            val before = tokens.take(index).toMutableList()
            if (teacher.size > 2 && isRoomToken(teacher.last())) before += teacher.removeAt(teacher.lastIndex)
            return before.joinToString(" ") to teacher.joinToString(" ")
        }
        return null
    }

    /** "lvan K." is "Ivan K.": a small L read for a capital I. */
    private fun fixInitials(line: String): String {
        if (smallLName.matches(line)) return "I" + line.drop(1)
        if (smallLInitial.matches(line)) return trailingSmallL.replace(line) { "I" + it.value.drop(1) }
        return line
    }

    private val smallLName = Regex("""l[b-df-hj-np-tv-z]\p{Ll}+,?$WS\p{Lu}\.?|lo\p{Ll}+,?$WS\p{Lu}\.""")
    private val smallLInitial = Regex("""\p{Lu}\p{Ll}+,?${WS}l\.?""")
    private val trailingSmallL = Regex("""l\.?$""")

    fun fixLookAlikes(room: String): String {
        val out = room.toCharArray()
        // Between two digits only: "I3" (informatics room 3) stays, "2O4" becomes "204".
        for (index in 1 until room.length - 1) {
            if (!room[index - 1].isDigit() || !room[index + 1].isDigit()) continue
            when (room[index]) {
                'O', 'o' -> out[index] = '0'
                'l', 'I' -> out[index] = '1'
            }
        }
        return String(out)
    }

    private fun abbreviation(part: Part, known: List<String>): Part {
        val folded = ImportText.fold(part.subject)
        val subject = folded.replace(".", "")
        if (subject.characterCount < 2 || known.isEmpty()) return part
        known.firstOrNull { ImportText.fold(it) == folded }?.let { return part.copy(subject = it) }
        val match = known.filter { name ->
            val full = ImportText.fold(name)
            val initials = full.split(nonLetters).mapNotNull { it.firstOrNull() }.joinToString("")
            (full.startsWith(subject) && full.length > subject.length) || (initials.length >= 2 && initials == subject)
        }.singleOrNull() ?: return part
        return part.copy(
            reasons = part.reasons + ImportConfidenceReason.abbreviation,
            alternatives = part.alternatives +
                ImportAlternative(ImportField.subject, ImportAlternativeKind.abbreviation, listOf(part.subject, match)),
        )
    }

    private val nonLetters = Regex("""[^\p{L}\p{M}\p{Nl}]+""")
}
