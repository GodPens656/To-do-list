"""Execution periods survive task forms, storage and automatic generation."""

import asyncio
from datetime import date, datetime, timedelta
from types import SimpleNamespace
from unittest.mock import Mock, patch

import flet as ft
import pytest

from Frontend.execution_period import ExecutionPeriodEditor
from test_glass import walk_controls
from test_ui_performance import serialize
from test_ui_state import make_front, task_menu


PERIOD = {
    "info_type": "execution_period",
    "execution_start": "2030-11-15T09:30",
    "execution_end": "2030-11-15T11:45",
}


def test_period_badge_updates_at_each_threshold_while_mounted():
    front = make_front()
    period = {
        "info_type": "execution_period",
        "execution_start": "2030-11-15T09:30",
        "execution_end": "2030-11-15T09:40",
    }
    now = datetime(2030, 11, 15, 9, 29, 59)
    colors = front.utils.colors
    period_label = "До 15-11-2030 09:30 – 09:40"

    async def advance(seconds):
        nonlocal now
        now += timedelta(seconds=seconds)

    with patch("Frontend.miscs.local_now", side_effect=lambda *_: now):
        card, *_ = front.utils.create_row_with_task("Task", False, "task", **period)
        badge = next(
            control for control in walk_controls(card)
            if isinstance(control, ft.Container) and isinstance(control.content, ft.Row)
            and any(isinstance(child, ft.Text) and child.value == period_label
                    for child in control.content.controls)
        )
        icon, label = badge.content.controls
        assert label.color == icon.color == colors["MutedColor"]

        session = Mock()
        page = ft.Page(sess=session, web=False)
        page.views[0].controls = [card]
        serialize(page, initial=True)
        changes = []

        def record_change(_):
            assert icon.color == label.color
            assert badge.bgcolor == ft.Colors.with_opacity(0.08, label.color)
            changes.append((now.time().isoformat(), label.color))
            serialize(page)

        async def run_badge():
            session.connection.loop = asyncio.get_running_loop()
            with patch("Frontend.execution_period.asyncio", sleep=advance), \
                 patch.object(ft.Page, "update", side_effect=record_change):
                badge.did_mount()
                await asyncio.wrap_future(badge._period_color._worker)
                badge.will_unmount()

        asyncio.run(run_badge())
        assert changes == [
            ("09:30:00", colors["SuccessColor"]),
            ("09:35:00", colors["WarnTextColor"]),
            ("09:38:00", colors["DangerColor"]),
        ]

        now = datetime(2030, 11, 15, 9, 45)
        late_card, *_ = front.utils.create_row_with_task("Task", False, "task", **period)
        late_label = next(control for control in walk_controls(late_card)
                          if isinstance(control, ft.Text) and control.value == period_label)
        assert late_label.color == colors["DangerColor"]


def fields_and_selector(root):
    controls = list(walk_controls(root))
    fields = {c.data: c for c in controls if isinstance(c, ft.TextField) and isinstance(c.data, str)}
    selector = next(c for c in controls if isinstance(c, ft.Dropdown)
                    and any(option.key == "execution_period" for option in c.options))
    return fields, selector


def fill_period(fields):
    fields["execution_date"].value = "15-11-2030"
    fields["execution_start_time"].value = "09:30"
    fields["execution_end_time"].value = "11:45"


@pytest.mark.parametrize("phone", (False, True))
def test_create_edit_render_and_reset_period(phone):
    front = make_front(phone=phone)
    front._update_control = Mock()
    front.button_add_task.on_click(None)
    fields, selector = fields_and_selector(front.screen_stack[-1])
    selector.value = "execution_period"
    selector.on_select(None)
    front.entry_task.value = "Встреча"
    assert front.create_task.on_click(None) is False
    assert front.back.read_tasks() == []
    fill_period(fields)
    assert front.create_task.on_click(None) is True
    task = front.back.read_tasks()[0]
    assert {key: task[key] for key in PERIOD} == PERIOD
    front.render_daily_repeat_tasks()
    card = next(c for c in front.tasks_cont.content.controls if c.key == task["id"])
    assert "До 15-11-2030 09:30 – 11:45" in [c.value for c in walk_controls(card) if isinstance(c, ft.Text)]
    task_menu(card).items[0].on_click(None)
    fields, selector = fields_and_selector(front.screen_stack[-1])
    assert selector.value == "execution_period"
    assert fields["execution_start_time"].value == "09:30"
    assert fields["execution_date"].value == "15-11-2030"
    assert set(fields) == {"execution_date", "execution_start_time", "execution_end_time"}
    fields["execution_date"].value = "16-11-2030"
    fields["execution_end_time"].value = "12:15"
    front.libs.entry_task.on_submit(None)
    edited = front.back.get_task(task["id"])
    assert edited["execution_start"] == "2030-11-16T09:30"
    assert edited["execution_end"] == "2030-11-16T12:15"
    front.button_add_task.on_click(None)
    fields, selector = fields_and_selector(front.screen_stack[-1])
    assert selector.value == "created_date"
    assert all(not field.value and not field.error for field in fields.values())


@pytest.mark.parametrize("kind", ["tasks", "repeat_tasks", "postponed"])
def test_important_shortcut_selects_and_saves_priority(kind):
    front = make_front(phone=True)
    front._update_control = Mock()
    if kind == "tasks":
        front.open_new_task()
    else:
        front.open_special_task_list(kind == "repeat_tasks")
        if kind == "repeat_tasks":
            front.open_repeat_dialog()
        else:
            front.open_postponed_dialog()

    controls = list(walk_controls(front.screen_stack[-1]))
    _, selector = fields_and_selector(front.screen_stack[-1])
    button = next(c for c in controls if isinstance(c, ft.Button) and c.content == "Важно")
    priority = next(c for c in controls if isinstance(c, ft.Dropdown) and c.label == "Важность дела")
    button.on_click(None)
    assert selector.value == "priority" and priority.value == "Важно" and button.icon
    button.on_click(None)
    assert selector.value == "created_date" and priority.value == "Неважно" and not button.icon
    button.on_click(None)
    priority.value = "Очень важно"
    priority.on_select(None)
    assert not button.icon
    button.on_click(None)

    if kind == "postponed":
        planned = next(c for c in controls if isinstance(c, ft.TextField) and c.label == "Дата добавления")
        planned.value = "15-11-2030"
    front.libs.entry_task.value = "План"
    front.libs.entry_task.on_submit(None)
    if kind == "tasks":
        task = front.back.read_tasks()[0]
        front.open_new_task()
        assert not button.icon and selector.value == "created_date"
    else:
        read = front.back2.read_repeat_tasks if kind == "repeat_tasks" else front.back2.read_postponed_tasks
        task = read()[0][-1]
    assert task["info_type"] == "priority" and task["priority"] == "Важно"


def test_quick_task_group_date_and_duplicate_feedback():
    front = make_front(phone=True)
    front.show_groups()
    work = front.back.create_group("Работа")
    notes = front.back.create_group("Заметки", group_type="notes")
    front.back.saveB("Отправить отчёт", work)
    front._update_control = Mock()
    today = date(2026, 11, 22)
    with patch("Frontend.main.local_today", return_value=today):
        front.button_add_task.on_click(None)
        controls = list(walk_controls(front.screen_stack[-1]))
        group = next(c for c in controls if c.data == "new-task-group")
        duplicate = next(c for c in controls if c.data == "new-task-duplicate")
        buttons = {c.content: c for c in controls if isinstance(c, ft.Button) and isinstance(c.content, str)}
        assert front.entry_task.autofocus and not duplicate.visible
        assert notes not in {option.key for option in group.options}
        assert group.value == "default"
        front.entry_task.value = "  отправить   ОТЧЁТ  "
        group.value = work
        group.on_select(None)
        assert duplicate.visible
        group.value = "default"
        group.on_select(None)
        assert not duplicate.visible
        group.value = work
        buttons["Сегодня"].on_click(None)
        assert front.create_task.on_click(None)
        assert front.back.read_tasks()[-1]["group"] == work
        assert front.back.read_tasks()[-1]["deadline"] == "22-11-2026"

        front.button_add_task.on_click(None)
        buttons["Дата"].on_click(None)
        picker = next(c for c in front.page.overlay if isinstance(c, ft.DatePicker) and c.open)
        picker.on_change(SimpleNamespace(control=picker, data="2026-11-24"))
        buttons["Время"].on_click(None)
        fields, selector = fields_and_selector(front.screen_stack[-1])
        assert selector.value == "execution_period"
        assert fields["execution_date"].value == "24-11-2026"


@pytest.mark.parametrize("start,end", [("9:30", "11:45"), ("24:00", "11:45"),
                                       ("09:60", "11:45"), ("09:30", "09:30"),
                                       ("09:30", "08:00"), ("", "11:45")])
def test_invalid_time_or_reversed_period_is_rejected(start, end):
    front = make_front()
    front._update_control = Mock()
    editor = ExecutionPeriodEditor(front, PERIOD)
    editor.time_fields["execution_start"].value = start
    editor.time_fields["execution_end"].value = end
    assert editor.values() is None
    assert any(field.error for field in editor.time_fields.values())
    editor.time_fields["execution_start"].value = "09:30"
    editor.time_fields["execution_end"].value = "11:45"
    assert editor.values() == {key: PERIOD[key] for key in ("execution_start", "execution_end")}
    assert not editor.date_field.error
    assert all(not field.error for field in editor.time_fields.values())


def test_single_calendar_button_sets_date_for_both_times_and_serializes():
    front = make_front()
    front._update_control = Mock()
    editor = ExecutionPeriodEditor(front, visible=True)
    page = ft.Page(sess=Mock(), web=False)
    page.views[0].controls = [editor.control]
    page.overlay.append(editor.picker)
    serialize(page, initial=True)
    buttons = [c for c in walk_controls(editor.control) if isinstance(c, ft.Button)]
    assert len(buttons) == 1
    buttons[0].on_click(None)
    assert editor.picker.open
    editor.picker.value = datetime(2030, 11, 16)
    editor.picker.on_change(Mock(control=editor.picker, data="2030-11-16"))
    assert editor.date_field.value == "16-11-2030"
    editor.time_fields["execution_start"].value = "09:30"
    editor.time_fields["execution_end"].value = "11:45"
    assert editor.values() == {
        "execution_start": "2030-11-16T09:30", "execution_end": "2030-11-16T11:45",
    }


def test_time_input_inserts_the_separator_and_moves_the_caret_to_minutes():
    front = make_front(phone=True)
    front._update_control = Mock()
    editor = ExecutionPeriodEditor(front, visible=True)
    editor.reset(date(2030, 11, 15))
    for field in editor.time_fields.values():
        field.value = "0"
        field.on_change(None)
        assert field.value == "0"
        field.value = "09"
        field.on_change(None)
        assert field.value == "09:"
        assert field.selection == ft.TextSelection(base_offset=3, extent_offset=3)
        field.value = "09"
        field.on_change(None)
        assert field.value == "0"
    start, end = editor.time_fields.values()
    start.value = "0930"
    start.on_change(None)
    end.value = "11:45"
    end.on_change(None)
    assert editor.values() == {key: PERIOD[key] for key in ("execution_start", "execution_end")}


def test_metadata_form_switching_hides_period_and_clears_saved_values():
    front = make_front()
    front._update_control = Mock()
    dialog = front.libs.widgets_for_ask_task("Дело", "Сохранить", "Дело")
    values = front._add_task_metadata_controls(dialog, PERIOD)
    fields, selector = fields_and_selector(dialog["Main Cont"])
    assert values()["execution_start"] == PERIOD["execution_start"]
    selector.value = "priority"
    selector.on_select(None)
    assert values()["execution_start"] == values()["execution_end"] == ""
    selector.value = "execution_period"
    selector.on_select(None)
    assert fields["execution_start_time"].value == "09:30"


@pytest.mark.parametrize("repeating", (False, True))
def test_special_task_creation_editing_and_generation_preserve_period(repeating):
    front = make_front()
    front._update_control = Mock()
    front.open_special_task_list(repeating)
    if repeating:
        front.open_repeat_dialog(name="План")
    else:
        front.open_postponed_dialog()
        front.libs.entry_task.value = "План"
    fields, selector = fields_and_selector(front.screen_stack[-1])
    selector.value = "execution_period"
    selector.on_select(None)
    fill_period(fields)
    if not repeating:
        planned = next(c for c in walk_controls(front.screen_stack[-1])
                       if isinstance(c, ft.TextField) and c.label == "Дата добавления")
        planned.value = "15-11-2030"
    front.libs.entry_task.on_submit(None)
    read = front.back2.read_repeat_tasks if repeating else front.back2.read_postponed_tasks
    record = read()[0]
    assert {key: record[-1][key] for key in PERIOD} == PERIOD
    (front.open_edit_repeat_dialog if repeating else front.open_edit_postponed_dialog)(*record)
    fields, _ = fields_and_selector(front.screen_stack[-1])
    fields["execution_start_time"].value = "09:00"
    front.libs.entry_task.on_submit(None)
    assert read()[0][-1]["execution_start"] == "2030-11-15T09:00"
    with patch("Backend.extended.local_today", return_value=date(2030, 11, 15)):
        if repeating:
            data = front.back2._load()
            data["repeat_tasks"][0]["last_date"] = "14-11-2030"
            front.back2._save(data)
        assert (front.check_and_add_repeat_task if repeating else front.check_and_add_postponed_task)()
    generated = front.back.read_tasks()[0]
    assert generated["info_type"] == "execution_period"
    assert generated["execution_start"] == "2030-11-15T09:00"
    assert generated["execution_end"] == PERIOD["execution_end"]


@pytest.mark.parametrize("mode,expected", [
    ("execution_period_asc", ["early", "late", "next", "missing", "broken"]),
    ("execution_period_desc", ["next", "late", "early", "missing", "broken"]),
])
def test_sort_by_date_and_time_keeps_missing_periods_last_and_persists(mode, expected):
    front = make_front()
    tasks = [
        {"id": "missing"},
        {"id": "next", **PERIOD, "execution_start": "2030-11-16T08:00", "execution_end": "2030-11-16T09:00"},
        {"id": "late", **PERIOD, "execution_start": "2030-11-15T10:00"},
        {"id": "broken", **PERIOD, "execution_start": "bad date"},
        {"id": "early", **PERIOD},
    ]
    front.current_sort = mode
    assert [task["id"] for task in front._sort_tasks(tasks)] == expected
    tasks[-1]["status"] = True
    front.current_status_sort = "complete_first"
    assert front._sort_tasks(tasks)[0]["id"] == "early"
    front.back2.redact_setting("default_task_sort", mode)
    front._load_default_task_filter()
    assert front.current_sort == mode
    front.back.set_group_default_filter("default", mode, "disabled")
    front._load_default_task_filter()
    assert front.current_sort == mode
    front.open_task_filter_dialog()
    dropdown = next(c for c in walk_controls(front.screen_stack[-1])
                    if isinstance(c, ft.Dropdown) and c.value == mode)
    assert {option.text for option in dropdown.options if option.key.startswith("execution_period")} == {
        "По периоду выполнения\n- по приближенности", "По периоду выполнения\n- по удаленности",
    }
