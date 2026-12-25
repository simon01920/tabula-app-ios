package sk.simondev.tabula.core.reminders

data class ReminderDiff<Item : PlannedReminder>(
    val toAdd: List<Item>,
    val toRemove: List<ReminderID>,
    val unchanged: List<ReminderID>,
    val changed: List<ReminderID>,
) {
    val isEmpty: Boolean get() = toAdd.isEmpty() && toRemove.isEmpty()

    companion object {
        fun <Item : PlannedReminder> between(old: List<Item>, new: List<Item>): ReminderDiff<Item> {
            val oldByID = index(old)
            val newByID = index(new)
            val (kept, added) = newByID.keys.partition { it in oldByID }
            val (unchanged, changed) = kept.partition { oldByID[it] == newByID[it] }
            return ReminderDiff(
                (added + changed).sorted().map(newByID::getValue), (oldByID.keys.filter { it !in newByID } + changed).sorted(), unchanged,
                changed,
            )
        }

        /** Against what the system still has: only the IDs are known, and only ours are touched. */
        fun <Item : PlannedReminder> reconciling(pending: List<String>, new: List<Item>): ReminderDiff<Item> {
            val known = pending.filter(ReminderID::isPlannerID).map(::ReminderID).toSet()
            val newByID = index(new)
            val (unchanged, added) = newByID.keys.partition { it in known }
            return ReminderDiff(added.map(newByID::getValue), known.filter { it !in newByID }.sorted(), unchanged, emptyList())
        }

        private fun <Item : PlannedReminder> index(items: List<Item>): Map<ReminderID, Item> =
            items.distinctBy { it.id }.associateBy { it.id }.toSortedMap()
    }
}

data class ReminderPlanDiff(val notifications: ReminderDiff<PlannedNotification>, val alarms: ReminderDiff<PlannedAlarm>) {
    val isEmpty: Boolean get() = notifications.isEmpty && alarms.isEmpty

    companion object {
        fun diff(old: ReminderPlan?, new: ReminderPlan) = ReminderPlanDiff(
            ReminderDiff.between(old?.notifications.orEmpty(), new.notifications), ReminderDiff.between(old?.alarms.orEmpty(), new.alarms),
        )
    }
}
