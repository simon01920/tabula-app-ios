# ПС-Розклад: test for a student volunteer / тест для студента-волонтера

Spec: `docs/specs/SCHOOL_SYNC_ROZKLAD.md` (open points UA-1 … UA-6). Tabula reads the **public timetable export** of a university
that uses ПС-Розклад, without signing in. The app has no screens for it yet, so this test happens **in a browser only**. You
download nothing, send nothing and sign in nowhere.

**Nothing personal.** Do not send the university's name, your group, teachers' names, screenshots, links or saved pages. Answer each
point only with *yes/no*, a number or a letter you see. Do the test in a teaching week (not in the holidays).

## English
### A. Is the export there?
- [ ] A1 Open your university's timetable page. Does its address contain `/cgi-bin/timetable.cgi`? yes/no.
- [ ] A2 Replace `timetable.cgi` and everything after it with `timetable_export.cgi` and open it. What happens: *a page with
      parameters ("ПС-Розклад-експорт")* / *an error* / *a sign-in page* / *a "checking your browser" page* / *a certificate warning
      (stop here)*?
- [ ] A3 Does the address start with `https://`? yes/no. Is there a port (a colon and a number after the name)? yes/no.
- [ ] A4 Add `?req_type=obj_list&req_mode=group&show_ID=yes&req_format=json&coding_mode=UTF8` after `timetable_export.cgi`. Do you
      see text with `"departments"`? yes/no. Is the Ukrainian text readable (not `Ð`/`Ã` signs)? yes/no. Does your group's `"ID"` start
      with `-`? yes/no.
- [ ] A5 In the browser's developer tools (Network tab, the request from A4, Response Headers), what does `Content-Type` say
      (e.g. `application/json; charset=utf-8`, `text/html; charset=windows-1251`)? Copy only that one line.

### B. Your lessons (use your group's ID from A4; dates of this week and the next five)
- [ ] B1 Open `timetable_export.cgi?req_type=rozklad&req_mode=group&OBJ_ID=<ID>&ros_text=separated&begin_date=<dd.mm.yyyy>&end_date=<dd.mm.yyyy>&req_format=json&coding_mode=UTF8`.
      Is `"object"` exactly your group's name as in A4? yes/no.
- [ ] B2 Compare this week with your real timetable: same days, times, subjects and rooms? yes / no (how many lessons differ?).
- [ ] B3 Do you see `"lesson_time" : "00:00-00:00"`? yes/no. If yes: how many lessons?
- [ ] B4 A cancelled lesson: does `"replacement"` say "відмінено"? yes/no/none this week. A substitute teacher ("Заміна")? A room
      change ("перенесено")? Any other wording in `"replacement"` (write only the first two words)?
- [ ] B5 Was a lesson cancelled or moved on the same day it happened? Did the export show it the same day? yes/no.
- [ ] B6 Subgroups and electives: do you see texts in `"group"` (e.g. "підгр. 1", "Збірна група")? yes/no. Would hiding the ones
      that are not yours leave exactly your lessons? yes/no.
- [ ] B7 Online lessons: is `"link"` filled? yes/no. Does it start with `https://`? yes/no. (Do not send it.)
- [ ] B8 Does the answer contain dates outside the dates you asked for? yes/no.
- [ ] B9 When did lessons for February appear (date, or "not yet")?

## Українською
**Нічого особистого.** Не надсилайте назву університету, групу, імена викладачів, знімки екрана, посилання чи збережені сторінки.
На кожен пункт відповідайте лише *так/ні*, числом або літерою, яку бачите. Робіть тест у навчальний тиждень (не під час канікул).

### A. Чи є експорт?
- [ ] A1 Відкрийте сторінку розкладу вашого університету. Чи містить адреса `/cgi-bin/timetable.cgi`? так/ні.
- [ ] A2 Замініть `timetable.cgi` і все, що після нього, на `timetable_export.cgi` і відкрийте. Що сталося: *сторінка з параметрами
      («ПС-Розклад-експорт»)* / *помилка* / *сторінка входу* / *сторінка «перевірка браузера»* / *попередження про сертифікат (далі не
      продовжуйте)*?
- [ ] A3 Чи починається адреса з `https://`? так/ні. Чи є порт (двокрапка й число після назви)? так/ні.
- [ ] A4 Допишіть після `timetable_export.cgi`: `?req_type=obj_list&req_mode=group&show_ID=yes&req_format=json&coding_mode=UTF8`.
      Чи бачите текст із `"departments"`? так/ні. Чи читається український текст (без знаків `Ð`/`Ã`)? так/ні. Чи починається `"ID"`
      вашої групи з `-`? так/ні.
- [ ] A5 В інструментах розробника браузера (вкладка Network, запит з A4, Response Headers): що вказано в `Content-Type`
      (наприклад, `application/json; charset=utf-8`, `text/html; charset=windows-1251`)? Скопіюйте лише цей рядок.

### B. Ваші заняття (ID групи з A4; дати цього тижня і наступних п’яти)
- [ ] B1 Відкрийте `timetable_export.cgi?req_type=rozklad&req_mode=group&OBJ_ID=<ID>&ros_text=separated&begin_date=<дд.мм.рррр>&end_date=<дд.мм.рррр>&req_format=json&coding_mode=UTF8`.
      Чи `"object"` точно збігається з назвою вашої групи з A4? так/ні.
- [ ] B2 Порівняйте цей тиждень зі справжнім розкладом: ті самі дні, час, предмети й аудиторії? так / ні (скільки занять
      відрізняється?).
- [ ] B3 Чи бачите `"lesson_time" : "00:00-00:00"`? так/ні. Якщо так: скільки занять?
- [ ] B4 Скасоване заняття: чи пише в `"replacement"` «відмінено»? так/ні/цього тижня немає. Заміна викладача («Заміна»)? Інша
      аудиторія («перенесено»)? Інше формулювання в `"replacement"` (напишіть лише перші два слова)?
- [ ] B5 Чи скасовували або переносили заняття в той самий день? Чи показав це експорт того ж дня? так/ні.
- [ ] B6 Підгрупи й вибіркові дисципліни: чи є тексти в `"group"` (наприклад, «підгр. 1», «Збірна група»)? так/ні. Якщо приховати
      не ваші, чи залишаться рівно ваші заняття? так/ні.
- [ ] B7 Онлайн-заняття: чи заповнене `"link"`? так/ні. Чи починається з `https://`? так/ні. (Не надсилайте його.)
- [ ] B8 Чи є у відповіді дати поза тими, які ви запитали? так/ні.
- [ ] B9 Коли з’явилися заняття на лютий (дата або «ще ні»)?
