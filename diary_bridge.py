"""Local, Flet-independent adapter for the Compose clients."""

import json
import base64
import os
from pathlib import Path
import secrets
import sys
from dataclasses import asdict
from datetime import date, datetime
from io import BytesIO
from zipfile import ZipFile


_client = None
_DROPBOX_CONFIG_KEYS = ("DROPBOX_ACCESS_TOKEN", "DROPBOX_APP_KEY", "DROPBOX_REFRESH_TOKEN", "DROPBOX_APP_SECRET")
_CONFIG_KEYS = {"ENCRYPTION_KEYWORD", *_DROPBOX_CONFIG_KEYS}
_TRANSFER_SETTINGS = ("settings/settings.txt", "settings/custom_icon_pack.zip")


def _read_config(path):
    with path.open(encoding="utf-8-sig") as file:
        config = json.load(file)
    if not isinstance(config, dict) or any(
        key not in _CONFIG_KEYS or not isinstance(value, str)
        for key, value in config.items()
    ):
        raise ValueError("Некорректный файл конфигурации Dropbox.")
    return config


def _configure(root, android):
    config = root / "diary-config.json"
    if config.is_file():
        for key, value in _read_config(config).items():
            os.environ.setdefault("ND_ENCRYPTION_KEYWORD" if key == "ENCRYPTION_KEYWORD" else key, value)
    if android:
        os.environ["FLET_APP_STORAGE_DATA"] = str(root)
    else:
        os.chdir(root)
    sys.path.insert(0, str(root))
    has_local_secret = (root / "secret.py").is_file()
    if not has_local_secret:
        # A separate data directory should not inherit the source checkout's secret.py.
        for key in _DROPBOX_CONFIG_KEYS:
            os.environ.setdefault(key, "")
    if "ND_ENCRYPTION_KEYWORD" not in os.environ and not has_local_secret:
        key_file = root / ".diary-key"
        if not key_file.exists():
            data = root if android else root / "saves"
            for path in data.glob("**/*"):
                if path.is_file():
                    with path.open("rb") as file:
                        if file.read(14).startswith(b"ND-AES256-GCM"):
                            raise ValueError("Для этих сохранений нужен прежний ключ шифрования.")
            with key_file.open("x", encoding="ascii") as file:
                file.write(secrets.token_urlsafe(48))
        os.environ["ND_ENCRYPTION_KEYWORD"] = key_file.read_text(encoding="ascii")


def _records(records, group=None):
    from Backend.schedule import stored_deadline_days

    result = []
    for record in records:
        if not isinstance(record, dict) or not record.get("id"):
            continue
        item = {**record, "attachments": [
            {key: value for key, value in attachment.items() if key != "content"}
            for attachment in record.get("attachments") or []
        ]}
        item["group"] = group or record.get("group") or "default"
        for key in ("task_icon", "task_icon_color"):
            if not isinstance(item.get(key), str):
                item.pop(key, None)
        origin = record.get("schedule_origin")
        if isinstance(origin, dict) and origin.get("kind") == "repeat" and isinstance(origin.get("template_id"), str):
            item["repeat_template_id"] = origin["template_id"]
        item["deadline_days"] = str(stored_deadline_days(record))
        if isinstance(item.get("name"), str):
            item["name"] = item["name"].replace("{N}", "\n")
        result.append(item)
    return result


def _require(result, message="Данные не сохранены. Проверьте поля и попробуйте ещё раз."):
    if not result:
        raise ValueError(message)


class Diary:
    def __init__(self, root, android):
        _configure(root, android)
        from Backend.core import Backend
        from Backend.extended import Backend2
        from Backend.cloud import Cloud
        from Backend.dropbox_disk import load_dropbox_credentials

        try:
            load_dropbox_credentials()
            self.cloud_configured = True
        except ValueError:
            self.cloud_configured = False

        class ClientCloud(Cloud):
            def check_connect(inner):
                return self.cloud_configured and super().check_connect()

        self.cloud = ClientCloud()
        self.back = Backend(cloud=self.cloud)
        self.extended = Backend2(back=self.back, cloud=self.cloud)
        self.extended.phone = android
        self.icon_revision = int(self.extended.has_custom_icon_pack())
        self.locked = self.extended.read_settings()["password_enabled"]
        self.started = False
        self.upload_blocked = False
        if self.cloud_configured:
            self.cloud.set_upload_unavailable_callback(self._mark_upload_blocked)
        self.back.on_data_change = self.cloud.alg_for_redact

    def _mark_upload_blocked(self):
        self.upload_blocked = True

    def check_dropbox(self):
        from Backend.dropbox_disk import DropboxDisk, DropboxDiskError

        _require(self.cloud_configured, "Настройте подключение к Dropbox.")
        try:
            # Keep the interactive probe independent of the longer transfer timeouts.
            with DropboxDisk(timeout=5, retries=0) as disk:
                self.cloud.connect = disk.check_connection()
        except DropboxDiskError as error:
            self.cloud.connect = False
            return {"connected": False, "message": str(error)}
        return {"connected": self.cloud.connect}

    def refresh(self, cloud=False, *, sync_shared=True):
        from Backend.dropbox_disk import DropboxDiskError

        if cloud and self.cloud_configured:
            self.cloud.connect = self.cloud.check_connect()
        if (cloud or not self.started) and self.cloud_configured and self.cloud.connect:
            try:
                self.cloud.alg_for_start_app(sync_shared=sync_shared)
            except DropboxDiskError as error:
                if cloud and not error.retryable:
                    raise
                self.cloud.connect = False
        with self.cloud.file_lock():
            self.back.migrate_groups_storage()
            self.extended.check_repeat_tasks()
            self.extended.check_postponed_tasks()
        self.started = True

    def background_refresh(self):
        from Backend.dropbox_disk import DropboxDiskError

        self.extended.write_last_update_tasks()
        try:
            self.refresh(cloud=self.cloud_configured, sync_shared=False)
        except (DropboxDiskError, ValueError):
            self.refresh()

    @staticmethod
    def appearance(settings):
        from Backend.palette import DIARY_THEME_COLORS, MATERIAL_BUTTON_RGB

        style = settings["theme_style"]
        mode = settings["button_bg_mode"]
        return {
            "dark": DIARY_THEME_COLORS[f"{style}_dark"],
            "light": DIARY_THEME_COLORS[f"{style}_light"],
            "accent": settings["button_custom_color"] if mode == "custom" else MATERIAL_BUTTON_RGB.get(mode),
            "accent_colors": MATERIAL_BUTTON_RGB,
        }

    def startup_preferences(self):
        settings = self.extended.read_settings()
        names = (
            "load_screen", "theme_style", "theme_effect", "new_year", "font_family", "font_size",
            "animated_wallpaper", "wallpaper_intensity", "dialog_animations", "border",
        )
        return {"load_screen": settings["load_screen"],
                "settings": {name: settings[name] for name in names},
                "appearance": self.appearance(settings)}

    def snapshot(self):
        if self.locked:
            return {"locked": True, **self.startup_preferences()}
        from Backend.usage_notes import USAGE_NOTES
        from Backend.version import APP_VERSION
        from Backend.core import local_today
        from Backend.schedule import repeat_status

        data = self.back._load()
        today = local_today()
        repeats = _records(data["repeat_tasks"])
        for item in repeats:
            item.update(repeat_status(item, today))
            item.pop("pauses", None)
        settings = self.extended.read_settings()
        groups = self.back.get_groups()
        if not any(group["id"] == "default" for group in groups):
            groups.insert(0, {"id": "default", "name": "Без группы", "type": "tasks"})
        for group in groups:
            group["default_filter"] = self.back.get_group_default_filter(group["id"])
        account = self.cloud.read_user_data_text().split("~~")
        upload_pending, upload_succeeded = self.cloud.upload_status()
        state = {
            "version": APP_VERSION,
            "usage_notes": USAGE_NOTES,
            "icon_revision": self.icon_revision,
            "groups": groups,
            "tasks": _records(data["tasks"]),
            "notes": {group["id"]: _records(group.get("notes", []), group["id"])
                      for group in data["groups"] if group.get("type") == "notes"},
            "repeat_tasks": repeats,
            "postponed": _records(data["postponed"]),
            "settings": settings,
            "appearance": self.appearance(settings),
            "achievements": self.back.get_achievements(),
            "account": account[1] if len(account) > 1 else "",
            "account_encryption": self.cloud.account_encryption_enabled(account[0]) if len(account) > 1 else None,
            "cloud_configured": self.cloud_configured,
            "cloud_connected": self.cloud_configured and self.cloud.connect,
            "upload_pending": upload_pending,
            "upload_succeeded": upload_succeeded,
            "upload_blocked": self.upload_blocked,
            "can_undo": self.back.can_undo(),
        }
        self.upload_blocked = False
        return state

    def calendar(self, start, end, group=None):
        from Backend.core import local_today
        from Backend.schedule import build_daily_deadlines, build_daily_schedule, build_overdue_schedule

        first, last = date.fromisoformat(start), date.fromisoformat(end)
        schedule = self.extended.read_schedule(first, last, group)
        entries = [entry for day in sorted(schedule) for entry in schedule[day]]
        tasks = self.back.read_tasks()
        groups = {group} if group else {item.get("group") or "default" for item in tasks}
        periods, due, overdue = [], [], []
        hours = {}
        if first == last:
            is_today = first == local_today()
            periods = build_daily_schedule(tasks, first, groups)
            overdue = build_overdue_schedule(tasks, first, groups) if is_today else []
            deadlines = build_daily_deadlines(tasks, first, groups, include_tomorrow=is_today)
            task_ids = {item.get("id") for item in tasks}
            used = {entry.task_id for entry in (*periods, *overdue)}
            other_events = (entry for entry in entries if entry.kind not in {"execution_period", "deadline"})
            for entry in (*deadlines, *other_events):
                if entry.task_id not in task_ids or entry.task_id in used:
                    continue
                due.append(entry)
                used.add(entry.task_id)
            seen = {(entry.task_id, entry.kind) for entry in entries}
            entries.extend(entry for entry in deadlines if (entry.task_id, entry.kind) not in seen)
            for entry in periods:
                for hour in entry.hours_on(first):
                    hours.setdefault(hour, []).append(asdict(entry))
        return {"entries": [asdict(item) for item in entries],
                "periods": [asdict(item) for item in periods], "due": [asdict(item) for item in due],
                "overdue": [asdict(item) for item in overdue], "hours": hours}

    def _entries(self, section, group):
        if section == "notes":
            return self.back.read_notes(group)
        if section in {"tasks", "repeat_tasks", "postponed"}:
            return self.back._load()[section]
        raise ValueError("Неизвестный список.")

    def _attachments(self, section, group, id, kept, added, edits):
        from Backend.attachments import (
            ATTACHMENT_LIMIT_MB, MAX_FILE_BYTES, MAX_TASK_BYTES, edit_image_attachment, make_attachment,
        )

        current = next((item for item in self._entries(section, group) if item.get("id") == id), {})

        def transformed(attachment, key):
            change = edits.get(key)
            if change and attachment.get("is_image"):
                return edit_image_attachment(attachment, change["turns"], change.get("crop"))
            return attachment

        attachments = [transformed(item, item["id"]) for item in current.get("attachments", []) if item["id"] in kept]
        for item in added:
            with Path(item["path"]).open("rb") as file:
                attachment = make_attachment(item["name"], file.read(MAX_FILE_BYTES + 1))
            attachments.append(transformed(attachment, item["path"]))
        if (added or edits) and sum(item["size"] for item in attachments) > MAX_TASK_BYTES:
            raise ValueError(f"Общий размер вложений записи не должен превышать {ATTACHMENT_LIMIT_MB} МБ.")
        return attachments

    def save(self, section, group, id, text, kept, added, edits=None, **fields):
        from Backend.core import local_today
        from Backend.execution_period import execution_period_bounds, repeat_execution_bounds
        from Backend.validation import text_length_error

        if not text.strip() or text_length_error(text):
            raise ValueError(text_length_error(text) or "Введите текст записи.")
        source = fields.get("copy_attachments_from") if section == "repeat_tasks" and not id else None
        attachments = self._attachments("tasks" if source else section, group, source or id, kept, added, edits or {})
        if source and len(attachments) != len(kept) + len(added):
            raise ValueError("Исходное вложение удалено. Откройте дело заново.")
        if section == "notes":
            _require(self.back.save_note(group, text, id, attachments=attachments,
                                         collapse=fields.get("collapse")))
            return
        deadline = fields.get("deadline", "").strip()
        if deadline:
            deadline = datetime.strptime(deadline, "%d-%m-%Y").strftime("%d-%m-%Y")
        metadata = {key: fields[key] for key in ("priority", "reminder", "collapse", "task_icon",
                    "task_icon_color", "execution_start", "execution_end", "info_type", "subtasks") if key in fields}
        if metadata.get("task_icon") == "":
            metadata["task_icon_color"] = ""
        if (metadata.get("execution_start") or metadata.get("execution_end")) and not execution_period_bounds(metadata):
            raise ValueError("Укажите начало и конец периода в формате ГГГГ-ММ-ДДTЧЧ:ММ. Конец должен быть позже начала.")
        metadata.update(deadline=deadline, attachments=attachments)
        if section == "repeat_tasks" or (section == "postponed" and "deadline_days" in fields):
            days = fields.get("deadline_days", "").strip()
            if days and (not days.isdecimal() or not 0 <= int(days) <= 3650):
                raise ValueError("Введите число дней до дедлайна от 0 до 3650.")
            metadata["deadline_days"] = days
        if section == "repeat_tasks":
            if "repeat_execution" in fields:
                period = fields["repeat_execution"]
                if period is not None:
                    if (metadata.get("info_type") != "execution_period"
                            or not repeat_execution_bounds(period, local_today())):
                        raise ValueError("Укажите число дней от появления дела и время начала и конца выполнения.")
                    metadata.update(execution_start="", execution_end="")
                metadata["repeat_execution"] = period
            repeat_type = fields["repeat_type"]
            repeat_value = fields["repeat_value"]
            if repeat_type == "week":
                repeat_value = [int(day.strip()) for day in repeat_value.split(",") if day.strip()]
                if not repeat_value or any(day not in range(1, 8) for day in repeat_value):
                    raise ValueError("Укажите дни недели числами от 1 до 7 через запятую.")
            if id:
                _require(self.extended.update_repeat_task(id, text, repeat_type, repeat_value, group, metadata))
            else:
                _require(self.extended.create_repeat_task(text, repeat_type, repeat_value, group, metadata))
        elif section == "postponed":
            if "appearance_time" in fields:
                metadata["appearance_time"] = fields["appearance_time"]
            planned_date = datetime.strptime(fields["planned"], "%d-%m-%Y").date()
            if planned_date < local_today():
                raise ValueError("Дата появления не может быть раньше сегодняшней.")
            planned = planned_date.strftime("%d-%m-%Y")
            if id:
                _require(self.extended.update_postponed_task(id, text, planned, group, metadata))
            else:
                _require(self.extended.create_postponed_task(text, planned, group, metadata))
        elif section == "tasks":
            if id:
                _require(self.back.get_task(id), "Дело уже удалено.")
                self.back.redact_taskB(id, text, {**metadata, "group": group})
            else:
                _require(self.back.saveB(text, group, **metadata))

    def delete(self, section, group, id):
        if section == "tasks":
            self.back.kill_taskB(id)
        elif section == "notes":
            self.back.delete_note(group, id)
        elif section in {"postponed", "repeat_tasks"}:
            data = self.back._load()
            data[section] = [item for item in data[section] if item.get("id") != id]
            self.back._save(data)

    def delete_tasks(self, group, status):
        data = self.back._load()
        data["tasks"] = [
            item for item in data["tasks"] if
            (group is not None and (item.get("group") or "default") != group)
            or (status is not None and bool(item.get("status")) != status)
        ]
        self.back._save(data)

    def reorder(self, section, group, ids):
        if section == "notes":
            self.back.reorder_notes(group, ids)
        elif section == "tasks":
            self.back.reorder_tasks(ids, group)
        elif section == "repeat_tasks":
            from Backend.core import local_today
            self.back.reorder_repeat_tasks(ids, local_today())
        elif section == "postponed":
            self.back.reorder_postponed_tasks(ids)
        elif section == "groups":
            self.back.reorder_groups(ids)

    def authentication(self, login, password, register=False):
        _require(login and password and not any(
            character in login + password for character in "/\\~\r\n"
        ), "Введите логин и пароль без символов /, \\ и ~.")
        _require(self.cloud_configured, "Настройте подключение к Dropbox.")
        self.cloud.connect = self.cloud.check_connect()
        action = self.cloud.alg_for_regist if register else self.cloud.alg_for_login
        result = action(login, password)
        _require(result["Connect"], "Dropbox недоступен.")
        _require(result["Completed"], "Аккаунт уже существует." if register else "Аккаунт не найден.")

    def set_password(self, password, current=""):
        if password:
            self.extended.set_app_password(password, current)
        else:
            self.extended.disable_app_password(current)

    def saved_accounts(self):
        current = self.cloud.read_user_data_text().split("~~")
        return [
            {"id": index, "login": login}
            for index, (login, password) in enumerate(self.extended.read_accounts())
            if [login, password] != current[1:3]
        ]

    def use_saved_account(self, index, login, forget=False):
        accounts = self.extended.read_accounts()
        _require(isinstance(index, int) and 0 <= index < len(accounts) and accounts[index][0] == login,
                 "Обновите список аккаунтов.")
        name, password = accounts[index]
        if forget:
            self.extended.exit_from_auth_accounts(name, password)
        else:
            self.authentication(name, password)

    def backup(self):
        result = self.cloud.create_manual_backup()
        _require(result.get("success") if isinstance(result, dict) else result,
                 "Облачная копия не создана. Проверьте вход в аккаунт и доступ к Dropbox.")

    def file(self, operation, path, **fields):
        from Backend.attachments import (
            MAX_FILE_BYTES, attachment_bytes, edit_image_attachment, image_preview, make_attachment,
        )
        from Backend.data_archive import MAX_ARCHIVE_BYTES

        target = Path(path)
        if operation == "import":
            with target.open("rb") as file:
                self.back.import_data_archive(file.read(MAX_ARCHIVE_BYTES + 1))
        elif operation == "export":
            target.write_bytes(self.back.export_data_archive())
        elif operation == "icon_pack":
            with target.open("rb") as file:
                self.extended.install_custom_icon_pack(file.read(self.extended.CUSTOM_ICON_ARCHIVE_LIMIT + 1))
            self.extended.redact_setting("icon_pack", "custom")
            self.icon_revision += 1
        elif operation == "inspect_local":
            with target.open("rb") as file:
                attachment = make_attachment(fields["name"], file.read(MAX_FILE_BYTES + 1))
            return {"is_image": attachment["is_image"]}
        elif operation in {"attachment", "preview", "preview_local", "clipboard_image"}:
            if "source" in fields:
                with Path(fields["source"]).open("rb") as file:
                    attachment = make_attachment(fields["name"], file.read(MAX_FILE_BYTES + 1))
            else:
                entries = self._entries(fields["section"], fields["group"])
                item = next((entry for entry in entries if entry.get("id") == fields["id"]), {})
                attachment = next((item for item in item.get("attachments", [])
                                   if item.get("id") == fields["attachment"]), None)
                _require(attachment, "Вложение уже удалено.")
            if change := fields.get("edit"):
                attachment = edit_image_attachment(attachment, change["turns"], change.get("crop"))
            if operation in {"preview", "preview_local"}:
                _require(attachment["is_image"], "Файл не является изображением.")
                payload = image_preview(attachment)
            elif operation == "clipboard_image":
                from Backend.clipboard import clipboard_image_png

                payload = clipboard_image_png(attachment)
            else:
                payload = attachment_bytes(attachment)
            target.write_bytes(payload)
            return {"name": attachment["name"]}
        else:
            raise ValueError("Неизвестная операция с файлом.")

    def dispatch(self, command, fields):
        if command == "startup_preferences":
            return self.startup_preferences()
        if command == "upload_status":
            pending, succeeded = self.cloud.upload_status()
            if not fields.get("include_result"):
                return pending
            return {"upload_pending": pending, "upload_succeeded": succeeded,
                    "cloud_connected": self.cloud_configured and self.cloud.connect}
        if command == "unlock":
            _require(self.extended.verify_app_password(fields["password"]), "Неверный пароль.")
            self.locked = False
            self.refresh()
        if self.locked:
            return self.snapshot()
        if command == "check_dropbox":
            return self.check_dropbox()
        if command == "tutorial_step":
            # Переход между подсказками не требует загрузки всех записей дневника.
            self.extended.redact_setting("tutorial_step", fields["step"])
            return None
        if not self.started and command != "sync":
            self.refresh()
        back, cloud = self.back, self.cloud
        actions = {
            "snapshot": lambda: self.refresh(),
            "background_refresh": self.background_refresh,
            "refresh_shared": lambda: self.cloud_configured and cloud.sync_shared_groups(),
            "sync": lambda: self.refresh(cloud=True),
            "save": lambda: self.save(**fields),
            "delete": lambda: self.delete(**fields),
            "delete_tasks": lambda: self.delete_tasks(**fields),
            "reorder": lambda: self.reorder(**fields),
            "subtasks": lambda: _require(back.update_subtasks(**fields), "Дело уже удалено."),
            "toggle": lambda: back.redact_statusB(fields["id"], fields["completed"]),
            "repeat_today": lambda: _require(self.extended.repeat_today(fields["id"]),
                                             "Повторяющееся дело уже удалено."),
            "repeat_disabled": lambda: _require(self.extended.set_repeat_task_disabled(
                fields["id"], fields["disabled"], until=fields.get("until"),
            ), "Повторяющееся дело уже удалено."),
            "undo": back.undo_last_action,
            "group_create": lambda: _require(back.create_group(
                fields["name"], group_type=fields["type"], group_icon=fields.get("group_icon", ""),
                group_icon_color=fields.get("group_icon_color", ""))),
            "group_edit": lambda: _require(back.edit_group(**fields)),
            "group_rename": lambda: _require(back.rename_group(fields["id"], fields["name"])),
            "group_delete": lambda: _require(back.delete_group(fields["id"])),
            "group_preferences": lambda: back.update_group_settings(**fields),
            "group_filter": lambda: (back.set_group_default_filter(fields["id"], fields["sort"], fields["status"])
                                     if fields.get("sort") else back.reset_group_default_filter(fields["id"])),
            "group_share": lambda: back.make_group_shared(fields["id"], fields["password"]),
            "group_join": lambda: back.connect_shared_group(fields["name"], fields["password"]),
            "setting": lambda: self.extended.redact_setting(fields["name"], fields["value"]),
            "settings": lambda: self.set_preferences(fields["names"], fields["values"]),
            "password": lambda: self.set_password(**fields),
            "authenticate": lambda: self.authentication(**fields),
            "saved_account": lambda: self.use_saved_account(**fields),
            "logout": lambda: (cloud.leave_from_account(), back.clear_undo()),
            "backup": self.backup,
            "account_encryption": lambda: cloud.set_account_encryption(
                cloud.read_user_data_text().split("~~")[0], fields["enabled"],
            ),
            "achievement_reset": back.reset_achievements,
            "game_record": lambda: self.game_record(fields["streak"]),
            "file": lambda: self.file(**fields),
            "unlock": lambda: None,
        }
        if command == "calendar":
            return self.calendar(**fields)
        if command == "leaderboard":
            from Backend.leaderboard import CONSENT
            if not self.cloud_configured:
                return {"name": "", "participants": [], "consent": CONSENT, "unconfigured": True}
            return cloud.leaderboard(fields.get("operation", "open"), fields.get("name"))
        if command == "accounts":
            return self.saved_accounts()
        if command == "open_attachment":
            from Backend.file_open import open_windows_file

            path = Path(fields["path"])
            _require(sys.platform == "win32" and path.is_file(), "Не удалось открыть выбранное вложение.")
            open_windows_file(path)
            return None
        if command == "icons":
            return {
                name: base64.b64encode(data).decode("ascii")
                for name, data in self.extended.custom_icons.items()
            }
        if command == "file" and fields.get("operation") in {
            "attachment", "preview", "preview_local", "inspect_local", "clipboard_image",
        }:
            return self.file(**fields)
        actions[command]()
        return self.snapshot()

    def game_record(self, streak):
        if self.back.record_loading_game_catch(streak) and (
                self.back.is_authenticated() or self.cloud.guest_in_leaderboard()):
            self.cloud.alg_for_redact()

    def set_preferences(self, names, values):
        for name, value in zip(names, values, strict=True):
            self.extended.redact_setting(name, value)


def request(root, android, message):
    global _client
    try:
        command = json.loads(message)
        if command["action"] == "app_update":
            from Backend.app_updates import check_for_update
            from Backend.version import APP_VERSION

            update = check_for_update(APP_VERSION, "android" if android else "windows", compose=True)
            return json.dumps({"data": asdict(update) if update is not None else None})
        if _client is None:
            _client = Diary(Path(root), android)
        result = _client.dispatch(command["action"], command.get("args", {}))
        return json.dumps({"data": result}, ensure_ascii=False, default=str)
    except Exception as error:
        from Backend.dropbox_disk import DropboxDiskError

        if isinstance(error, (ValueError, DropboxDiskError)):
            message = str(error)
        else:
            message = "Не удалось выполнить операцию. Проверьте настройки и доступ к файлам."
            print(type(error).__name__, file=sys.stderr)
        return json.dumps({"error": message}, ensure_ascii=False)


def _export_local_profile(root, output):
    from Backend.crypto import decrypt_bytes
    from Backend.data_archive import create_data_archive
    from Backend.storage import SECTION_FILENAMES, empty_data

    account = root / "saves/user_data/user_data.txt"
    if account.is_file() and decrypt_bytes(account.read_bytes()).strip():
        raise ValueError("В профиле уже выполнен вход. Используйте его настройки Dropbox.")
    data = empty_data()
    for key, name in SECTION_FILENAMES.items():
        path = root / "saves" / name
        if path.is_file():
            data[key] = json.loads(decrypt_bytes(path.read_bytes()))
    bundle = BytesIO(create_data_archive(data))
    with ZipFile(bundle, "a") as archive:
        for name in _TRANSFER_SETTINGS:
            path = root / name
            if path.is_file():
                archive.writestr(name, decrypt_bytes(path.read_bytes()))
    output.write(bundle.getbuffer())


def _import_local_profile(root, source):
    from Backend.crypto import write_bytes
    from Backend.data_archive import MAX_ARCHIVE_BYTES, read_data_archive
    from Backend.storage import save_all_sections

    bundle = source.read(MAX_ARCHIVE_BYTES + 1)
    data = read_data_archive(bundle)
    save_all_sections(root / "saves", data)
    with ZipFile(BytesIO(bundle)) as archive:
        for name in _TRANSFER_SETTINGS:
            if name in archive.namelist():
                write_bytes(root / name, archive.read(name))


def main():
    if len(sys.argv) == 3 and sys.argv[1] in ("--export-local-profile", "--import-local-profile"):
        root = Path(sys.argv[2]).resolve()
        output = sys.stdout.buffer
        sys.stdout = sys.stderr
        _configure(root, android=False)
        if sys.argv[1] == "--export-local-profile":
            _export_local_profile(root, output)
        else:
            _import_local_profile(root, sys.stdin.buffer)
        return
    sys.stdin.reconfigure(encoding="utf-8")
    sys.stdout.reconfigure(encoding="utf-8")
    output = sys.stdout
    sys.stdout = sys.stderr
    for line in sys.stdin:
        print(request(sys.argv[1], False, line), file=output, flush=True)


if __name__ == "__main__":
    main()
