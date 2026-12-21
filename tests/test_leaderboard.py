import asyncio
from datetime import date, timedelta
from importlib.util import find_spec
from pathlib import Path
import tempfile
import unittest
from unittest.mock import Mock, patch

import flet as ft

from Backend.achievements import achievement_summary
from Backend.cloud import Cloud
from Backend.leaderboard import BOARD
from Backend.webstorage import WebSessionStore
from memory_disk import MemoryDisk

if find_spec("Frontend"):
    from Frontend.leaderboard import LeaderboardView
    from test_daily_schedule import category
    from test_glass import walk_controls
    from test_ui_state import make_front


class LeaderboardTests(unittest.TestCase):
    def setUp(self):
        self.disk = MemoryDisk()
        self.today = date(2026, 12, 13)

    def client(self, account="", native=None):
        store = WebSessionStore(Mock()) if native is None else None
        with patch.object(Cloud, "_connect", True), patch.object(Cloud, "_disk", self.disk), \
                patch("Backend.cloud.threading.Thread"), \
                patch.dict("os.environ", {"FLET_APP_STORAGE_DATA": str(native)} if native else {}):
            cloud = Cloud(store)
        cloud.ranking_today = lambda: self.today
        if account:
            cloud.write_user_data_text(account + "~~login~~password")
        return cloud

    def complete(self, client, offsets):
        client.web_store.save_all_sections({
            "tasks": [{"name": "Private text", "id": "secret", "status": False}],
            "achievements": [{"task_id": f"private-id-{i}", "date": (self.today - timedelta(days=n)).isoformat()}
                             for i, n in enumerate(offsets)],
        })

    def test_opt_in_and_lifetime_scores_across_guests(self):
        one, two = self.client(), self.client()
        self.complete(one, [0, 1, 2, 6, 7, 9])
        self.assertEqual(one.leaderboard()["participants"], [])
        self.assertFalse(self.disk.files)
        for name in ("", "  ", "a" * 25, "one\ntwo", "one\u202etwo"):
            with self.assertRaises(ValueError):
                one.leaderboard("join", name)
        self.assertFalse(self.disk.files)
        first = one.leaderboard("join", "  Мария  ")
        self.assertEqual(first["name"], "Мария")
        self.assertEqual(two.leaderboard()["participants"], [])
        joined = two.leaderboard("join", "Антон")
        self.assertEqual(len(joined["participants"]), 2)
        person, me = joined["participants"]
        self.assertEqual((person["awards"], person["points"], person["current_streak"]), (2, 60, 3))
        self.assertEqual(me["rank"]["awards"], 2)
        self.assertTrue(me["me"])
        self.assertFalse(person["me"])
        self.assertNotIn("private", str(self.disk.json(BOARD)).lower())
        self.today += timedelta(days=7)
        person, me = two.leaderboard()["participants"]
        self.assertEqual(person["points"], 60)
        self.assertEqual(me["rank"]["points"], 2)
        self.assertIn("60 баллов", me["hints"]["points"])
        self.assertEqual(one.leaderboard("leave")["participants"], [])
        self.assertEqual(len(two.leaderboard()["participants"]), 1)

    def test_points_and_current_streak_match_achievements(self):
        client = self.client()
        self.complete(client, [0] * 95 + [8, 9, 10] + [30] * 435)
        summary = achievement_summary(client._shared_load(), self.today)
        self.assertEqual((summary["points"], summary["current_streak"]), (5330, 1))
        me, = client.leaderboard("join", "Саша")["participants"]
        self.assertEqual(me["points"], summary["points"])
        self.assertEqual(summary["best_streak"], 3)
        self.assertEqual(me["current_streak"], summary["current_streak"])
        self.assertEqual(sum(next(iter(self.disk.json(BOARD).values()))["days"].values()), 950)
        self.complete(client, [])
        client.leaderboard("sync")
        self.assertEqual(next(iter(self.disk.json(BOARD).values()))["points"], 0)

    def test_streak_rank_and_hint_follow_current_run_and_expire_while_offline(self):
        first, second = self.client(), self.client()
        self.complete(first, range(9))
        self.complete(second, [0, *range(12, 24)])
        first.leaderboard("join", "Анна")
        other, me = second.leaderboard("join", "Саша")["participants"]
        self.assertEqual(other["current_streak"], 9)
        self.assertEqual(me["current_streak"], 1)
        self.assertEqual(me["rank"]["current_streak"], 2)
        self.assertIn("8 дней", me["hints"]["current_streak"])
        self.today += timedelta(days=1)
        other, me = second.leaderboard()["participants"]
        self.assertEqual((other["current_streak"], me["current_streak"]), (9, 1))
        self.today += timedelta(days=1)
        other, me = second.leaderboard()["participants"]
        self.assertEqual((other["current_streak"], me["current_streak"]), (0, 0))
        self.assertEqual(other["rank"]["current_streak"], 1)
        self.assertEqual(me["rank"]["current_streak"], 1)

    def test_legacy_record_is_not_used_as_current_streak(self):
        old, new = self.client(), self.client()
        self.complete(old, [0, 10, 11, 12])
        old.leaderboard("join", "Анна")
        board = self.disk.json(BOARD)
        del next(iter(board.values()))["current_streak"]
        self.disk.put_json(BOARD, board)
        other, me = new.leaderboard("join", "Саша")["participants"]
        self.assertIsNone(other["current_streak"])
        self.assertNotIn("current_streak", other["rank"])
        self.assertEqual(me["rank"]["current_streak"], 1)
        old.leaderboard()
        other, me = new.leaderboard()["participants"]
        self.assertEqual(other["current_streak"], 1)
        self.assertEqual(me["rank"]["current_streak"], 2)

    def test_legacy_weekly_points_are_unranked_until_owner_refreshes(self):
        old, new = self.client(), self.client()
        self.complete(old, [0, 1, 15])
        old.leaderboard("join", "Анна")
        board = self.disk.json(BOARD)
        del next(iter(board.values()))["points"]
        self.disk.put_json(BOARD, board)
        other, me = new.leaderboard("join", "Саша")["participants"]
        self.assertIsNone(other["points"])
        self.assertNotIn("points", other["rank"])
        self.assertEqual(other["rank"]["current_streak"], 1)
        self.assertEqual(me["rank"]["points"], 1)
        old.leaderboard()
        other, me = new.leaderboard()["participants"]
        self.assertEqual(other["points"], 30)
        self.assertEqual(me["rank"]["points"], 2)

    def test_same_account_across_devices_and_no_rejoin_on_stale_sync(self):
        a, b = self.client("login_password"), self.client("login_password")
        a.leaderboard("join", "Первый")
        self.assertEqual(b.leaderboard()["name"], "Первый")
        b.leaderboard("rename", "Второй")
        self.complete(a, [0, 1])
        a.leaderboard("sync", expected_account="login_password")
        rows = list(self.disk.json(BOARD).values())
        self.assertEqual(len(rows), 1)
        self.assertEqual(rows[0]["name"], "Второй")
        self.assertNotIn("login", str(self.disk.json(BOARD)))
        self.assertNotIn("password", str(self.disk.json(BOARD)))
        b.leaderboard("leave")
        self.complete(a, [0, 1, 2])
        a.leaderboard("sync", expected_account="login_password")
        self.assertEqual(self.disk.json(BOARD), {})
        self.assertFalse(a.leaderboard()["name"])

    def test_native_bridge_and_second_device_refresh(self):
        from diary_bridge import Diary
        diary = Diary.__new__(Diary)
        diary.locked, diary.started, diary.cloud_configured = False, True, True
        diary.cloud, diary.back, diary.extended = self.client("demo_test"), Mock(), Mock()
        joined = diary.dispatch("leaderboard", {"operation": "join", "name": "Кирилл"})
        self.assertEqual(joined["name"], "Кирилл")
        second = self.client("demo_test")
        self.disk.put_json("/For_to-do/demo_test/tasks.json", [])
        second._download_snapshot("demo_test", 1)
        self.complete(second, [0, 1, 2])
        second.leaderboard("sync", expected_account="demo_test")
        self.assertEqual(list(self.disk.json(BOARD).values())[0]["current_streak"], 3)
        diary.dispatch("leaderboard", {"operation": "leave"})
        self.assertEqual(self.disk.json(BOARD), {})

    def test_conditional_upload_conflict_and_guest_scope(self):
        a, b = self.client(), self.client()
        a.leaderboard("join", "Катя")
        self.disk.before_upload = lambda path: b.leaderboard("join", "Олег")
        self.complete(a, [0])
        a.leaderboard("sync", expected_account="")
        self.assertEqual(len(a.leaderboard()["participants"]), 2)
        a.write_user_data_text("third_password~~third~~password")
        self.assertEqual(a.leaderboard()["participants"], [])
        before = self.disk.revision
        a.leaderboard("sync", expected_account="")
        self.assertEqual(self.disk.revision, before)
        a.write_user_data_text("")
        self.assertEqual(a.leaderboard()["name"], "Катя")

    def test_local_guest_survives_restart_and_failed_leave(self):
        with tempfile.TemporaryDirectory() as directory:
            self.client(native=Path(directory)).leaderboard("join", "Вера")
            client = self.client(native=Path(directory))
            self.disk.fail = True
            with self.assertRaises(TimeoutError):
                client.leaderboard("leave")
            self.disk.fail = False
            self.assertEqual(client.leaderboard()["name"], "Вера")

    @unittest.skipUnless(find_spec("Frontend"), "Legacy Flet UI is not installed")
    def test_web_enrollment_podium_and_exit(self):
        client = self.client()
        for other in ("Олег", "Соня", "Даша"):
            self.client().leaderboard("join", other)
        front = make_front(phone=True)
        front._update_control = Mock()
        front.cloud = client
        view = LeaderboardView(front)
        front.show_groups()
        view.screen = front.open_page(view.header, view.content, view.back)
        asyncio.run(view.load())
        self.assertIn(view.name, view.body.controls)
        view.name.value = "Саша"
        asyncio.run(view.load("join"))
        self.assertFalse(view.feedback.visible, view.feedback.value)
        self.assertEqual(len(view.body.controls[3].controls), 3)
        view.body.controls[1].on_change(Mock(control=Mock(selected=["points"])))
        self.assertEqual(view.metric, "points")
        view.body.controls[3].controls[0].on_click(None)
        front.page.show_dialog.assert_called_once()
        asyncio.run(view.load("leave"))
        self.assertIn(view.name, view.body.controls)

    @unittest.skipUnless(find_spec("Frontend"), "Legacy Flet UI is not installed")
    def test_return_from_each_entry_point(self):
        for phone in (False, True):
            front = make_front(phone=phone)
            front.show_groups()
            front.cloud.read_user_data.return_value = {"Start text": "", "Login": "", "Password": ""}
            front.cloud.check_user_data.return_value = False
            for entry in (front.open_settings, front.open_auth_dialog, front.open_day_schedule):
                entry()
                previous = front.screen_stack[-1]
                if entry == front.open_day_schedule:
                    launch = next(c for c in walk_controls(previous)
                                  if isinstance(c, ft.IconButton) and c.icon == ft.Icons.LEADERBOARD_ROUNDED)
                else:
                    launch = category(previous, "Таблица лидеров")
                launch.on_click(None)
                self.assertIs(front.screen_stack[-1], front.modified_dialog2)
                view = front.page.run_task.call_args.args[0].__self__
                self.assertIsInstance(view, LeaderboardView)
                view.back.on_click(None)
                self.assertIs(front.screen_stack[-1], previous)
                front.close_page()
