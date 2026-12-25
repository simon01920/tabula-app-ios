package sk.simondev.tabula.logic

import sk.simondev.tabula.core.support.compareScalars

/** Orders text by Unicode scalars like Swift's `String <` (Kotlin compares UTF-16 units). */
internal fun <T> Comparator<T>.thenByText(selector: (T) -> String): Comparator<T> =
    thenComparator { a, b -> compareScalars(selector(a), selector(b)) }

/** The same as the first criterion. */
internal fun <T> compareByText(selector: (T) -> String): Comparator<T> = Comparator { a, b -> compareScalars(selector(a), selector(b)) }
