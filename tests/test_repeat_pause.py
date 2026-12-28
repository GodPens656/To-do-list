import os
import tempfile
import unittest
from datetime import date
from unittest.mock import Mock, patch

from Backend.extended import Backend2


class RepeatPauseTest(unittest.TestCase):
    def setUp(self):
        directory = self.enterContext(tempfile.TemporaryDirectory())
        self.enterContext(patch.dict(os.environ, FLET_APP_STORAGE_DATA=directory))
        self.today = self.enterContext(patch("Backend.extended.local_today", return_value=date(2026, 12, 28)))
        self.cloud = Mock(connect=False)
        self.cloud.check_user_data.return_value = False
        self.backend = Backend2(cloud=self.cloud)

    def test_same_day_deadline_is_preserved_and_applied_to_every_occurrence(self):
        backend = self.backend
        task = backend.create_repeat_task("Отчёт", "day", 1, metadata={"info_type": "deadline", "deadline_days": 0})
        self.assertEqual(0, backend.read_repeat_tasks()[0][-1]["deadline_days"])
        self.assertEqual(task, backend.read_repeat_tasks()[0][4])
        occurrences = (date(2026, 12, 29), date(2026, 12, 30), date(2026, 12, 31))
        schedule = backend.read_schedule(occurrences[0], occurrences[-1])
        self.assertEqual({day: [event.kind for event in entries] for day, entries in schedule.items()},
                         {day: ["deadline", "repeat"] for day in occurrences})
        for day in occurrences:
            self.today.return_value = day
            generated, _ = backend.check_repeat_tasks()
            self.assertEqual(1, len(generated))
            self.assertEqual(day.strftime("%d-%m-%Y"), generated[0][2]["deadline"])
            self.assertEqual([], backend.check_repeat_tasks()[0])
        self.assertEqual([day.strftime("%d-%m-%Y") for day in occurrences],
                         [item["deadline"] for item in backend._load()["tasks"]])
        self.assertEqual({day: [event.kind for event in entries] for day, entries in
                          backend.read_schedule(occurrences[0], occurrences[-1]).items()},
                         {day: ["deadline"] for day in occurrences})

    def test_pause_survives_restart_and_matches_calendar_and_deadlines(self):
        backend = self.backend
        task = backend.create_repeat_task("Отчёт", "day", 3, metadata={"info_type": "deadline", "deadline_days": 1})
        backend.set_repeat_task_disabled(task, until="02-01-2027")
        self.today.return_value = date(2026, 12, 31)
        backend = Backend2(cloud=self.cloud)
        self.assertEqual(backend.check_repeat_tasks()[0], [])
        self.assertEqual(backend._load()["repeat_tasks"][0]["last_date"], "28-12-2026")
        self.assertTrue(backend.read_repeat_tasks()[0][-1]["disabled"])
        schedule = backend.read_schedule(date(2026, 12, 31), date(2027, 1, 6))
        self.assertEqual({day: [event.kind for event in entries] for day, entries in schedule.items()}, {
            date(2027, 1, 2): ["repeat"], date(2027, 1, 3): ["deadline"],
            date(2027, 1, 5): ["repeat"], date(2027, 1, 6): ["deadline"],
        })
        self.today.return_value = date(2027, 1, 2)
        self.assertFalse(backend.read_repeat_tasks()[0][-1]["disabled"])
        self.assertEqual(len(backend.check_repeat_tasks()[0]), 1)
        self.assertEqual(backend.check_repeat_tasks()[0], [])
        self.assertEqual(len(backend.back.read_tasks()), 1)
        self.today.return_value = date(2027, 1, 4)
        backend.set_repeat_task_disabled(task, until="10-01-2027")
        # A second pause must not reintroduce the first pause's missed tasks or deadlines.
        schedule = backend.read_schedule(date(2026, 12, 31), date(2027, 1, 10))
        self.assertEqual(sorted(schedule), [date(2027, 1, 2), date(2027, 1, 3), date(2027, 1, 10)])

    def test_pause_does_not_shift_calendar_rules_or_delete_existing_tasks(self):
        backend = self.backend
        rules = [("week", [2]), ("month", 29), ("year", "29-12")]
        ids = [backend.create_repeat_task(kind, kind, value) for kind, value in rules]
        self.today.return_value = date(2026, 12, 29)
        self.assertEqual(len(backend.check_repeat_tasks()[0]), 3)
        for task in ids:
            backend.set_repeat_task_disabled(task, until="06-01-2027")
        self.assertEqual(len(backend.read_schedule(date(2026, 12, 29), date(2026, 12, 29))[self.today()]), 3)
        self.today.return_value = date(2027, 1, 5)
        self.assertEqual(backend.check_repeat_tasks()[0], [])
        self.today.return_value = date(2027, 1, 6)
        self.assertEqual(backend.check_repeat_tasks()[0], [])
        self.assertEqual(list(backend.read_schedule(date(2027, 1, 5), date(2027, 1, 12))), [date(2027, 1, 12)])
        self.today.return_value = date(2027, 1, 12)
        self.assertEqual([task[0] for task in backend.check_repeat_tasks()[0]], ["week"])

    def test_change_resume_date_enable_early_and_disable_indefinitely(self):
        backend = self.backend
        task = backend.create_repeat_task("Проверить почту")
        for invalid in ("", "28-12-2026", "27-12-2026", "31-02-2027"):
            with self.assertRaises(ValueError):
                backend.set_repeat_task_disabled(task, until=invalid)
        backend.set_repeat_task_disabled(task, until="30-12-2026")
        backend.set_repeat_task_disabled(task, until="01-01-2027")
        self.today.return_value = date(2026, 12, 30)
        self.assertEqual(backend.check_repeat_tasks()[0], [])
        backend.set_repeat_task_disabled(task, False)
        self.assertEqual(len(backend.check_repeat_tasks()[0]), 1)
        backend.set_repeat_task_disabled(task)
        self.today.return_value = date(2027, 1, 2)
        self.assertEqual(backend.check_repeat_tasks()[0], [])
        self.assertTrue(backend.read_repeat_tasks()[0][-1]["disabled"])
