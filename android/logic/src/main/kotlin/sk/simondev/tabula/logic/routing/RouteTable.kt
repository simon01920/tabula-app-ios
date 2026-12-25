package sk.simondev.tabula.logic.routing

/**
 * Validation and lookup of route ids (`-TabulaScreen <id>`): lowercase ASCII words separated by "." or "-", e.g. `today`,
 * `timetable.week`, `debug-platform`. Each feature owns a prefix, so ids of different features never collide by accident.
 *
 * [registered]: ids in registration order.
 */
class RouteTable(registered: List<String>) {
    /** Why an id was rejected at registration. */
    sealed interface Problem {
        /** The same id was registered more than once ([positions] after the first). */
        data class Duplicate(val id: String, val positions: List<Int>) : Problem {
            override fun toString() = "duplicate route id \"$id\" at positions $positions"
        }
        /** The id does not match the route id syntax. */
        data class InvalidID(val id: String, val position: Int) : Problem {
            override fun toString() = "invalid route id \"$id\" at position $position"
        }
    }

    /** Outcome of resolving a requested id. */
    sealed interface Resolution {
        /** No `-TabulaScreen` given: the app shell's normal start. */
        data object None : Resolution
        /** A registered id; [position] indexes the registration order. */
        data class Matched(val id: String, val position: Int) : Resolution
        /** Nothing is registered under the id: the shell is shown and the debug screen lists it, so a typo is visible. */
        data class Unknown(val id: String) : Resolution
    }

    val ids: List<String> = registered.toList()
    /** Problems found while registering. */
    val problems: List<Problem>
    /** First registration of each id wins. */
    private val index: Map<String, Int>

    init {
        val positions = ids.withIndex().groupBy({ it.value }, { it.index })
        index = positions.mapValues { it.value.first() }
        problems = ids.withIndex().filter { !isValidID(it.value) }.map { Problem.InvalidID(it.value, it.index) } +
            positions.filterValues { it.size > 1 }.toSortedMap().map { Problem.Duplicate(it.key, it.value.drop(1)) }
    }

    /** Resolves a requested id (`LaunchOptions.screen`). */
    fun resolve(requested: String?): Resolution = when {
        requested == null -> Resolution.None
        else -> index[requested]?.let { Resolution.Matched(requested, it) } ?: Resolution.Unknown(requested)
    }

    companion object {
        private val syntax = Regex("[a-z][a-z0-9]*([.-][a-z0-9]+)*")

        fun isValidID(id: String): Boolean = syntax.matches(id)

        /** One-line developer description of a resolution, e.g. `requested "today" → today`. */
        fun summary(resolution: Resolution): String = when (resolution) {
            Resolution.None -> "no -TabulaScreen → app shell"
            is Resolution.Matched -> "requested \"${resolution.id}\" → ${resolution.id}"
            is Resolution.Unknown -> "UNKNOWN \"${resolution.id}\" → app shell"
        }
    }
}
