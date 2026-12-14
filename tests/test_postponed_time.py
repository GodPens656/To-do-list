import asyncio
from datetime import datetime
from unittest.mock import Mock, patch

import flet as ft
import pytest

from test_glass import walk_controls
from test_ui_state import make_front


@pytest.mark.parametrize("clock,expected", [
    ("09:29", False), ("09:30", True), ("09:31", True),
])
def test_postponed_minute(clock, expected):
    front = make_front()
    front._update_control = Mock()
    front.open_special_task_list(False)
    front.open_postponed_dialog()
    front.libs.entry_task.value = "План"

    def time_field():
        return next(c for c in walk_controls(front.screen_stack[-1])
                    if isinstance(c, ft.TextField) and c.data == "appearance_time")

    next(c for c in walk_controls(front.screen_stack[-1])
         if isinstance(c, ft.TextField) and c.label == "Дата добавления").value = "15-11-2030"
    field = time_field()
    field.value = "24:00"
    front.libs.entry_task.on_submit(None)
    assert field.error and not front.back2.read_postponed_tasks()
    field.value = "0900"
    field.on_change(None)
    front.libs.entry_task.on_submit(None)
    front.open_edit_postponed_dialog(*front.back2.read_postponed_tasks()[0])
    assert time_field().value == "09:00"
    time_field().value = "09:30"
    front.libs.entry_task.on_submit(None)
    now = datetime.fromisoformat("2030-11-15T" + clock)
    with patch("Backend.extended.local_today", return_value=now.date()), \
            patch("Backend.extended.local_now", return_value=now):
        asyncio.run(front._refresh_postponed())
        assert not front.check_and_add_postponed_task()
    assert len(front.back.read_tasks()) == int(expected)
    assert len(front.back2.read_postponed_tasks()) == int(not expected)


def test_previous_day_and_cleared_time():
    back = make_front().back2
    now = datetime(2030, 11, 15, 0, 0)
    back.create_postponed_task("Вчера", "14-11-2030", metadata={"appearance_time": "23:59"})
    task = back.create_postponed_task("Сегодня", "15-11-2030", metadata={"appearance_time": "23:59"})
    assert back.update_postponed_task(task, "Сегодня", "15-11-2030", "default", {"appearance_time": ""})
    with patch("Backend.extended.local_today", return_value=now.date()), \
            patch("Backend.extended.local_now", return_value=now):
        assert len(back.check_postponed_tasks()) == 2
