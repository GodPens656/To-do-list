import os
import tempfile
import unittest
from datetime import date
from unittest.mock import Mock, patch

from Backend.extended import Backend2


class SubtaskOrderTest(unittest.TestCase):
    def test_reorder_survives_reload_and_scheduled_generation(self):
        directory = self.enterContext(tempfile.TemporaryDirectory())
        self.enterContext(patch.dict(os.environ, FLET_APP_STORAGE_DATA=directory))
        today = self.enterContext(patch("Backend.extended.local_today", return_value=date(2030, 3, 5)))
        cloud = Mock(connect=False)
        cloud.check_user_data.return_value = False
        backend = Backend2(cloud=cloud)
        steps = [{"id": key, "name": "Шаг", "completed": key == "b"} for key in "abc"]
        backend.back.saveB("Обычное", subtasks=steps)
        backend.create_repeat_task("Повтор", metadata={"subtasks": steps})
        backend.create_postponed_task("Отложенное", "06-03-2030", metadata={"subtasks": steps})
        for section in ("tasks", "repeat_tasks", "postponed"):
            task, = backend._load()[section]
            first, second, third = task["subtasks"]
            self.assertTrue(backend.back.update_subtasks(section, task["id"], [second, third, first]))

        backend = Backend2(cloud=cloud)
        today.return_value = date(2030, 3, 6)
        backend.check_repeat_tasks()
        backend.check_postponed_tasks()
        today.return_value = date(2030, 3, 7)
        backend.check_repeat_tasks()
        regular, repeat, postponed, next_repeat = backend._load()["tasks"]
        expected = [steps[1], steps[2], steps[0]]
        for task in (regular, postponed):
            self.assertEqual(expected, task["subtasks"])
        for task in (repeat, next_repeat):
            self.assertEqual([dict(step, completed=False) for step in expected], task["subtasks"])
