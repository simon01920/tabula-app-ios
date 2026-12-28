# Student tools: on-device checklist (STUDENT_TOOLS.md)

## Grades, revision plan, revision sessions (iOS)

Debug launch routes: `grades`, `grades.subject`, `grades.editor`, `exams.plan-revision`, `exams.detail`, with
`-TabulaSeed secondary` (grades 1-5) or `university` (percent).

### Grades
- [ ] Empty (`-TabulaSeed empty` or a fresh timetable): Exams tab shows "Grades" above the empty exam state; the page says
      "No Grades Yet" with "Add Grade".
- [ ] Normal: overall average, subjects with average and count; period picker only when there is more than one period.
- [ ] A period without grades says so and keeps the picker.
- [ ] Add: subject, grade "1,5" and "1.5" both accepted; "abc", "1.234" and weight 0 show the reason; Save disabled.
- [ ] Edit by tapping; swipe deletes; Delete in the editor asks first. Cancel with changes asks first.
- [ ] A finished exam: "Add Grade" pre-fills subject, title and date.
- [ ] Deleting a subject lists the grades in the confirmation.

### Revision
- [ ] Upcoming exam without sessions: section with the explanation and "Plan Revision"; an exam today has no section.
- [ ] Sheet: changing count, length, switches and "Finish by" updates the preview at once; swipe removes a session and the
      button count follows.
- [ ] More sessions than fit: the sheet says how many do not fit. No free time at all: says so, button disabled.
- [ ] "Add N Sessions": sessions appear in the exam detail and Tasks with a time range; tick and untick works and the
      reminder of a ticked session is gone (notification list / reminder health).
- [ ] "Change Plan" keeps finished sessions.
- [ ] Delete an exam with open sessions: the confirmation says so.
- [ ] Task editor of a session: no Type picker; "Starts" (read only) and "Ends"; save keeps it a session with its length.

### Every screen above
- [ ] Dynamic Type XXL and AX5: nothing clipped; rows stack; the sheet's bottom button still reachable.
- [ ] Dark mode: overdue session and ticks readable.
- [ ] German and Slovak: "Sessions hinzufügen"-length labels wrap.
- [ ] CJK (ja / zh-Hans) subject and topic names.
- [ ] VoiceOver: subject row reads name, average, count; grade row reads name, value, weight, date and offers Delete;
      session row reads topic, date, time, state and toggles with a double tap; preview row offers Remove.
- [ ] 44 pt: ticks, rows, buttons.
- [ ] iPad / wide: Grades opens in the detail column; its row stays highlighted; subject page has Back.
