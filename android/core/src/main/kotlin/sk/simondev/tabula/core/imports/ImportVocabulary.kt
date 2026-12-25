package sk.simondev.tabula.core.imports

import kotlin.math.abs
import sk.simondev.tabula.core.calendar.Weekday
import sk.simondev.tabula.core.model.LessonType
import sk.simondev.tabula.core.support.characterCount
import sk.simondev.tabula.core.support.parts

object ImportVocabulary {
    private val dayNames: List<List<String>> = listOf(
        // Monday
        listOf("monday", "mon", "mo", "pondelok", "po", "pondeli", "poniedzialek", "pon", "pn", "hetfo", "h", "he", "luni", "lu",
         "montag", "lundi", "lun", "понеділок", "пн", "понедељак", "пон", "ponedeljak", "月曜日", "月曜", "月",
         "星期一", "周一", "週一", "礼拜一", "禮拜一"),
        // Tuesday
        listOf("tuesday", "tue", "tues", "tu", "utorok", "ut", "utery", "wtorek", "wt", "kedd", "k", "ke", "marti", "ma",
         "dienstag", "di", "mardi", "mar", "вівторок", "вт", "уторак", "уто", "utorak", "uto", "火曜日", "火曜", "火",
         "星期二", "周二", "週二", "礼拜二", "禮拜二"),
        // Wednesday
        listOf("wednesday", "wed", "we", "streda", "st", "streda", "sroda", "sr", "szerda", "sze", "sz", "miercuri", "mi",
         "mittwoch", "mercredi", "mer", "me", "середа", "ср", "среда", "сре", "sreda", "sre", "水曜日", "水曜", "水",
         "星期三", "周三", "週三", "礼拜三", "禮拜三"),
        // Thursday
        listOf("thursday", "thu", "thur", "thurs", "th", "stvrtok", "st", "ctvrtek", "ct", "czwartek", "czw", "cz", "csutortok",
         "cs", "csut", "joi", "jo", "donnerstag", "do", "jeudi", "jeu", "je", "четвер", "чт", "четвртак", "чет",
         "cetvrtak", "cet", "木曜日", "木曜", "木", "星期四", "周四", "週四", "礼拜四", "禮拜四"),
        // Friday
        listOf("friday", "fri", "fr", "piatok", "pi", "patek", "pa", "piatek", "pt", "pia", "pentek", "p", "pe", "vineri",
         "vi", "freitag", "vendredi", "ven", "ve", "пʼятниця", "п'ятниця", "пятниця", "пт", "петак", "пет", "petak", "pet",
         "金曜日", "金曜", "金", "星期五", "周五", "週五", "礼拜五", "禮拜五"),
        // Saturday
        listOf("saturday", "sat", "sa", "sobota", "so", "sob", "szombat", "szo", "szom", "sambata", "sam", "samstag", "samedi",
         "субота", "сб", "суб", "subota", "sub", "土曜日", "土曜", "土", "星期六", "周六", "週六", "礼拜六", "禮拜六"),
        // Sunday
        listOf("sunday", "sun", "su", "nedela", "ne", "nedele", "niedziela", "nd", "niedz", "vasarnap", "v", "va", "duminica",
         "du", "sonntag", "so", "dimanche", "dim", "di", "неділя", "нд", "недеља", "нед", "nedelja", "ned", "日曜日",
         "日曜", "日", "星期日", "星期天", "周日", "週日", "礼拜日", "禮拜日", "礼拜天"),
    )

    private val dayIndex: Map<String, Set<Weekday>> = HashMap<String, MutableSet<Weekday>>().apply {
        dayNames.forEachIndexed { offset, names ->
            for (name in names) getOrPut(ImportText.fold(name)) { LinkedHashSet() } += Weekday.entries[offset]
        }
    }

    private val fullNames: List<Pair<String, Weekday>> = dayNames.flatMapIndexed { offset, names ->
        names.map(ImportText::fold).filter { it.length >= 5 }.map { it to Weekday.entries[offset] }
    }

    fun days(text: String): Set<Weekday> {
        val line = text.parts('\n').firstOrNull() ?: return emptySet()
        val word = ImportText.fold(line).trim { it in "()[]（）.,:;-–— " }
        dayIndex[word]?.let { return it }
        val first = word.parts(' ').firstOrNull()
        if (first != null && first.length < word.length) {
            val head = first.trim { it in "()[]（）.,:;" }
            val hit = dayIndex[head]
            if (hit != null && (head.length >= 2 || head.any { it > '\u007F' })) return hit
        }
        if (word.characterCount < 3 || !word.all(Char::isLetter)) return emptySet()
        val hits = fullNames.filter { it.first.startsWith(word) }.map { it.second }.toSet()
        return if (hits.size == 1) hits else emptySet()
    }

    /** The day labels of a page and whether they stand side by side (a week) instead of below each other. */
    data class DayLabels(val labels: List<RecognizedLine>, val areAcross: Boolean)

    fun dayLabels(lines: List<RecognizedLine>): DayLabels {
        // A page has at most two weeks of labels; the cap keeps hostile input fast.
        val candidates = lines.asSequence().filter { it.text.toByteArray().size <= 80 }.map { it to days(it.text) }
            .filter { it.second.isNotEmpty() }.take(200).toList()
        fun run(labels: List<Pair<RecognizedLine, Set<Weekday>>>): Pair<List<RecognizedLine>, Int> {
            var previous = 0
            val kept = ArrayList<RecognizedLine>()
            val distinct = HashSet<Int>()
            for ((line, found) in labels) {
                val next = found.filter { it.rawValue > previous }.minOrNull()
                // Otherwise: week B starts again.
                    ?: (if (previous >= 5 || distinct.size >= 4) found.min() else continue)
                previous = next.rawValue
                distinct += previous
                kept += line
            }
            return kept to distinct.size * 100 + kept.sumOf { minOf(9, it.text.characterCount) }
        }
        var best = DayLabels(emptyList(), false)
        var bestScore = 0
        for ((seed, _) in candidates) {
            val a = seed.flat ?: seed.box
            val across = run(candidates.filter { abs((it.first.flat ?: it.first.box).midY - a.midY) < a.height }.sortedBy { it.first.box.midX })
            val down = run(candidates.filter { (line, _) ->
                val b = line.flat ?: line.box
                minOf(a.maxX, b.maxX) > maxOf(a.minX, b.minX) // left-aligned or centred: they share some width
            }.sortedBy { it.first.box.midY })
            if (across.second > bestScore) { best = DayLabels(across.first, true); bestScore = across.second }
            if (down.second > bestScore) { best = DayLabels(down.first, false); bestScore = down.second }
        }
        return best
    }

    // Lesson types

    private val typeWords: Map<LessonType, List<String>> = mapOf(
        LessonType.lecture to listOf("lecture", "lect", "lec", "prednaska", "pred", "prednasky", "vorlesung", "vl", "wyklad", "eloadas", "ea",
                   "curs", "cours", "cm", "лекція", "лекция", "лек", "предавање", "predavanje", "講義", "讲座", "讲课", "講課"),
        LessonType.seminar to listOf("seminar", "sem", "seminare", "seminarium", "seminaire", "семінар", "семинар", "семинар", "ゼミ", "研讨课", "討論課"),
        LessonType.lab to listOf("lab", "laboratory", "labs", "laboratorium", "laboratorne", "labor", "laborator", "tp", "лаб", "лабораторна",
               "лабораторија", "実験", "实验", "實驗"),
        LessonType.tutorial to listOf("tutorial", "tut", "cvicenie", "cviceni", "cv", "cvic", "cwiczenia", "cw", "ubung", "ub", "ue", "gyakorlat",
                    "gyak", "gy", "td", "practica", "practical", "практичне", "практ", "вежбе", "vezbe", "演習", "习题课", "習題課"),
    )

    private val typeLetters: Map<String, Map<String, LessonType>> = mapOf(
        "sk" to mapOf("p" to LessonType.lecture, "c" to LessonType.tutorial, "s" to LessonType.seminar, "l" to LessonType.lab),
        "cs" to mapOf("p" to LessonType.lecture, "c" to LessonType.tutorial, "s" to LessonType.seminar, "l" to LessonType.lab),
        "pl" to mapOf("w" to LessonType.lecture, "c" to LessonType.tutorial, "s" to LessonType.seminar, "l" to LessonType.lab),
        "ro" to mapOf("c" to LessonType.lecture, "s" to LessonType.seminar, "l" to LessonType.lab),
        "hu" to mapOf("e" to LessonType.lecture, "g" to LessonType.tutorial, "l" to LessonType.lab),
        "de" to mapOf("v" to LessonType.lecture, "u" to LessonType.tutorial, "s" to LessonType.seminar, "p" to LessonType.lab),
        "en" to mapOf("l" to LessonType.lecture, "t" to LessonType.tutorial, "s" to LessonType.seminar),
    )

    private val typeIndex: Map<String, LessonType> =
        HashMap<String, LessonType>().apply { for ((type, words) in typeWords) for (word in words) put(ImportText.fold(word), type) }

    fun lessonType(token: String, bracketed: Boolean, languages: List<String>): LessonType? {
        val word = ImportText.fold(token).trim { it in "()[]（）.,:;" }
        typeIndex[word]?.let { return it }
        if (!bracketed || word.length != 1) return null
        return languages.firstNotNullOfOrNull { typeLetters[it.take(2).lowercase()]?.get(word) }
    }

    // Rooms and teachers

    val roomWords: Set<String> = listOf(
        "aula", "auditorium", "gym", "pc", "studio", "hall", "telocvicna", "lab", "labo", "poslucharen", "ucebna", "uc", "miestnost", "mistnost",
        "room", "rm", "raum", "turnhalle", "sporthalle", "sala", "sali", "salle", "gymnase", "terem", "tornaterem",
        "tornacsarnok", "amfi", "amfiteatru", "amfiteatr", "kab", "kabinet", "аудиторія", "ауд", "кабінет", "каб", "лаб",
        "спортзал", "учионица", "сала", "ucionica", "fiskulturna", "教室", "体育館", "体育馆", "礼堂", "講堂", "讲堂",
    ).map(ImportText::fold).toSet()

    val teacherTitles: Set<String> = listOf(
        "mgr", "ing", "bc", "dr", "phdr", "rndr", "paeddr", "mudr", "judr", "doc", "prof", "phd", "mr", "mrs", "ms",
        "miss", "herr", "frau", "mme", "mlle", "inz", "pan", "pani", "dott", "пан", "пані", "доц", "проф", "д-р", "др",
    ).map(ImportText::fold).toSet()
}
