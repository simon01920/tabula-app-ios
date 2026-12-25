package sk.simondev.tabula.core.schedule

import sk.simondev.tabula.core.calendar.LocalTime
import sk.simondev.tabula.core.model.*

/** A bell schedule with its periods sorted and indexed. */
class BellScheduleIndex(val schedule: BellSchedule) {
    val periods: List<Period> = schedule.periods.sortedWith(compareBy(Period::start, Period::end, Period::id))
    val positionByID: Map<EntityID<Period>, Int> =
        HashMap<EntityID<Period>, Int>().apply { periods.forEachIndexed { position, period -> putIfAbsent(period.id, position) } }
    val positionsByKind: Map<PeriodKind, List<Int>> = periods.indices.groupBy { periods[it].kind }

    val id: EntityID<BellSchedule> get() = schedule.id
    val lessonPositions: List<Int> get() = positionsByKind[PeriodKind.lesson].orEmpty()

    /** The period's kind and its 0-based place among periods of that kind. */
    fun ordinal(of: EntityID<Period>): Pair<PeriodKind, Int>? {
        val position = positionByID[of] ?: return null
        val kind = periods[position].kind
        return kind to positionsByKind.getValue(kind).indexOf(position)
    }

    fun position(ofOrdinal: Int, kind: PeriodKind): Int? = positionsByKind[kind]?.getOrNull(ofOrdinal)

    fun lessonNumber(atPosition: Int): Int? = lessonPositions.indexOf(atPosition).takeIf { it >= 0 }?.let { it + 1 }

    override fun equals(other: Any?): Boolean = other is BellScheduleIndex && schedule == other.schedule
    override fun hashCode(): Int = schedule.hashCode()
}

data class PlacedSlot(
    val startTime: LocalTime,
    val endTime: LocalTime,
    val periodID: EntityID<Period>? = null,
    val periodLabel: String? = null,
    val periodNumber: Int? = null,
    val periodSpan: Int? = null,
    val coveredPeriodIDs: List<EntityID<Period>> = emptyList(),
    val mappedByOrdinal: Boolean = false,
    val truncatedFromSpan: Int? = null,
)

enum class SlotFailure { noBellSchedule, periodNotInSchedule, invalidTimeRange }

/** What placing a slot gives (Swift `Result<PlacedSlot, SlotFailure>`). */
sealed interface Placement {
    data class Placed(val slot: PlacedSlot) : Placement
    data class Failed(val failure: SlotFailure) : Placement
}

object SlotPlacement {
    fun place(slot: LessonSlot, schedule: BellScheduleIndex?, ordinalSources: List<BellScheduleIndex>): Placement {
        if (slot is LessonSlot.Time) {
            return if (slot.end > slot.start) Placement.Placed(PlacedSlot(slot.start, slot.end)) else Placement.Failed(SlotFailure.invalidTimeRange)
        }
        slot as LessonSlot.Period
        if (schedule == null) return Placement.Failed(SlotFailure.noBellSchedule)
        val own = schedule.positionByID[slot.periodID]
        // Another schedule's period: the same ordinal among periods of the same kind.
        val ordinal = if (own == null) ordinalSources.firstNotNullOfOrNull { it.ordinal(slot.periodID) } else null
        val first = own ?: ordinal?.let { (kind, index) -> schedule.position(index, kind) }
            ?: return Placement.Failed(SlotFailure.periodNotInSchedule)
        val requested = maxOf(1, slot.span)
        val covered = listOf(first) + schedule.lessonPositions.filter { it > first }.take(requested - 1)
        val start = schedule.periods[first]
        val end = schedule.periods[covered.last()].end
        if (end <= start.start) return Placement.Failed(SlotFailure.invalidTimeRange)
        return Placement.Placed(PlacedSlot(
            start.start, end, start.id, start.label, schedule.lessonNumber(first), covered.size,
            covered.map { schedule.periods[it].id }, mappedByOrdinal = own == null,
            truncatedFromSpan = requested.takeIf { covered.size < it },
        ))
    }
}
