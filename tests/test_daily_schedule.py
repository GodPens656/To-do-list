"""Daily schedules use local dates and half-open execution intervals."""

import asyncio
import unittest
from copy import deepcopy
from datetime import date, datetime, timedelta, timezone
from itertools import product
from types import SimpleNamespace
from unittest.mock import AsyncMock, Mock, patch

import flet as ft

from Backend.schedule import build_daily_schedule
from Frontend.daily_schedule import DailyTaskSchedule, _SchedulePeriodLabel
from Frontend.schedule import TaskSchedule
from test_glass import walk_controls
from test_ui_performance import serialize
from test_ui_state import make_front, task_menu


TODAY = date(2026, 10, 29)
NOW = datetime(2026, 10, 29, 9, 45, tzinfo=timezone(timedelta(hours=3)))
PERIOD = dict(info_type="execution_period", execution_start="2026-10-29T09:30",
              execution_end="2026-10-29T11:00")


def category(root, label):
    return next(control for control in walk_controls(root)
                if isinstance(control, ft.Button) and isinstance(control.content, ft.Row)
                and any(getattr(child, "value", "").strip() == label
                        for child in control.content.controls))


def select_view(schedule, view):
    schedule.view_switch.selected = [view]
    schedule.view_switch.on_change(None)
    return schedule


def period_label(card):
    return next(control for control in walk_controls(card) if isinstance(control, _SchedulePeriodLabel))


def agenda_cards(schedule):
    return [card for card in schedule.listing.controls if card.data is not None]


class DailyProjectionTests(unittest.TestCase):
    def test_period_boundaries_overnight_dates_validation_and_read_only_snapshot(self):
        tasks = [
            dict(id="meeting", name="Встреча{N}с командой", **PERIOD),
            dict(id="short", name="Короткое", **{**PERIOD, "execution_end": "2026-10-29T09:31"}),
            dict(id="night", name="Ночное", **{**PERIOD, "execution_start": "2026-10-28T23:30",
                                                "execution_end": "2026-10-29T01:00"}),
            dict(id="late", name="Позднее", **{**PERIOD, "execution_start": "2026-10-29T23:30",
                                                "execution_end": "2026-10-30T00:30"}),
            dict(name="Вчера", **{**PERIOD, "execution_start": "2026-10-28T22:30",
                                    "execution_end": "2026-10-29T00:00"}),
            dict(name="Завтра", **{**PERIOD, "execution_start": "2026-10-30T00:00",
                                    "execution_end": "2026-10-30T01:00"}),
            dict(name="Неверное время", **{**PERIOD, "execution_end": "bad"}),
            dict(name="Обратный интервал", **{**PERIOD, "execution_end": "2026-10-29T08:00"}),
            dict(name="Другое поле", **{**PERIOD, "info_type": "deadline"}),
            dict(name="Заметка", group="notes", **PERIOD),
            dict(name="   ", **PERIOD), None,
        ]
        original = deepcopy(tasks)
        entries = build_daily_schedule(tasks, TODAY, ["default"])
        self.assertEqual([entry.task_id for entry in entries], ["night", "short", "meeting", "late"])
        self.assertEqual([list(entry.hours_on(TODAY)) for entry in entries], [[0], [9], [9, 10], [23]])
        self.assertEqual(entries[2].name, "Встреча\nс командой")
        self.assertEqual(tasks, original)


class DailyScheduleUiTests(unittest.TestCase):
    def test_today_combines_overdue_timed_deadline_and_materialized_special_tasks(self):
        front = make_front()
        work = front.back.create_group("Работа")
        late = front.back.saveB("Отправить отчёт", work, deadline="28-10-2026", info_type="deadline")
        completed = front.back.saveB("Сданный отчёт", work, deadline="28-10-2026", info_type="deadline")
        front.back.redact_statusB(completed, True)
        front.back.saveB("Встреча", work, **PERIOD)
        front.back.saveB("Оплатить счёт", work, deadline="29-10-2026", info_type="deadline")
        front.back.saveB("Личный срок", deadline="29-10-2026", info_type="deadline")
        tomorrow = front.back.saveB("Срок завтра", work, deadline="30-10-2026", info_type="deadline")
        front.back.saveB("Личный срок завтра", deadline="30-10-2026", info_type="deadline")
        front.back.saveB("Срок послезавтра", work, deadline="31-10-2026", info_type="deadline")
        snapshot = front.back._load()
        snapshot["repeat_tasks"] = [dict(id="work-rule", name="Позвонить", group=work,
                                        repeat_type="week", repeat_value=[4], created_date="01-10-2026")]
        snapshot["postponed"] = [dict(id="send-later", name="Отложенное", group=work, date="29-10-2026")]
        front.back._save(snapshot)
        with patch("Frontend.daily_schedule.local_now", return_value=NOW), \
             patch("Backend.extended.local_today", return_value=TODAY), \
             patch("Backend.core.local_today", return_value=TODAY):
            front.check_and_add_repeat_task()
            front.check_and_add_postponed_task()
            schedule = DailyTaskSchedule(front, group_id=work)
            self.assertEqual([item.value for item in schedule.listing.controls if isinstance(item, ft.Text)],
                             ["Просрочено", "По времени", "До конца дня"])
            cards = agenda_cards(schedule)
            self.assertEqual([card.data.name for card in cards],
                             ["Отправить отчёт", "Встреча", "Оплатить счёт", "Срок завтра",
                              "Отложенное", "Позвонить"])
            self.assertEqual([entry.task_id for entry in schedule.due if entry.date > TODAY], [tomorrow])
            self.assertIsNone(schedule._focus_card)
            schedule.set_completed(late, True)
            self.assertEqual(schedule.overdue, [])
            schedule.move_day(1)
            self.assertEqual([entry.task_id for entry in schedule.due], [tomorrow])

    def test_end_of_day_only_shows_standard_cards_for_saved_tasks(self):
        front = make_front()
        deadline = front.back.saveB("Оплатить счёт", deadline="29-10-2026", info_type="deadline")
        snapshot = front.back._load()
        snapshot["repeat_tasks"] = [
            dict(id="weekly", name="Позвонить", repeat_type="week",
                 repeat_value=[4], created_date="01-10-2026"),
            dict(id="weekly-with-deadline", name="Сдать отчёт", repeat_type="week",
                 repeat_value=[4], created_date="01-10-2026",
                 info_type="deadline", deadline="29-10-2026"),
        ]
        snapshot["postponed"] = [dict(id="later", name="Проверить почту", date="29-10-2026")]
        front.back._save(snapshot)
        front.show_groups()
        main = next(card for card in front.tasks_cont.content.controls if card.key == deadline)

        with patch("Frontend.daily_schedule.local_now", return_value=NOW), \
             patch("Backend.extended.local_today", return_value=TODAY), \
             patch("Backend.core.local_today", return_value=TODAY):
            schedule = DailyTaskSchedule(front)
            self.assertEqual([card.data.task_id for card in agenda_cards(schedule)], [deadline])
            self.assertEqual(front.back._load(), snapshot)

            front.check_and_add_repeat_task()
            front.check_and_add_postponed_task()
            schedule.refresh()
            self.assertCountEqual([card.data.name for card in agenda_cards(schedule)],
                                  ["Оплатить счёт", "Позвонить", "Сдать отчёт", "Проверить почту"])
            for card in agenda_cards(schedule):
                self.assertIs(type(card), type(main))
                for attr in ("bgcolor", "border", "border_radius", "padding"):
                    self.assertEqual(getattr(card, attr), getattr(main, attr))
                checkbox = next(control for control in walk_controls(card) if isinstance(control, ft.Checkbox))
                self.assertFalse(checkbox.disabled)
                self.assertFalse(task_menu(card).disabled)
                if card.data.task_id == deadline:
                    self.assertIn("До 29-10-2026", [getattr(control, "value", None)
                                                   for control in walk_controls(card)])
                checkbox.value = True
                checkbox.on_change(None)
                self.assertTrue(front.back.get_task(card.data.task_id)["status"])

    def test_deadline_labels_match_the_main_task_colors(self):
        front = make_front()
        with patch("Frontend.daily_schedule.local_now", return_value=NOW), \
             patch("Frontend.miscs.local_today", return_value=TODAY):
            expected_labels = {}
            for days in (-1, 0, 1, 2, 3, 4):
                deadline = TODAY + timedelta(days=days)
                task_id = front.back.saveB(
                    f"Дело {days}", created_date=TODAY.strftime("%d-%m-%Y"),
                    deadline=deadline.strftime("%d-%m-%Y"), info_type="deadline",
                )
                expected_labels[task_id] = (f"До {deadline:%d-%m-%Y}", f"До {deadline:%d.%m.%Y}")
            front.render_daily_repeat_tasks()
            main_cards = {card.key: card for card in front.tasks_cont.content.controls if card.key}
            schedule_cards = {card.data.task_id: card for card in agenda_cards(DailyTaskSchedule(front))}
            self.assertEqual(schedule_cards.keys(), expected_labels.keys())
            for task_id, (main_label, schedule_label) in expected_labels.items():
                main_color = next(text.color for text in walk_controls(main_cards[task_id])
                                  if isinstance(text, ft.Text) and text.value == main_label)
                labels = [text for text in walk_controls(schedule_cards[task_id]) if isinstance(text, ft.Text)]
                schedule_colors = [text.color for text in labels if text.value == main_label]
                schedule_colors.extend(span.style.color for text in labels for span in (text.spans or [])
                                       if span.text == schedule_label)
                self.assertEqual(schedule_colors, [main_color])

    def test_manual_and_repeated_deadlines_share_the_same_day_and_order(self):
        front = make_front()
        manual = front.back.saveB("Аванс", created_date="29-10-2026",
                                  deadline="01-11-2026", info_type="deadline")
        older = front.back.saveB("Старый срок", created_date="28-10-2026",
                                 deadline="01-11-2026", info_type="deadline")
        snapshot = front.back._load()
        snapshot["repeat_tasks"] = [dict(
            id="with-deadline", name="Встреча", repeat_type="week", repeat_value=[4],
            created_date="01-10-2026", info_type="deadline", deadline_days="3",
        )]
        front.back._save(snapshot)

        with patch("Frontend.daily_schedule.local_now", return_value=NOW), \
             patch("Backend.extended.local_today", return_value=TODAY):
            front.check_and_add_repeat_task()
            repeat = next(task["id"] for task in front.back.read_tasks() if task.get("schedule_origin"))
            schedule = DailyTaskSchedule(front)
            self.assertEqual([card.data.task_id for card in agenda_cards(schedule)], [manual, repeat])
            self.assertEqual([(entry.kind, entry.date) for entry in schedule.due],
                             [("deadline", date(2026, 11, 1))] * 2)
            schedule.move_day(3)
            self.assertEqual([entry.task_id for entry in schedule.due], [manual, repeat, older])

    def test_period_marker_follows_the_main_period_color_at_each_transition(self):
        front = make_front()
        period = {**PERIOD, "execution_end": "2026-10-29T09:31"}
        front.back.saveB("Короткое дело", **period)
        now = NOW.replace(minute=29, second=59)
        colors = front.libs.colors

        def main_period_color():
            card, *_ = front.utils.create_row_with_task("Короткое дело", False, "task", **period)
            return next(control.color for control in walk_controls(card)
                        if isinstance(control, ft.Text) and control.value == "До 29-10-2026 09:30 – 09:31")

        async def advance(seconds):
            nonlocal now
            now += timedelta(seconds=seconds)

        with patch("Frontend.daily_schedule.local_now", side_effect=lambda *_: now), \
             patch("Frontend.miscs.local_now", side_effect=lambda *_: now):
            schedule = DailyTaskSchedule(front)
            card = agenda_cards(schedule)[0]
            label = period_label(card)
            self.assertEqual(label.border.left.color, main_period_color())
            self.assertEqual(label.border.left.color, colors["MutedColor"])

            session = Mock()
            page = ft.Page(sess=session, web=False)
            page.views[0].controls = [card]
            serialize(page, initial=True)
            changes = []

            def record_change(_):
                self.assertEqual(label.border.left.color, main_period_color())
                changes.append((now.time().isoformat(), label.border.left.color))
                serialize(page)

            async def run_card():
                session.connection.loop = asyncio.get_running_loop()
                with patch("Frontend.execution_period.asyncio", sleep=advance), \
                     patch.object(ft.Page, "update", side_effect=record_change):
                    label.did_mount()
                    await asyncio.wrap_future(label._period_color._worker)
                    label.will_unmount()

            asyncio.run(run_card())
            self.assertEqual(changes, [
                ("09:30:00", colors["SuccessColor"]),
                ("09:30:30", colors["WarnTextColor"]),
                ("09:30:48", colors["DangerColor"]),
            ])

            now += timedelta(minutes=1)
            select_view(schedule, "table")
            table_card = schedule.grid.controls[10].controls[1].content.controls[0]
            self.assertEqual(period_label(table_card).border.left.color, main_period_color())
            schedule.show_hour(9, "default")
            hour_dialog = front.page.show_dialog.call_args.args[0]
            hour_card = hour_dialog.content.content.controls[0].controls[0]
            self.assertEqual(period_label(hour_card).border.left.color, colors["DangerColor"])

    def test_main_card_appearance_and_edit_actions_keep_schedule_time_format(self):
        for phone in (False, True):
            with self.subTest(phone=phone), patch("Frontend.daily_schedule.local_now", return_value=NOW):
                front = make_front(phone=phone, effect="liquid_glass_half")
                task_id = front.back.saveB("Встреча", **PERIOD)
                front.back.redact_statusB(task_id, True)
                front.show_groups()
                main = next(c for c in front.tasks_cont.content.controls if c.key == task_id)
                front.today_btn.on_click(None)
                schedule = front.daily_schedule
                card = agenda_cards(schedule)[0]
                for row in (main, card):
                    front.libs.prepare(row)
                for attr in ("bgcolor", "border", "border_radius", "padding", "opacity", "gradient"):
                    self.assertEqual(getattr(card, attr), getattr(main, attr))
                title = next(c for c in walk_controls(card) if isinstance(c, ft.Text) and c.value == "Встреча")
                self.assertEqual(title.style.decoration, ft.TextDecoration.LINE_THROUGH)
                self.assertEqual(period_label(card).content.value, "09:30–11:00")
                main_labels = [item.content for item in task_menu(main).items]
                self.assertEqual([item.content for item in task_menu(card).items], main_labels)

                select_view(schedule, "table")
                schedule.show_hour(9, "default")
                dialog = front.page.show_dialog.call_args.args[0]
                dialog.open = True
                hour_card = dialog.content.content.controls[0].controls[0]
                task_menu(hour_card).items[0].on_click(None)
                front.page.pop_dialog.assert_called_once()
                front.libs.entry_task.value = "Перенесённая встреча"
                end_time = next(c for c in walk_controls(front.screen_stack[-1])
                                if isinstance(c, ft.TextField) and c.data == "execution_end_time")
                end_time.value = "09:55"
                front.libs.entry_task.on_submit(None)
                self.assertEqual(front.back.read_name(task_id), "Перенесённая встреча")
                self.assertEqual(set(schedule.hour_entries), {(9, "default")})
                table_card = schedule.grid.controls[10].controls[1].content.controls[0]
                title, footer = table_card.content.controls
                self.assertEqual(table_card.content.horizontal_alignment, ft.CrossAxisAlignment.STRETCH)
                self.assertEqual(title.content.value, "Перенесённая встреча")
                self.assertEqual(title.content.overflow, ft.TextOverflow.ELLIPSIS)
                self.assertIn(period_label(table_card), list(walk_controls(footer)))
                self.assertEqual(period_label(table_card).content.value, "09:30–09:55")
                table_card.on_click(None)
                self.assertTrue(front.page.show_dialog.call_args.args[0].scrollable)
                task_menu(table_card).items[-1].on_click(None)
                callback, *args = front.page.run_task.call_args.args
                asyncio.run(callback(*args))
                self.assertIsNone(front.back.get_task(task_id))
                self.assertTrue(schedule.empty.visible)

    def test_default_list_marks_overlapping_tasks_and_scrolls_to_the_first_active_card(self):
        front = make_front()
        work = front.back.create_group("Работа")

        def add(name, start, end, *, group="default", completed=False):
            task_id = front.back.saveB(name, group, **{
                **PERIOD, "execution_start": f"{TODAY}T{start}", "execution_end": f"{TODAY}T{end}",
            })
            if completed:
                front.back.redact_statusB(task_id, True)
            return task_id

        past = add("Прошедшее", "08:00", "09:45")
        first = add("Длинное дело", "09:30", "11:00", group=work)
        second = add("Пересечение", "09:45", "10:00")
        done = add("Заранее выполнено", "10:00", "10:20", completed=True)
        upcoming = add("После встречи", "10:30", "11:00", group=work)

        def marked(schedule, label):
            return [card.data.task_id for card in agenda_cards(schedule)
                    if any(isinstance(widget, ft.Text) and widget.value == label
                           for widget in walk_controls(card))]

        with patch("Frontend.daily_schedule.local_now", return_value=NOW):
            schedule = DailyTaskSchedule(front)
            self.assertIs(schedule.body.content, schedule.listing)
            self.assertEqual(schedule.view_switch.selected, ["list"])
            self.assertEqual(schedule.date_title.value, "Сегодня, 29 октября")
            self.assertEqual([card.data.task_id for card in agenda_cards(schedule)],
                             [past, first, second, done, upcoming])
            self.assertEqual(marked(schedule, "Сейчас"), [first, second])
            self.assertEqual(marked(schedule, "Следующее"), [upcoming])
            self.assertEqual(marked(schedule, "Работа"), [first, upcoming])
            anchor = agenda_cards(schedule)[1]
            event = SimpleNamespace(control=anchor)
            with patch.object(schedule.listing, "scroll_to", new_callable=AsyncMock) as scroll_to:
                on_size_change = anchor.on_size_change
                asyncio.run(on_size_change(event))
                asyncio.run(on_size_change(event))
                scroll_to.assert_awaited_once_with(scroll_key=anchor.key, duration=200)

            checkbox = next(control for control in walk_controls(agenda_cards(schedule)[1])
                            if isinstance(control, ft.Checkbox))
            checkbox.value = True
            checkbox.on_change(None)
            self.assertTrue(front.back.get_task(first)["status"])
            self.assertEqual(marked(schedule, "Сейчас"), [second])
            front.cloud.alg_for_redact.assert_called_once()

            with patch.object(front, "_update_control") as update:
                schedule.refresh_clock(NOW.replace(hour=10, minute=0))
                self.assertEqual(marked(schedule, "Сейчас"), [])
                self.assertEqual(marked(schedule, "Следующее"), [upcoming])
                update.assert_called_once_with(schedule.listing)
            self.assertTrue(all(card.on_size_change is None for card in schedule.listing.controls))

            with patch("Frontend.daily_schedule.local_now", return_value=NOW.replace(hour=10, minute=5)):
                select_view(schedule, "table")
                select_view(schedule, "list")
                self.assertEqual(schedule._focus_card.data.task_id, upcoming)

    def test_mobile_list_and_table_scroll_their_filters_and_use_the_standard_footer(self):
        for effect in ("liquid_glass_half", "none"):
            with self.subTest(effect=effect), patch("Frontend.daily_schedule.local_now", return_value=NOW):
                front = make_front(phone=True, effect=effect)
                front.back.saveB("Встреча", **PERIOD)
                schedule = DailyTaskSchedule(front)
                self.assertIsNone(schedule.listing.scroll)
                self.assertIsNone(schedule._focus_card)
                self.assertEqual(schedule.table.scroll, ft.ScrollMode.AUTO)
                footer = schedule.screen_content.controls[-1]
                if effect == "liquid_glass_half":
                    self.assertIsInstance(schedule.screen_content, ft.Stack)
                    self.assertIsNotNone(footer.bottom)
                    self.assertGreater(schedule.layout.controls[-1].height, schedule.undo_button.height)
                else:
                    self.assertIsInstance(schedule.screen_content, ft.Column)
                    self.assertIsNone(footer.bottom)
                footer_controls = list(walk_controls(footer))
                self.assertIn(schedule.add_task_button, footer_controls)
                self.assertIn(schedule.undo_button, footer_controls)

                for view, body in (("list", schedule.listing), ("table", schedule.table), ("list", schedule.listing)):
                    select_view(schedule, view)
                    self.assertEqual(schedule.layout.scroll, ft.ScrollMode.AUTO)
                    self.assertIsNone(schedule.body.expand)
                    self.assertIs(schedule.body.content, body)
                    controls = list(walk_controls(schedule.layout))
                    for control in (body, schedule.date_title, schedule.mode_switch, schedule.view_switch,
                                    schedule.group_filter, schedule.status_filter):
                        self.assertIn(control, controls)
                    self.assertNotIn(schedule.add_task_button, controls)

    def test_day_status_filter_groups_completed_tasks_across_list_sections(self):
        front = make_front(phone=True)
        front.current_status_sort = "complete_first"
        overdue = front.back.saveB("Просроченный срок", info_type="deadline", deadline="28-10-2026")
        timed_done = front.back.saveB("Утреннее дело", **{**PERIOD, "execution_start": f"{TODAY}T09:00"})
        timed_open = front.back.saveB("Дневное дело", **PERIOD)
        due_open = front.back.saveB("Открытый срок", info_type="deadline", deadline="29-10-2026")
        due_done = front.back.saveB("Закрытый срок", info_type="deadline", deadline="29-10-2026")
        for task_id in (timed_done, due_done):
            front.back.redact_statusB(task_id, True)

        with patch("Frontend.daily_schedule.local_now", return_value=NOW):
            schedule = DailyTaskSchedule(front)
            self.assertEqual(schedule.status_filter.value, "complete_first")
            self.assertEqual([card.data.task_id for card in agenda_cards(schedule)],
                             [timed_done, due_done, overdue, timed_open, due_open])

            schedule.status_filter.value = "disabled"
            schedule.status_filter.on_select(None)
            self.assertEqual([card.data.task_id for card in agenda_cards(schedule)],
                             [overdue, timed_done, timed_open, due_open, due_done])

            schedule.status_filter.value = "incomplete_first"
            schedule.status_filter.on_select(None)
            self.assertEqual([card.data.task_id for card in agenda_cards(schedule)],
                             [overdue, timed_open, due_open, timed_done, due_done])

            timed_card = agenda_cards(schedule)[1]
            checkbox = next(control for control in walk_controls(timed_card) if isinstance(control, ft.Checkbox))
            checkbox.value = True
            checkbox.on_change(None)
            self.assertEqual([card.data.task_id for card in agenda_cards(schedule)],
                             [overdue, due_open, timed_done, timed_open, due_done])
            self.assertIn("Дел на сегодня: 5", schedule.summary.value)
            self.assertEqual(front.current_status_sort, "complete_first")

    def test_day_table_sorts_previews_and_hour_details_within_each_cell(self):
        front = make_front(phone=True)
        task_ids = [front.back.saveB(f"Дело {number}", **PERIOD) for number in range(5)]
        for task_id in task_ids[::2]:
            front.back.redact_statusB(task_id, True)

        with patch("Frontend.daily_schedule.local_now", return_value=NOW):
            schedule = select_view(DailyTaskSchedule(front), "table")
            for mode, order in (("incomplete_first", [1, 3, 0, 2, 4]),
                                ("complete_first", [0, 2, 4, 1, 3]),
                                ("disabled", [0, 1, 2, 3, 4])):
                with self.subTest(mode=mode):
                    schedule.status_filter.value = mode
                    schedule.status_filter.on_select(None)
                    cell = schedule.grid.controls[10].controls[1]
                    expected = [task_ids[index] for index in order]
                    preview = cell.content.controls[:-1]
                    self.assertEqual([card.data.task_id for card in preview], expected[:3])
                    cell.content.controls[-1].on_click(None)
                    dialog = front.page.show_dialog.call_args.args[0]
                    listing = dialog.content.content.controls[0]
                    self.assertEqual([card.data.task_id for card in listing.controls], expected)

    def test_switching_views_keeps_the_filter_and_date_for_an_overnight_task(self):
        front = make_front()
        work = front.back.create_group("Работа")
        front.back.saveB("Ночная работа", work, **{
            **PERIOD, "execution_start": "2026-10-29T23:30", "execution_end": "2026-10-30T01:00",
        })
        front.back.saveB("Дело без группы", **PERIOD)

        with patch("Frontend.daily_schedule.local_now", return_value=NOW):
            schedule = DailyTaskSchedule(front)
            schedule.group_filter.value = work
            schedule.group_filter.on_select(None)
            schedule.next.on_click(None)
            self.assertEqual([card.data.name for card in agenda_cards(schedule)], ["Ночная работа"])
            card = agenda_cards(schedule)[0]
            self.assertEqual(period_label(card).content.value, "29.10 23:30–01:00")
            self.assertIn("29.10 23:30–01:00", card.tooltip)
            select_view(schedule, "table")
            self.assertIs(schedule.body.content, schedule.table)
            self.assertEqual(schedule.layout.scroll, ft.ScrollMode.AUTO)
            self.assertEqual(schedule.table.scroll, ft.ScrollMode.AUTO)
            self.assertIsNone(schedule.body.expand)
            self.assertEqual(set(schedule.hour_entries), {(0, work)})
            select_view(schedule, "list")
            self.assertIsNone(schedule.layout.scroll)
            self.assertEqual(schedule.listing.scroll, ft.ScrollMode.AUTO)
            self.assertEqual(schedule.day, TODAY + timedelta(days=1))
            self.assertEqual(schedule.group_filter.value, work)
            self.assertEqual([card.data.name for card in agenda_cards(schedule)], ["Ночная работа"])

            with patch.object(front, "open_new_task") as new_task:
                schedule.add_task_button.on_click(None)
                self.assertEqual(new_task.call_args.kwargs["execution_date"], schedule.day)
                self.assertEqual(new_task.call_args.kwargs["group_id"], work)

    def test_group_without_tasks_today_is_compact_before_first_render(self):
        front = make_front()
        work = front.back.create_group("Программирование")
        home = front.back.create_group("Дом")
        front.back.saveB("Прогулка", **PERIOD)
        front.back.saveB("Дело на завтра", work, **{
            **PERIOD, "execution_start": "2026-10-30T09:30", "execution_end": "2026-10-30T11:00",
        })

        with patch("Frontend.daily_schedule.local_now", return_value=NOW):
            schedule = select_view(DailyTaskSchedule(front), "table")
            rows = schedule.grid.controls
            _, active, long_heading, short_heading = rows[0].controls
            self.assertEqual((long_heading.data, short_heading.data), (work, home))
            self.assertIsNone(long_heading.content.on_size_change)
            self.assertLess(short_heading.width, long_heading.width)
            self.assertLess(long_heading.width, active.width)
            widths = [cell.width for cell in rows[0].controls]
            self.assertTrue(all([cell.width for cell in row.controls] == widths for row in rows))

            front.back.saveB("Встреча", work, **PERIOD)
            schedule.refresh(update=False)
            self.assertTrue(all(row.controls[2].width == active.width for row in schedule.grid.controls))

    def test_empty_hour_rows_compact_after_group_filter_changes(self):
        front = make_front()
        work = front.back.create_group("Работа")
        front.back.saveB("Встреча", work, **PERIOD)

        with patch("Frontend.daily_schedule.local_now", return_value=NOW):
            schedule = select_view(DailyTaskSchedule(front), "table")
            empty_row = schedule.grid.controls[9]
            occupied_row = schedule.grid.controls[10]
            self.assertEqual(empty_row.controls[0].content.value, "08:00–09:00")
            self.assertTrue(all(not cell.content.controls for cell in empty_row.controls[1:]))
            self.assertEqual(occupied_row.controls[0].content.value, "09:00\n10:00")
            self.assertFalse(occupied_row.controls[1].content.controls)
            self.assertTrue(occupied_row.controls[2].content.controls)

            schedule.group_filter.value = "default"
            schedule.group_filter.on_select(None)
            filtered_row = schedule.grid.controls[10]
            self.assertEqual(filtered_row.controls[0].content.value, "09:00–10:00")
            self.assertFalse(filtered_row.controls[1].content.controls)

    def test_group_columns_hour_cells_completed_tasks_and_filter_ignore_main_screen_filters(self):
        for phone in (False, True):
            with self.subTest(phone=phone), patch("Frontend.daily_schedule.local_now", return_value=NOW):
                front = make_front(phone=phone)
                work = front.back.create_group("Работа")
                notes = front.back.create_group("Заметки", group_type="notes")
                front.back.saveB("Встреча", work, **PERIOD)
                done = front.back.saveB("Прогулка", **PERIOD)
                front.back.redact_statusB(done, True)
                front.back.saveB("Без времени")
                front.back.saveB("Не дело", notes, **PERIOD)
                front.back.saveB("Завтра", **{**PERIOD, "execution_start": "2026-10-30T09:30",
                                               "execution_end": "2026-10-30T11:00"})
                front.current_group_id = work
                front.apply_search_filter("скрыть всё")
                before = front.back.read_tasks()
                undo = front.back._undo_state
                schedule = select_view(DailyTaskSchedule(front), "table")
                self.assertEqual(len(schedule.grid.controls), 25)
                self.assertTrue(all(len(row.controls) == 3 for row in schedule.grid.controls))
                self.assertEqual(list(schedule.groups), ["default", work])
                self.assertEqual([entry.name for entry in schedule.entries], ["Встреча", "Прогулка"])
                self.assertEqual(set(schedule.hour_entries), {(9, work), (10, work), (9, "default"), (10, "default")})
                self.assertIn("Дел на сегодня: 2", schedule.summary.value)
                self.assertLessEqual(schedule.width, front.page.width)
                self.assertFalse(schedule.empty.visible)
                entry = next(entry for entry in schedule.entries if entry.completed)
                card = schedule.entry_card(entry)
                self.assertLess(card.opacity, 1)
                card.on_click(None)
                detail = front.page.show_dialog.call_args.args[0]
                self.assertIn("09:30", detail.content.value)
                self.assertIn("Выполнено", detail.content.value)
                schedule.group_filter.value = work
                schedule.group_filter.on_select(None)
                self.assertTrue(all(len(row.controls) == 2 for row in schedule.grid.controls))
                self.assertEqual([entry.name for entry in schedule.entries], ["Встреча"])
                self.assertEqual(front.back.read_tasks(), before)
                self.assertIs(front.back._undo_state, undo)
                with patch("Frontend.daily_schedule.local_now", return_value=NOW.replace(day=31)):
                    schedule.refresh_button.on_click(None)
                self.assertTrue(schedule.empty.visible)
                self.assertEqual(schedule.date_title.value, "Сегодня, 31 октября")

    def test_picker_has_two_icon_actions_and_reopening_reads_fresh_data(self):
        for phone in (False, True):
            with self.subTest(phone=phone), patch("Frontend.daily_schedule.local_now", return_value=NOW):
                front = make_front(phone=phone)
                front.open_settings()
                settings = front.screen_stack[-1]
                with patch.object(front.back2, "read_schedule") as month_read, \
                     patch.object(front.back, "read_tasks") as day_read:
                    category(settings, "Расписания").on_click(None)
                    month_read.assert_not_called()
                    day_read.assert_not_called()
                picker = front.screen_stack[-1]
                for label, icon in (("Расписание на сегодня", ft.Icons.TODAY_ROUNDED),
                                    ("Расписание на месяц", ft.Icons.CALENDAR_MONTH_ROUNDED)):
                    button = category(picker, label)
                    self.assertIn(icon, [c.icon for c in walk_controls(button) if isinstance(c, ft.Icon)])
                category(picker, "Расписание на сегодня").on_click(None)
                self.assertTrue(front.daily_schedule.empty.visible)
                front.daily_schedule.back.on_click(None)
                self.assertIs(front.screen_stack[-1], picker)
                front.back.saveB("Новое дело", **PERIOD)
                category(picker, "Расписание на сегодня").on_click(None)
                self.assertEqual(front.daily_schedule.entries[0].name, "Новое дело")

    def test_day_navigation_preserves_group_and_selected_date_on_refresh(self):
        front = make_front(phone=True)
        work = front.back.create_group("Работа")
        period = {**PERIOD, "execution_start": "2026-10-31T23:30", "execution_end": "2026-11-01T00:30"}
        front.back.saveB("Ночная работа", work, **period)
        front.back.saveB("Дело без группы", **period)

        with patch("Frontend.daily_schedule.local_now", return_value=NOW.replace(day=31)) as local_now:
            schedule = select_view(DailyTaskSchedule(front), "table")
            self.assertTrue(schedule.today_button.disabled)
            schedule.group_filter.value = work
            schedule.group_filter.on_select(None)
            self.assertEqual(set(schedule.hour_entries), {(23, work)})

            schedule.next.on_click(None)
            self.assertIn("01.11.2026", schedule.date_title.value)
            self.assertIn("Дел на выбранный день: 1", schedule.summary.value)
            self.assertEqual(set(schedule.hour_entries), {(0, work)})
            self.assertFalse(schedule.today_button.disabled)
            schedule.previous.on_click(None)
            self.assertEqual(schedule.date_title.value, "Сегодня, 31 октября")
            self.assertTrue(schedule.today_button.disabled)

            schedule.next.on_click(None)
            local_now.return_value = NOW.replace(month=11, day=2)
            schedule.refresh_button.on_click(None)
            self.assertIn("01.11.2026", schedule.date_title.value)
            self.assertEqual([entry.name for entry in schedule.entries], ["Ночная работа"])
            schedule.today_button.on_click(None)
            self.assertEqual(schedule.date_title.value, "Сегодня, 2 ноября")
            self.assertTrue(schedule.empty.visible)
            self.assertEqual(schedule.group_filter.value, work)

    def test_toolbar_opens_daily_schedule_and_back_returns_to_tasks(self):
        for phone in (False, True):
            with self.subTest(phone=phone):
                front = make_front(phone=phone)
                front.show_groups()
                front.today_btn.on_click(None)
                self.assertEqual(len(front.screen_stack), 2)
                self.assertEqual(front.daily_schedule.back.tooltip, "Назад к делам")
                schedule = front.daily_schedule
                controls = list(walk_controls(schedule.screen_content))
                self.assertLess(controls.index(schedule.back_button), controls.index(schedule.add_task_button))
                schedule.back_button.on_click(None)
                self.assertEqual(front.screen_stack, [front.main_cont])

    def test_add_task_presets_period_and_returns_to_the_updated_schedule(self):
        for (phone, effect), view in product(((False, "none"), (True, "liquid_glass")), ("list", "table")):
            with self.subTest(phone=phone, view=view), patch("Frontend.daily_schedule.local_now", return_value=NOW):
                front = make_front(phone=phone, effect=effect)
                work = front.back.create_group("Работа")
                front.show_groups()
                front.today_btn.on_click(None)
                schedule = select_view(front.daily_schedule, view)
                schedule_screen = front.screen_stack[-1]
                self.assertIn(schedule.add_task_button, list(walk_controls(schedule_screen)))
                if phone:
                    front.back.clear_undo()
                    self.assertTrue(schedule.undo_button.disabled)
                else:
                    self.assertIsNone(schedule.undo_button)
                schedule.group_filter.value = work
                schedule.group_filter.on_select(None)

                def open_form():
                    schedule.add_task_button.on_click(None)
                    controls = list(walk_controls(front.screen_stack[-1]))
                    selector = next(c for c in controls if isinstance(c, ft.Dropdown)
                                    and any(option.key == "execution_period" for option in c.options))
                    extra = next(c for c in controls if isinstance(c, ft.ExpansionTile)
                                 and any(child is selector for child in walk_controls(c)))
                    fields = {c.data: c for c in walk_controls(extra) if isinstance(c, ft.TextField)}
                    return selector, extra, fields

                selector, extra, fields = open_form()
                self.assertEqual(selector.value, "execution_period")
                self.assertTrue(extra.expanded)
                self.assertEqual(fields["execution_date"].value, "29-10-2026")
                self.assertFalse(fields["execution_start_time"].value)
                self.assertFalse(fields["execution_end_time"].value)
                front.entry_task.value = "Отменённое дело"
                front.cancel.on_click(None)
                self.assertIs(front.screen_stack[-1], schedule_screen)
                self.assertEqual(front.back.read_tasks(), [])

                _, _, fields = open_form()
                front.entry_task.value = "Запланированная встреча"
                fields["execution_start_time"].value = "09:30"
                fields["execution_end_time"].value = "11:00"
                self.assertTrue(front.entry_task.on_submit(None))
                self.assertIs(front.screen_stack[-1], schedule_screen)
                self.assertEqual(schedule.group_filter.value, work)
                self.assertEqual(schedule.entries[0].name, "Запланированная встреча")
                if view == "list":
                    self.assertEqual(agenda_cards(schedule)[0].data, schedule.entries[0])
                else:
                    self.assertEqual(schedule.hour_entries[(9, work)], schedule.entries)
                task, = front.back.read_tasks()
                self.assertEqual(task["group"], work)
                self.assertEqual({key: task[key] for key in PERIOD}, PERIOD)
                front.cloud.alg_for_redact.assert_called_once()

                if phone:
                    self.assertFalse(schedule.undo_button.disabled)
                    schedule.undo_button.on_click(None)
                    self.assertIs(front.screen_stack[-1], schedule_screen)
                    self.assertEqual(schedule.entries, [])
                    self.assertEqual(front.back.read_tasks(), [])
                    self.assertTrue(schedule.undo_button.disabled)

                schedule.back.on_click(None)
                front.button_add_task.on_click(None)
                self.assertEqual(selector.value, "created_date")
                self.assertFalse(extra.expanded)
                self.assertTrue(all(not field.value for field in fields.values()))

    def test_mobile_table_cell_prefills_group_date_and_hour_including_midnight(self):
        front = make_front(phone=True)
        work = front.back.create_group("Работа")
        front.show_groups()
        front.open_day_schedule(day=TODAY)
        schedule = select_view(front.daily_schedule, "table")
        screen = front.screen_stack[-1]

        for hour, end in ((9, "2026-10-29T10:00"), (23, "2026-10-30T00:00")):
            with self.subTest(hour=hour):
                cell = next(cell for cell in schedule.grid.controls[hour + 1].controls if cell.data == (hour, work))
                cell.on_click(None)
                controls = list(walk_controls(front.screen_stack[-1]))
                fields = {field.data: field.value for field in controls if isinstance(field, ft.TextField)}
                group = next(control for control in controls if control.data == "new-task-group")
                self.assertEqual(group.value, work)
                self.assertEqual(fields["execution_date"], "29-10-2026")
                self.assertEqual(fields["execution_start_time"], f"{hour:02d}:00")
                self.assertEqual(fields["execution_end_time"], end[-5:])
                front.entry_task.value = f"Дело на {hour:02d}:00"
                self.assertTrue(front.create_task.on_click(None))
                self.assertIs(front.screen_stack[-1], screen)
                self.assertEqual(schedule.hour_entries[(hour, work)][0].end.isoformat(timespec="minutes"), end)

    def test_mobile_undo_keeps_schedule_open_when_the_current_group_is_removed(self):
        front = make_front(phone=True)
        group_id = front.back.create_group("Работа")
        front.current_group_id = group_id
        front.show_groups()
        front.open_day_schedule(group_id=group_id)
        schedule = front.daily_schedule
        screen = front.screen_stack[-1]

        schedule.undo_button.on_click(None)

        self.assertIs(front.screen_stack[-1], screen)
        self.assertNotIn(group_id, schedule.groups)
        self.assertEqual(schedule.group_filter.value, "")
        self.assertTrue(schedule.undo_button.disabled)

    def test_native_daily_navigation_returns_to_the_opening_screen(self):
        async def navigate(phone):
            front = make_front(phone=phone)
            front.web = False
            front.page.push_route = AsyncMock()
            front.show_groups()
            front.today_btn.on_click(None)
            self.assertTrue(front.page.views[-1].route.startswith("/schedule-day-"))
            front.daily_schedule.back.on_click(None)
            self.assertEqual(front.page.views, [front.root_view])
            front.open_settings()
            settings = front.page.views[-1]
            front.open_schedule()
            picker = front.page.views[-1]
            front.open_day_schedule()
            self.assertTrue(front.page.views[-1].route.startswith("/schedule-day-"))
            self.assertEqual(front.daily_schedule.back.tooltip, "Назад к расписаниям")
            front.daily_schedule.back.on_click(None)
            self.assertIs(front.page.views[-1], picker)
            front.close_page()
            self.assertIs(front.page.views[-1], settings)
            await asyncio.sleep(0)

        for phone in (False, True):
            with self.subTest(phone=phone):
                asyncio.run(navigate(phone))

    def test_busy_hour_bounds_preview_and_pages_reach_every_task(self):
        front = make_front()
        for number in range(83):
            front.back.saveB(f"Дело {number:03}", **PERIOD)
        with patch("Frontend.daily_schedule.local_now", return_value=NOW):
            schedule = select_view(DailyTaskSchedule(front), "table")
        cell = next(c for row in schedule.grid.controls[1:] for c in row.controls
                    if c.data == (9, "default"))
        cards = [c for c in cell.content.controls if not isinstance(c, ft.TextButton)]
        self.assertEqual(len(cards), schedule.CELL_PREVIEW_LIMIT)
        more = cell.content.controls[-1]
        more.on_click(None)
        dialog = front.page.show_dialog.call_args.args[0]
        listing, pager = dialog.content.content.controls
        previous, counter, next_button = pager.controls
        visited = []
        while True:
            self.assertLessEqual(len(listing.controls), schedule.DAY_PAGE_SIZE)
            visited.extend(card.data for card in listing.controls)
            if next_button.disabled:
                break
            next_button.on_click(None)
        self.assertEqual(visited, schedule.hour_entries[(9, "default")])
        self.assertEqual(counter.value, "81–83 из 83")
        self.assertFalse(previous.disabled)

    def test_checkbox_saves_status_and_refreshes_all_hours_and_the_open_hour_list(self):
        front = make_front(phone=True)
        task_id = front.back.saveB("Большое дело", **PERIOD)
        for number in range(3):
            front.back.saveB(f"Дело {number}", **PERIOD)

        with patch("Frontend.daily_schedule.local_now", return_value=NOW):
            schedule = select_view(DailyTaskSchedule(front), "table")

            def grid_checkboxes():
                cards = [row.controls[1].content.controls[0] for row in schedule.grid.controls[10:12]]
                return [next(c for c in walk_controls(card) if isinstance(c, ft.Checkbox)) for card in cards]

            schedule.show_hour(9, "default")
            dialog = front.page.show_dialog.call_args.args[0]
            dialog.open = True
            listing = dialog.content.content.controls[0]
            card = next(c for c in listing.controls if c.data.task_id == task_id)
            checkbox = card.content.controls[0]
            self.assertIsInstance(checkbox, ft.Checkbox)
            self.assertFalse(checkbox.value)
            checkbox.value = True
            checkbox.on_change(None)
            self.assertTrue(front.back.get_task(task_id)["status"])
            self.assertEqual(front.back.get_achievements()["points"], 10)
            self.assertEqual([checkbox.value for checkbox in grid_checkboxes()], [True, True])
            card = next(c for c in listing.controls if c.data.task_id == task_id)
            self.assertTrue(card.data.completed)
            self.assertLess(card.opacity, 1)
            checkbox = card.content.controls[0]
            self.assertTrue(checkbox.value)
            checkbox.value = False
            checkbox.on_change(None)
            self.assertFalse(front.back.get_task(task_id)["status"])
            self.assertEqual([checkbox.value for checkbox in grid_checkboxes()], [False, False])
            self.assertEqual(front.cloud.alg_for_redact.call_count, 2)

    def test_schedule_tables_keep_flat_cells_across_themes_and_refreshes(self):
        for phone, dark, effect in product((False, True), (False, True),
                                           ("none", "liquid_glass_half", "liquid_glass")):
            with self.subTest(phone=phone, dark=dark, effect=effect), \
                 patch("Frontend.daily_schedule.local_now", return_value=NOW), \
                 patch("Frontend.schedule.local_today", return_value=TODAY):
                front = make_front(phone=phone, dark=dark, effect=effect)
                front.back.saveB("Встреча", **PERIOD)
                front.back.saveB("Отчёт", info_type="deadline", deadline="29-10-2026")
                for schedule in (select_view(DailyTaskSchedule(front), "table"), TaskSchedule(front)):
                    self.assertTrue(schedule.entries)
                    page = ft.Page(sess=Mock())
                    page.views[0].controls = [schedule.header, schedule.content]
                    front.libs.prepare(schedule.content)
                    for initial in (True, False):
                        if not initial:
                            schedule.refresh(update=False)
                        self.assertTrue(serialize(page, initial=initial))
                        body = front.libs.colors["ContBgColor"]
                        secondary = front.libs.colors["BgColor"]
                        if effect != "none":
                            body = ft.Colors.with_opacity(0.42, body)
                            secondary = ft.Colors.with_opacity(0.56, secondary)
                        if isinstance(schedule, DailyTaskSchedule):
                            self.assertEqual(schedule.grid.controls[1].controls[0].bgcolor, secondary)
                            self.assertEqual(schedule.grid.controls[1].controls[1].bgcolor, body)
                        elif schedule.compact:
                            self.assertTrue(all(isinstance(cell, ft.TextButton)
                                                for row in schedule.grid.controls[1:] for cell in row.controls))
                            self.assertEqual(schedule.content.gradient is not None, effect != "none")
                            continue
                        else:
                            cells = [cell for row in schedule.grid.controls[1:] for cell in row.controls]
                            self.assertEqual(next(c.bgcolor for c in cells if c.data == date(2026, 10, 1)), body)
                            self.assertEqual(next(c.bgcolor for c in cells if c.data == date(2026, 9, 30)), secondary)
                        for row in schedule.grid.controls[1:]:
                            for cell in row.controls:
                                self.assertIsNone(cell.border_radius)
                                self.assertIsNotNone(cell.bgcolor)
                                self.assertEqual(cell.border, ft.Border.all(
                                    0.5, front.libs.colors["SoftBorderColor"],
                                ))
                        for control in walk_controls(schedule.grid):
                            if isinstance(control, ft.Container):
                                self.assertIsNone(control.gradient)
                                self.assertIsNone(control.foreground_decoration)
                                self.assertIsNone(control.blur)
                        self.assertEqual(schedule.content.gradient is not None, effect != "none")
                    if isinstance(schedule, DailyTaskSchedule):
                        self.assertEqual(serialize(page), [])

    def test_narrow_desktop_window_places_date_above_group_filter(self):
        front = make_front()
        front.page.width = 360
        schedule = DailyTaskSchedule(front)
        toolbar = schedule.content.content.controls[0].content
        self.assertEqual(len(toolbar.controls), 3)
        self.assertIs(toolbar.controls[0].controls[0], schedule.date_title)
        self.assertIs(toolbar.controls[1], schedule.mode_switch)
        self.assertIs(toolbar.controls[2].controls[0], schedule.group_filter)
        self.assertTrue(schedule.group_filter.expand)

    def test_first_task_column_fits_with_the_time_column_on_a_small_phone(self):
        front = make_front(phone=True)
        front.page.width = 320
        work = front.back.create_group("Работа")
        front.back.saveB("Подготовить материалы для встречи", **PERIOD)
        front.back.saveB("Встреча", work, **PERIOD)
        with patch("Frontend.daily_schedule.local_now", return_value=NOW):
            schedule = select_view(DailyTaskSchedule(front), "table")

        time, first_group, second_group = schedule.grid.controls[10].controls
        self.assertLessEqual(time.width + first_group.width, schedule.width - 30)
        self.assertEqual(first_group.width, second_group.width)


if __name__ == "__main__":
    unittest.main()
