from collections import deque
from pathlib import Path
from copy import deepcopy
from datetime import date, datetime, timedelta
import base64
import io
import json
import os
import threading
import uuid
import zipfile
from PIL import Image, UnidentifiedImageError
from .core import Backend, local_now, local_today
from .validation import normalize_subtasks, should_collapse_task, text_length_error
from .execution_period import repeat_execution_bounds
from .security import hash_password, verify_password
from .schedule import build_schedule, deadline_offset, normalize_weekdays, repeat_pauses, repeat_status, stored_deadline_days
from .cloud import Cloud
from .storage import STORAGE_LOCK, save_data, empty_data, ensure_split_storage, load_all_sections, save_all_sections
from .json_migration import migrate_legacy_storage
from .crypto import (
    encrypt_file_if_plaintext,
    read_bytes as read_encrypted_bytes,
    read_text as read_encrypted_text,
    write_bytes as write_encrypted_bytes,
    write_text as write_encrypted_text,
)
from .preferences import (
    normalize_button_background_mode,
    normalize_custom_color,
    normalize_theme_effect,
    normalize_theme_style,
    normalize_font_family,
    normalize_font_size,
    normalize_new_year,
    normalize_action_panel_position,
    normalize_group_panel_position,
    normalize_wallpaper,
    normalize_wallpaper_intensity,
)

class Backend2:
    CUSTOM_ICON_NAMES = (
        "plusS.png",
        "settings.png",
        "auth.png",
        "update.png",
        "nazad.png",
        "basket1.png",
        "redact.png",
        "info.png",
    )
    OPTIONAL_CUSTOM_ICON_NAMES = ("logout.png",)
    CUSTOM_ICON_ARCHIVE_LIMIT = 20 * 1024 * 1024
    CUSTOM_ICON_FILE_LIMIT = 5 * 1024 * 1024
    CUSTOM_ICON_MAX_SIDE = 192

    def __init__(self, page=None, web_store=None, back=None, cloud=None):
        self.page = page
        self.cloud = cloud or Cloud(web_store=web_store)
        self.web = web_store is not None
        self.back = back if back is not None else Backend(
            page=page, web_store=web_store, cloud=self.cloud
        )
        self.phone = self.back.get_device()
        if self.web:
            # Сайт: свои дела и настройки у каждого посетителя, в браузере
            # (Backend/webstorage.py) — миграции старых форматов (файлы на диске
            # сервера) тут не нужны, это всегда "чистый" визит.
            self.store = web_store
            self.date = local_today(self.web, self.page).strftime('%d-%m-%Y')
            self.set_default_settings()
            self.load_custom_icon_pack()
            return
        if os.getenv("FLET_APP_STORAGE_DATA"):  # Запуск на Android
            self.Save_in_time1 = Path(os.getenv("FLET_APP_STORAGE_DATA"))
            self.Save_in_time1.mkdir(parents=True, exist_ok=True)
            self.setting_dir = Path(os.getenv("FLET_APP_STORAGE_DATA"))
            self.setting_dir.mkdir(parents=True, exist_ok=True)
            self.phone = True
        else:  # Запуск на ПК
            self.Save_in_time1 = Path("saves")
            self.setting_dir = Path("settings")
            self.setting_dir.mkdir(parents=True, exist_ok=True)
            self.phone = False

        self.user_data = self.Save_in_time1 / "user_data"
        self.user_data.mkdir(parents=True, exist_ok=True)
        # itog.json нужен только как временный формат для однократного
        # переноса очень старых сохранений (itog.txt) — см. Backend/json_migration.py.
        self.Save_in_time = self.Save_in_time1 / "itog.json"
        migrate_legacy_storage(self.Save_in_time1, self.Save_in_time)

        self.settings = self.setting_dir / "settings.txt"
        self.accounts = self.user_data / "accounts.txt"
        self.accounts.touch(exist_ok=True)
        self.postponed_tasks = self.user_data / "postponed_tasks.txt"
        self.postponed_tasks.touch(exist_ok=True)

        self.last_update = self.user_data / "last_update.txt"
        self.last_notification = self.user_data / "last_notification.txt"
        self.last_update_tasks = self.user_data / "last_update_tasks.txt"

        for private_file in (
            self.accounts,
            self.postponed_tasks,
            self.last_update,
            self.last_notification,
            self.last_update_tasks,
        ):
            if private_file.exists():
                encrypt_file_if_plaintext(private_file)

        self.date = local_today(self.web, self.page).strftime('%d-%m-%Y')
        self.set_default_settings()
        # _migrate_group_date_settings ещё работает с единым self.Save_in_time
        # (нужно перенести старые настройки внутрь itog.json до того, как он
        # будет разложен на отдельные файлы).
        self._migrate_group_date_settings()
        # Раздельное хранение: вместо одного itog.json — 4 файла прямо в
        # папке сохранений (tasks.json, postponed.json, groups.json,
        # repeat_tasks.json). При первом запуске переносит данные из старого
        # itog.json (или из прежней подпапки saves/data) один раз, дальше
        # эта проверка — дешёвый no-op.
        self.data_dir = self.Save_in_time1
        ensure_split_storage(self.data_dir, self.Save_in_time)
        self._migrate_postponed_tasks_to_itog()
        self._migrate_special_tasks_ids()
        self.load_custom_icon_pack()

    @property
    def custom_icon_archive(self):
        """Путь к пользовательскому паку в нативной версии приложения."""
        if self.web:
            return None
        return self.setting_dir / "custom_icon_pack.zip"

    def _read_custom_icon_archive(self):
        if self.web:
            encoded = self.store.read_meta_text("custom_icon_pack")
            if not encoded:
                return None
            try:
                return base64.b64decode(encoded, validate=True)
            except (ValueError, TypeError):
                return None
        archive = self.custom_icon_archive
        if archive is None or not archive.is_file():
            return None
        try:
            return read_encrypted_bytes(archive)
        except OSError:
            return None

    def _validate_custom_icon_archive(self, archive_data):
        """Проверяет ZIP и возвращает PNG по имени, ничего не распаковывая."""
        if not isinstance(archive_data, bytes) or not archive_data:
            raise ValueError("Не удалось прочитать выбранный архив.")
        if len(archive_data) > self.CUSTOM_ICON_ARCHIVE_LIMIT:
            raise ValueError("Архив слишком большой (максимум 20 МБ).")

        required = set(self.CUSTOM_ICON_NAMES)
        supported = required | set(self.OPTIONAL_CUSTOM_ICON_NAMES)
        icons = {}
        try:
            with zipfile.ZipFile(io.BytesIO(archive_data)) as archive:
                members = [item for item in archive.infolist() if not item.is_dir()]
                if len(members) > 64:
                    raise ValueError("В архиве слишком много файлов.")
                total_size = sum(item.file_size for item in members)
                if total_size > self.CUSTOM_ICON_ARCHIVE_LIMIT:
                    raise ValueError("Суммарный размер файлов в архиве превышает 20 МБ.")
                for item in members:
                    # Разрешаем общую папку внутри ZIP, но учитываем только
                    # точные имена ожидаемых PNG и не извлекаем пути на диск.
                    name = Path(item.filename.replace("\\", "/")).name
                    # В тексте формата исторически указано `basket1` без
                    # расширения, поэтому принимаем оба написания.
                    if name == "basket1":
                        name = "basket1.png"
                    if name not in supported:
                        continue
                    if name in icons:
                        raise ValueError(f"Иконка {name} встречается в архиве дважды.")
                    if item.file_size > self.CUSTOM_ICON_FILE_LIMIT:
                        raise ValueError(f"Иконка {name} слишком большая (максимум 5 МБ).")
                    data = archive.read(item)
                    if not data.startswith(b"\x89PNG\r\n\x1a\n"):
                        raise ValueError(f"Файл {name} не является PNG-изображением.")
                    icons[name] = self._optimize_custom_icon(data, name)
        except (zipfile.BadZipFile, RuntimeError, NotImplementedError, EOFError) as error:
            raise ValueError("Выбранный файл не является корректным ZIP-архивом.") from error

        missing = [name for name in self.CUSTOM_ICON_NAMES if name not in icons]
        if missing:
            raise ValueError("В архиве не хватает файлов: " + ", ".join(missing))
        return {Path(name).stem: data for name, data in icons.items()}

    def _optimize_custom_icon(self, data, name):
        """Уменьшает PNG до размера UI, чтобы не пересылать мегабайты на кнопку."""
        try:
            with Image.open(io.BytesIO(data)) as source:
                source.verify()
            with Image.open(io.BytesIO(data)) as source:
                if source.format != "PNG" or source.width < 1 or source.height < 1:
                    raise ValueError
                if source.width > 4096 or source.height > 4096:
                    raise ValueError(
                        f"Иконка {name} имеет слишком большое разрешение "
                        "(максимум 4096×4096)."
                    )
                icon = source.convert("RGBA")
                icon.thumbnail(
                    (self.CUSTOM_ICON_MAX_SIDE, self.CUSTOM_ICON_MAX_SIDE),
                    Image.Resampling.LANCZOS,
                )
                optimized = io.BytesIO()
                icon.save(optimized, format="PNG", optimize=True)
                return optimized.getvalue()
        except ValueError:
            raise
        except (OSError, SyntaxError, UnidentifiedImageError) as error:
            raise ValueError(f"Файл {name} повреждён или не является PNG.") from error

    def load_custom_icon_pack(self):
        """Загружает сохранённый пак в память текущей страницы."""
        archive_data = self._read_custom_icon_archive()
        try:
            icons = self._validate_custom_icon_archive(archive_data)
        except ValueError:
            icons = {}
        self._cache_custom_icons_for_page(icons)
        return icons

    def _cache_custom_icons_for_page(self, icons):
        """Готовит байты для native и data URI для браузерного клиента."""
        self.custom_icons = icons
        if self.page is None:
            return
        self.page._nd_custom_icons = icons
        self.page._nd_custom_icon_sources = {
            name: "data:image/png;base64," + base64.b64encode(data).decode("ascii")
            for name, data in icons.items()
        }

    def has_custom_icon_pack(self):
        if self.page is None:
            return bool(getattr(self, "custom_icons", {}))
        return bool(getattr(self.page, "_nd_custom_icons", {}))

    def install_custom_icon_pack(self, archive_data):
        """Проверяет, сохраняет и активирует пользовательский пак иконок."""
        icons = self._validate_custom_icon_archive(archive_data)
        if self.web:
            self.store.write_meta_text(
                "custom_icon_pack", base64.b64encode(archive_data).decode("ascii")
            )
        else:
            archive = self.custom_icon_archive
            temporary = archive.with_suffix(".tmp")
            write_encrypted_bytes(temporary, archive_data)
            temporary.replace(archive)
        self._cache_custom_icons_for_page(icons)

    def _load(self, *, copy_data=True):
        """Использует тот же проверяемый файловый кэш, что и основной Backend."""
        if self.web:
            return self.store.load_all_sections()
        return load_all_sections(self.data_dir, copy_data=copy_data)

    def _save(self, data, *, undoable=True):
        """Сохраняет секции, перезаписывая только реально изменившиеся файлы."""
        self.back._save(data, undoable=undoable)

    def _migrate_postponed_tasks_to_itog(self):
        """Переносит старые отложенные дела из отдельного файла
        (saves/user_data/postponed_tasks.txt, формат 'дело|дата|группа|id')
        в общее хранилище отложенных дел."""
        old_rows = [row for row in read_encrypted_text(self.postponed_tasks, encoding='utf-8').splitlines() if row.strip()]
        if not old_rows:
            return

        data = self._load()
        existing_keys = {(p.get('name'), p.get('date'), p.get('group')) for p in data["postponed"] if isinstance(p, dict)}
        changed = False
        for row in old_rows:
            try:
                task, planned_date, group_id, task_id = self._parse_postponed_row(row)
            except ValueError:
                continue
            key = (task, planned_date, group_id)
            if key in existing_keys:
                continue
            data["postponed"].append({
                "id": task_id or uuid.uuid4().hex,
                "name": task,
                "date": planned_date,
                "group": group_id,
            })
            existing_keys.add(key)
            changed = True

        if changed:
            self._save(data, undoable=False)
        write_encrypted_text(self.postponed_tasks, "", encoding='utf-8')

    def _migrate_special_tasks_ids(self):
        """Добавляет id старым повторяющимся и отложенным делам, у которых
        его ещё нет (например, после переноса из postponed_tasks.txt)."""
        data = self._load()
        changed = False
        for item in data["repeat_tasks"]:
            if isinstance(item, dict) and not item.get("id"):
                item["id"] = uuid.uuid4().hex
                changed = True
        for item in data["postponed"]:
            if isinstance(item, dict) and not item.get("id"):
                item["id"] = uuid.uuid4().hex
                changed = True
        if changed:
            self._save(data, undoable=False)

    def delete_special_tasks(self, status, group_id=None):
        """Удаляет дела по статусу (None — все), при необходимости в одной группе."""
        data = self._load()
        data["tasks"] = [
            task for task in data["tasks"]
            if not (
                (group_id is None or task.get("group", "default") == group_id)
                and (status is None or str(task.get("status")) == str(status))
            )
        ]
        self._save(data)
        self.cloud.alg_for_redact()

    def set_default_settings(self):
        default_settings = {
            "password_enabled": "False",
            "password_hash": "",
            "notes_accepted": "False",
            "tutorial_completed": "False",
            "tutorial_step": "",
            "border": "False",
            "load_screen": "True",
            "special_tasks_separate_dialogs": "False",
            "theme_style": "chatgpt",
            "theme_effect": "liquid_glass_half",
            "new_year": "auto",
            "animated_wallpaper": "waves",
            "wallpaper_intensity": "60",
            "dialog_animations": "False" if self.web else "True",
            "show_dropbox_offline_warning": "True",
            "action_panel_position": normalize_action_panel_position(None, phone=getattr(self, "phone", False)),
            "group_panel_position": "top",
            "font_family": "default",
            "font_size": "medium",
            "icon_pack": "minimalistic",
            "button_bg_mode": "default",
            "button_custom_color": "#5659F0",
            "notifications_enabled": "False" if self.web else "True",
            "notification_interval": "15",
            "shared_refresh_minutes": "10",
            "notification_important_enabled": "False",
            "notification_deadline_enabled": "False",
            "notification_quiet_enabled": "False",
            "notification_quiet_start": "22:00",
            "notification_quiet_end": "08:00",
            "default_task_sort": "disabled",
            "default_task_status_sort": "disabled",
        }
        settings = self._settings_read()
        changed = not settings
        # Сам показ приглашения не означает, что обучение пройдено.
        if "tutorial_offered" in settings:
            del settings["tutorial_offered"]
            changed = True
        if settings.get("theme_style") == "liquid_glass":
            settings["theme_style"] = "chatgpt"
            settings.setdefault("theme_effect", "liquid_glass")
            changed = True
        for key, value in default_settings.items():
            if key not in settings:
                settings[key] = value
                changed = True
        style = normalize_theme_style(settings["theme_style"])
        if style != settings["theme_style"]:
            settings["theme_style"] = style
            changed = True
        effect = normalize_theme_effect(settings["theme_effect"], phone=getattr(self, "phone", False))
        if effect != settings["theme_effect"]:
            settings["theme_effect"] = effect
            changed = True
        for key, value in (
            ("action_panel_position", normalize_action_panel_position(
                settings["action_panel_position"], phone=getattr(self, "phone", False))),
            ("group_panel_position", normalize_group_panel_position(settings["group_panel_position"])),
        ):
            if settings[key] != value:
                settings[key] = value
                changed = True
        if changed:
            self._settings_write(settings)

    def _settings_read(self):
        """Единая точка чтения настроек: на сайте — из браузера посетителя
        (WebSessionStore), на ПК/Android — из settings.txt."""
        if self.web:
            return self.store.read_settings_text()
        return self._read_settings_as_text()

    def _settings_write(self, settings):
        """Единая точка записи настроек: на сайте — в браузер посетителя
        (в фоне), на ПК/Android — в settings.txt."""
        if self.web:
            self.store.write_settings_text(settings)
            return
        write_encrypted_text(self.settings, self._serialize_settings(settings))

    def _serialize_settings(self, settings):
        keys = [
            "notes_accepted",
            "tutorial_completed",
            "tutorial_step",
            "border",
            "load_screen",
            "special_tasks_separate_dialogs",
            "theme_style",
            "theme_effect",
            "new_year",
            "animated_wallpaper",
            "wallpaper_intensity",
            "dialog_animations",
            "show_dropbox_offline_warning",
            "action_panel_position",
            "group_panel_position",
            "font_family",
            "font_size",
            "icon_pack",
            "button_bg_mode",
            "button_custom_color",
            "notifications_enabled",
            "notification_interval",
            "shared_refresh_minutes",
            "notification_important_enabled",
            "notification_deadline_enabled",
            "notification_quiet_enabled",
            "notification_quiet_start",
            "notification_quiet_end",
            "default_task_sort",
            "default_task_status_sort",
        ]
        # Неизвестные ключи сохраняем: среди них могут быть параметры
        # старого формата, которые следующая миграция ещё должна обработать.
        ordered_keys = [key for key in keys if key in settings]
        ordered_keys.extend(key for key in settings if key not in keys)
        return "\n".join(
            f"{key}: {settings[key]}" for key in ordered_keys
        ) + "\n"

    def _read_settings_as_text(self):
        settings = {}
        if not self.settings.is_file():
            return settings
        for row in read_encrypted_text(self.settings).splitlines():
            if ": " not in row:
                continue
            key, value = row.split(": ", 1)
            settings[key] = value
        return settings

    def _migrate_group_date_settings(self):
        """Однократно переносит старые общие настройки split_by_dates и
        show_created_date (из settings.txt) в характеристики каждой
        группы в itog.json, сохраняя прежнее поведение приложения.
        После переноса ключи удаляются из settings.txt, поэтому повторно
        миграция не выполняется.

        Работает напрямую с сырым itog.json (а не через load_all_sections),
        потому что чтение через общий слой совместимости уже подставляет
        группе «Без группы» значения по умолчанию True/True, если её ещё
        не было явно в файле — из-за этого нельзя было бы отличить
        «поле отсутствует, нужно взять старое глобальное значение» от
        «поле уже сохранено как True»."""
        if not self.settings.is_file():
            return
        raw_settings = self._read_settings_as_text()
        if "split_by_dates" not in raw_settings and "show_created_date" not in raw_settings:
            return

        old_split = self._to_bool(raw_settings.get("split_by_dates", "True"))
        old_show = self._to_bool(raw_settings.get("show_created_date", "True"))

        try:
            raw_data = json.loads(read_encrypted_text(self.Save_in_time, encoding="utf-8"))
        except (OSError, json.JSONDecodeError):
            raw_data = {}
        if not isinstance(raw_data, dict):
            raw_data = {}
        groups = raw_data.get("groups")
        if not isinstance(groups, list):
            groups = []

        changed = False
        has_default = False
        for group in groups:
            if not isinstance(group, dict):
                continue
            if group.get("id") == "default":
                has_default = True
            if "split_by_dates" not in group:
                group["split_by_dates"] = old_split
                changed = True
            if "show_created_date" not in group:
                group["show_created_date"] = old_show
                changed = True
        if not has_default:
            groups.insert(0, {
                "id": "default",
                "name": "Без группы",
                "split_by_dates": old_split,
                "show_created_date": old_show,
            })
            changed = True

        if changed:
            raw_data["groups"] = groups
            for key in ("tasks", "postponed", "repeat_tasks"):
                raw_data.setdefault(key, [])
            save_data(self.Save_in_time, raw_data)

        raw_settings.pop("split_by_dates", None)
        raw_settings.pop("show_created_date", None)
        write_encrypted_text(self.settings, "\n".join(f"{key}: {value}" for key, value in raw_settings.items()) + "\n")

    def _to_bool(self, value):
        return value == "True"

    @staticmethod
    def _normalize_shared_refresh(value):
        return int(value) if str(value) in {"0", "1", "5", "10", "30", "60"} else 10

    def _normalize_notification_interval(self, value):
        try:
            interval = int(value)
        except (TypeError, ValueError):
            interval = 15
        return max(1, min(60, interval))

    def _normalize_time_value(self, value, default):
        try:
            parsed = datetime.strptime(str(value), "%H:%M")
        except (TypeError, ValueError):
            return default
        return parsed.strftime("%H:%M")

    @staticmethod
    def _normalize_task_sort(value):
        valid_values = {
            "disabled",
            "priority_desc",
            "priority_asc",
            "deadline_desc",
            "deadline_asc",
            "execution_period_asc",
            "execution_period_desc",
        }
        return value if value in valid_values else "disabled"

    @staticmethod
    def _normalize_task_status_sort(value):
        valid_values = {"disabled", "incomplete_first", "complete_first"}
        return value if value in valid_values else "disabled"

    def read_settings(self):
        settings = self._settings_read()
        return {
            'password_enabled': self._to_bool(settings.get("password_enabled", "False")),
            'font_family': normalize_font_family(settings.get("font_family")),
            'font_size': normalize_font_size(settings.get("font_size")),
            'new_year': normalize_new_year(settings.get("new_year")),
            'border': self._to_bool(settings.get("border", "False")),
            'notes_accepted': self._to_bool(settings.get("notes_accepted", "False")),
            'tutorial_completed': self._to_bool(settings.get("tutorial_completed", "False")),
            'tutorial_step': settings.get("tutorial_step", ""),
            'load_screen': self._to_bool(settings.get("load_screen", "True")),
            'special_tasks_separate_dialogs': self._to_bool(
                settings.get("special_tasks_separate_dialogs", "False")
            ),
            'theme_style': (
                normalize_theme_style(settings.get("theme_style", "chatgpt"))
            ),
            'theme_effect': normalize_theme_effect(
                settings.get("theme_effect", "liquid_glass_half"), phone=getattr(self, "phone", False)
            ),
            'animated_wallpaper': normalize_wallpaper(settings.get("animated_wallpaper", "waves")),
            'wallpaper_intensity': normalize_wallpaper_intensity(settings.get("wallpaper_intensity")),
            'dialog_animations': self._to_bool(settings.get(
                "dialog_animations", "False" if self.web else "True"
            )),
            'show_dropbox_offline_warning': self._to_bool(settings.get("show_dropbox_offline_warning", "True")),
            'action_panel_position': normalize_action_panel_position(
                settings.get("action_panel_position"), phone=getattr(self, "phone", False)
            ),
            'group_panel_position': normalize_group_panel_position(settings.get("group_panel_position")),
            'icon_pack': (
                settings.get("icon_pack", "minimalistic")
                if (
                    settings.get("icon_pack", "minimalistic") in {
                        "flet", "minimalistic", "minimalistic-blue", "old"
                    }
                    or (
                        settings.get("icon_pack") == "custom"
                        and self.has_custom_icon_pack()
                    )
                )
                else "minimalistic"
            ),
            'button_bg_mode': normalize_button_background_mode(
                settings.get("button_bg_mode", "default")
            ),
            'button_custom_color': normalize_custom_color(
                settings.get("button_custom_color", "#5659F0")
            ),
            'notifications_enabled': False if self.web else self._to_bool(
                settings.get("notifications_enabled", "True")
            ),
            'notification_interval': self._normalize_notification_interval(settings.get("notification_interval", "15")),
            'shared_refresh_minutes': self._normalize_shared_refresh(settings.get("shared_refresh_minutes")),
            'notification_important_enabled': False if self.web else self._to_bool(
                settings.get("notification_important_enabled", "False")
            ),
            'notification_deadline_enabled': False if self.web else self._to_bool(
                settings.get("notification_deadline_enabled", "False")
            ),
            'notification_quiet_enabled': False if self.web else self._to_bool(
                settings.get("notification_quiet_enabled", "False")
            ),
            'notification_quiet_start': self._normalize_time_value(
                settings.get("notification_quiet_start", "22:00"),
                "22:00",
            ),
            'notification_quiet_end': self._normalize_time_value(
                settings.get("notification_quiet_end", "08:00"),
                "08:00",
            ),
            'default_task_sort': self._normalize_task_sort(
                settings.get("default_task_sort", "disabled")
            ),
            'default_task_status_sort': self._normalize_task_status_sort(
                settings.get("default_task_status_sort", "disabled")
            ),
        }

    def verify_app_password(self, password):
        return verify_password(password, self._settings_read().get("password_hash", ""))

    def set_app_password(self, password, current_password=""):
        settings = self._settings_read()
        if self._to_bool(settings.get("password_enabled", "False")):
            if not verify_password(current_password, settings.get("password_hash", "")):
                raise ValueError("Текущий пароль неверный.")
        settings["password_hash"] = hash_password(password)
        settings["password_enabled"] = "True"
        self._settings_write(settings)

    def disable_app_password(self, current_password):
        settings = self._settings_read()
        if self._to_bool(settings.get("password_enabled", "False")):
            if not verify_password(current_password, settings.get("password_hash", "")):
                raise ValueError("Текущий пароль неверный.")
        settings["password_enabled"] = "False"
        settings["password_hash"] = ""
        self._settings_write(settings)

    def redact_setting(self, setting, status):
        settings = self._settings_read()
        if self.web and setting in {
            "notifications_enabled",
            "notification_important_enabled",
            "notification_deadline_enabled",
            "notification_quiet_enabled",
        }:
            status = False
        if setting == "notification_interval":
            status = self._normalize_notification_interval(status)
        elif setting == "shared_refresh_minutes":
            status = self._normalize_shared_refresh(status)
        elif setting == "theme_style":
            status = normalize_theme_style(status)
        elif setting == "theme_effect":
            status = normalize_theme_effect(status, phone=getattr(self, "phone", False))
        elif setting == "new_year":
            status = normalize_new_year(status)
        elif setting == "animated_wallpaper":
            status = normalize_wallpaper(status)
        elif setting == "wallpaper_intensity":
            status = normalize_wallpaper_intensity(status)
        elif setting == "action_panel_position":
            status = normalize_action_panel_position(status, phone=getattr(self, "phone", False))
        elif setting == "group_panel_position":
            status = normalize_group_panel_position(status)
        elif setting == "font_family":
            status = normalize_font_family(status)
        elif setting == "font_size":
            status = normalize_font_size(status)
        elif setting == "icon_pack":
            status = (
                status
                if status in {
                    "flet", "minimalistic", "minimalistic-blue", "old", "custom"
                }
                else "minimalistic"
            )
        elif setting == "button_bg_mode":
            status = normalize_button_background_mode(status)
        elif setting == "button_custom_color":
            status = normalize_custom_color(status)
        elif setting in {
            "notification_quiet_enabled",
            "notification_important_enabled",
            "notification_deadline_enabled",
        }:
            status = self._to_bool(str(status)) if isinstance(status, str) else bool(status)
        elif setting == "notification_quiet_start":
            status = self._normalize_time_value(status, "22:00")
        elif setting == "notification_quiet_end":
            status = self._normalize_time_value(status, "08:00")
        elif setting == "default_task_sort":
            status = self._normalize_task_sort(status)
        elif setting == "default_task_status_sort":
            status = self._normalize_task_status_sort(status)
        elif setting == "tutorial_completed" and self._to_bool(str(status)):
            settings["tutorial_step"] = ""
        settings[setting] = str(status)
        self._settings_write(settings)

    def _normalize_repeat_interval(self, value):
        """Приводит интервал повторения к целому числу от 1 до 367 дней"""
        try:
            interval = int(value)
        except (TypeError, ValueError):
            interval = 1
        return max(1, min(367, interval))

    def _normalize_month_day(self, value):
        """Приводит число месяца к целому числу от 1 до 31"""
        try:
            day = int(value)
        except (TypeError, ValueError):
            day = 1
        return max(1, min(31, day))

    def _normalize_year_value(self, value):
        """Приводит значение дня/месяца для ежегодного повторения к строке 'ДД-ММ'"""
        try:
            day_str, month_str = str(value).split("-")
            day = max(1, min(31, int(day_str)))
            month = max(1, min(12, int(month_str)))
        except (TypeError, ValueError, AttributeError):
            day, month = 1, 1
        return f"{day:02d}-{month:02d}"

    def _normalize_repeat_rule(self, repeat_type, repeat_value):
        """Приводит тип и значение повторения к нормальному виду.
        Поддерживаемые типы: 'day' (интервал в днях, в т.ч. ежедневно=1),
        'week' (список дней недели 1-7), 'month' (число месяца 1-31),
        'year' (день и месяц в формате 'ДД-ММ')"""
        if repeat_type == "week":
            return "week", normalize_weekdays(repeat_value)
        elif repeat_type == "month":
            return "month", self._normalize_month_day(repeat_value)
        elif repeat_type == "year":
            return "year", self._normalize_year_value(repeat_value)
        else:
            return "day", self._normalize_repeat_interval(repeat_value)

    def create_repeat_task(self, task, repeat_type="day", repeat_value=1, group_id='default', metadata=None):
        if text_length_error(task):
            return None
        collapse = should_collapse_task(task, (metadata or {}).get("collapse", False))
        task = task.replace('\n', '{N}')
        repeat_type, repeat_value = self._normalize_repeat_rule(repeat_type, repeat_value)
        today_str = local_today(self.web, self.page).strftime('%d-%m-%Y')
        data = self._load()
        task_id = uuid.uuid4().hex
        metadata = metadata or {}
        data["repeat_tasks"].append({
            "id": task_id,
            "name": task,
            "last_date": today_str,
            "repeat_type": repeat_type,
            "repeat_value": repeat_value,
            "disabled": False,
            "collapse": collapse,
            "reminder": bool(metadata.get("reminder", False)),
            "group": group_id,
            "created_date": metadata.get("created_date") or today_str,
            "deadline": metadata.get("deadline") or "",
            "deadline_days": stored_deadline_days(metadata),
            "priority": metadata.get("priority") or "Неважно",
            "task_icon": metadata.get("task_icon") or "",
            "task_icon_color": metadata.get("task_icon_color") or "",
            "info_type": metadata.get("info_type") or "created_date",
            "execution_start": metadata.get("execution_start") or "",
            "execution_end": metadata.get("execution_end") or "",
            "repeat_execution": metadata.get("repeat_execution"),
            "attachments": deepcopy(metadata.get("attachments") or []),
            "subtasks": normalize_subtasks(metadata.get("subtasks"), reset=True),
        })
        self._save(data)
        self.cloud.alg_for_redact()
        return task_id

    def _parse_postponed_row(self, row):
        """Разбирает строку старого файла postponed_tasks.txt
        ('дело|дата|группа|id') — нужно только для одноразового переноса
        в основное хранилище, см. _migrate_postponed_tasks_to_itog."""
        parts = row.split("|")
        if len(parts) < 2:
            raise ValueError
        group_id = parts[2] if len(parts) >= 3 and parts[2] else 'default'
        task_id = parts[3] if len(parts) >= 4 and parts[3] else None
        return parts[0], parts[1], group_id, task_id

    def _generated_deadline(self, item, generated_date):
        """Возвращает дату дедлайна для создаваемого из шаблона дела."""
        days = deadline_offset(item)
        if days is None:
            # Совместимость со старыми шаблонами, где хранилась готовая дата.
            return item.get("deadline") or ""
        ordinal = generated_date.toordinal() + days
        return date.fromordinal(ordinal).strftime("%d-%m-%Y") if ordinal <= date.max.toordinal() else ""

    def _is_repeat_due(self, repeat_type, repeat_value, last_date_str, today):
        """Определяет, нужно ли сегодня добавить повторяющееся дело"""
        today_str = today.strftime('%d-%m-%Y')
        if last_date_str == today_str:
            return False  # уже добавляли сегодня

        if repeat_type == "week":
            return today.isoweekday() in normalize_weekdays(repeat_value)
        elif repeat_type == "month":
            return today.day == repeat_value
        elif repeat_type == "year":
            try:
                day_str, month_str = str(repeat_value).split("-")
                return today.day == int(day_str) and today.month == int(month_str)
            except (ValueError, AttributeError):
                return False
        else:
            last_date = self._normalize_postponed_date(last_date_str)
            return last_date is None or (today - last_date).days >= repeat_value

    def _load_schedule_templates(self, section):
        data = self._load()
        legacy = [item for item in data[section] if isinstance(item, dict) and not item.get("id")
                  and not (section == "repeat_tasks" and item.get("disabled", False))]
        for item in legacy:
            item["id"] = uuid.uuid4().hex
        if legacy:
            # Keep the origin stable if saving the task succeeds and saving the template fails.
            self._save(data, undoable=False)
            data = self._load()
        return data

    def _scheduled_task_metadata(self, item, today, kind, occurrence_date):
        execution_start = item.get("execution_start") or ""
        execution_end = item.get("execution_end") or ""
        if kind == "repeat" and item.get("info_type") == "execution_period":
            bounds = repeat_execution_bounds(item.get("repeat_execution"), today)
            if bounds:
                execution_start, execution_end = (value.isoformat(timespec="minutes") for value in bounds)
        return {
            "created_date": item.get("created_date") or today.strftime('%d-%m-%Y'),
            "collapse": bool(item.get("collapse", False)),
            "reminder": bool(item.get("reminder", False)),
            "deadline": self._generated_deadline(item, today),
            "deadline_days": stored_deadline_days(item),
            "priority": item.get("priority") or "Неважно",
            "task_icon": item.get("task_icon") or "",
            "task_icon_color": item.get("task_icon_color") or "",
            "info_type": item.get("info_type") or "created_date",
            "execution_start": execution_start,
            "execution_end": execution_end,
            "attachments": deepcopy(item.get("attachments") or []),
            "subtasks": normalize_subtasks(item.get("subtasks"), reset=kind == "repeat"),
            "schedule_origin": {"kind": kind, "date": occurrence_date, "template_id": item["id"]},
        }

    @staticmethod
    def _merge_postponed(tasks, new_tasks, stamp):
        # A later time can fall before an already transferred card. Reserve
        # occupied positions and fill the gaps from the remaining daily list.
        occupied = {}
        for index, task in enumerate(tasks):
            origin = task.get("schedule_origin")
            if (task.get("created_date") == stamp and isinstance(origin, dict)
                    and origin.get("kind") == "postponed" and isinstance(origin.get("order"), int)):
                occupied[index] = origin["order"]
        positions = sorted(occupied.values())
        offset = 0
        for task in new_tasks:
            origin = task["schedule_origin"]
            while offset < len(positions) and positions[offset] <= origin["order"] + offset:
                offset += 1
            origin["order"] += offset

        # Insert only new cards so manual changes to existing tasks survive.
        merged = []
        cursor = 0
        for index, order in occupied.items():
            while new_tasks and new_tasks[0]["schedule_origin"]["order"] < order:
                merged.extend(tasks[cursor:index])
                cursor = index
                merged.append(new_tasks.popleft())
        merged.extend(tasks[cursor:])
        merged.extend(new_tasks)
        return merged

    def _save_scheduled_tasks(self, data, tasks, today):
        # Native storage writes tasks before templates. Use the origin to finish a retry
        # if the task was written and the template still appears due.
        def origin_key(origin):
            return tuple(str(origin.get(field, "")) for field in ("kind", "template_id", "date"))

        origins = {origin_key(origin) for task in data["tasks"]
                   if isinstance(origin := task.get("schedule_origin"), dict) and not origin.get("manual")}
        postponed = deque()
        for name, group_id, metadata in tasks:
            origin = origin_key(metadata["schedule_origin"])
            if origin in origins:
                continue
            fields = dict(metadata, created_date=today.strftime('%d-%m-%Y'))
            fields.pop("deadline_days")
            target = postponed if origin[0] == "postponed" else data["tasks"]
            target.append(self.back._new_task_record(name, group_id, is_repeat=True, **fields))
            origins.add(origin)
        if postponed:
            data["tasks"] = self._merge_postponed(data["tasks"], postponed, today.strftime("%d-%m-%Y"))
        self._save(data, undoable=False)

    def repeat_today(self, task_id):
        """Add an independent occurrence without advancing or resuming the rule."""
        with (self.store.data_lock() if self.web else STORAGE_LOCK):
            data = self._load()
            item = next((t for t in data["repeat_tasks"] if t.get("id") == task_id), None)
            if item is None:
                return False
            today = local_today(self.web, self.page)
            stamp = today.strftime("%d-%m-%Y")
            metadata = self._scheduled_task_metadata(item, today, "repeat", stamp)
            metadata["schedule_origin"]["manual"] = True
            metadata["created_date"] = stamp
            metadata.pop("deadline_days")
            task = self.back._new_task_record(
                item["name"].replace("{N}", "\n"), item.get("group") or "default",
                is_repeat=True, **metadata,
            )
            data["tasks"].append(task)
            self._save(data)
        self.cloud.alg_for_redact()
        return task["id"]

    def check_repeat_tasks(self):
        """Сохраняет наступившие повторы и обновляет даты в шаблонах."""
        with (self.store.data_lock() if self.web else STORAGE_LOCK):
            today = local_today(self.web, self.page)
            data = self._load_schedule_templates("repeat_tasks")
            tasks = self._due_repeat_tasks(data, today)
            self._save_scheduled_tasks(data, tasks, today)
        if tasks or self.cloud.connect:
            self.cloud.alg_for_redact()
        return tasks, today.strftime('%d-%m-%Y')

    def _due_repeat_tasks(self, data, today):
        tasks = []
        today_str = today.strftime('%d-%m-%Y')
        for item in data["repeat_tasks"]:
            if not isinstance(item, dict) or repeat_status(item, today)["disabled"]:
                continue
            repeat_type, repeat_value = self._normalize_repeat_rule(item.get("repeat_type", "day"), item.get("repeat_value", 1))
            last_date = item.get("last_date", "")
            group_id = item.get("group", "default") or "default"
            item["repeat_type"] = repeat_type
            item["repeat_value"] = repeat_value
            item["group"] = group_id
            name = str(item.get("name", "")).replace('{N}', '\n')
            if name.strip() and not text_length_error(name) and self._is_repeat_due(repeat_type, repeat_value, last_date, today):
                metadata = self._scheduled_task_metadata(item, today, "repeat", today_str)
                tasks.append((name, group_id, metadata))
                item["last_date"] = today_str
        return tasks

    def read_schedule(self, start, end, group_id=None, *, today=None):
        """Read a calendar snapshot; viewing it never generates real tasks."""
        data = self._load()
        for item in data["repeat_tasks"]:
            if isinstance(item, dict):
                item["repeat_type"], item["repeat_value"] = self._normalize_repeat_rule(
                    item.get("repeat_type", "day"), item.get("repeat_value", 1),
                )
        return build_schedule(
            data, start, end, today or local_today(self.web, self.page),
            self._generated_deadline, group_id,
        )

    def read_repeat_tasks(self):
        """Возвращает список (текст_дела, тип_повторения, значение_повторения, группа, id)
        для повторяющихся дел"""
        itog = []
        today = local_today(self.web, self.page)
        today_str = today.strftime('%d-%m-%Y')
        for item in self._load()["repeat_tasks"]:
            if not isinstance(item, dict):
                continue
            name = str(item.get("name", ""))
            if not name.strip():
                continue
            repeat_type, repeat_value = self._normalize_repeat_rule(item.get("repeat_type", "day"), item.get("repeat_value", 1))
            group_id = item.get("group", "default") or "default"
            task_id = item.get("id")
            # Имя остаётся исходным: auto_add_new_string применяется только
            # при построении строки интерфейса.
            task_text = name.replace('{N}', '\n')
            metadata = {
                "created_date": item.get("created_date") or item.get("last_date") or today_str,
                "collapse": bool(item.get("collapse", False)),
                "reminder": bool(item.get("reminder", False)),
                "deadline": item.get("deadline") or "",
                "deadline_days": stored_deadline_days(item),
                "priority": item.get("priority") or "Неважно",
                "task_icon": item.get("task_icon") or "",
                "task_icon_color": item.get("task_icon_color") or "",
                "info_type": item.get("info_type") or "created_date",
                "execution_start": item.get("execution_start") or "",
                "execution_end": item.get("execution_end") or "",
                "repeat_execution": deepcopy(item.get("repeat_execution")),
                "attachments": deepcopy(item.get("attachments") or []),
                "subtasks": deepcopy(item.get("subtasks") or []),
                **repeat_status(item, today),
            }
            itog.append((task_text, repeat_type, repeat_value, group_id, task_id, metadata))
        return itog

    def set_repeat_task_disabled(self, task_id, disabled=True, *, until=None):
        """Отключает повтор бессрочно или до указанного дня, либо включает его."""
        today = local_today(self.web, self.page)
        if until is not None:
            resume = self._normalize_postponed_date(until)
            if not disabled or not resume or resume <= today:
                raise ValueError("Выберите дату возобновления позже сегодняшней.")
        data = self._load()
        for item in data["repeat_tasks"]:
            if item.get("id") == task_id:
                item["disabled"] = bool(disabled and until is None)
                # Only change the current pause, keeping skipped calendar days.
                pauses = [(a, min(b, today)) for a, b in repeat_pauses(item) if a < today]
                if until is not None:
                    start = pauses.pop()[0] if pauses and pauses[-1][1] == today else today
                    pauses.append((start, resume))
                item["pauses"] = [{"from": a.strftime("%d-%m-%Y"), "until": b.strftime("%d-%m-%Y")}
                                  for a, b in pauses]
                self._save(data)
                self.cloud.alg_for_redact()
                return True
        return False

    def delete_repeat_task(self, name_task, group_id=None):
        data = self._load()
        task_for_delete = name_task.replace('\n', '{N}')
        data["repeat_tasks"] = [
            item for item in data["repeat_tasks"]
            if not (item.get("name") == task_for_delete and (group_id is None or item.get("group") == group_id))
        ]
        self._save(data)
        self.cloud.alg_for_redact()

    def update_repeat_task(self, task_id, task, repeat_type, repeat_value, group_id, metadata=None):
        """Изменяет повторяющееся дело по его ID."""
        if text_length_error(task):
            return False
        collapse_by_length = should_collapse_task(task)
        task = task.replace('\n', '{N}')
        repeat_type, repeat_value = self._normalize_repeat_rule(repeat_type, repeat_value)
        data = self._load()
        found = False
        for item in data["repeat_tasks"]:
            if item.get("id") == task_id:
                item["name"] = task
                item["repeat_type"] = repeat_type
                item["repeat_value"] = repeat_value
                item["group"] = group_id
                if metadata is not None:
                    item.update(metadata)
                    if "subtasks" in metadata:
                        self.back._set_subtasks(item, metadata["subtasks"], reset=True)
                item["collapse"] = bool(collapse_by_length or item.get("collapse", False))
                found = True
        if found:
            self._save(data)
            self.cloud.alg_for_redact()
        return found

    def _normalize_postponed_date(self, value):
        try:
            return datetime.strptime(value, '%d-%m-%Y').date()
        except (TypeError, ValueError):
            return None

    @staticmethod
    def valid_appearance_time(value):
        if value == "":
            return True
        try:
            return datetime.strptime(value, "%H:%M").strftime("%H:%M") == value
        except (TypeError, ValueError):
            return False

    def create_postponed_task(self, task, planned_date, group_id='default', metadata=None):
        if text_length_error(task):
            return False
        collapse = should_collapse_task(task, (metadata or {}).get("collapse", False))
        task = task.replace('\n', '{N}')
        normal_date = self._normalize_postponed_date(planned_date)
        if normal_date is None or not self.valid_appearance_time((metadata or {}).get("appearance_time", "")):
            return False

        today_str = local_today(self.web, self.page).strftime('%d-%m-%Y')
        data = self._load()
        task_id = uuid.uuid4().hex
        metadata = metadata or {}
        data["postponed"].append({
            "id": task_id,
            "name": task,
            "date": normal_date.strftime("%d-%m-%Y"),
            "appearance_time": metadata.get("appearance_time", ""),
            "collapse": collapse,
            "reminder": bool(metadata.get("reminder", False)),
            "group": group_id,
            "created_date": metadata.get("created_date") or today_str,
            "deadline": metadata.get("deadline") or "",
            "deadline_days": stored_deadline_days(metadata),
            "priority": metadata.get("priority") or "Неважно",
            "task_icon": metadata.get("task_icon") or "",
            "task_icon_color": metadata.get("task_icon_color") or "",
            "info_type": metadata.get("info_type") or "created_date",
            "execution_start": metadata.get("execution_start") or "",
            "execution_end": metadata.get("execution_end") or "",
            "attachments": deepcopy(metadata.get("attachments") or []),
            "subtasks": normalize_subtasks(metadata.get("subtasks")),
        })
        self._save(data)
        self.cloud.alg_for_redact()
        return task_id

    def read_postponed_tasks(self):
        itog = []
        today_str = local_today(self.web, self.page).strftime('%d-%m-%Y')
        for item in self._load()["postponed"]:
            if not isinstance(item, dict):
                continue
            name = str(item.get("name", ""))
            if not name.strip():
                continue
            # Имя остаётся исходным: auto_add_new_string применяется только
            # при построении строки интерфейса.
            task_text = name.replace('{N}', '\n')
            metadata = {
                "appearance_time": item.get("appearance_time") or "",
                "created_date": item.get("created_date") or today_str,
                "collapse": bool(item.get("collapse", False)),
                "reminder": bool(item.get("reminder", False)),
                "deadline": item.get("deadline") or "",
                "deadline_days": stored_deadline_days(item),
                "priority": item.get("priority") or "Неважно",
                "task_icon": item.get("task_icon") or "",
                "task_icon_color": item.get("task_icon_color") or "",
                "info_type": item.get("info_type") or "created_date",
                "execution_start": item.get("execution_start") or "",
                "execution_end": item.get("execution_end") or "",
                "attachments": deepcopy(item.get("attachments") or []),
                "subtasks": deepcopy(item.get("subtasks") or []),
            }
            itog.append((task_text, item.get("date", ""), item.get("group", "default") or "default", item.get("id"), metadata))
        return itog

    def delete_postponed_task(self, name_task, planned_date, group_id=None, task_id=None):
        task_for_delete = name_task.replace('\n', '{N}')
        data = self._load()
        data["postponed"] = [
            item for item in data["postponed"]
            if not (
                item.get("name") == task_for_delete
                and item.get("date") == planned_date
                and (task_id is None or item.get("id") == task_id)
                and (group_id is None or item.get("group") == group_id)
            )
        ]
        self._save(data)
        self.cloud.alg_for_redact()

    def update_postponed_task(self, task_id, task, planned_date, group_id, metadata=None):
        """Изменяет отложенное дело по его ID."""
        if text_length_error(task):
            return False
        collapse_by_length = should_collapse_task(task)
        normalized_date = self._normalize_postponed_date(planned_date)
        if normalized_date is None or not self.valid_appearance_time((metadata or {}).get("appearance_time", "")):
            return False
        task = task.replace('\n', '{N}')
        data = self._load()
        found = False
        for item in data["postponed"]:
            if item.get("id") == task_id:
                item["name"] = task
                item["date"] = normalized_date.strftime("%d-%m-%Y")
                item["group"] = group_id
                if metadata is not None:
                    item.update(metadata)
                    if "subtasks" in metadata:
                        self.back._set_subtasks(item, metadata["subtasks"])
                item["collapse"] = bool(collapse_by_length or item.get("collapse", False))
                found = True
        if found:
            self._save(data)
            self.cloud.alg_for_redact()
        return found

    def check_postponed_tasks(self):
        """Сохраняет наступившие отложенные дела в основном списке."""
        with (self.store.data_lock() if self.web else STORAGE_LOCK):
            today = local_today(self.web, self.page)
            data = self._load_schedule_templates("postponed")
            tasks = self._due_postponed_tasks(data, today)
            if not tasks:
                return []
            self._save_scheduled_tasks(data, ((name, group, meta) for name, _, group, meta in tasks), today)
        self.cloud.alg_for_redact()
        return tasks

    def _due_postponed_tasks(self, data, today):
        current_time = local_now(self.web, self.page).strftime("%H:%M")
        ready_tasks = []
        remaining = []
        order = 0
        for item in data["postponed"]:
            if not isinstance(item, dict):
                continue
            name = str(item.get("name", "")).replace('{N}', '\n')
            if not name.strip():
                continue
            planned_date = item.get("date", "")
            parsed_date = self._normalize_postponed_date(planned_date)
            appearance = item.get("appearance_time") or ""
            if parsed_date is None or parsed_date > today or text_length_error(name):
                remaining.append(item)
                continue
            order += 1
            if parsed_date == today and self.valid_appearance_time(appearance) and appearance > current_time:
                remaining.append(item)
                continue
            metadata = self._scheduled_task_metadata(item, today, "postponed", parsed_date.strftime("%d-%m-%Y"))
            metadata["schedule_origin"]["order"] = order - 1
            ready_tasks.append((name, planned_date, item.get("group") or "default", metadata))
        data["postponed"] = remaining
        return ready_tasks

    def _accounts_read(self):
        if self.web:
            return self.store.read_meta_text("accounts")
        return read_encrypted_text(self.accounts)

    def _accounts_write(self, text):
        if self.web:
            self.store.write_meta_text("accounts", text)
            return
        write_encrypted_text(self.accounts, text)

    def read_accounts(self):
        self.delete_repeat_accounts()
        a = self._accounts_read()
        itog = []
        for row in a.splitlines():
            try:
                rowSP = row.split("~~")
                itog.append([rowSP[0], rowSP[1]])
            except IndexError:
                pass
        return itog

    def check_accounts(self, login, password):
        self.delete_repeat_accounts()
        a = self.cloud.read_user_data_text()
        if a != '':
            b = a.split("~~")
            return b[1] == login and b[2] == password
        else:
            return False

    def delete_repeat_accounts(self):
        a = self._accounts_read()
        itog = []
        for item in a.split("\n"):
            if item not in itog:
                itog.append(item)
        self._accounts_write('\n'.join(itog) + '\n')

    def exit_from_auth_accounts(self, login, password):
        a = self._accounts_read()
        itog = []
        for row in a.split("\n"):
            try:
                rowSP = row.split("~~")
                if not (rowSP[0] == login and rowSP[1] == password):
                    itog.append(row)
            except IndexError:
                pass
        self._accounts_write('\n'.join(itog) + '\n')

    def check_lasts(self):
        pass

    def write_last_update_tasks(self):
        """Записывает текущие дату и время последнего автообновления дел —
        на ПК/Android в файл, на сайте — в памяти сессии."""
        now_str = datetime.now().strftime('%d-%m-%Y %H:%M:%S')
        if self.web:
            self.store.write_meta_text("last_update_tasks", now_str)
            return now_str
        self.last_update_tasks.touch(exist_ok=True)
        write_encrypted_text(self.last_update_tasks, now_str, encoding='utf-8')
        return now_str

    def read_last_update_tasks(self):
        """Возвращает дату и время последнего автообновления дел, либо None."""
        if self.web:
            return self.store.read_meta_text("last_update_tasks") or None
        if not self.last_update_tasks.exists():
            return None
        text = read_encrypted_text(self.last_update_tasks, encoding='utf-8').strip()
        return text or None
