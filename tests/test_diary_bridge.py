import json
import base64
from datetime import datetime, timedelta
import os
from pathlib import Path
import subprocess
import sys
import tempfile
import unittest
import zipfile

from PIL import Image

from Backend.data_archive import create_data_archive
from Backend.storage import empty_data
from Backend.usage_notes import USAGE_NOTES

ROOT = Path(__file__).resolve().parents[1]


class DiaryBridgeTest(unittest.TestCase):
    def test_offline_upload_is_reported_once_and_saves_the_task_locally(self):
        env = {key: value for key, value in os.environ.items()
               if not key.upper().startswith("DROPBOX_") and not key.upper().endswith("_PROXY")
               and key.upper() not in {"ND_ENCRYPTION_KEYWORD", "FLET_APP_STORAGE_DATA"}}
        env["HTTPS_PROXY"] = "http://127.0.0.1:1"
        env["NO_PROXY"] = ""
        with tempfile.TemporaryDirectory() as directory:
            profile = Path(directory)
            (profile / "secret.py").write_text('ENCRYPTION_KEYWORD = "test encryption key"\n'
                                              'DROPBOX_ACCESS_TOKEN = "test access token"\n', encoding="utf-8")
            user_data = profile / "saves" / "user_data" / "user_data.txt"
            user_data.parent.mkdir(parents=True)
            user_data.write_text("test_password~~test~~password", encoding="utf-8")
            requests = (
                {"action": "snapshot"},
                {"action": "save", "args": {"section": "tasks", "group": "default", "id": None,
                                              "text": "Offline task", "kept": [], "added": []}},
                {"action": "upload_status", "args": {"include_result": True}},
                {"action": "background_refresh"},
            )
            response = subprocess.run(
                [sys.executable, str(ROOT / "diary_bridge.py"), directory],
                input="\n".join(json.dumps(request) for request in requests) + "\n",
                encoding="utf-8", capture_output=True, timeout=30, env=env,
            )
            self.assertEqual(response.returncode, 0, response.stderr)
            initial, saved, status, refreshed = [json.loads(line)["data"] for line in response.stdout.splitlines()]
            self.assertEqual(status, {"upload_pending": False, "upload_succeeded": False, "cloud_connected": False})
            self.assertTrue(initial["cloud_configured"])
            self.assertFalse(initial["cloud_connected"])
            self.assertFalse(initial["upload_blocked"])
            self.assertTrue(saved["upload_blocked"])
            self.assertFalse(saved["upload_pending"])
            self.assertFalse(refreshed["upload_blocked"])
            self.assertEqual(refreshed["tasks"][0]["name"], "Offline task")

    def test_local_profile_can_be_copied_to_dropbox_without_changing_original(self):
        executable = os.getenv("DIARY_TEST_BACKEND")
        command = [executable] if executable else [sys.executable, str(ROOT / "diary_bridge.py")]
        env = {key: value for key, value in os.environ.items()
               if not key.upper().startswith("DROPBOX_") and not key.upper().endswith("_PROXY")
               and key.upper() not in {"ND_ENCRYPTION_KEYWORD", "FLET_APP_STORAGE_DATA"}}
        env["HTTPS_PROXY"] = "http://127.0.0.1:1"
        env["NO_PROXY"] = ""

        def invoke(*args, payload=b""):
            run = subprocess.run(command + list(map(str, args)), input=payload, env=env,
                                 capture_output=True, timeout=30)
            self.assertEqual(run.returncode, 0, run.stderr.decode(errors="replace"))
            return run.stdout

        with tempfile.TemporaryDirectory() as directory:
            local = Path(directory) / "local"
            dropbox = Path(directory) / "dropbox"
            local.mkdir()
            dropbox.mkdir()
            request = {"action": "save", "args": {"section": "tasks", "group": "default", "id": None,
                                                   "text": "Локальное дело", "kept": [], "added": []}}
            setting = {"action": "setting", "args": {"name": "theme_style", "value": "nord"}}
            commands = ("\n".join(json.dumps(item) for item in (request, setting)) + "\n").encode()
            saved = json.loads(invoke(local, payload=commands).splitlines()[-1])["data"]
            self.assertFalse(saved["cloud_configured"])
            tracked = (".diary-key", "saves/tasks.json", "settings/settings.txt")
            original = {name: (local / name).read_bytes() for name in tracked}

            (dropbox / "secret.py").write_text('ENCRYPTION_KEYWORD = "test encryption key"\n'
                                              'DROPBOX_ACCESS_TOKEN = "test access token"\n', encoding="utf-8")
            archive = invoke("--export-local-profile", local)
            invoke("--import-local-profile", dropbox, payload=archive)
            copied, refreshed = [json.loads(result)["data"] for result in invoke(
                dropbox, payload=b'{"action":"snapshot"}\n{"action":"sync"}\n',
            ).splitlines()]

            self.assertTrue(copied["cloud_configured"])
            self.assertFalse(copied["cloud_connected"])
            self.assertFalse(refreshed["cloud_connected"])
            self.assertEqual(saved["tasks"], copied["tasks"])
            self.assertEqual(copied["tasks"], refreshed["tasks"])
            self.assertEqual(copied["settings"]["theme_style"], "nord")
            self.assertEqual({name: (local / name).read_bytes() for name in tracked}, original)
            self.assertFalse((dropbox / ".diary-key").exists())

    def test_android_reads_secret_from_private_app_directory(self):
        env = {key: value for key, value in os.environ.items()
               if not key.startswith("DROPBOX_") and key != "ND_ENCRYPTION_KEYWORD"}
        with tempfile.TemporaryDirectory() as directory:
            secret = Path(directory) / "secret.py"
            secret.write_text('ENCRYPTION_KEYWORD = "test encryption key"\n'
                              'DROPBOX_ACCESS_TOKEN = "test access token"\n', encoding="utf-8")
            run = subprocess.run([sys.executable, "-c", """
from pathlib import Path
import sys

from diary_bridge import _configure

root = Path(sys.argv[1])
_configure(root, android=True)
from Backend.crypto import KEYWORD
from Backend.dropbox_disk import load_dropbox_credentials

assert KEYWORD == "test encryption key"
assert load_dropbox_credentials()["DROPBOX_ACCESS_TOKEN"] == "test access token"
assert not (root / ".diary-key").exists()
""", directory], cwd=ROOT, env=env, capture_output=True, text=True, timeout=15)
            self.assertEqual(run.returncode, 0, run.stderr)

    def test_native_client_round_trip(self):
        executable = os.getenv("DIARY_TEST_BACKEND")
        command = [executable] if executable else [sys.executable, str(ROOT / "diary_bridge.py")]
        env = {key: value for key, value in os.environ.items() if not key.startswith("DROPBOX_")}
        with tempfile.TemporaryDirectory() as directory:
            with subprocess.Popen(command + [directory], stdin=subprocess.PIPE, stdout=subprocess.PIPE,
                                  encoding="utf-8", text=True, env=env) as backend:
                try:
                    self._round_trip(backend, Path(directory))
                finally:
                    backend.stdin.close()
                    backend.wait(timeout=15)
                self.assertEqual(0, backend.returncode)

    def test_repeat_today_copies_files_and_preserves_paused_rule(self):
        env = {key: value for key, value in os.environ.items() if not key.startswith("DROPBOX_")}
        with tempfile.TemporaryDirectory() as directory, subprocess.Popen(
            [sys.executable, str(ROOT / "diary_bridge.py"), directory],
            stdin=subprocess.PIPE, stdout=subprocess.PIPE, encoding="utf-8", text=True, env=env,
        ) as backend:
            def call(action, **args):
                backend.stdin.write(json.dumps({"action": action, "args": args}) + "\n")
                backend.stdin.flush()
                return json.loads(backend.stdout.readline())["data"]

            file = Path(directory) / "sample.txt"
            file.write_bytes(b"test")
            fields = dict(group="default", id=None, text="Звонок")
            source = call("save", section="tasks", kept=[], added=[{"name": file.name, "path": str(file)}],
                          **fields)["tasks"][0]
            template = call("save", section="repeat_tasks", repeat_type="day", repeat_value="3",
                            info_type="deadline", deadline_days="2", reminder=True, added=[],
                            kept=[source["attachments"][0]["id"]], copy_attachments_from=source["id"],
                            **fields)["repeat_tasks"][0]
            paused = call("repeat_disabled", id=template["id"], disabled=True)["repeat_tasks"]
            for count in (1, 2):
                result = call("repeat_today", id=template["id"])
                self.assertEqual(paused, result["repeat_tasks"])
                copies = [t for t in result["tasks"] if t.get("repeat_template_id") == template["id"]]
                self.assertEqual(count, len({t["id"] for t in copies}))
                for task in copies:
                    self.assertTrue(task["reminder"])
                    self.assertEqual(source["attachments"], task["attachments"])
                    created = datetime.strptime(task["created_date"], "%d-%m-%Y")
                    self.assertEqual((created + timedelta(days=2)).strftime("%d-%m-%Y"), task["deadline"])
            backend.stdin.close()

    def test_postponed_saving_rejects_past_dates(self):
        env = {key: value for key, value in os.environ.items() if not key.startswith("DROPBOX_")}
        today = datetime.now().date()
        dates = [(today - timedelta(days=1)).strftime("%d-%m-%Y"), today.strftime("%d-%m-%Y"),
                 (today + timedelta(days=1)).strftime("%d-%m-%Y")]
        fields = dict(section="postponed", group="default", id=None, kept=[], added=[])

        def invoke(directory, requests):
            run = subprocess.run([sys.executable, str(ROOT / "diary_bridge.py"), directory],
                                 input="\n".join(json.dumps(item) for item in requests) + "\n",
                                 encoding="utf-8", capture_output=True, timeout=30, env=env)
            self.assertEqual(0, run.returncode, run.stderr)
            return list(map(json.loads, run.stdout.splitlines()))

        requests = [{"action": "save", "args": dict(fields, planned=planned, text=planned)} for planned in dates]
        requests[-1]["args"].update(info_type="deadline", deadline_days="1")
        requests.insert(1, {"action": "snapshot"})
        with tempfile.TemporaryDirectory() as directory:
            rejected, empty, current, future = invoke(directory, requests)
            self.assertEqual("Дата появления не может быть раньше сегодняшней.", rejected["error"])
            self.assertFalse(empty["data"]["postponed"])
            self.assertFalse(empty["data"]["tasks"])
            self.assertIn(dates[1], [task["date"] for task in current["data"]["postponed"]])
            original = next(task for task in future["data"]["postponed"] if task["date"] == dates[2])
            self.assertEqual("1", original["deadline_days"])
            edit = dict(fields, id=original["id"], text="Изменённое дело", appearance_time="23:59",
                        info_type="deadline", deadline=dates[2], deadline_days="")
            rejected_edit, unchanged, accepted_edit = invoke(directory, [
                {"action": "save", "args": dict(edit, planned=dates[0])},
                {"action": "snapshot"},
                {"action": "save", "args": dict(edit, planned=dates[1])},
            ])
            self.assertEqual("Дата появления не может быть раньше сегодняшней.", rejected_edit["error"])
            self.assertIn(original, unchanged["data"]["postponed"])
            edited = next(task for task in accepted_edit["data"]["postponed"] if task["id"] == original["id"])
            self.assertEqual(dates[1], edited["date"])
            self.assertEqual("23:59", edited["appearance_time"])
            self.assertEqual(dates[2], edited["deadline"])
            self.assertEqual("", edited["deadline_days"])

    def test_repeating_same_day_deadline_projects_on_occurrence_date(self):
        env = {key: value for key, value in os.environ.items() if not key.startswith("DROPBOX_")}
        first = datetime.now().date() + timedelta(days=1)
        last = first + timedelta(days=1)
        requests = [
            {"action": "save", "args": dict(section="repeat_tasks", group="default", id=None, kept=[], added=[],
                                             text="Отчёт", repeat_type="day", repeat_value="1",
                                             info_type="deadline", deadline_days="0")},
            {"action": "snapshot"},
            {"action": "calendar", "args": {"start": str(first), "end": str(last)}},
        ]
        with tempfile.TemporaryDirectory() as directory:
            run = subprocess.run([sys.executable, str(ROOT / "diary_bridge.py"), directory],
                                 input="\n".join(json.dumps(item) for item in requests) + "\n",
                                 encoding="utf-8", capture_output=True, timeout=30, env=env)
        self.assertEqual(0, run.returncode, run.stderr)
        saved, snapshot, calendar = map(json.loads, run.stdout.splitlines())
        template = saved["data"]["repeat_tasks"][0]
        self.assertEqual("0", template["deadline_days"])
        self.assertEqual(template, snapshot["data"]["repeat_tasks"][0])
        events = calendar["data"]["entries"]
        self.assertEqual([(str(day), kind) for day in (first, last) for kind in ("deadline", "repeat")],
                         [(event["date"], event["kind"]) for event in events])

    def _round_trip(self, backend, directory):
        def call(action, **args):
            backend.stdin.write(json.dumps({"action": action, "args": args}) + "\n")
            backend.stdin.flush()
            response = json.loads(backend.stdout.readline())
            self.assertIn("data", response, (action, response))
            return response["data"]

        self.assertTrue(call("startup_preferences")["load_screen"])
        initial = call("snapshot")
        self.assertEqual("auto", initial["settings"]["new_year"])
        for choice in ("on", "off", "auto"):
            call("setting", name="new_year", value=choice)
            self.assertEqual(choice, call("startup_preferences")["settings"]["new_year"])
        call("setting", name="font_family", value="Monocraft")
        self.assertEqual("Monocraft", call("startup_preferences")["settings"]["font_family"])
        self.assertFalse(initial["cloud_configured"])
        self.assertEqual(10, initial["settings"]["shared_refresh_minutes"])
        for minutes in (1, 0, 30):
            call("setting", name="shared_refresh_minutes", value=minutes)
            self.assertEqual(minutes, call("snapshot")["settings"]["shared_refresh_minutes"])
        self.assertFalse(initial["upload_pending"])
        self.assertFalse(call("upload_status"))
        self.assertEqual("default", initial["groups"][0]["id"])
        self.assertEqual(USAGE_NOTES, initial["usage_notes"])
        self.assertFalse(initial["settings"]["notes_accepted"])
        self.assertFalse(initial["settings"]["tutorial_completed"])
        self.assertEqual(initial["settings"]["tutorial_step"], "")
        self.assertIsNone(call("tutorial_step", step="Files"))
        self.assertEqual(call("snapshot")["settings"]["tutorial_step"], "Files")
        completed = call("setting", name="tutorial_completed", value=True)["settings"]
        self.assertTrue(completed["tutorial_completed"])
        self.assertEqual(completed["tutorial_step"], "")
        self.assertTrue(call("setting", name="notes_accepted", value=True)["settings"]["notes_accepted"])
        for name, value in {
            "theme_style": "nord", "font_family": "PT Sans", "animated_wallpaper": "none",
            "button_bg_mode": "custom", "button_custom_color": "#123456", "load_screen": False,
        }.items():
            call("setting", name=name, value=value)
        startup = call("startup_preferences")
        self.assertFalse(startup["load_screen"])
        self.assertEqual("nord", startup["settings"]["theme_style"])
        self.assertEqual("PT Sans", startup["settings"]["font_family"])
        self.assertEqual("none", startup["settings"]["animated_wallpaper"])
        self.assertEqual("#123456", startup["appearance"]["accent"])
        self.assertEqual(call("snapshot")["appearance"], startup["appearance"])
        fields = dict(id=None, kept=[], added=[], group="default")
        state = call("save", section="tasks", text="Kotlin smoke", reminder=True, task_icon="work",
                     task_icon_color="#DC3545",
                     deadline="05-12-2080", info_type="deadline", subtasks=[{"name": "Проверка"}], **fields)
        task = state["tasks"][0]
        self.assertTrue(task["reminder"])
        self.assertEqual("work", task["task_icon"])
        self.assertEqual("#DC3545", task["task_icon_color"])
        step, = task["subtasks"]
        self.assertTrue(step["id"])
        self.assertFalse(step["completed"])
        checked = dict(step, completed=True)
        changed = call("subtasks", section="tasks", id=task["id"], subtasks=[checked])["tasks"][0]
        self.assertFalse(changed["status"])
        self.assertEqual(changed["deadline"], task["deadline"])
        self.assertEqual(call("snapshot")["tasks"][0]["subtasks"], [checked])
        events = call("calendar", start="2080-12-05", end="2080-12-05")["entries"]
        self.assertEqual("deadline", events[0]["kind"])
        self.assertTrue(call("toggle", id=task["id"], completed=True)["tasks"][0]["status"])
        self.assertFalse(call("undo")["tasks"][0]["status"])
        work = call("group_create", name="Работа", type="tasks", group_icon="work",
                    group_icon_color="#3572DF")["groups"][-1]
        group = call("group_create", name="Notebook", type="notes", group_icon="menu_book",
                     group_icon_color="#20995A")["groups"][-1]
        self.assertEqual("menu_book", group["group_icon"])
        self.assertEqual("#20995A", group["group_icon_color"])
        updated = call("group_edit", group_id=group["id"], name=None, group_icon="lightbulb",
                       group_icon_color="#E67124")["groups"]
        self.assertEqual(work, updated[-2])
        self.assertEqual("Notebook", updated[-1]["name"])
        self.assertEqual("lightbulb", updated[-1]["group_icon"])
        renamed = call("group_rename", id=group["id"], name="Идеи")["groups"][-1]
        self.assertEqual("#E67124", renamed["group_icon_color"])
        reset = call("group_edit", group_id=work["id"], name="Офис", group_icon="",
                     group_icon_color="#3572DF")["groups"][-2]
        self.assertEqual(("Офис", "", ""), (reset["name"], reset["group_icon"], reset["group_icon_color"]))
        attachment = directory / "sample.txt"
        attachment.write_bytes(b"sample text")
        note_fields = fields | {"group": group["id"], "added": [{"name": attachment.name, "path": str(attachment)}]}
        note = call("save", section="notes", text="Note", **note_fields)["notes"][group["id"]][0]
        self.assertEqual(group["id"], note["group"])
        exported = directory / "attachment.txt"
        call("file", operation="attachment", path=str(exported), section="notes", group=group["id"],
             id=note["id"], attachment=note["attachments"][0]["id"])
        self.assertEqual(attachment.read_bytes(), exported.read_bytes())
        repeat_fields = dict(section="repeat_tasks", text="Repeat", repeat_type="week", repeat_value="1, 3", task_icon="home",
                             task_icon_color="#20995A",
                             subtasks=[checked], info_type="execution_period", **fields)
        period = dict(days=0, start="05:30", end="06:00")
        repeat = call("save", repeat_execution=period, **repeat_fields)["repeat_tasks"][0]
        self.assertEqual(repeat["subtasks"], [step])
        self.assertEqual(repeat["repeat_execution"], period)
        self.assertEqual(repeat["execution_start"], "")
        next_day_period = dict(days=1, start="06:00", end="06:30")
        repeat = call("save", repeat_execution=next_day_period,
                      **(repeat_fields | {"id": repeat["id"]}))["repeat_tasks"][0]
        self.assertEqual(repeat["repeat_execution"], next_day_period)
        self.assertEqual("home", repeat["task_icon"])
        self.assertEqual("#20995A", repeat["task_icon_color"])
        until = (datetime.now().date() + timedelta(days=4)).strftime("%d-%m-%Y")
        paused = call("repeat_disabled", id=repeat["id"], disabled=True, until=until)["repeat_tasks"][0]
        self.assertTrue(paused["disabled"])
        self.assertEqual(paused["paused_until"], until)
        self.assertEqual(call("snapshot")["repeat_tasks"][0], paused)
        self.assertEqual(call("repeat_disabled", id=repeat["id"], disabled=False)["repeat_tasks"][0], repeat)
        later = call("save", section="postponed", text="Later", planned="05-12-2080",
                     appearance_time="17:45", subtasks=[checked], task_icon="school",
                     task_icon_color="#123ABC", **fields)["postponed"]
        self.assertEqual("school", later[0]["task_icon"])
        self.assertEqual(later[0]["subtasks"], [checked])
        self.assertEqual(later[0]["appearance_time"], "17:45")
        archive = directory / "backup.zip"
        call("file", operation="export", path=str(archive))
        self.assertFalse(call("delete", section="tasks", group="default", id=task["id"])["tasks"])
        imported = call("file", operation="import", path=str(archive))
        self.assertEqual(dict(renamed, note_count=1), imported["groups"][-1])
        restored = imported["tasks"][0]
        self.assertEqual(task["id"], restored["id"])
        self.assertEqual([checked], restored["subtasks"])
        self.assertEqual("work", restored["task_icon"])
        self.assertEqual("#DC3545", restored["task_icon_color"])
        for icon, color in (("work", "#3572DF"), ("work", ""), ("event", "#DC3545"), ("", "#DC3545")):
            edited = call("save", section="tasks", text="Kotlin smoke", task_icon=icon, task_icon_color=color,
                          deadline=task["deadline"], info_type=task["info_type"],
                          **(fields | {"id": task["id"]}))["tasks"][0]
            self.assertEqual(icon, edited["task_icon"])
            self.assertEqual(color if icon else "", edited["task_icon_color"])

        night = call("save", section="tasks", text="Last hour", info_type="execution_period",
                     execution_start="2080-12-05T23:00", execution_end="2080-12-06T00:00", **fields)["tasks"]
        night_id = next(item["id"] for item in night if item["name"] == "Last hour")
        day = call("calendar", start="2080-12-05", end="2080-12-05")
        self.assertEqual([night_id], [event["task_id"] for event in day["periods"]])
        self.assertEqual(["23"], list(day["hours"]))
        self.assertEqual(task["id"], day["due"][0]["task_id"])
        following_day = call("calendar", start="2080-12-06", end="2080-12-06")
        self.assertFalse(following_day["periods"])

        self.assertEqual(4, call("game_record", streak=4)["achievements"]["best_card_streak"])
        self.assertEqual(4, call("game_record", streak=2)["achievements"]["best_card_streak"])
        image = directory / "photo.png"
        Image.new("RGB", (8, 4), "orange").save(image)
        preview = directory / "preview.png"
        self.assertTrue(call("file", operation="inspect_local", path=str(image), name=image.name)["is_image"])
        call("file", operation="preview_local", path=str(preview), source=str(image), name=image.name)
        with Image.open(preview) as bitmap:
            self.assertEqual((8, 4), bitmap.size)
        prepared = directory / "edited-preview.png"
        call("file", operation="attachment", path=str(prepared), source=str(image), name=image.name,
             edit={"turns": 1, "crop": [0.0, 0.0, 0.5, 1.0]})
        with Image.open(prepared) as bitmap:
            self.assertEqual((2, 8), bitmap.size)
        with zipfile.ZipFile(directory / "icons.zip", "w") as icon_pack:
            for name in ("plusS", "settings", "auth", "update", "nazad", "basket1", "redact", "info"):
                icon_pack.write(image, name + ".png")
        installed = call("file", operation="icon_pack", path=str(directory / "icons.zip"))
        self.assertEqual("custom", installed["settings"]["icon_pack"])
        self.assertGreater(installed["icon_revision"], 0)
        self.assertTrue(base64.b64decode(call("icons")["plusS"]).startswith(b"\x89PNG"))
        cropped = call(
            "save", section="tasks", text="Edited image",
            **(fields | {"added": [{"name": image.name, "path": str(image)}]}),
            edits={str(image): {"turns": 1, "crop": [0.0, 0.0, 0.5, 1.0]}},
        )
        item = next(task for task in cropped["tasks"] if task["name"] == "Edited image")
        cropped_path = directory / "cropped.png"
        call("file", operation="attachment", path=str(cropped_path), section="tasks", group="default",
             id=item["id"], attachment=item["attachments"][0]["id"])
        with Image.open(cropped_path) as bitmap:
            self.assertEqual((2, 8), bitmap.size)

        schedules = empty_data()
        schedules["groups"].append({"id": "work", "name": "Работа", "type": "tasks"})
        schedules["repeat_tasks"].append({
            "id": "daily", "name": "Ежедневное дело", "group": "work", "last_date": "01-01-2000",
            "repeat_type": "day", "repeat_value": 1, "priority": "Важно", "reminder": True,
            "task_icon": repeat["task_icon"],
            "task_icon_color": repeat["task_icon_color"],
            "info_type": "execution_period", "repeat_execution": repeat["repeat_execution"],
        })
        schedules["postponed"].append({
            "id": "later", "name": "Отложенное дело", "group": "work", "date": "01-01-2000",
            "task_icon": later[0]["task_icon"],
            "task_icon_color": later[0]["task_icon_color"],
        })
        archive.write_bytes(create_data_archive(schedules))
        call("file", operation="import", path=str(archive))

        state = call("snapshot")
        generated = {task["schedule_origin"]["template_id"]: task for task in state["tasks"]}
        self.assertEqual({"daily", "later"}, generated.keys())
        daily = generated["daily"]
        self.assertEqual("home", daily["task_icon"])
        self.assertEqual("school", generated["later"]["task_icon"])
        self.assertEqual("#20995A", daily["task_icon_color"])
        self.assertEqual("#123ABC", generated["later"]["task_icon_color"])
        self.assertEqual("work", daily["group"])
        self.assertTrue(daily["is_repeat"])
        self.assertEqual("Важно", daily["priority"])
        self.assertTrue(daily["reminder"])
        self.assertEqual(daily["created_date"], state["repeat_tasks"][0]["last_date"])
        appearance = datetime.strptime(daily["created_date"], "%d-%m-%Y").date()
        execution_date = appearance + timedelta(days=1)
        self.assertEqual(daily["execution_start"], f"{execution_date}T06:00")
        self.assertEqual(daily["execution_end"], f"{execution_date}T06:30")
        events = call("calendar", start=str(execution_date), end=str(execution_date))["periods"]
        self.assertEqual([daily["id"]], [event["task_id"] for event in events])
        self.assertFalse(state["postponed"])
        self.assertEqual(state["tasks"], call("background_refresh")["tasks"])

        # A partial write can leave the task saved while its template still appears due.
        schedules["tasks"] = state["tasks"]
        archive.write_bytes(create_data_archive(schedules))
        call("file", operation="import", path=str(archive))
        retried = call("snapshot")
        self.assertEqual(state["tasks"], retried["tasks"])
        self.assertEqual(state["repeat_tasks"], retried["repeat_tasks"])
        self.assertFalse(retried["postponed"])

        saved = call("save", section="tasks", text="Other group", group="default", id=None, kept=[], added=[])
        other = next(item for item in saved["tasks"] if item["group"] == "default")
        for item in (other, daily):
            call("toggle", id=item["id"], completed=True)
        remaining = call("delete_tasks", group="work", status=True)["tasks"]
        self.assertEqual({other["id"], generated["later"]["id"]}, {item["id"] for item in remaining})
