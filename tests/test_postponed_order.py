import os
import tempfile
import unittest
from datetime import datetime
from unittest.mock import Mock, patch

from Backend.extended import Backend2


class PostponedOrderTest(unittest.TestCase):
    def setUp(self):
        directory = self.enterContext(tempfile.TemporaryDirectory())
        self.enterContext(patch.dict(os.environ, FLET_APP_STORAGE_DATA=directory))
        self.now = self.enterContext(patch("Backend.extended.local_now"))
        self.now.return_value = datetime(2030, 3, 5, 9)
        self.enterContext(patch("Backend.extended.local_today", side_effect=lambda *_: self.now.return_value.date()))
        self.cloud = Mock(connect=False)
        self.cloud.check_user_data.return_value = False
        self.backend = Backend2(cloud=self.cloud)

    def add(self, name, time="", day="05-03-2030"):
        return self.backend.create_postponed_task(name, day, metadata={"appearance_time": time})

    def names(self):
        self.backend.check_postponed_tasks()
        return [task["name"] for task in self.backend._load()["tasks"]]

    def test_filtered_reorder_undo_and_transfer(self):
        first = self.add("First")
        self.add("Tomorrow", day="06-03-2030")
        self.add("Hidden")
        last = self.add("Last")
        back = self.backend.back
        before = back._load()
        self.assertFalse(back.reorder_postponed_tasks([last, "missing"]))
        self.assertTrue(back.reorder_postponed_tasks([last, first]))
        self.assertEqual(["Last", "Tomorrow", "Hidden", "First"],
                         [task["name"] for task in back._load()["postponed"]])
        self.assertTrue(back.undo_last_action())
        self.assertEqual(before, back._load())
        self.assertTrue(back.reorder_postponed_tasks([last, first]))
        self.assertEqual(["Last", "Hidden", "First"], self.names())
        self.now.return_value = datetime(2030, 3, 6, 9)
        self.assertEqual(["Last", "Hidden", "First", "Tomorrow"], self.names())

    def test_different_appearance_times_and_restart(self):
        morning = self.add("Morning", "09:00")
        noon = self.add("Noon", "12:00")
        evening = self.add("Evening", "18:00")
        self.add("Night", "22:00")
        self.assertTrue(self.backend.back.reorder_postponed_tasks([evening, morning, noon]))
        self.assertEqual(["Morning"], self.names())
        self.backend.back.saveB("Ordinary")
        self.backend = Backend2(cloud=self.cloud)
        self.now.return_value = datetime(2030, 3, 5, 12)
        self.assertEqual(["Morning", "Ordinary", "Noon"], self.names())
        self.now.return_value = datetime(2030, 3, 5, 22)
        expected = ["Evening", "Morning", "Ordinary", "Noon", "Night"]
        self.assertEqual(expected, self.names())
        self.assertEqual(expected, self.names())
