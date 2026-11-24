import asyncio
import json
import tempfile
import unittest
from datetime import date, timedelta
from pathlib import Path
from types import SimpleNamespace
from unittest.mock import Mock, patch

import flet as ft

from Backend.achievements import achievement_summary
from Backend.core import Backend, local_today
from Backend.crypto import is_encrypted, read_text
from Backend.storage import empty_data, ensure_split_storage, load_all_sections, save_all_sections
from Backend.webstorage import WebSessionStore
from test_ui_state import make_front


class AchievementStorageTests(unittest.TestCase):
    def setUp(self):
        self.page = SimpleNamespace(_nd_timezone="Europe/Moscow")
        self.store = WebSessionStore(self.page)
        self.back = Backend(page=self.page, web_store=self.store, cloud=Mock())
        self.today = date(2026, 10, 30)
        clock = patch("Backend.core.local_today", return_value=self.today)
        self.clock = clock.start()
        self.addCleanup(clock.stop)

    def complete(self, title="Дело", day=None, **kwargs):
        self.clock.return_value = day or self.today
        task_id = self.back.saveB(title, **kwargs)
        self.back.redact_statusB(task_id, True)
        return task_id

    def test_points_noop_uncheck_and_recheck(self):
        task_id = self.complete()
        self.assertEqual(self.back.get_achievements()["points"], 10)
        original = self.back._load()
        self.back.redact_statusB(task_id, True)
        self.back.redact_statusB("missing", True)
        self.assertEqual(self.back._load(), original)
        self.back.redact_statusB(task_id, False)
        self.assertEqual(self.back.get_achievements()["points"], 0)
        self.assertEqual(self.back.get_achievements()["current_streak"], 0)
        self.complete("Другое дело")
        self.back.redact_statusB(task_id, True)
        self.assertEqual(self.back.get_achievements()["points"], 20)
        self.assertEqual(self.back.get_achievements()["current_streak"], 1)

    def test_loading_card_streak_unlocks_milestones_and_survives_undo_and_archive_transfer(self):
        unlocked_at = []
        self.back.on_achievements_change = lambda before, after: unlocked_at.append(after["best_card_streak"])
        for streak in range(1, 1000):
            self.back.record_loading_game_catch(streak)
        self.assertEqual(unlocked_at, [100, 200, 500])
        task_id = self.back.saveB("Дело")
        self.back.record_loading_game_catch(1000)
        self.assertEqual(unlocked_at, [100, 200, 500, 1000])
        self.assertFalse(self.back.record_loading_game_catch(1))
        self.assertEqual(unlocked_at, [100, 200, 500, 1000])
        self.assertTrue(self.back.undo_last_action())
        self.assertIsNone(self.back.get_task(task_id))
        self.complete()
        archive = self.back.export_data_archive()
        other = Backend(web_store=WebSessionStore(self.page), cloud=Mock())
        other.import_data_archive(archive)
        progress = other.get_achievements()
        self.assertEqual(progress["best_card_streak"], 1000)
        self.assertEqual(progress["points"], 10)
        self.assertEqual([award["target"] for award in progress["awards"]
                          if award["kind"] == "cards" and award["unlocked"]], [100, 200, 500, 1000])
        self.assertTrue(all("подряд" in award["description"] for award in progress["awards"]
                            if award["kind"] == "cards"))
        other.reset_achievements()
        self.assertEqual(other.get_achievements()["best_card_streak"], 0)

    def test_old_total_and_separate_short_runs_do_not_unlock_card_achievements(self):
        self.store.save_section("achievements", [{"caught_cards": 1000}])
        self.assertEqual(self.back.get_achievements()["best_card_streak"], 0)
        for _ in range(2):
            for streak in range(1, 61):
                self.back.record_loading_game_catch(streak)
        progress = self.back.get_achievements()
        self.assertEqual(progress["best_card_streak"], 60)
        self.assertFalse(any(award["unlocked"] for award in progress["awards"]
                             if award["kind"] == "cards"))

    def test_daily_streak_grace_period_gap_restart_and_earned_awards(self):
        for offset in range(7):
            self.complete(day=self.today - timedelta(days=6 - offset))
        progress = self.back.get_achievements()
        self.assertEqual((progress["current_streak"], progress["best_streak"]), (7, 7))
        self.assertEqual(progress["points"], 70)
        self.assertTrue(next(a for a in progress["awards"] if a["id"] == "streak_7")["unlocked"])
        self.clock.return_value = self.today + timedelta(days=1)
        self.assertEqual(self.back.get_achievements()["current_streak"], 7)
        self.assertFalse(self.back.get_achievements()["completed_today"])
        self.clock.return_value += timedelta(days=1)
        self.assertEqual(self.back.get_achievements()["current_streak"], 0)
        self.complete(day=self.clock.return_value)
        progress = self.back.get_achievements()
        self.assertEqual((progress["current_streak"], progress["best_streak"]), (1, 7))
        self.assertEqual(progress["unlocked_count"], 3)

    def test_unchecking_only_completion_revokes_day_but_other_completions_preserve_it(self):
        first = self.complete()
        second = self.complete()
        self.back.redact_statusB(first, False)
        self.assertTrue(self.back.get_achievements()["completed_today"])
        self.back.redact_statusB(second, False)
        self.assertFalse(self.back.get_achievements()["completed_today"])

    def test_deletion_preserves_progress_and_undo_restores_exact_snapshots(self):
        task_id = self.complete()
        completed = self.back._load()
        self.back.kill_taskB(task_id)
        self.assertEqual(self.back.get_achievements()["points"], 10)
        self.assertTrue(self.back.undo_last_action())
        self.assertEqual(self.back._load(), completed)
        self.back.redact_statusB(task_id, False)
        self.assertTrue(self.back.undo_last_action())
        self.assertEqual(self.back._load(), completed)
        self.back.redact_statusB(task_id, False)
        incomplete = self.back._load()
        self.back.redact_statusB(task_id, True)
        # Opening achievements must not replace the undo slot.
        self.back.get_achievements()
        self.assertTrue(self.back.undo_last_action())
        self.assertEqual(self.back._load(), incomplete)

    def test_legacy_completions_receive_points_without_fabricating_streak(self):
        data = empty_data()
        data["tasks"] = [{"id": "old", "status": True, "created_date": "30-10-2026"}]
        self.store.replace_from_cloud(data)
        progress = self.back.get_achievements()
        self.assertEqual(progress["points"], 10)
        self.assertEqual(progress["current_streak"], 0)
        self.back.kill_taskB("old")
        self.assertEqual(self.back.get_achievements()["points"], 10)

    def test_repeating_instances_and_other_groups_contribute_to_same_progress(self):
        group = self.back.create_group("Работа")
        self.complete("Ежедневное", is_repeat=True)
        self.complete("Ежедневное", is_repeat=True, group_id=group)
        self.assertEqual(self.back.get_achievements()["points"], 20)
        self.assertEqual(self.back.get_achievements()["today_count"], 2)

    def test_reset_preserves_tasks_and_only_future_completions_count(self):
        first = self.complete(day=self.today - timedelta(days=2))
        second = self.complete(day=self.today - timedelta(days=1))
        deleted = self.complete()
        self.back.kill_taskB(deleted)
        notes = self.back.create_group("Заметки", group_type="notes")
        self.back.save_note(notes, "Сохранить запись")
        before = self.back._load()
        callback = self.back.on_achievements_change = Mock()

        self.back.reset_achievements()
        progress = self.back.get_achievements()
        for key in ("points", "completed_tasks", "current_streak", "best_streak", "unlocked_count"):
            self.assertEqual(progress[key], 0)
        self.assertFalse(progress["completed_today"])
        self.assertTrue(all(not day["completed"] for day in progress["week"]))
        self.assertTrue(all(not award["unlocked"] for award in progress["awards"]))
        for key in before.keys() - {"achievements"}:
            self.assertEqual(self.back._load()[key], before[key])
        self.assertFalse(self.back.undo_last_action())
        callback.assert_called_once()
        self.assertEqual(callback.call_args.args[1]["points"], 0)

        self.back.redact_statusB(first, True)
        self.back.redact_taskB(second, "Переименовано после сброса")
        self.assertEqual(self.back.get_achievements()["points"], 0)
        self.back.kill_taskB(second)
        self.assertTrue(self.back.undo_last_action())
        self.assertEqual(self.back.get_achievements()["points"], 0)
        self.complete("Новое выполненное дело")
        self.assertEqual(self.back.get_achievements()["points"], 10)
        self.back.redact_statusB(first, False)
        self.assertEqual(self.back.get_achievements()["points"], 10)
        self.back.redact_statusB(first, True)
        self.assertEqual(self.back.get_achievements()["points"], 20)
        self.assertEqual(self.back.get_achievements()["current_streak"], 1)

    def test_reset_persists_on_restart_and_archive_transfer(self):
        with tempfile.TemporaryDirectory() as directory:
            back = Backend.__new__(Backend)
            back.web, back.page, back.data_dir = False, self.page, Path(directory)
            task_id = back.saveB("Завершённое дело")
            back.redact_statusB(task_id, True)
            original_tasks = (back.data_dir / "tasks.json").read_bytes()
            back.reset_achievements()
            self.assertEqual((back.data_dir / "tasks.json").read_bytes(), original_tasks)
            self.assertTrue(is_encrypted((back.data_dir / "achievements.json").read_bytes()))

            reopened = Backend.__new__(Backend)
            reopened.web, reopened.page, reopened.data_dir = False, self.page, back.data_dir
            self.assertEqual(reopened.get_achievements()["points"], 0)
            self.back.import_data_archive(reopened.export_data_archive())
            self.assertEqual(self.back.get_achievements()["points"], 0)
            self.assertTrue(self.back.get_task(task_id)["status"])
            other_store = WebSessionStore(self.page)
            other_store.replace_from_cloud(self.back._load())
            other = Backend(page=self.page, web_store=other_store, cloud=Mock())
            self.assertEqual(other.get_achievements()["points"], 0)
            other.redact_taskB(task_id, "Новое название")
            self.assertEqual(other.get_achievements()["points"], 0)

    def test_failed_reset_keeps_progress_and_undo(self):
        self.complete()
        before = self.back._load()
        callback = self.back.on_achievements_change = Mock()
        with patch.object(self.store, "save_all_sections", side_effect=OSError("Disk full")):
            with self.assertRaises(OSError):
                self.back.reset_achievements()
        self.assertEqual(self.back._load(), before)
        self.assertTrue(self.back.can_undo())
        callback.assert_not_called()

    def test_native_restart_keeps_encrypted_progress_and_upgrade_preserves_existing_files(self):
        with tempfile.TemporaryDirectory() as directory:
            data_dir = Path(directory)
            legacy = data_dir / "itog.json"
            # Stale legacy data must not overwrite the four existing sections.
            legacy.write_text(json.dumps(empty_data()), encoding="utf-8")
            current = empty_data()
            current.pop("achievements")
            current["tasks"] = [{"id": "keep", "status": False}]
            save_all_sections(data_dir, current)
            ensure_split_storage(data_dir, legacy)
            self.assertEqual(load_all_sections(data_dir)["tasks"], current["tasks"])
            back = Backend.__new__(Backend)
            back.web = False
            back.page = self.page
            back.data_dir = data_dir
            back.redact_statusB("keep", True)
            back.record_loading_game_catch(1)
            raw = (data_dir / "achievements.json").read_bytes()
            self.assertTrue(is_encrypted(raw))
            self.assertEqual(json.loads(read_text(data_dir / "achievements.json")),
                             [{"task_id": "keep", "date": "2026-10-30"}, {"best_card_streak": 1}])
            restored = Backend.__new__(Backend)
            restored.web = False
            restored.data_dir = data_dir
            self.assertEqual(restored.get_achievements()["points"], 10)
            self.assertEqual(restored.get_achievements()["current_streak"], 1)
            self.assertEqual(restored.get_achievements()["best_card_streak"], 1)
            self.assertFalse(ensure_split_storage(data_dir, legacy))

    def test_browser_preferences_round_trip_keeps_history(self):
        self.complete()
        self.back.record_loading_game_catch(1)
        preferences = {}
        self.page.shared_preferences = SimpleNamespace(
            set=lambda key, value: preferences.__setitem__(key, value),
            get=preferences.get,
        )
        asyncio.run(self.store._persist_async())
        restored = WebSessionStore(self.page)
        asyncio.run(restored.load())
        self.assertEqual(restored.load_all_sections(), self.back._load())

    def test_malformed_duplicate_and_future_dates_do_not_inflate_streak(self):
        data = empty_data()
        data["achievements"] = [None, {}, {"task_id": "a", "date": "bad"},
                                {"task_id": "a", "date": "2026-10-30"},
                                {"task_id": "b", "date": "2026-11-01"}]
        progress = achievement_summary(data, self.today)
        self.assertEqual(progress["points"], 20)
        self.assertEqual(progress["current_streak"], 0)

    def test_client_date_independent_of_server_timezone(self):
        from datetime import datetime, timezone
        instant = datetime(2026, 10, 30, 21, 1, tzinfo=timezone.utc)
        self.clock.side_effect = local_today
        with patch("Backend.core.datetime", wraps=datetime) as client_clock:
            client_clock.now.side_effect = lambda tz=None: instant.astimezone(tz)
            for zone, expected in (("Europe/Moscow", "2026-10-31"),
                                   ("America/Los_Angeles", "2026-10-30")):
                with self.subTest(zone=zone):
                    self.page._nd_timezone = zone
                    task_id = self.back.saveB("Перед сном")
                    self.back.redact_statusB(task_id, True)
                    entry = next(item for item in self.back._load()["achievements"]
                                 if item["task_id"] == task_id)
                    self.assertEqual(entry["date"], expected)
                    self.assertTrue(self.back.get_achievements()["completed_today"])


class AchievementUITests(unittest.TestCase):
    def test_reset_confirmation_cancel_and_live_refresh(self):
        for phone in (False, True):
            with self.subTest(phone=phone):
                front = make_front(phone=phone)
                front._update_control = Mock()
                task_id = front.back.saveB("Завершённое дело")
                front.back.redact_statusB(task_id, True)
                front.open_settings()
                settings_screen = front.screen_stack[-1]
                front.open_achievements()
                screen = front.screen_stack[-1]
                view = front.achievements_view
                front.cloud.alg_for_redact.reset_mock()
                before = front.back._load()

                view.reset_button.on_click(None)
                dialog = front.page.show_dialog.call_args.args[0]
                self.assertIsInstance(dialog, ft.AlertDialog)
                self.assertTrue(dialog.modal)
                self.assertEqual(front.back._load(), before)
                dialog.actions[0].on_click(None)
                self.assertEqual(front.back._load(), before)
                front.cloud.alg_for_redact.assert_not_called()

                view.reset_button.on_click(None)
                front.page.show_dialog.call_args.args[0].actions[-1].on_click(None)
                self.assertEqual(view.progress["points"], 0)
                self.assertEqual(view.progress["unlocked_count"], 0)
                self.assertEqual(front.back.get_achievements()["points"], 0)
                self.assertTrue(front.back.get_task(task_id)["status"])
                self.assertIs(front.screen_stack[-1], screen)
                front._update_control.assert_called_with(view.content)
                front.cloud.alg_for_redact.assert_called_once()
                view.back.on_click(None)
                self.assertIs(front.screen_stack[-1], settings_screen)
                front.open_achievements()
                self.assertEqual(front.achievements_view.progress["points"], 0)

    def test_failed_reset_keeps_displayed_progress_and_reports_error(self):
        front = make_front()
        front._update_control = Mock()
        task_id = front.back.saveB("Завершённое дело")
        front.back.redact_statusB(task_id, True)
        front.open_achievements()
        view = front.achievements_view
        view.reset_button.on_click(None)
        dialog = front.page.show_dialog.call_args.args[0]
        front.cloud.alg_for_redact.reset_mock()
        with patch.object(front.back, "reset_achievements", side_effect=OSError("Disk full")):
            dialog.actions[-1].on_click(None)
        self.assertEqual(view.progress["points"], 10)
        self.assertEqual(front.back.get_achievements()["points"], 10)
        front.cloud.alg_for_redact.assert_not_called()
        error = front.page.show_dialog.call_args.args[0]
        self.assertIn("Не удалось сохранить", error.content.value)

    def test_settings_navigation_fresh_progress_and_back_on_desktop_and_phone(self):
        for phone in (False, True):
            with self.subTest(phone=phone):
                front = make_front(phone=phone)
                front.open_settings()
                settings_screen = front.screen_stack[-1]
                button = next(c for c in front.settings_cont.content.controls
                              if isinstance(c, ft.Button) and isinstance(c.content, ft.Row)
                              and any(isinstance(t, ft.Text) and t.value.strip() == "Достижения"
                                      for t in c.content.controls))
                button.on_click(None)
                self.assertEqual(front.achievements_view.progress["points"], 0)
                front.achievements_view.back.on_click(None)
                self.assertIs(front.screen_stack[-1], settings_screen)
                front.close_page()
                task_id = front.back.saveB("Сделать")
                front.back.redact_statusB(task_id, True)
                front.open_settings()  # Reuses the cached web settings screen.
                button.on_click(None)
                self.assertEqual(front.achievements_view.progress["points"], 10)
                self.assertTrue(front.achievements_view.progress["completed_today"])
                self.assertEqual(len(front.achievements_view.progress["week"]), 7)


if __name__ == "__main__":
    unittest.main()
