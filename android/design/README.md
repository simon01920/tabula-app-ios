# :design — SwiftUI construct to Kotlin call

`import sk.simondev.tabula.design.*` (and `sk.simondev.tabula.logic.theme.*` for `AppSymbol`, `DesignTokens`, `LessonTileStyle`).
Measured on the iOS screenshots: do not add your own paddings, colours or fonts to these controls.
See everything: `bash android/tools/shot.sh <out> debug.design` (more routes: `app/src/debug/.../DebugScreens.kt`; `THEMES="light dark ax"`).

## Rules
1. All controls are stateless: pass the value and a change function (`Toggle("Title", on, { on = it })`).
2. Text is `Text(l10n("catalog.key", args))`; user data is `Text(name)`. Never a literal.
3. Inside a `Section`, **every direct child is one row**. The section adds the insets (20 / 15), the separator and the card. A
   composable that emits three children makes three rows (as in SwiftUI). Wrap in one `Column` for one row.
4. A row that reacts as a whole is `NavigationLink`, `NavigationRow`, `ButtonRow`, `TapRow` or `CheckRow`; it must be the direct child.
   `Button` inside a row is only that button.
5. One page = `NavigationPage` with `Form`, `GroupedList` or `ScrollView` in it. Free content pads itself with `LocalSafeArea.current`.
6. Android back: `OnBack { }`, never `BackHandler` (hidden tabs and pages stay composed). Close a sheet or page: `LocalDismiss.current()`.
7. Sheets, alerts, menus: call them anywhere in the page, next to the content; they draw above everything and see your CompositionLocals.
8. Accessibility sizes: `AdaptiveLayout.isStacked`. Text is never capped. Reduce Motion: `LocalTraits.current.reduceMotion`.

## Text, colour, icons
| SwiftUI | Kotlin |
|---|---|
| `Text("key")`, `Text("key \(n)")` | `Text(l10n("key"))`, `Text(l10n("key %lld", n))` |
| `.font(.headline)`, `.title2.weight(.semibold)`, `.caption.bold()` | `font = Font.headline`, `Font.title2.semibold()`, `Font.caption.bold()` |
| `TypeScale.rowTitle`, `.timeStyle()`, `.countdownStyle()` | `TypeScale.rowTitle`, `Font.body.timeStyle()`, `Font.title3.countdownStyle()` |
| `.font(.system(size: 16, weight: .medium))` | `Font.system(16.dp, FontWeight.Medium)` (does not follow the text size) |
| `.monospacedDigit()`, `design: .rounded`, `.monospaced` | `.monospacedDigit()`, `.rounded()`, `.monospaced()` on the font |
| `.foregroundStyle(.secondary)` on a text / on a container | `color = Color.secondary` / `Styled(color = Color.secondary) { … }` |
| `.lineLimit(1).minimumScaleFactor(0.7)`, `.strikethrough()` | `maxLines = 1, minScale = .7f`, `strikethrough = true` |
| `Color.ink .onInk .correction .changed .pencil .highlighter` | the same names on `Color` |
| `.primary .secondary .tertiary .quaternary`, `.red .orange .green …` | the same names on `Color` (lower case; `Color.Red` is Android's) |
| `.background(.quaternary)`, `Color(uiColor: .systemGray5)` | `Color.fill` / `Color.quaternaryFill`, `Color.systemGray5` |
| `Color(colorValue)`, `token.color`, `color.gradient` | `Color(colorValue)`, `token.color`, `color.gradient` (a `Brush`) |
| `DesignTokens.Surface.page / .card / .nestedCard` | `Surface.page / .card / .nestedCard` |
| `.cardSurface(cornerRadius:)` | `Modifier.cardSurface(16.dp)` |
| `RoundedRectangle(cornerRadius: 12, style: .continuous)`, `Capsule()` | `ContinuousShape(12.dp)`, `CapsuleShape` |
| `Image(systemName: "bell")`, `Image(.room)` | `Icon("bell")`, `Icon(AppSymbol.room)`; TalkBack text: `label = l10n("…")` |
| the same symbol outside a list row (`Image`, chips, `.titleAndIcon`) | drawings have the `.large` scale of list labels; pass a font of .84 x the size there |
| `Image(...).resizable().frame(width: 28, height: 28)` | `Icon("bell", size = 28.dp)`; `ScaledIcon(AppSymbol.room, base = 28.dp, maximum = 44.dp)` |
| `Label("key", systemImage: "bell")`, `.labelStyle(.adaptive)` | `Label(l10n("key"), "bell")`, `style = LabelStyle.Adaptive` |
| `Label { a } icon: { b }` | `Label(icon = { b() }) { a() }` |
| `@ScaledMetric(relativeTo: .title3) var x = 28` | `val x = scaledMetric(28.dp, FontRole.Title3)` |
| `UIImage(systemName:) != nil` | `AppSymbol.exists(name)`; a new symbol: add it in `tools/icons.py`, run it |
| drawable for widgets, notifications, watch | `R.drawable.ic_mappin_and_ellipse` (dots become underscores) |

## Screens
| SwiftUI | Kotlin |
|---|---|
| `NavigationStack { … }` | `NavigationStack { FirstPage() }`; by hand: `val nav = rememberNavigator()`, `nav.push { Page() }`, `nav.pop()` |
| `.navigationTitle("Tasks")` (large) + `.toolbar` | `NavigationPage(title, TitleMode.Large, leading = { … }, trailing = { … }) { Form { … } }` |
| `.navigationBarTitleDisplayMode(.inline)`, `.navigationSubtitle` | `TitleMode.Inline` (default), `subtitle = "…"` |
| title at the left with a `toolbarTitleMenu` (Timetable) | `leadingTitle = true, titleMenu = { MenuItem(…) }`; own title view: `titleContent = { }` |
| `.navigationDestination(item: $x) { Detail($0) }` | `NavigationDestination(x, { x = null }) { Detail(it) }` |
| `ToolbarItem { Button { Image(systemName: "plus") } }` | `ToolbarButton("plus", l10n("a11y.add"), { … })` |
| `.cancellationAction` / `.confirmationAction` text button | `ToolbarButton(null, l10n("…cancel"), { … })` / the same with `bold = true` |
| `SheetCloseButton()` | `SheetCloseButton(LocalDismiss.current)` |
| `ToolbarItemGroup` (one glass shape), `ToolbarSpacer(.fixed)` | `ToolbarGroup { ToolbarItem("chevron.backward", label, { }); … }`; groups side by side are spaced already |
| `Menu` in the toolbar | `ToolbarMenu("slider.horizontal.3", label) { MenuItem(…) }` |
| `.safeAreaInset(edge: .bottom) { bar }` | `bottomBar = { … }` of `NavigationPage` |
| `TabView { Tab(…) }.tabViewStyle(.sidebarAdaptable)` | `TabView(listOf(TabItem(title, "sun.max.fill") { … }), index, { index = it })` (use the `.fill` icons) |
| `NavigationSplitView`, `.inspector` | `SplitView(side = { … }, main = { … })`, `sideAtEnd = true`; the screen decides when (`LayoutWidth`) |
| `.readableWidth()` | `ReadableWidth { … }` |
| `.sheet(isPresented:)`, `.sheet(item:)`, `.presentationDetents([.medium, .large])` | `Sheet(shown, { shown = false }) { … }`, `Sheet(item, { item = null }, listOf(Detent.Medium, Detent.Large)) { … }` |
| `.interactiveDismissDisabled(dirty)` | in the sheet: `InteractiveDismissDisabled(dirty) { askToDiscard() }` (runs on Android back) |
| `@Environment(\.dismiss)` | `val dismiss = LocalDismiss.current` |
| `.fullScreenCover(isPresented:)` | `FullScreenCover(shown, { shown = false }) { … }` |
| `EditorScaffold(titleKey:initial:canSave:save:)` | in `:app`: `editors.EditorScaffold(title, initial, { it.canSave }, { model.apply(…) }) { draft, edit -> Section { … edit { it.copy(…) } } }` |
| `NavigationStack(path: $path)`, `.navigationDestination(for:)` | `NavigationStack(path, { path = it }, { step -> Page(step) }) { FirstPage() }` |
| `.navigationBarBackButtonHidden`, `.toolbar(.hidden, for: .tabBar)` | `NavigationPage(hidesBack = true)`, `HidesTabBar(dirty)` |
| `.disabled(x)` on a Form or Section | `Disabled(x) { … }` around it |
| `.alert("t", isPresented:) { } message: { }` | `Alert(title, shown, { shown = false }, message, listOf(AlertAction("OK") { … }))`; fields: `fields = { … }` |
| `.confirmationDialog(titleVisibility: .visible)` | `ConfirmationDialog(title, shown, { shown = false }, message, listOf(AlertAction(t, AlertAction.Role.Destructive) { }))` |
| `.popover`, `.popoverTip`, `TipView` | `Popover(shown, { shown = false }, { TipContent(title, text, "star") { … } }) { anchor }`; inline tip: `Banner(…)` |

## Lists
| SwiftUI | Kotlin |
|---|---|
| `Form { }`, short `List { }` | `Form { Section(…) { … } }` (all rows are composed) |
| long `List { ForEach }` | `GroupedList { section(…) { … }; rows(items, { it.id }, header = "…") { item -> … } }` (lazy) |
| `Section { } header: { Text } footer: { Text }` | `Section(header = l10n("…"), footer = l10n("…")) { … }`; views: `headerContent = { }`, `footerContent = { }` |
| `.listRowBackground(Color.clear)` for all rows | `Section(background = Color.Transparent) { … }` (rows then have no insets) |
| `.listRowInsets`, `.listRowBackground`, `.listRowSeparator(.hidden)` on a row | `Modifier.listRowInsets(PaddingValues(…))`, `.listRowBackground(c)`, `.listRowSeparatorHidden()` on the direct child |
| `NavigationLink { Detail() } label: { … }` | `NavigationLink({ Detail() }) { Text("…") }` |
| `Button` row that looks like a link | `NavigationRow({ open() }) { … }` |
| `Button("Add…", systemImage:)` row, `role: .destructive` | `ButtonRow(title, { … }, icon = "plus.circle")`, `destructive = true`, `centered = true` |
| any other tappable row | `TapRow({ … }) { … }` |
| `LabeledContent("Room", value: "214")` | `LabeledContent(l10n("room"), "214")`; view: `LabeledContent(title) { … }` |
| `SettingsRowLabel(key, symbol:, color:)` | `SettingsRowLabel(l10n("key"), "bell.fill", Color.pink)` |
| `DisclosureGroup(isExpanded:)` | `DisclosureGroup(open, { open = it }, { Text("…") }) { rows }` |
| `.swipeActions(edge:allowsFullSwipe:)` | `SwipeActions(leading = listOf(SwipeAction(title, "checkmark", Color.green) { }), trailing = …, trailingFullSwipe = false) { TapRow(…) }`; plain content: `padded = true` |
| `.contextMenu { }` | `ContextMenu({ MenuItem(…) }, Modifier.listRowInsets()) { menu -> TapRow({ … }, onLongClick = menu) { … } }` |
| `.onMove`, `.onDelete`, `EditButton`, `\.editMode` | `ReorderableRows(items, { it.id }, editing, onMove = { from, to -> … }, onDelete = { i -> … }) { row }`; `to` = the final index, **not** Swift's `toOffset` |
| `.searchable(text:prompt:)` | `SearchField(query, { query = it }, l10n("…"))` in a transparent `Section` |
| `.refreshable { }` | `Refreshable({ reload() }) { Form { … } }` |
| `ContentUnavailableView(title, systemImage:, description:)` | `ContentUnavailableView(title, "tray", description = "…") { Button(…) }` |
| `LazyVGrid(columns: [GridItem(.adaptive(minimum: 48))])` | `AdaptiveGrid(48.dp, spacing = 12.dp) { … }` (few items) |
| `Divider()` | `Divider()` |

## Controls
| SwiftUI | Kotlin |
|---|---|
| `Button("…")`, `.bordered`, `.borderedProminent`, `.controlSize(.large)`, `.plain` | `Button(title, { }, style = ButtonStyle.BorderedProminent, size = ControlSize.Large)`; `Button({ }, style = ButtonStyle.Plain) { label }` |
| `Button { Image }` in content | `IconButton("xmark", label, { … })` (44 dp) |
| `Toggle("…", isOn:)` | `Toggle(title, on, { on = it }, icon = "bell")` |
| `Stepper`, `ValueStepper` | `Stepper({ minus }, { plus }) { label }`, `ValueStepper(title, n, { n = it }, 1..4)` |
| `Picker(.segmented)`, `.adaptiveSegmentedPicker()` | `SegmentedPicker(options, value, { value = it }) { titleOf(it) }`, `AdaptiveSegmentedPicker(label, …)` |
| `Picker(.menu)` (the default in forms) | `MenuPicker(label, options, value, { value = it }) { titleOf(it) }`; without label: `PickerMenu(…)` |
| `Picker(.inline)`, `.navigationLink`, `.longValuePicker()` | `InlinePicker(…)`, `LinkPicker(…)`, `LongValuePicker(…)` |
| `Menu { Button; Section; Picker(.inline); Menu } label: { }` | `Menu({ MenuItem(title, "pencil") { }; MenuSection("…") { MenuItem(t, checked = on) { } }; Submenu(t, value = v) { … } }) { label }` |
| `DateRow`, `DatePicker(.date)`, `.labelsHidden()` | `DatePicker(label, localDate, { … }, firstWeekday)`, `showsLabel = false`; month only: `CalendarPicker(…)` |
| `TimeRow`, `DatePicker(.hourAndMinute)`, `.wheel` | `TimePicker(label, localTime, { … }, is24Hour)`, `TimeWheels(…)`, any drum: `WheelRow { Wheel(items, i, { }, label) }` |
| `ColorPicker(selection:supportsOpacity: false)` | `ColorPicker(label, colorValue, { … })` |
| `TextField`, `axis: .vertical`, `.focused` | `TextField(text, { text = it }, label, prompt = "…", wraps = true, focus = requester, keyboard = KeyboardOptions(…))` |
| `LabeledTextField`, `EditorTitleField`, `EditorHintField` | same names, texts instead of keys |
| `ValidationMessage(key:severity:)` | `ValidationMessage(text, ValidationSeverity.hint)` |
| `ProgressView(value:)`, `ProgressView()` | `ProgressBar(.4f)`, `ProgressView(size = ControlSize.Large)` |
| `NowMarker(size: .small)`, `HighlighterStroke()` | `NowMarker(size = NowMarkerSize.Small)`, the `Shape` `HighlighterStroke` |
| `SubjectBadge(subject:size:)`, `LessonStatusBadge`, `ProBadge()` | `SubjectBadge(color, symbol, name, shortName, size = 32.dp)`, `LessonStatusBadge(text, symbol, tint)`, `ProBadge()` |
| chip, notice card | `Chip(text, icon = "checklist")`, `Banner(title, text, icon = "bell.badge", onClose = { })` |
| `AdaptiveStack(spacing: 12) { }` | `AdaptiveStack(spacing = 12.dp) { }`; a child with `maxWidth: .infinity`: `Modifier.expands()` |
| `.glassEffect()` | `Modifier.glass(ContinuousShape(20.dp))` |
| `.sensoryFeedback(.success, trigger:)` | `SensoryFeedback(added)`; `rememberHaptics().impact()` |

## Regenerating
Symbols: `py -3 android/tools/icons.py [preview.png]`. Rounded digits: `android/tools/rounded_font.py`. System words (Cancel, Done, Close …):
`l10n/overrides/design/<lang>.json`, keys `system.*`. Font and icon licences ship in `assets/licenses` (show them under Acknowledgments).

Origin of the 184 symbols: 66 are built from Lucide 1.96.0 paths (ISC, `LUCIDE` in `icons.py`), 118 are our own shapes typed by
hand there. None come from Material Symbols or SF Symbols files, and none were auto-traced. The families bell, calendar, person, cap,
backpack, map pin, stethoscope, checklist, books and clipboard are Lucide shapes on purpose, so they look different from iOS; their filled
variants fill the same outline. New ones: Lucide or your own geometry, never an Apple outline.
