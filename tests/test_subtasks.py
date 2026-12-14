from datetime import date
from types import SimpleNamespace
from unittest.mock import Mock, patch

import flet as ft
import pytest

from Frontend.task_actions import TaskActionsMenu
from test_glass import walk_controls
from test_ui_state import make_front


def front_with_screen():
    front = make_front()
    front._update_control = Mock()
    front._set_screen(front.main_cont, reset=True)
    return front


def add_step(front, name):
    button = next(c for c in walk_controls(front.screen_stack[-1])
                  if getattr(c, "content", None) == "Подзадача")
    button.on_click(None)
    dialog = front.page.show_dialog.call_args.args[0]
    assert isinstance(dialog.content, ft.TextField)
    dialog.content.value = name
    dialog.content.on_submit(None)


def test_card_progress_menu_confirmation_and_reopen():
    front = front_with_screen()
    front.open_new_task()
    front.entry_task.value = "Отчёт"
    add_step(front, "Сверить")
    add_step(front, "Отправить")
    front.entry_task.on_submit(None)
    task, = front.back.read_tasks()
    ident = task["id"]

    def controls():
        row = next(c for c in front.tasks_cont.content.controls if c.key == ident)
        return walk_controls(row)

    menus = [c for c in controls() if isinstance(c, TaskActionsMenu)]
    assert len(menus) == 3
    assert [i.content for i in menus[1].build_items()] == [
        "Редактировать", "Скопировать", "Переместить ниже", "Удалить"]
    menus[1].items[2].on_click(None)
    assert front.back.get_task(ident)["subtasks"][0]["name"] == "Отправить"

    def toggle(index, value):
        check = [c for c in controls() if isinstance(c, ft.Checkbox)][index]
        check.value = value
        check.on_change(SimpleNamespace(control=check))

    toggle(1, True)
    assert [c.value for c in controls() if isinstance(c, ft.ProgressBar)] == [0.5]
    toggle(0, True)
    assert not front.back.get_task(ident)["status"]
    front.page.show_dialog.call_args.args[0].actions[-1].on_click(None)
    assert all(step["completed"] for step in front.back.get_task(ident)["subtasks"])
    assert front.back.get_task(ident)["status"]
    toggle(1, False)
    assert not front.back.get_task(ident)["status"]
    front.open_new_task()
    assert not any(isinstance(c, TaskActionsMenu) for c in walk_controls(front.screen_stack[-1]))


@pytest.mark.parametrize("repeat", [True, False])
def test_scheduled_forms_and_generation(repeat):
    front = front_with_screen()
    front.open_special_task_list(repeat)
    if repeat:
        front.open_repeat_dialog()
    else:
        front.open_postponed_dialog()
        next(c for c in walk_controls(front.screen_stack[-1])
             if isinstance(c, ft.TextField) and c.label == "Дата добавления").value = "15-11-2030"
    front.libs.entry_task.value = "План"
    add_step(front, "Собрать материалы")
    front.libs.entry_task.on_submit(None)
    section = "repeat_tasks" if repeat else "postponed"
    template, = front.back._load()[section]
    step, = template["subtasks"]
    assert set(step) == {"id", "name", "completed"}
    front.back.update_subtasks(section, template["id"], [
        dict(step, completed=True, priority="Важно", attachments=["ignored"], subtasks=[step])])
    with patch("Backend.extended.local_today", return_value=date(2030, 11, 16)):
        if repeat:
            front.back2.check_repeat_tasks()
        else:
            front.back2.check_postponed_tasks()
    generated, = front.back.read_tasks()
    assert generated["subtasks"] == [dict(step, completed=not repeat)]
    if repeat:
        front.back.redact_statusB(generated["id"], True)
        with patch("Backend.extended.local_today", return_value=date(2030, 11, 17)):
            front.back2.check_repeat_tasks()
        assert [t["subtasks"][0]["completed"] for t in front.back.read_tasks()] == [True, False]
