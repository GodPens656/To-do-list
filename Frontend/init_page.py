import asyncio
import threading
from functools import wraps
from datetime import date, datetime, timezone
from time import monotonic

import flet as ft
from .controls import ActionIconButton, LazyListView
from .dayplanner import PlannerHost, contrast_color
from Backend.app_paths import get_assets_dir
from Backend.core import Backend
from Backend.extended import Backend2
from Backend.schedule import normalize_weekdays
from Backend.validation import (
    MAX_GROUP_NAME_LENGTH, MAX_TEXT_LENGTH, should_collapse_task, text_length_error,
)
from Backend.attachments import AttachmentQuotaError
from Backend.execution_period import execution_period_bounds
from Backend.cloud import Cloud
from .libs import Fr_Libs
from .auth import AuthWidgets
from .settings import Utils2
from .main import ALL_TASKS_GROUP_ID, MainWidgets
from .notes import NotesMixin
from .reordering import ReorderingMixin
from .attachments import AttachmentEditor, clipboard
from .subtasks import SubtaskList, confirm_completion
from .execution_period import ExecutionPeriodEditor, format_clock_field
from Backend.notifications import NotificationService
from Backend.autoupdate import AutoUpdateService
from .theme import (
    build_flet_theme,
    get_theme_colors,
    resolve_button_color,
    resolve_theme,
)
from Backend.core import local_today
from Backend.timing import timed
from .typography import apply_typography
from .glass import GlassHost, glass_background
from .wallpaper import WallpaperManager
from .app_updates import ApplicationUpdatePrompt



class Front(NotesMixin, ReorderingMixin):
    # Leave time for user input and animations between batches.
    UI_BUILD_BUDGET = 0.008

    def __init__(self, page: ft.Page, web_store=None):
        self.page = page
        self.web = bool(getattr(page, "web", False))
        self._loading_widget = None
        self._loading_token = None
        self._loading_sequence = 0
        self._task_render_generation = 0
        self._task_data_generation = 0
        self._silent_refresh_running = False
        self.web_store = web_store
        self.modified_dialog2 = ft.Container()
        self.modified_dialog3 = ft.Container()
        self._notes_dialog = None
        self._dropbox_offline_dialog = None

        """Импорт модулей"""
        self.cloud = Cloud(web_store=web_store)
        self.back = Backend(page=self.page, web_store=web_store, cloud=self.cloud)
        if self.web:
            # На сайте телефон/ПК определяем по User-Agent браузера — это
            # влияет ТОЛЬКО на вёрстку интерфейса (см. Fr_Libs ниже), а не
            # на то, какой канал уведомлений использовать: на сайте
            # уведомления отключены в любом случае (см. NotificationService
            # ниже, web=True).
            ua = (self.page.client_user_agent or "").lower()
            self.back.phone = any(marker in ua for marker in ("iphone", "android", "mobile"))
        self.back2 = Backend2(
            page=self.page, web_store=web_store, back=self.back, cloud=self.cloud
        )
        customization_settings = self.back2.read_settings()
        self._app_locked = customization_settings["password_enabled"]
        self.theme_style = customization_settings["theme_style"]
        self.theme_effect = customization_settings["theme_effect"]
        self.action_panel_position = customization_settings["action_panel_position"]
        self.group_panel_position = customization_settings["group_panel_position"]
        self.icon_pack = customization_settings["icon_pack"]
        self.button_bg_mode = customization_settings["button_bg_mode"]
        self.button_custom_color = customization_settings["button_custom_color"]
        self.theme = resolve_theme(self.theme_style, self.page.platform_brightness, self.theme_effect)
        self.button_color = resolve_button_color(
            self.theme,
            self.button_bg_mode,
            self.button_custom_color,
        )
        self.wallpaper = WallpaperManager(self.page)
        self.page._nd_wallpaper = self.wallpaper
        self._apply_page_theme()

        # Все вспомогательные классы создают свои Fr_Libs в __init__.
        # Определить телефон нужно ДО их создания: иначе Utils/Utils2
        # сохраняют desktop-ширину 550 px и вложенные окна выходят за экран.
        self.utils = AuthWidgets(
            self.cloud,
            self.back,
            self.theme,
            page=self.page,
            web_store=web_store,
            icon_pack=self.icon_pack,
            button_color=self.button_color,
        )
        self.main_widgets = MainWidgets(
            self.theme,
            page=self.page,
            web_store=web_store,
            icon_pack=self.icon_pack,
            button_color=self.button_color,
        )
        self.utils2 = Utils2(
            self.cloud,
            self.back,
            self.theme,
            self.back2,
            on_theme_change=self.apply_theme_style,
            on_icon_pack_change=self.apply_icon_pack,
            on_button_color_change=self.apply_button_color,
            on_font_change=self.apply_font_settings,
            on_effect_change=self.apply_theme_effect,
            on_layout_change=self.apply_layout_settings,
            on_wallpaper_change=self.apply_wallpaper_settings,
            on_dialog_animations_change=self.apply_dialog_animation_settings,
            icon_pack=self.icon_pack,
            button_color=self.button_color,
        )
        self.phone = self.back.get_device()
        # На мобильном сайте начинаем экран без верхнего отступа.
        # Остальные края: 10 px на сайте и 20 px в нативных клиентах.
        self.page_edge_padding = (
            ft.Padding.only(left=10, right=10, bottom=10)
            if self.web and self.phone else 10 if self.web else 20
        )
        self.dialog_padding = self.page_edge_padding if self.phone else ft.Padding.only(
            top=self.page_edge_padding,
            left=self.page_edge_padding, right=self.page_edge_padding,
            bottom=self.page_edge_padding,
        )
        self.libs = Fr_Libs(
            self.theme,
            self.phone,
            page=self.page,
            web=self.web,
            icon_pack=self.icon_pack,
            button_color=self.button_color,
        )
        self.notification_service = NotificationService(
            self.page,
            self.phone,
            self.back2.read_settings,
            web=self.web,
            data_provider=lambda: self.back._load(copy_data=False),
        )

        self.back.on_data_change = self._on_data_change
        self.cloud.ranking_today = lambda: local_today(self.web, self.page)
        self.back.on_achievements_change = self._on_achievements_change

        """Фоновое автообновление дел из облака раз в 10 минут"""
        self.auto_update_service = AutoUpdateService(
            self.page,
            self.back2,
            self.refresh_tasks_silent,
            on_minute=self._refresh_postponed,
        )
        self.application_updates = ApplicationUpdatePrompt(self.page, lambda: self.libs)

        def _on_close(e=None):
            self.utils.stop_execution_period_badges()
            self._stop_loading_game()
            self.notification_service.stop()
            self.auto_update_service.stop()
            self.application_updates.stop()
            self.wallpaper.stop()

        self.page.on_close = _on_close
        self.page.on_app_lifecycle_state_change = self.wallpaper.on_lifecycle
        def _on_disconnect(e=None):
            self._stop_loading_game()
            self.wallpaper.on_disconnect(e)

        self.page.on_disconnect = _on_disconnect
        self.page.on_connect = self.wallpaper.on_connect
        """Базовые настройки страницы"""
        self.page.title = "Дневник"
        self.page.padding = 0
        #self.page.theme = ft.Theme(color_scheme_seed="#030712", use_material3=True)

        if not self.web:
            self.page.window.icon = str(get_assets_dir() / "dnevnik.ico")

        """Задание контейнеров"""
        self.main_cont, self.btns_cont, self.tasks_cont = self.main_widgets.build_main_conts(self.page)

        self.sets = self.back2.read_settings()

        self.status_border = self.sets["border"]

        self.border = self.main_widgets.build_status_border(self.status_border)
        self.main_cont.content.controls.append(self.border)

        """Выполнение функций перед запуском"""

        self.page.on_view_pop = self._on_view_pop
        self.page.on_platform_brightness_change = self._on_platform_brightness_change
        self.current_group_id = None
        self._load_default_task_filter()
        self.screen_host = None
        self.screen_stack = []
        self.root_view = self.page.views[0] if self.page.views else ft.View()
        self._reset_root_view()
        self._settings_screens = {}
        self._groups_screen = None
        self._groups_column = None
        self.main_widgets.build_static_input(self)
        self.add_main_widgets()
        # При запуске сначала показывается загрузка. После неё гостю
        # сразу открываем экран авторизации, а авторизованному пользователю —
        # список дел с вкладками групп.
        if self._app_locked:
            self.show_app_lock()
        else:
            self._start_unlocked_app()

        if self.phone:
            pass
        else:
            self.page.on_keyboard_event = self.exit_from_pc

        if not self.web:
            self.page.update()
        self.application_updates.start()

    def _on_data_change(self):
        # Invalidate even when Undo restores the same records as the last
        # render: controls may already reflect the intervening local action.
        self._task_render_signature = None
        self._task_data_generation += 1
        self.notification_service.data_changed()

    def _on_achievements_change(self, previous, current):
        if self._app_locked:
            return
        from .achievements import AchievementNotifications

        if not hasattr(self, "_achievement_notifications"):
            self._achievement_notifications = AchievementNotifications(self)
        self._achievement_notifications.show(previous, current)

    def _start_unlocked_app(self):
        self.notification_service.setup()
        self.notification_service.start()
        self.auto_update_service.start()
        self.update_tasks(self.show_start_screen)

    def _reset_root_view(self):
        """Сохраняет корневой View, к которому Flet привязывает сервисы."""
        self._stop_loading_game()
        self.wallpaper.clear_view(self.root_view)
        self.root_view.route = "/"
        self.root_view.padding = self.page_edge_padding
        self.root_view.bgcolor = ft.Colors.TRANSPARENT if self.libs.glass else self.BgColor
        self.root_view.decoration = (
            ft.BoxDecoration(gradient=glass_background(self.theme))
            if self.libs.glass else None
        )
        if self.web:
            self.screen_host = self.libs.host(
                expand=True,
                gradient=glass_background(self.theme) if self.libs.glass and not self.wallpaper.enabled else None,
                border_radius=20 if self.libs.glass else None,
            )
            self.root_view.controls = [self.screen_host]
            self.wallpaper.wrap_view(self.root_view)
        else:
            self.root_view.controls = []
        self.page.views[:] = [self.root_view]

    def show_app_lock(self):
        """Единственный доступный экран до проверки пароля приложения."""
        password = ft.TextField(
            label="Пароль приложения", password=True, can_reveal_password=True,
            autofocus=True, autocorrect=False, enable_suggestions=False,
            color=self.TxtColor, border_color=self.BorderColor,
            text_size=self.libs.text_size(14),
        )
        status = ft.Text(color=self.TxtColor, size=self.libs.text_size(13))
        unlock = self.libs.create_style_button("Войти", ft.Icons.LOCK_OPEN_ROUNDED)

        async def submit(e):
            if unlock.disabled or not self._app_locked:
                return
            unlock.disabled = password.disabled = True
            status.value = ""
            # Состояние проверки пароля меняется только внутри карточки входа.
            self._update_control(card)
            try:
                valid = await asyncio.to_thread(self.back2.verify_app_password, password.value)
            except (OSError, ValueError):
                valid = False
                status.value = "Не удалось проверить пароль. Попробуйте ещё раз."
            if valid:
                password.value = ""
                self._app_locked = False
                # Экран пароля не остаётся в истории навигации.
                if self.web:
                    self.screen_stack.clear()
                else:
                    self._reset_root_view()
                self._start_unlocked_app()
                return
            password.value = ""
            status.value = status.value or "Неверный пароль. Попробуйте ещё раз."
            unlock.disabled = password.disabled = False
            # Ошибка и доступность полей относятся к той же карточке.
            self._update_control(card)

        unlock.on_click = password.on_submit = submit
        card = self.libs.create_style_cont([
            ft.Icon(ft.Icons.LOCK_ROUNDED, color=self.TxtColor, size=36),
            ft.Text("Вход в приложение", color=self.TxtColor,
                    size=self.libs.text_size(22), weight=ft.FontWeight.W_600),
            password, unlock, status,
        ])
        body = ft.Container(content=card, alignment=ft.Alignment.CENTER, expand=True)
        if self.web:
            self._set_screen(body, reset=True)
        else:
            self.root_view.route = "/unlock"
            self.wallpaper.clear_view(self.root_view)
            self.root_view.controls = [body]
            self.wallpaper.wrap_view(self.root_view)
            self.page.views[:] = [self.root_view]
            self.page.update()

    def _apply_page_theme(self):
        """Применяет палитру к странице и сохраняет часто используемые цвета."""
        self.colors = get_theme_colors(self.theme, self.button_color)
        self.BorderColor = self.colors["BorderColor"]
        self.ContBgColor = self.colors["ContBgColor"]
        self.BgColor = self.colors["BgColor"]
        self.TxtColor = self.colors["TxtColor"]
        self.BtnColor = self.colors["BtnColor"]
        self.ProgressColor = self.colors["ProgressColor"]
        self.ProgressBgColor = self.colors["ProgressBgColor"]
        self.page.theme_mode = (
            ft.ThemeMode.DARK if self.theme.endswith("dark") else ft.ThemeMode.LIGHT
        )
        flet_theme = build_flet_theme(self.theme, self.button_color)
        settings = self.back2.read_settings()
        apply_typography(
            self.page, flet_theme, settings["font_family"], settings["font_size"]
        )
        self.page.theme = flet_theme
        self.page.dark_theme = flet_theme
        self.apply_dialog_animation_settings(update=False)
        self.page.bgcolor = self.BgColor
        self.wallpaper.configure(
            settings["animated_wallpaper"], settings["wallpaper_intensity"],
            self.colors["ProgressColor"], self.theme.endswith("dark"),
        )

    def apply_theme_style(self, theme_style, platform_brightness=None):
        """Сразу перестраивает интерфейс, не перезапуская фоновые сервисы."""
        self.theme_style = theme_style
        customization_settings = self.back2.read_settings()
        self.theme_effect = customization_settings["theme_effect"]
        self.action_panel_position = customization_settings["action_panel_position"]
        self.group_panel_position = customization_settings["group_panel_position"]
        self.icon_pack = customization_settings["icon_pack"]
        self.button_bg_mode = customization_settings["button_bg_mode"]
        self.button_custom_color = customization_settings["button_custom_color"]
        brightness = platform_brightness or self.page.platform_brightness
        self.theme = resolve_theme(theme_style, brightness, self.theme_effect)
        self.button_color = resolve_button_color(
            self.theme,
            self.button_bg_mode,
            self.button_custom_color,
        )
        self._apply_page_theme()

        self.utils.stop_execution_period_badges()
        self.utils = AuthWidgets(
            self.cloud,
            self.back,
            self.theme,
            page=self.page,
            web_store=self.web_store,
            icon_pack=self.icon_pack,
            button_color=self.button_color,
        )
        self.main_widgets = MainWidgets(
            self.theme,
            page=self.page,
            web_store=self.web_store,
            icon_pack=self.icon_pack,
            button_color=self.button_color,
        )
        self.utils2 = Utils2(
            self.cloud,
            self.back,
            self.theme,
            self.back2,
            on_theme_change=self.apply_theme_style,
            on_icon_pack_change=self.apply_icon_pack,
            on_button_color_change=self.apply_button_color,
            on_font_change=self.apply_font_settings,
            on_effect_change=self.apply_theme_effect,
            on_layout_change=self.apply_layout_settings,
            on_wallpaper_change=self.apply_wallpaper_settings,
            on_dialog_animations_change=self.apply_dialog_animation_settings,
            icon_pack=self.icon_pack,
            button_color=self.button_color,
        )
        self.libs = Fr_Libs(
            self.theme,
            self.phone,
            page=self.page,
            web=self.web,
            icon_pack=self.icon_pack,
            button_color=self.button_color,
        )

        self.main_cont, self.btns_cont, self.tasks_cont = (
            self.main_widgets.build_main_conts(self.page)
        )
        self.sets = self.back2.read_settings()
        self.status_border = self.sets["border"]
        self.border = self.main_widgets.build_status_border(self.status_border)
        self.main_cont.content.controls.append(self.border)

        self.screen_host = None
        self.screen_stack = []
        self._reset_root_view()
        self._settings_screens = {}
        self._groups_screen = None
        self._groups_column = None
        self.main_widgets.build_static_input(self)
        self.add_main_widgets()
        if self._app_locked:
            self.show_app_lock()
        else:
            self.show_groups()

    def _on_platform_brightness_change(self, event):
        """Переключает палитру вслед за светлой или тёмной темой устройства."""
        # В Flet 0.81.0 обработчик может получить как типизированный
        # PlatformBrightnessChangeEvent, так и обычный Event с полем data.
        brightness = getattr(event, "brightness", None)
        if brightness is None:
            brightness = getattr(event, "data", None)
        if isinstance(brightness, dict):
            brightness = brightness.get("brightness")
        brightness = brightness or self.page.platform_brightness

        next_theme = resolve_theme(self.theme_style, brightness, self.theme_effect)
        if next_theme != self.theme:
            self.apply_theme_style(self.theme_style, brightness)

    def apply_icon_pack(self, icon_pack):
        """Сразу перестраивает интерфейс с выбранным паком иконок."""
        self.icon_pack = icon_pack
        self.apply_theme_style(self.theme_style)

    def apply_button_color(self):
        """Сразу перестраивает интерфейс с выбранным акцентным цветом."""
        self.apply_theme_style(self.theme_style)

    def apply_font_settings(self):
        """Rebuild text and keep customization open for further adjustments."""
        self._refresh_customization()

    def apply_theme_effect(self):
        """Apply the material immediately and keep customization open."""
        self._refresh_customization()

    def apply_wallpaper_settings(self, intensity=None):
        """Change the wallpaper without rebuilding the current screen."""
        if intensity is not None:
            # Dragging must not read settings, rebuild particles or patch the page.
            self.wallpaper.set_intensity(intensity)
            return
        settings = self.back2.read_settings()
        self.wallpaper.configure(
            settings["animated_wallpaper"],
            settings["wallpaper_intensity"],
            self.colors["ProgressColor"], self.theme.endswith("dark"),
        )
        if self.screen_host is not None:
            self.screen_host.gradient = (
                glass_background(self.theme) if self.libs.glass and not self.wallpaper.enabled else None
            )
        self.page.update()

    def apply_dialog_animation_settings(self, *, update=True):
        enabled = self.back2.read_settings()["dialog_animations"]
        self._dialog_animations_enabled = enabled
        for theme in (self.page.theme, self.page.dark_theme):
            theme.page_transitions = ft.PageTransitionsTheme() if enabled else ft.PageTransitionsTheme(
                android=ft.PageTransitionTheme.NONE, ios=ft.PageTransitionTheme.NONE,
                windows=ft.PageTransitionTheme.NONE, macos=ft.PageTransitionTheme.NONE,
                linux=ft.PageTransitionTheme.NONE,
            )
        host = getattr(self, "screen_host", None)
        if self.web and host is not None and host.content is not None:
            body = host.content.content if isinstance(host.content, ft.AnimatedSwitcher) else host.content
            self._set_screen_content(body)
        if update:
            self.page.update()

    def apply_layout_settings(self):
        """Rebuild both panels and keep the current group and customization open."""
        self._refresh_customization()

    def _refresh_customization(self):
        group_id = self.current_group_id
        self.apply_theme_style(self.theme_style)
        if group_id is not None:
            self.current_group_id = group_id
            self.render_daily_repeat_tasks()
        self.open_settings()
        header, content, back = self.utils2.build_dialog_customization()
        self.open_modified_dialog2(header, content, back)

    def add_input(self, widget):
        """Функция для добавления виджета в контейнер для создания нового дела"""
        self.btns_cont.content.controls.append(widget)

    def add_main_widgets(self):
        """Добавляет созданные в ``Frontend.main`` виджеты на главную страницу."""
        floating = self.phone and self.libs.glass_mobile and self.action_panel_position == "bottom"
        if not floating:
            self.add_input(self.button_add_task)
        self.add_input(self.settings)
        self.add_input(self.auth_btn)
        self.add_input(self.today_btn)
        self.add_input(self.undo_btn)
        search_row = None
        if not self.phone:
            self.add_input(self.upd_btn)
            if self.action_panel_position in {"left", "right"}:
                self.search_field.width = None
                self.search_field.expand = True
                search_row = ft.Row([
                    self.search_btn, self.search_field, self.search_close_btn, self.filter_btn,
                ], spacing=5)
            else:
                self.add_input(self.search_btn)
                self.add_input(self.search_field)
                self.add_input(self.search_close_btn)
                self.add_input(self.filter_btn)
            self.add_input(self.upload_progress)
        actions = self.btns_cont.content
        progress = self.upload_progress_cont if self.phone else None
        if self.phone:
            self.btns_cont.content = ft.Column([actions, progress], spacing=0)
            labels = ["Настройки", "Аккаунт", "Сегодня", "Отмена"]
            if not floating:
                labels.insert(0, "Добавить")
            self.libs.style_glass_toolbar(self.btns_cont, actions, labels=labels)
        elif self.libs.glass_toolbar:
            self.libs.style_glass_toolbar_surface(self.btns_cont)

        if floating:
            body = ft.Column([
                self.task_overview,
                self.libs.build_glass_body(
                    self.tasks_cont, self.button_add_task, self.btns_cont, toolbar_actions=actions,
                    wrap_list=self._wrap_task_group_swipe),
            ], expand=True, horizontal_alignment=ft.CrossAxisAlignment.STRETCH)
        else:
            self.libs.configure_action_panel(
                self.btns_cont, actions, self.action_panel_position, progress=progress)
            task_area = self._wrap_task_group_swipe(self.tasks_cont) if self.phone else self.tasks_cont
            body = self.libs.dock_action_panel(
                ft.Column([self.task_overview, *([search_row] if search_row is not None else []),
                           task_area], expand=True,
                          horizontal_alignment=ft.CrossAxisAlignment.STRETCH),
                self.btns_cont, self.action_panel_position, scrollable=self.tasks_cont.content,
            )
        controls = ([self.group_tabs, body] if self.group_panel_position == "top"
                    else [body, self.group_tabs])
        self.main_cont.content = ft.Column(
            [*controls, self.border], spacing=10,
            horizontal_alignment=ft.CrossAxisAlignment.STRETCH,
        )

    def _refresh_undo_buttons(self):
        disabled = not self.back.can_undo()
        for button in (
            getattr(self, 'undo_btn', None),
            getattr(self, 'groups_undo_btn', None),
            getattr(getattr(self, 'daily_schedule', None), 'undo_button', None),
        ):
            if button is not None:
                button.disabled = disabled
                try:
                    # При точечном обновлении карточки панель больше не обходится:
                    # обновляем также стеклянную оболочку самой кнопки отмены.
                    self.libs.prepare(button)
                    button.update()
                except RuntimeError:
                    pass

    def undo_last_action(self, e=None, *, refresh_schedule=None):
        if not self._guard_attachment_quota(self.back.undo_last_action)():
            return
        self.cloud.alg_for_redact()
        self._settings_screens.clear()
        self._refresh_special_task_lists()
        groups = self.back.get_groups()
        if refresh_schedule is None and self.current_group_id != ALL_TASKS_GROUP_ID and not any(
            group['id'] == self.current_group_id for group in groups
        ):
            self.show_groups()
        else:
            if refresh_schedule is not None:
                self._ensure_current_group(groups)
            self._load_default_task_filter()
            self.render_daily_repeat_tasks()
            if not self.web or (self.screen_stack and self.screen_stack[-1] is self.main_cont):
                self._update_control(self.main_cont)
        self._refresh_group_management()
        if refresh_schedule is not None:
            refresh_schedule()

    async def show_offline_start_dialog(self):
        """Показывает предупреждение при запуске без интернета."""
        if self.cloud.connect:
            return
        await asyncio.sleep(0.2)
        await self.show_dropbox_offline_dialog()

    def _warn_dropbox_upload_unavailable(self):
        try:
            self.page.run_task(self.show_dropbox_offline_dialog)
        except RuntimeError:
            pass

    async def show_dropbox_offline_dialog(self):
        if (self.cloud.connect or self._dropbox_offline_dialog is not None
                or not self.back2.read_settings()["show_dropbox_offline_warning"]):
            return

        hide_warning = ft.Checkbox(label="Больше не показывать", value=False)

        def dismiss(_):
            self._dropbox_offline_dialog = None
            if hide_warning.value:
                self.back2.redact_setting("show_dropbox_offline_warning", False)

        ok = self.libs.create_style_button("OK")
        ok.on_click = lambda _: self.page.pop_dialog()
        dialog = self.libs.prepare(ft.AlertDialog(
            modal=True,
            scrollable=True,
            bgcolor=self.ContBgColor,
            title=self.libs.create_dialog_title("Нет подключения к Dropbox"),
            content=ft.Column([
                ft.Text("Изменения сохраняются локально. Проверьте подключение к интернету.",
                        color=self.TxtColor),
                hide_warning,
            ], tight=True, spacing=12, width=self.libs.width_dialogs),
            actions=[ok],
            actions_alignment=ft.MainAxisAlignment.END,
            on_dismiss=dismiss,
        ))
        self.page.show_dialog(dialog)
        self._dropbox_offline_dialog = dialog

    def show_start_screen(self):
        """Показывает нужный экран после запуска приложения."""
        if self._notes_dialog is not None:
            return
        self.show_groups()
        if not self.back2.read_settings()["notes_accepted"]:
            self.show_notes_agreement()
            return
        self._finish_start_screen()

    def show_notes_agreement(self):
        """Сохраняет согласие только после явного нажатия кнопки."""
        if self._notes_dialog is not None:
            return

        accepted = False

        def accept_notes(e):
            nonlocal accepted
            if accepted or self._notes_dialog is not dialog:
                return
            self.back2.redact_setting("notes_accepted", True)
            accepted = True
            self.page.pop_dialog()

        def dismiss_notes(e):
            if self._notes_dialog is not dialog:
                return
            self._notes_dialog = None
            # Закрытие модального окна на клиенте асинхронное. Новый View
            # открываем после on_dismiss, чтобы окно не оставалось под ним.
            if accepted:
                self._finish_start_screen()

        accept = self.libs.create_style_button("Согласен и продолжить")
        accept.on_click = accept_notes
        dialog = ft.AlertDialog(
            modal=True,
            scrollable=True,
            bgcolor=self.ContBgColor,
            title=self.libs.create_dialog_title("Примечания"),
            content=ft.Container(
                content=ft.Column([
                    ft.Text("Перед началом работы ознакомьтесь с примечаниями.",
                            color=self.TxtColor),
                    self.main_widgets.create_notes_text(),
                ], tight=True, spacing=16),
                width=self.libs.width_dialogs,
            ),
            actions=[accept],
            actions_alignment=ft.MainAxisAlignment.END,
            on_dismiss=dismiss_notes,
        )
        self._notes_dialog = dialog
        self.page.show_dialog(self.libs.prepare(dialog))

    def _finish_start_screen(self):
        """Продолжает обычный запуск после согласия с примечаниями."""
        if not self.cloud.check_user_data():
            self.open_auth_dialog()
        self.cloud.set_upload_unavailable_callback(self._warn_dropbox_upload_unavailable)
        self.page.run_task(self.show_offline_start_dialog)
        self.application_updates.allow_prompt()

    async def _apply_upload_indicator_state(self, is_uploading):
        """Обновляет индикатор фоновой загрузки на облако.

        Виджеты (upload_progress, search_btn) находятся внутри main_cont,
        который примонтирован в screen_host только пока открыт экран дел
        конкретной группы (не на экране выбора групп). Колбэк облака может
        сработать в любой момент из фонового потока, поэтому здесь нужно
        безопасно обрабатывать случай, когда контрола ещё нет на странице.
        """
        self.upload_progress.visible = is_uploading
        self.groups_progress.visible = is_uploading
        self.upload_progress_cont.visible = is_uploading
        self.groups_progress_cont.visible = is_uploading
        if self.phone:
            self.search_btn.text = "Поиск" if is_uploading else "Поиск дел"
            try:
                self.search_btn.update()
            except RuntimeError:
                pass
        try:
            (self.upload_progress_cont if self.phone else self.upload_progress).update()
        except RuntimeError:
            pass
        try:
            self.groups_progress_cont.update()
        except RuntimeError:
            pass

    def _set_upload_indicator(self, is_uploading):
        try:
            self.page.run_task(self._apply_upload_indicator_state, is_uploading)
        except Exception:
            pass

    def to_task_content(self, widget):
        """Функция для добавления виджета в контейнер с делами"""
        self.tasks_cont.content.controls.append(widget)

    def create_date_divider(self):
        """Создает разделитель между делами, созданными в разные дни.
        Цвет совпадает с цветом текста темы: белый на тёмной теме,
        чёрный на светлой."""
        return ft.Divider(color=self.libs.colors["SoftBorderColor"], thickness=1, height=16)

    async def open_search(self, e):
        """Функция для открытия поля поиска"""
        self.search_btn.visible = False
        self.search_field.visible = True
        self.search_close_btn.visible = True
        self._update_control(self.main_cont)
        await self.search_field.focus()

    def close_search(self, e):
        """Функция для закрытия поля поиска и сброса фильтрации"""
        self.search_field.value = ""
        self.apply_search_filter("")
        self.search_field.visible = False
        self.search_close_btn.visible = False
        self.search_btn.visible = True
        self._update_control(self.main_cont)

    def apply_search_filter(self, query):
        """Функция для применения фильтрации дел по названию"""
        query = (query or "").strip().lower()
        self.current_search = query
        for control in self.tasks_cont.content.controls:
            if isinstance(control, ft.Divider):
                control.visible = not query
            name = getattr(control, "data", None)
            if name is None:
                continue  # пропускаем spacer и прочие служебные виджеты
            control.visible = (query in name.lower()) if query else True
        self._refresh_task_overview()

    def _refresh_task_overview(self):
        """Обновляет счётчики по отображаемым карточкам без чтения хранилища."""
        cards = [c for c in self.tasks_cont.content.controls
                 if isinstance(getattr(c, "data", None), str)]
        total = len(cards)
        completed = sum(
            bool(control.value) for card in cards for control in card.content.controls
            if isinstance(control, ft.Checkbox)
        )
        shown = sum(bool(c.visible) for c in cards)
        if getattr(self, '_notes_group', False):
            self._refresh_notes_overview(total, shown)
            return
        self.task_summary.value = (
            f"Найдено: {shown} из {total}" if self.current_search else
            f"Выполнено {completed} из {total}  ·  Осталось {total - completed}"
            if total else "Всё начинается с первого дела"
        )
        self.task_progress.value = completed / total if total else 0
        show_counter = getattr(self, "show_completion_counter", True)
        self.task_summary.visible = show_counter or bool(self.current_search)
        self.task_progress.visible = show_counter and total > 0
        self.task_overview.visible = self.task_heading.visible or self.task_summary.visible
        self.empty_title.value = " Ничего не найдено" if self.current_search else " Здесь пока нет дел"
        self.empty_hint.value = (
            "Попробуйте другое название или очистите поиск."
            if self.current_search else "Добавьте первое дело — начните с самого простого."
        )
        self.empty_state.visible = shown == 0
        if self.empty_state not in self.tasks_cont.content.controls:
            self.tasks_cont.content.controls.append(self.empty_state)

    def filter_tasks(self, e):
        """Функция для поиска/фильтрации дел по названию"""
        self.apply_search_filter(e.control.value)
        self._update_control(self.main_cont)

    @staticmethod
    def _deadline_sort_value(task):
        """Возвращает дедлайн в сравнимом виде; пустые/битые даты идут в конец."""
        try:
            return datetime.strptime(task.get("deadline") or "", "%d-%m-%Y")
        except (TypeError, ValueError):
            return None

    def _sort_tasks(self, tasks):
        """Применяет основной и дополнительный фильтры к списку дел."""
        tasks = list(tasks)
        if self.current_sort in ("deadline_desc", "deadline_asc"):
            with_deadline = []
            without_deadline = []
            for task in tasks:
                deadline = self._deadline_sort_value(task)
                if deadline is None:
                    without_deadline.append(task)
                else:
                    with_deadline.append((deadline, task))
            with_deadline.sort(
                key=lambda item: item[0],
                reverse=self.current_sort == "deadline_desc",
            )
            tasks = [task for _, task in with_deadline] + without_deadline

        elif self.current_sort in ("priority_desc", "priority_asc"):
            priority_order = {
                "Неважно": 0,
                "Важно": 1,
                "Очень важно": 2,
            }
            tasks = sorted(
                tasks,
                key=lambda task: priority_order.get(task.get("priority"), 0),
                reverse=self.current_sort == "priority_desc",
            )

        elif self.current_sort in ("execution_period_asc", "execution_period_desc"):
            with_period = []
            without_period = []
            for task in tasks:
                bounds = execution_period_bounds(task) if task.get("info_type") == "execution_period" else None
                if bounds:
                    with_period.append((bounds[0], task))
                else:
                    without_period.append(task)
            with_period.sort(key=lambda item: item[0], reverse=self.current_sort == "execution_period_desc")
            tasks = [task for _, task in with_period] + without_period

        # Стабильная сортировка сохраняет порядок основного фильтра внутри
        # каждой из двух групп статусов.
        if self.current_status_sort == "incomplete_first":
            tasks.sort(key=lambda task: bool(task.get("status")))
        elif self.current_status_sort == "complete_first":
            tasks.sort(key=lambda task: not bool(task.get("status")))
        return tasks

    def _rebuild_sorted_tasks(self):
        """Перестраивает открытый список после выбора способа сортировки."""
        self.render_daily_repeat_tasks()
        self._update_control(self.main_cont)

    def _reorder_task_cards(self):
        """Меняет порядок готовых карточек, сохраняя обработчики и состояние.

        Исходный порядок берём из хранилища: при одинаковых ключах фильтра
        результат остаётся таким же, как после повторного открытия группы.
        """
        controls = self.tasks_cont.content.controls
        positions = [i for i, control in enumerate(controls)
                     if isinstance(getattr(control, "data", None), str)]
        cards = {controls[i].key: controls[i] for i in positions}
        tasks = self._sort_tasks(
            task for task in self.back.read_tasks()
            if self._task_group_is_visible(task.get("group", "default"))
            and isinstance(task.get("name"), str) and task["name"].strip()
        )
        if len(tasks) != len(positions) or any(task["id"] not in cards for task in tasks):
            # Например, фоновая синхронизация уже изменила состав группы.
            self.render_daily_repeat_tasks()
            return
        for position, task in zip(positions, tasks):
            controls[position] = cards[task["id"]]

    def _load_default_task_filter(self):
        """Выбирает фильтр группы, а при его отсутствии — общий."""
        self.sets = self.back2.read_settings()
        group_filter = (
            self.back.get_group_default_filter(self.current_group_id)
            if self.current_group_id not in (None, ALL_TASKS_GROUP_ID) else None
        )
        if group_filter is None:
            sort_mode = self.sets["default_task_sort"]
            status_sort = self.sets["default_task_status_sort"]
        else:
            sort_mode = self.back2._normalize_task_sort(group_filter["sort"])
            status_sort = self.back2._normalize_task_status_sort(group_filter["status_sort"])
        self.current_sort = None if sort_mode == "disabled" else sort_mode
        self.current_status_sort = None if status_sort == "disabled" else status_sort

    def apply_task_sort(self, sort_mode, status_sort=None):
        self.current_sort = sort_mode
        self.current_status_sort = status_sort
        self._rebuild_sorted_tasks()

    def open_task_filter_dialog(self, e=None):
        """Открывает экран комплексного фильтра в общем стиле приложения."""
        group_id = None if self.current_group_id == ALL_TASKS_GROUP_ID else self.current_group_id
        group_filter = self.back.get_group_default_filter(group_id)
        group_name = next(
            (group["name"] for group in self.back.get_groups() if group["id"] == group_id),
            "Все дела" if self.current_group_id == ALL_TASKS_GROUP_ID else "Без группы",
        )
        main_filter = ft.Dropdown(
            value=self.current_sort or "disabled",
            width=self.libs.width_dialogs * 0.95,
            options=[
                ft.dropdown.Option(key="disabled", text="Отключено"),
                ft.dropdown.Option(key="priority_desc", text="По важности - по убыванию"),
                ft.dropdown.Option(key="priority_asc", text="По важности - по возрастанию"),
                ft.dropdown.Option(key="deadline_desc", text="По дедлайну - по убыванию"),
                ft.dropdown.Option(key="deadline_asc", text="По дедлайну - по возрастанию"),
                ft.dropdown.Option(key="execution_period_asc", text="По периоду выполнения\n- по приближенности"),
                ft.dropdown.Option(key="execution_period_desc", text="По периоду выполнения\n- по удаленности"),
            ],
        )
        additional_filter = self.libs.create_task_status_filter(
            self.current_status_sort,
            width=self.libs.width_dialogs * 0.95,
        )

        def apply_filters(event=None):
            main_sort = None if main_filter.value == "disabled" else main_filter.value
            status_sort = (
                None
                if additional_filter.value == "disabled"
                else additional_filter.value
            )
            self.close_page()
            self.apply_task_sort(main_sort, status_sort)

        def apply_saved_default():
            self._load_default_task_filter()
            self.close_page()
            self._rebuild_sorted_tasks()

        def save_as_default(event=None):
            self.back2.redact_setting("default_task_sort", main_filter.value)
            self.back2.redact_setting(
                "default_task_status_sort", additional_filter.value
            )
            apply_saved_default()

        def reset_default(event=None):
            self.back2.redact_setting("default_task_sort", "disabled")
            self.back2.redact_setting("default_task_status_sort", "disabled")
            apply_saved_default()

        def save_for_group(event=None):
            if self.back.set_group_default_filter(
                group_id, main_filter.value, additional_filter.value
            ):
                self.cloud.alg_for_redact()
                apply_saved_default()

        def reset_for_group(event=None):
            if self.back.reset_group_default_filter(group_id):
                self.cloud.alg_for_redact()
                apply_saved_default()

        apply_button = self.libs.create_style_button("Применить")
        apply_button.on_click = apply_filters
        save_default_button = self.libs.create_style_button(
            "Сохранить общий фильтр", ft.Icons.SAVE_OUTLINED
        )
        save_default_button.on_click = save_as_default
        reset_default_button = self.libs.create_style_button(
            "Сбросить общий фильтр", ft.Icons.RESTART_ALT
        )
        reset_default_button.on_click = reset_default
        save_group_button = self.libs.create_style_button(
            "Сохранить для этой группы", ft.Icons.SAVE_OUTLINED
        )
        save_group_button.on_click = save_for_group
        save_group_button.disabled = group_id is None
        reset_group_button = self.libs.create_style_button(
            "Использовать общий фильтр", ft.Icons.RESTART_ALT
        )
        reset_group_button.on_click = reset_for_group
        reset_group_button.disabled = group_filter is None
        back_button = self.libs.create_style_button("Назад")

        header = self.libs.create_style_header("Фильтр дел")
        content = self.libs.create_style_cont(
            [
                ft.Text(
                    "Основной фильтр",
                    size=self.libs.text_size(16),
                    weight=ft.FontWeight.W_500,
                    color=self.TxtColor,
                ),
                main_filter,
                ft.Divider(color=self.BorderColor),
                ft.Text(
                    "Дополнительный фильтр",
                    size=self.libs.text_size(16),
                    weight=ft.FontWeight.W_500,
                    color=self.TxtColor,
                ),
                additional_filter,
                ft.Divider(color=self.BorderColor),
                ft.Text(
                    f"Группа: {group_name}. "
                    + ("Задан фильтр группы." if group_filter is not None else "Используется общий фильтр."),
                    size=self.libs.text_size(13),
                    color=self.TxtColor,
                ),
                ft.Row([save_group_button, reset_group_button], wrap=True),
                ft.Text(
                    "При открытии группы применяется её фильтр по умолчанию. "
                    "Если он не задан, применяется общий фильтр.",
                    size=self.libs.text_size(13),
                    color=self.TxtColor,
                ),
                ft.Row([save_default_button, reset_default_button], wrap=True),
                ft.Row([back_button, apply_button], wrap=True),
            ],
            framed=True,
        )
        self.open_page(header, content, back_button, "task-filter")

    def exit_from_pc(
        self,
        e: ft.KeyboardEvent,
    ):
        """Функция для выхода из последнего диалога на ПК"""
        if e.key == "Escape":
            self.close_page()
        elif e.key.upper() == "V" and (e.ctrl or e.meta) and not e.alt:
            root = self.screen_stack[-1] if self.web and self.screen_stack else self.page.views[-1]

            def find_editor(control):
                if isinstance(getattr(control, "data", None), AttachmentEditor):
                    return control.data
                children = list(getattr(control, "controls", None) or [])
                content = getattr(control, "content", None)
                if isinstance(content, ft.Control):
                    children.append(content)
                for child in children:
                    if isinstance(child, ft.Control) and child.visible:
                        editor = find_editor(child)
                        if editor is not None:
                            return editor
                return None

            editor = find_editor(root)
            if editor is not None:
                self.page.run_task(editor.paste, None, quiet=True)

    def _on_view_pop(self, e=None):
        self.close_page()

    def _update_control(self, control, *other_controls):
        """Отправляет один патч изменённых поддеревьев в web и нативных клиентах."""
        for subtree in (control, *other_controls):
            if not isinstance(subtree, (GlassHost, PlannerHost)):
                self.libs.prepare(subtree)
        try:
            if other_controls:
                self.page.update(control, *other_controls)
            else:
                control.update()
        except RuntimeError:
            if self.web:
                raise
            self.page.update()
        ft.context.disable_auto_update()

    def _update_screen_host(self):
        """Отправляет только изменение содержимого корневого экрана."""
        try:
            self.screen_host.update()
        except RuntimeError:
            # Во время начальной сборки host ещё не примонтирован.
            self.page.update()
        ft.context.disable_auto_update()

    def _set_screen(self, body, *, push=False, reset=False):
        """Переключает экран без маршрутов и лишних полных page.update()."""
        self._cancel_reordering()
        if reset:
            self.screen_stack = [body]
        elif push:
            if not self.screen_stack or self.screen_stack[-1] is not body:
                self.screen_stack.append(body)
        elif self.screen_stack:
            self.screen_stack[-1] = body
        else:
            self.screen_stack = [body]
        self._set_screen_content(body)
        self._update_screen_host()

    def _set_screen_content(self, body):
        """Keep browser navigation in one host, with optional fade transitions."""
        if body is not self._loading_widget:
            self._stop_loading_game()
        if self._dialog_animations_enabled:
            if isinstance(self.screen_host.content, ft.AnimatedSwitcher):
                self.screen_host.content.content = body
            else:
                self.screen_host.content = ft.AnimatedSwitcher(
                    content=body, expand=True,
                    transition=ft.AnimatedSwitcherTransition.FADE,
                    duration=220, reverse_duration=220,
                    switch_in_curve=ft.AnimationCurve.EASE_IN_OUT,
                    switch_out_curve=ft.AnimationCurve.EASE_IN_OUT,
                )
        else:
            self.screen_host.content = body

    def close_page(self, e=None):
        """Возвращает пользователя с текущей страницы на предыдущую."""
        self._stop_loading_game()
        self._cancel_reordering()
        if self._app_locked:
            return
        if not self.web:
            if len(self.page.views) > 1:
                self.page.views.pop()
                if self.page.views[-1].route == "/groups":
                    self.show_groups()
                    return
                if self.wallpaper.view_controls(self.page.views[-1]) == [self._groups_screen]:
                    self._refresh_group_management()
                asyncio.create_task(self.page.push_route(self.page.views[-1].route))
            self.page.update()
            ft.context.disable_auto_update()
            return
        if len(self.screen_stack) <= 1:
            return
        self.screen_stack.pop()
        if self.screen_stack[-1] is self._groups_screen:
            self._refresh_group_management()
        elif self.screen_stack[-1] is self.main_cont:
            self._ensure_current_group()
            self.render_daily_repeat_tasks()
        self._set_screen_content(self.screen_stack[-1])
        self._update_screen_host()

    def _refresh_special_task_lists(self):
        """Refresh special-task lists without pushing another settings screen."""
        if hasattr(self.utils2, 'cont_with_repeat_task'):
            self.utils2.cont_with_repeat_task.content.controls.clear()
            self.utils2.read_repeat_tasks_and_add_to_cont()
        if hasattr(self.utils2, 'cont_with_postponed_task'):
            self.utils2.cont_with_postponed_task.content.controls.clear()
            self.utils2.read_postponed_tasks_and_add_to_cont()

    @staticmethod
    def _normalize_picker_date(picker_value):
        """Восстанавливает локальную календарную дату из значения DatePicker."""
        if picker_value is None:
            return None

        if isinstance(picker_value, str):
            value = picker_value.strip()
            if not value:
                return None
            try:
                picker_value = datetime.fromisoformat(value.replace("Z", "+00:00"))
            except ValueError:
                try:
                    return date.fromisoformat(value[:10])
                except ValueError:
                    return None

        if isinstance(picker_value, datetime):
            if picker_value.tzinfo is not None:
                return picker_value.astimezone().date()

            # В Flet 0.81 веб/desktop-клиент может прислать локальную полночь
            # как UTC без tzinfo: для Алматы это 18:00 предыдущего дня.
            # Полночь без зоны уже является календарной датой и не переводится.
            if picker_value.time() != datetime.min.time():
                return picker_value.replace(tzinfo=timezone.utc).astimezone().date()
            return picker_value.date()

        if isinstance(picker_value, date):
            return picker_value
        return None

    def _picker_event_date(self, event):
        """Берёт исходную дату события, не полагаясь только на control.value."""
        event_value = getattr(event, "data", None)
        picked = self._normalize_picker_date(event_value)
        if picked is not None:
            return picked
        return self._normalize_picker_date(event.control.value)

    def _guard_attachment_quota(self, action):
        @wraps(action)
        def guarded(*args, **kwargs):
            try:
                return action(*args, **kwargs)
            except AttachmentQuotaError as error:
                self.libs.open_dialog("Лимит вложений", str(error), self.page)
                return False
        return guarded

    def _add_task_metadata_controls(self, dialog, metadata=None, deadline_as_days=False,
                                    *, task_id=None, attachment_section="tasks", seed_subtasks=None):
        """Adds the single-choice metadata picker and returns its current values."""
        creating = metadata is None and task_id is None
        metadata = metadata or {}
        deadline = metadata.get("deadline") or ""
        collapse_task = self.libs.add_task_collapse_control(dialog, metadata.get("collapse", False))
        reminder = self.libs.task_reminder_checkbox(metadata.get("reminder", False))
        deadline_days = metadata.get("deadline_days")
        if deadline_as_days and deadline_days in (None, "") and deadline:
            try:
                deadline_date = datetime.strptime(deadline, "%d-%m-%Y").date()
                deadline_days = max(1, (deadline_date - local_today(self.web, self.page)).days)
            except (TypeError, ValueError):
                deadline_days = ""
        priority = metadata.get("priority") or "Неважно"
        today = local_today(self.web, self.page)
        created_date = metadata.get("created_date") or today.strftime("%d-%m-%Y")
        kind = metadata.get("info_type") or (
            "deadline" if deadline or deadline_days not in (None, "") else
            "priority" if priority != "Неважно" else "created_date"
        )
        label = ft.Text("Выберите дополнительную информацию о деле", size=self.libs.text_size(16),
                        weight=ft.FontWeight.W_500, color=self.TxtColor)
        selector = self.libs.create_task_dropdown(value=kind, options=[
            ft.dropdown.Option(key="created_date", text="Дата создания дела"),
            ft.dropdown.Option(key="deadline", text="Дедлайн дела"),
            ft.dropdown.Option(key="priority", text="Важность дела"),
            ft.dropdown.Option(key="execution_period", text="Период выполнения"),
        ])
        deadline_field = ft.TextField(
                                      label="Дедлайн через (дней)" if deadline_as_days else "Дедлайн дела",
                                      value=str(deadline_days or "") if deadline_as_days else deadline,
                                      hint_text="Введите количество дней" if deadline_as_days else "Не выбран",
                                      read_only=not deadline_as_days,
                                      keyboard_type=ft.KeyboardType.NUMBER if deadline_as_days else ft.KeyboardType.TEXT,
                                      width=self.libs.width_dialogs * 0.95,
                                      visible=kind == "deadline")
        deadline_button = self.libs.create_style_button("Выбрать дату", ft.Icons.CALENDAR_MONTH)
        deadline_button.visible = kind == "deadline" and not deadline_as_days
        priority_dropdown = self.libs.create_task_dropdown(label="Важность дела", value=priority,
            options=[ft.dropdown.Option(key=value, text=value) for value in
                     ("Неважно", "Важно", "Очень важно")],
            visible=kind == "priority")
        priority_row = ft.Row([priority_dropdown], visible=priority_dropdown.visible)
        period = ExecutionPeriodEditor(self, metadata, visible=kind == "execution_period")

        def on_deadline_change(event):
            picked = self._picker_event_date(event)
            if picked:
                deadline_field.value = picked.strftime("%d-%m-%Y")
                # Выбор даты меняет только значение этого поля.
                self._update_control(deadline_field)

        picker = ft.DatePicker(current_date=today, on_change=on_deadline_change,
                               locale=ft.Locale("ru", "RU"))
        if picker not in self.page.overlay:
            self.page.overlay.append(picker)
        deadline_button.on_click = lambda _: (setattr(picker, "open", True), self.page.update())

        def update_visibility(event=None):
            deadline_field.visible = selector.value == "deadline"
            deadline_button.visible = selector.value == "deadline" and not deadline_as_days
            priority_dropdown.visible = selector.value == "priority"
            priority_row.visible = priority_dropdown.visible
            period.control.visible = selector.value == "execution_period"
            if creating:
                sync_important()
            # Переразметка видимых полей ограничена формой метаданных.
            self._update_control(dialog["Main Cont"])

        selector.on_select = update_visibility
        controls = dialog["Main Cont"].content.controls
        if creating:
            important_button, sync_important = self.libs.task_important_button(
                selector, priority_dropdown, update_visibility,
            )
            controls.insert(-1, ft.Row([important_button]))
        attachments = AttachmentEditor(
            self.libs, metadata.get("attachments"), back=self.back,
            task_id=task_id or metadata.get("id"), section=attachment_section,
        )
        attachments.refresh()
        subtasks = SubtaskList(self.libs, metadata.get("subtasks", seed_subtasks),
                               repeating=attachment_section == "repeat_tasks")
        controls.insert(-1, subtasks.control)
        controls[-1:-1] = self.libs.create_task_form_sections(
            [reminder, label, ft.Row([selector]), deadline_field, deadline_button, priority_row, period.control],
            attachments.control,
        )

        def values():
            selected = selector.value
            period_values = period.values() if selected == "execution_period" else {
                "execution_start": "", "execution_end": "",
            }
            if period_values is None:
                return None
            selected_deadline_days = ""
            if selected == "deadline" and deadline_as_days:
                try:
                    selected_deadline_days = int(deadline_field.value)
                    if not 1 <= selected_deadline_days <= 3650:
                        raise ValueError
                except (TypeError, ValueError):
                    deadline_field.label = "Введите число от 1 до 3650"
                    deadline_field.border_color = ft.Colors.RED
                    # Ошибка ввода не затрагивает остальные элементы страницы.
                    self._update_control(deadline_field)
                    return None
                deadline_field.label = "Дедлайн через (дней)"
                deadline_field.border_color = None
            return {
                "created_date": created_date,
                "deadline": (
                    deadline_field.value
                    if selected == "deadline" and not deadline_as_days
                    else ""
                ),
                "deadline_days": selected_deadline_days,
                "priority": priority_dropdown.value if selected == "priority" else "Неважно",
                "info_type": selected,
                **period_values,
                "attachments": attachments.values(),
                "subtasks": subtasks.items,
                "reminder": reminder.value,
                "collapse": should_collapse_task(dialog["entry_task"].value, collapse_task.value),
            }
        return values

    def open_page(self, header, content, cancel_button=None, route="dialog", *, width=None,
                  replace=False):
        """Открывает экран оптимизированно на сайте и через View на клиентах."""
        self._stop_loading_game()
        self._cancel_reordering()
        if cancel_button is not None:
            cancel_button.on_click = self.close_page
        back = getattr(header, "_nd_dialog_back", None)
        if back is not None:
            back.on_click = self.close_page
        body = self.libs.collection_widgets_fo_dialog(header, content, self.border, width=width)
        if self.web:
            self._set_screen(body, push=not replace)
        else:
            path = f"/{route}-{len(self.page.views) - int(replace)}"
            view = self.libs.view(route=path, controls=[body], padding=self.dialog_padding)
            if replace:
                self.page.views[-1] = view
            else:
                self.page.views.append(view)
            asyncio.create_task(self.page.push_route(path))
            self.page.update()
            ft.context.disable_auto_update()
        return body

    def _validate_text_length(self, entry, text=None, *, max_length=MAX_TEXT_LENGTH):
        entry.error = text_length_error(entry.value if text is None else text, max_length)
        if entry.error:
            self._update_control(entry)
            return False
        return True

    def add_task(self, e, name_task, status, new_task, repeat_task, group_id=None,
                 mark_as_daily_repeat=False, created_date=None, deadline=None,
                 priority='Неважно', info_type='created_date', *, task_id=None,
                 group_settings=None, attachments=None, subtasks=None, collapse=False,
                 reminder=False, execution_start=None, execution_end=None, refresh_parent=None):
        """Функция для добавления дела.

        mark_as_daily_repeat=True помечает создаваемое дело как ежедневное
        (повторяющееся) — используется при автодобавлении из
        check_and_add_repeat_task.
        refresh_parent обновляет экран расписания перед закрытием формы.
        """
        new_task = bool(new_task)
        if (new_task or repeat_task) and not self._validate_text_length(self.entry_task, name_task):
            return False
        if name_task.strip() == "":  # Проверка на непустое дело
            self.entry_task.label = "Вводите непустое дело"
            self.entry_task.border_color = ft.Colors.RED
            return False
        else:
            self.entry_task.hint_text = "Обязательно для заполнения"
            self.entry_task.label = "Название дела"
            self.entry_task.border_color = None

            target_group_id = group_id or (
                'default' if self.current_group_id == ALL_TASKS_GROUP_ID else self.current_group_id
            ) or 'default'
            if new_task or repeat_task:
                collapse = should_collapse_task(name_task, collapse)
            if new_task:
                id_ = self._guard_attachment_quota(self.back.saveB)(
                    name_task, target_group_id, created_date=created_date,
                    deadline=deadline, priority=priority, info_type=info_type,
                    attachments=attachments, subtasks=subtasks,
                    collapse=collapse, reminder=reminder,
                    execution_start=execution_start, execution_end=execution_end,
                )
                if id_ is False:
                    return False
                if refresh_parent is not None:
                    refresh_parent()
                self.close_dlg("f")  # Закрываем диалог
            elif repeat_task:
                id_ = self.back.saveB(name_task, target_group_id, is_repeat=mark_as_daily_repeat,
                                      created_date=created_date, deadline=deadline, priority=priority,
                                      info_type=info_type, execution_start=execution_start,
                                      execution_end=execution_end, attachments=attachments, subtasks=subtasks,
                                      collapse=collapse, reminder=reminder)
            else:
                id_ = task_id if task_id is not None else self.back.read_id(name_task)
            # Храним и ищем исходное название; переносы нужны только для показа.

            if new_task or repeat_task:
                self.cloud.alg_for_redact()
                self.back.delete_empty_lines()
                if new_task and refresh_parent is not None:
                    return True
                if not self._task_group_is_visible(target_group_id):
                    self.page.update()
                    return True

            if created_date is None and id_ and task_id is None:
                created_date = self.back.read_created_date(id_)

            if new_task or repeat_task:
                # Возврат из формы уже мог перестроить весь открытый список.
                if new_task and any(card.key == id_ for card in self.tasks_cont.content.controls):
                    return True

                if new_task and (self.current_sort or self.current_status_sort):
                    self._rebuild_sorted_tasks()
                    return True

                # Полная перестройка нужна только для небольших списков:
                # она позволяет сразу правильно расположить дело по датам.
                # Для больших списков добавляем только новый виджет, чтобы
                # добавление дела не перегружало интерфейс.
                tasks_in_group = sum(
                    1
                    for task_data in self.back.read_tasks()
                    if self._task_group_is_visible(task_data.get("group", "default"))
                )
                if tasks_in_group <= 10 and repeat_task:
                    self.render_daily_repeat_tasks()
                    # Перестроен только основной список и его счётчики.
                    self._update_control(self.main_cont)
                    return True

            row = self._create_main_task_row(
                name_task, status, id_, created_date=created_date, group_id=target_group_id,
                deadline=deadline, priority=priority, info_type=info_type,
                group_settings=group_settings,
                attachments=attachments, subtasks=subtasks,
                collapse=collapse,
                execution_start=execution_start, execution_end=execution_end,
            )
            self.to_task_content(row)
            self._refresh_task_overview()
            # Новая карточка, прогресс и счётчики находятся в main_cont.
            self._update_control(self.main_cont)
            return True

    def _create_main_task_row(self, name, status, task_id, **card_options):
        def on_deleted(row):
            controls = self.tasks_cont.content.controls
            if row in controls:
                controls.remove(row)
            self.apply_search_filter(self.current_search)
            self._update_control(self.main_cont)

        def on_saved(row, new_name):
            task = self.back.get_task(task_id)
            if task is not None:
                if self.current_sort or self.current_status_sort:
                    self.close_page()
                    self.cloud.alg_for_redact()
                    self._rebuild_sorted_tasks()
                    return
                controls = self.tasks_cont.content.controls
                if row in controls:
                    controls[controls.index(row)] = self._create_main_task_row(
                        new_name, task.get("status", False), task_id,
                        created_date=task.get("created_date"), group_id=task.get("group", "default"),
                        deadline=task.get("deadline", ""), priority=task.get("priority", "Неважно"),
                        info_type=task.get("info_type", "created_date"),
                        execution_start=task.get("execution_start"), execution_end=task.get("execution_end"),
                        attachments=task.get("attachments"), subtasks=task.get("subtasks"), collapse=task.get("collapse", False),
                    )
                    self.apply_search_filter(self.current_search)
            self.close_page()
            self.cloud.alg_for_redact()
            self.page.update()

        row, task_text, checkbox = self._create_task_card(
            name, status, task_id, on_saved=on_saved, on_deleted=on_deleted, **card_options,
        )
        row.data = name  # Поиск не зависит от переносов для отображения.
        row.key = task_id
        if self.current_search:
            row.visible = self.current_search in name.lower()
        self._bind_record_reordering(row)

        def save_status_and_refresh(event):
            self.utils.on_change_checkbox(event, task_id, checkbox.value, row, task_text, update=False)
            if self.current_status_sort:
                self._reorder_task_cards()
            self._refresh_task_overview()
            if self.current_status_sort:
                self._update_control(self.main_cont)
            else:
                self._update_control(row, self.task_overview)

        def handle_completion(event):
            items = card_options.get("subtasks")
            if not items:
                return save_status_and_refresh(event)

            def save():
                save_status_and_refresh(event)
                self._rebuild_sorted_tasks()

            confirm_completion(self.libs, checkbox, items, save)

        checkbox.on_change = handle_completion
        return row

    def _create_task_card(self, name, status, task_id, *, on_saved, on_deleted,
                          before_open=None, interactive=True, subtasks=None, refresh_subtasks=None, **card_options):
        async def copy_task_name(_):
            current_name = self.back.read_name(task_id)
            if current_name is None:
                return
            try:
                await clipboard(self.page).set(current_name)
            except Exception:
                self.libs.open_dialog(
                    "Копирование дела", "Не удалось скопировать название дела в буфер обмена.", self.page,
                )

        def make_task_repeating(_):
            task = self.back.get_task(task_id)
            if task is not None:
                if before_open is not None:
                    before_open()
                self.open_repeat_dialog(
                    name=self.back.read_name(task_id), group_id=task.get("group", "default"),
                    subtasks=task.get("subtasks"),
                )

        row, delete, edit, task_text, checkbox = self.utils.create_row_with_task(
            self.back.auto_add_new_string(name), status, task_id,
            on_copy=copy_task_name, on_repeat=make_task_repeating, interactive=interactive,
            **card_options,
        )

        if interactive and subtasks and not card_options.get("compact"):
            def save_steps(items):
                if self.back.update_subtasks("tasks", task_id, items):
                    if refresh_subtasks:
                        refresh_subtasks()
                    elif not items or (checkbox.value and any(not item["completed"] for item in items)):
                        self._rebuild_sorted_tasks()
                    else:
                        subtasks[:] = items
                        self._update_control(row)
                    self.cloud.alg_for_redact()

            checklist = SubtaskList(self.libs, subtasks, on_change=save_steps, task_id=task_id)
            row.content = ft.Column([row.content, checklist.control], tight=True, spacing=4)

        if interactive:
            async def delete_task(_):
                self.back.kill_taskB(task_id)
                self.back.delete_empty_lines()
                on_deleted(row)
                self.cloud.alg_for_redact()

            def edit_task(_):
                task = self.back.get_task(task_id)
                if task is not None:
                    if before_open is not None:
                        before_open()
                    self._open_task_editor(task, lambda new_name: on_saved(row, new_name))

            delete.on_click = lambda event: self.page.run_task(delete_task, event)
            edit.on_click = edit_task
        return row, task_text, checkbox

    def _open_task_editor(self, task, on_saved):
        form = self.libs.widgets_for_ask_task(
            "Введите новое название дела", "Изменить дело", "Редактирование дела",
        )
        entry = form["entry_task"]
        entry.value = str(task.get("name", "")).replace("{N}", "\n")
        self.libs.update_text_counter(entry)
        metadata_values = self._add_task_metadata_controls(form, task)

        @self._guard_attachment_quota
        def save(_=None):
            if not self._validate_text_length(entry):
                return
            metadata = metadata_values()
            if metadata is not None and self.back.redact_taskB(task["id"], entry.value, metadata) is not False:
                on_saved(entry.value)

        form["btn_create_task"].on_click = entry.on_submit = save
        self.open_modified_dialog(form["Header"], form["Main Cont"], form["cancel"])

    def close_dlg(self, e):
        self.entry_task.label = ""
        self.entry_task.hint_text = "Обязательно для заполнения"
        self.close_page()

    def open_modified_dialog(self, cont_title, cont_actions, button_for_cancel):
        """Функция для открытия диалога для редактирования дела"""
        self.modified_dialog = self.open_page(
            cont_title, cont_actions, button_for_cancel
        )

    def open_modified_dialog2(self, cont_title, cont_actions, button_for_cancel):
        """Функция для открытия диалога для редактирования дела"""
        self.modified_dialog2 = self.open_page(
            cont_title, cont_actions, button_for_cancel, "dialog-2"
        )

    def open_modified_dialog3(self, cont_title, cont_actions, button_for_cancel):
        """Функция для открытия диалога третьего уровня
        (например, добавление ежедневного дела из окна 'Особые дела')"""
        self.modified_dialog3 = self.open_page(
            cont_title, cont_actions, button_for_cancel, "dialog-3"
        )

    def open_auth_dialog(self):
        """Функция для открытия диалога авторизации"""

        widgets = self.utils.build_widgets_for_login(
            self.page, lambda: self.update_tasks(self.show_groups), self.login
        )
        btn_login = widgets["Login_act"]
        btn_register = widgets["Register_act"]
        widgets["Leaderboard"].on_click = self.open_leaderboard
        login = widgets["Login"]
        password = widgets["Password"]
        cancel = widgets["Cancel"]

        cancel.on_click = self.close_page
        btn_login.on_click = lambda _: self.login(login.value, password.value)
        btn_register.on_click = lambda _: self.register(login.value, password.value)

        self.open_modified_dialog(widgets["Header_cont"], widgets["Main_cont"], cancel)

    def open_settings(self):
        """Функция для открытия окна настроек.
        Главный экран содержит только кнопки-категории,
        по нажатию на каждую открывается свой диалог с настройками."""
        group_id = None if self.current_group_id == ALL_TASKS_GROUP_ID else self.current_group_id
        cached = self._settings_screens.get(group_id) if self.web else None
        if cached is not None:
            screen, self.settings_cont, only_current_group = cached
            only_current_group.value = False
            self._set_screen(screen, push=True)
            return

        self.settings_cont, a, primechanya, dialogs = (
            self.utils2.build_widgets_for_settings(
                self.update_and_show_groups,
                self.open_repeat_dialog,
                self.open_postponed_dialog,
                self.page,
                self.notification_service.reload_settings,
                self.notification_service.request_battery_optimization_exemption,
                group_id,
                self.render_daily_repeat_tasks,
            )
        )

        # Назначаем обработчики до монтирования экрана. Иначе веб-клиент
        # сначала получает кнопки без on_click, и они начинают работать
        # только после следующего случайного обновления интерфейса.
        special = dialogs["special"]
        self.utils2.on_edit_repeat = self.open_edit_repeat_dialog
        self.utils2.on_edit_postponed = self.open_edit_postponed_dialog
        special["button"].on_click = lambda e: self.open_special_tasks()
        dialogs["schedule"]["button"].on_click = lambda e: self.open_schedule()
        dialogs["achievements"]["button"].on_click = lambda e: self.open_achievements()
        dialogs["leaderboard"]["button"].on_click = self.open_leaderboard
        dialogs["loading_game"]["button"].on_click = lambda e: self.open_loading_game()

        # «Управление делами» и «Общие настройки» теперь ExpansionTile:
        # их содержимое уже встроено в окно настроек, on_click не нужен.

        async def open_security(e):
            header, content, back, load = self.utils2.build_dialog_security(self.page)
            self.open_modified_dialog2(header, content, back)
            await load()

        dialogs["security"]["button"].on_click = open_security

        """Кастомизация"""
        customization = dialogs["customization"]
        customization["button"].on_click = lambda e: self.open_modified_dialog2(
            *customization["build"](),
        )

        """Уведомления"""
        notifications = dialogs["notifications"]
        notifications["button"].on_click = lambda e: self.open_modified_dialog2(
            *notifications["build"](),
        )

        """Примечания"""
        h, m, n = self.main_widgets.dialog_for_primechanya()
        primechanya.on_click = lambda e: self.open_modified_dialog2(h, m, n)

        """Основное окно (только кнопки)"""
        self.open_modified_dialog(
            self.libs.create_style_header(
            'Настройки'),
            self.settings_cont,
            a,
        )
        if self.web:
            self._settings_screens[group_id] = (
                self.modified_dialog, self.settings_cont,
                self.utils2.only_current_group_checkbox,
            )

    def open_leaderboard(self, _=None):
        from .leaderboard import LeaderboardView
        view = LeaderboardView(self)
        self.open_modified_dialog2(view.header, view.content, view.back)
        view.screen = self.modified_dialog2
        self.page.run_task(view.load)

    def open_achievements(self):
        from .achievements import AchievementsView

        self.achievements_view = AchievementsView(self)
        self.open_modified_dialog2(
            self.achievements_view.header, self.achievements_view.content,
            self.achievements_view.back,
        )

    def open_schedule(self):
        self.open_modified_dialog2(*self.utils2.build_dialog_schedules(
            self.open_day_schedule, self.open_month_schedule,
        ))

    def open_day_schedule(self, *, back_tooltip="Назад к расписаниям", day=None, group_id="",
                          status_sort=None, replace=False):
        from .daily_schedule import DailyTaskSchedule

        self.daily_schedule = DailyTaskSchedule(
            self, back_tooltip=back_tooltip, day=day, group_id=group_id, status_sort=status_sort,
        )
        self.open_page(
            self.daily_schedule.header, self.daily_schedule.screen_content,
            self.daily_schedule.back, "schedule-day", width=self.daily_schedule.width, replace=replace,
        )

    def open_month_schedule(self, *, back_tooltip="Назад к расписаниям", day=None, group_id="",
                            status_sort=None, replace=False):
        from .schedule import TaskSchedule

        self.task_schedule = TaskSchedule(
            self, back_tooltip=back_tooltip, day=day, group_id=group_id, status_sort=status_sort,
        )
        self.open_page(
            self.task_schedule.header, self.task_schedule.content,
            self.task_schedule.back, "schedule", width=self.task_schedule.width, replace=replace,
        )

    def _open_special_task_info(self, repeating):
        build_info = (
            self.main_widgets.dialog_for_info_repeat if repeating
            else self.main_widgets.dialog_for_info_postponed
        )
        self.open_modified_dialog3(*build_info())

    def open_special_tasks(self):
        self.utils2.on_edit_repeat = self.open_edit_repeat_dialog
        self.utils2.on_edit_postponed = self.open_edit_postponed_dialog
        self.open_modified_dialog2(*self.utils2.build_dialog_special_tasks(
            self.open_repeat_dialog, self.open_postponed_dialog, self.page,
            self.open_special_task_list,
            lambda: self._open_special_task_info(True),
            lambda: self._open_special_task_info(False),
        ))

    def open_special_task_list(self, repeating):
        self.open_modified_dialog3(*self.utils2.build_dialog_special_task_list(
            repeating,
            self.open_repeat_dialog if repeating else self.open_postponed_dialog,
            lambda: self._open_special_task_info(repeating),
            self.page,
        ))

    def create_group_dropdown(self):
        groups = [g for g in self.back.get_groups() if g['type'] == 'tasks']
        if not any(group["id"] == 'default' for group in groups):
            groups.insert(0, {"name": "Без группы", "id": "default"})
        value = self.current_group_id if any(group["id"] == self.current_group_id for group in groups) else 'default'
        return self.libs.create_task_dropdown(
            label="Группа дел",
            value=value,
            options=[
                ft.dropdown.Option(key=group["id"], text=group["name"])
                for group in groups
            ],
        )

    def _show_task_schedule_error(self, dialog, control):
        """Раскрывает настройки, чтобы ошибка не оставалась в скрытом поле."""
        section = dialog["schedule_settings"]
        tile = section if isinstance(section, ft.ExpansionTile) else section.content
        if not tile.expanded:
            tile.expanded = True
            self._update_control(section)
        else:
            self._update_control(control)

    def _repeat_weekday_values(self, dialog, value=1):
        """Заполняет дни недели и возвращает проверку выбранных дней."""
        checks = dialog["weekday_checks"]
        error = dialog["weekday_error"]
        selected = normalize_weekdays(value)

        def clear_error(_):
            if error.visible:
                error.visible = False
                self._update_control(error)

        for checkbox in checks:
            checkbox.value = checkbox.data in selected
            checkbox.on_change = clear_error

        def read_weekdays():
            days = [checkbox.data for checkbox in checks if checkbox.value]
            if not days:
                error.visible = True
                self._show_task_schedule_error(dialog, dialog["weekday_picker"])
                return None
            return days

        return read_weekdays

    def open_repeat_dialog(self, *, name="", group_id=None, subtasks=None):
        """Функция для открытия диалога с запросом имени повторяющегося дела
        и его периодичности: ежедневно, еженедельно (дни недели),
        ежемесячно (число месяца 1-31), ежегодно (дата) или свой интервал
        (число дней от 1 до 367)."""
        dialog = self.libs.widgets_for_ask_task(
            "Введите повторяющееся дело",
            "Добавить повторяющееся дело",
            "Новое повторяющееся дело",
            with_interval=True,
        )

        btn_create_repeat = dialog["btn_create_task"]
        entry_task_rep = dialog["entry_task"]
        entry_task_rep.value = name
        self.libs.update_text_counter(entry_task_rep)
        repeat_type_dd = dialog["repeat_type_dd"]
        entry_interval_rep = dialog["entry_interval"]
        weekday_picker = dialog["weekday_picker"]
        weekday_values = self._repeat_weekday_values(dialog)
        month_day_entry = dialog["month_day_entry"]
        year_date_button = dialog["year_date_button"]
        year_date_field = dialog["year_date_field"]
        group_dropdown = self.create_group_dropdown()
        if group_id is not None:
            group_dropdown.value = group_id
        main_cont = dialog["Main Cont"]
        section = dialog["schedule_settings"]
        tile = section if isinstance(section, ft.ExpansionTile) else section.content
        tile.controls[0].controls.insert(0, ft.Row([group_dropdown]))
        metadata_values = self._add_task_metadata_controls(
            dialog, deadline_as_days=True, attachment_section="repeat_tasks", seed_subtasks=subtasks,
        )

        def on_year_date_change(e):
            picker_value = self._picker_event_date(e)
            if picker_value is not None:
                year_date_field.value = picker_value.strftime("%d-%m")
                year_date_field.label = "Выбранная дата"
                year_date_field.border_color = None
            # После DatePicker обновляется только поле выбранной даты.
            self._update_control(year_date_field)


        self.page.locale_configuration = ft.LocaleConfiguration(
           supported_locales=[ft.Locale("ru", "RU")],
            current_locale=ft.Locale("ru", "RU"),
)
        year_picker = ft.DatePicker(
            first_date=date(local_today(self.web, self.page).year, 1, 1),
            current_date=local_today(self.web, self.page),
            value=local_today(self.web, self.page),
            help_text="Выберите дату повторения",
            field_label_text="Выбранная дата",
            confirm_text="Выбрать",
            cancel_text="Отмена",
            on_change=on_year_date_change,
            locale=ft.Locale("ru", "RU")
        )
        if year_picker not in self.page.overlay:
            self.page.overlay.append(year_picker)

        def open_year_picker(e):
            year_picker.open = True
            self.page.update()

        year_date_button.on_click = open_year_picker

        def update_repeat_widgets(e=None, *, update=True):
            """Показывает набор виджетов, соответствующий выбранной
            периодичности повторения, и скрывает остальные."""
            repeat_type = repeat_type_dd.value
            entry_interval_rep.visible = repeat_type == "custom"
            weekday_picker.visible = repeat_type == "week"
            month_day_entry.visible = repeat_type == "month"
            year_date_button.visible = repeat_type == "year"
            year_date_field.visible = repeat_type == "year"
            # Меняется раскладка формы; при первоначальной сборке она ещё не смонтирована.
            if update:
                self._update_control(main_cont)

        repeat_type_dd.on_select = update_repeat_widgets
        update_repeat_widgets(update=False)
        # Новые DatePicker в overlay и локаль относятся к Page: подготовка
        # диалога сохраняет полный апдейт, последующие выборы меняют только форму.
        self.page.update()

        @self._guard_attachment_quota
        def create_repeat(_):
            if not self._validate_text_length(entry_task_rep):
                return
            repeat_type = repeat_type_dd.value

            if repeat_type == "custom":
                try:
                    interval = int(entry_interval_rep.value)
                    if not (1 <= interval <= 367):
                        raise ValueError
                except (TypeError, ValueError):
                    entry_interval_rep.label = "Введите число от 1 до 367"
                    entry_interval_rep.border_color = ft.Colors.RED
                    self._show_task_schedule_error(dialog, entry_interval_rep)
                    return
                entry_interval_rep.label = "Повторять через (дней)"
                entry_interval_rep.border_color = None
                backend_type, backend_value = "day", interval

            elif repeat_type == "week":
                backend_type, backend_value = "week", weekday_values()
                if backend_value is None:
                    return

            elif repeat_type == "month":
                try:
                    month_day = int(month_day_entry.value)
                    if not (1 <= month_day <= 31):
                        raise ValueError
                except (TypeError, ValueError):
                    month_day_entry.label = "Введите число от 1 до 31"
                    month_day_entry.border_color = ft.Colors.RED
                    self._show_task_schedule_error(dialog, month_day_entry)
                    return
                month_day_entry.label = "Число месяца"
                month_day_entry.border_color = None
                backend_type, backend_value = "month", month_day

            elif repeat_type == "year":
                if not year_date_field.value:
                    year_date_field.label = "Сначала выберите дату"
                    year_date_field.border_color = ft.Colors.RED
                    self._show_task_schedule_error(dialog, year_date_field)
                    return
                year_date_field.label = "Выбранная дата"
                year_date_field.border_color = None
                backend_type, backend_value = "year", year_date_field.value

            else:
                backend_type, backend_value = "day", 1

            group_id = group_dropdown.value or 'default'
            metadata = metadata_values()
            if metadata is None:
                return
            task_id = self.back2.create_repeat_task(entry_task_rep.value, backend_type, backend_value, group_id, metadata)
            if hasattr(self.utils2, "cont_with_repeat_task"):
                self.utils2.add_to_cont_with_repeat_task(
                    entry_task_rep.value, backend_type, backend_value, group_id, task_id, metadata
                )
            self.close_page()

        btn_create_repeat.on_click = create_repeat
        entry_task_rep.on_submit = create_repeat
        entry_interval_rep.on_submit = create_repeat
        month_day_entry.on_submit = create_repeat

        nazad = dialog["cancel"]
        title_cont = dialog["Header"]

        """Открывается на третьем уровне, т.к. второй занят окном 'Особые дела'"""
        self.open_modified_dialog3(title_cont, main_cont, nazad)

    def _postponed_schedule(self, dialog, group, date_field, date_button, metadata_values, metadata=None):
        previous = (metadata or {}).get("appearance_time") or ""

        def change(_):
            nonlocal previous
            field.error = None
            previous = format_clock_field(self, field, previous)

        field = ft.TextField(
            label="Время появления (необязательно)", hint_text="ЧЧ:ММ",
            value=previous, data="appearance_time", max_length=5,
            width=self.libs.width_dialogs * 0.95, keyboard_type=ft.KeyboardType.NUMBER,
            input_filter=ft.InputFilter(regex_string="[0-9:]"), on_change=change,
        )
        dialog["schedule_settings"] = self.libs.create_task_form_section(
            ft.Icons.CALENDAR_MONTH_ROUNDED, "Настройки появления",
            [ft.Row([group]), date_field, date_button, field],
        )

        def values():
            value = field.value or ""
            if not self.back2.valid_appearance_time(value):
                field.error = "Введите время от 00:00 до 23:59"
                self._show_task_schedule_error(dialog, field)
                return None
            result = metadata_values()
            if result is not None:
                result["appearance_time"] = value
            return result

        return values

    def open_postponed_dialog(self):
        """Открывает диалог создания отложенного дела с выбором даты через календарь."""
        dialog = self.libs.widgets_for_ask_task(
            "Введите отложенное дело",
            "Добавить отложенное дело",
            "Новое отложенное дело",
        )

        btn_create_postponed = dialog["btn_create_task"]
        entry_task_post = dialog["entry_task"]
        main_cont = dialog["Main Cont"]
        title_cont = dialog["Header"]
        nazad = dialog["cancel"]
        group_dropdown = self.create_group_dropdown()
        metadata_values = self._add_task_metadata_controls(
            dialog, deadline_as_days=True, attachment_section="postponed",
        )

        date_field = ft.TextField(
            label="Дата добавления",
            hint_text="Выберите дату в календаре",
            width=self.libs.width_dialogs * 0.95,
            read_only=True,
        )
        date_button = self.libs.create_style_button("Выбрать дату", ft.Icons.CALENDAR_MONTH)

        def on_date_change(e):
            picker_value = self._picker_event_date(e)
            if picker_value is not None:
                date_field.value = picker_value.strftime("%d-%m-%Y")
                date_field.label = "Дата добавления"
                date_field.border_color = None
            # Выбранная дата отображается в одном поле формы.
            self._update_control(date_field)

        self.page.locale_configuration = ft.LocaleConfiguration(
            supported_locales=[ft.Locale("ru", "RU"), ft.Locale("en", "GB")],
            current_locale=ft.Locale("ru", "RU"),
        )
        picker = ft.DatePicker(
            first_date=local_today(self.web, self.page),
            current_date=local_today(self.web, self.page),
            value=local_today(self.web, self.page),
            help_text="Выберите дату дела",
            field_label_text="Дата добавления",
            confirm_text="Выбрать",
            cancel_text="Отмена",
            on_change=on_date_change,
            locale = ft.Locale("ru", "RU"),
        )
        if picker not in self.page.overlay:
            self.page.overlay.append(picker)

        def open_picker(e):
            picker.open = True
            self.page.update()

        date_button.on_click = open_picker
        metadata_values = self._postponed_schedule(
            dialog, group_dropdown, date_field, date_button, metadata_values,
        )
        main_cont.content.controls.insert(4, dialog["schedule_settings"])

        @self._guard_attachment_quota
        def create_postponed(_):
            if not self._validate_text_length(entry_task_post):
                return
            if not date_field.value:
                date_field.label = "Сначала выберите дату"
                date_field.border_color = ft.Colors.RED
                self._show_task_schedule_error(dialog, date_field)
                return

            metadata = metadata_values()
            if metadata is None:
                return
            created = self.back2.create_postponed_task(
                entry_task_post.value,
                date_field.value,
                group_dropdown.value or 'default',
                metadata,
            )
            if not created:
                date_field.label = "Некорректная дата"
                date_field.border_color = ft.Colors.RED
                self._show_task_schedule_error(dialog, date_field)
                return

            self.utils2.add_to_cont_with_postponed_task(
                entry_task_post.value,
                date_field.value,
                group_dropdown.value or 'default',
                created,
                metadata,
            )
            self.close_page()

        btn_create_postponed.on_click = create_postponed
        entry_task_post.on_submit = create_postponed
        self.open_modified_dialog3(title_cont, main_cont, nazad)

    def open_edit_repeat_dialog(self, task, repeat_type, repeat_value, group_id, task_id, metadata=None):
        """Открывает форму редактирования с теми же полями, что и добавление."""
        dialog = self.libs.widgets_for_ask_task(
            "Измените повторяющееся дело", "Сохранить",
            "Редактировать повторяющееся дело", with_interval=True,
        )
        entry = dialog["entry_task"]
        entry.value = task.replace('{N}', '\n')
        self.libs.update_text_counter(entry)
        repeat_type_dd = dialog["repeat_type_dd"]
        entry_interval = dialog["entry_interval"]
        weekday_picker = dialog["weekday_picker"]
        weekday_values = self._repeat_weekday_values(
            dialog, repeat_value if repeat_type == "week" else 1,
        )
        month_day_entry = dialog["month_day_entry"]
        year_date_button = dialog["year_date_button"]
        year_date_field = dialog["year_date_field"]
        group_dropdown = self.create_group_dropdown()
        group_dropdown.value = group_id
        section = dialog["schedule_settings"]
        tile = section if isinstance(section, ft.ExpansionTile) else section.content
        tile.controls[0].controls.insert(0, ft.Row([group_dropdown]))
        metadata_values = self._add_task_metadata_controls(
            dialog, metadata, deadline_as_days=True,
            task_id=task_id, attachment_section="repeat_tasks",
        )

        # В хранилище ежедневное правило и свой интервал используют тип day.
        # В интерфейсе для интервала показываем отдельную опцию custom.
        ui_repeat_type = "custom" if repeat_type == "day" and int(repeat_value) != 1 else repeat_type
        repeat_type_dd.value = ui_repeat_type
        if ui_repeat_type == "custom":
            entry_interval.value = str(repeat_value)
        elif ui_repeat_type == "month":
            month_day_entry.value = str(repeat_value)
        elif ui_repeat_type == "year":
            year_date_field.value = str(repeat_value)

        def on_year_date_change(e):
            picker_value = self._picker_event_date(e)
            if picker_value is not None:
                year_date_field.value = picker_value.strftime("%d-%m")
                year_date_field.border_color = None
            # Редактор правила меняет только поле годовой даты.
            self._update_control(year_date_field)

        year_picker = ft.DatePicker(
            first_date=date(local_today(self.web, self.page).year, 1, 1), current_date=local_today(self.web, self.page), value=local_today(self.web, self.page),
            help_text="Выберите дату повторения", field_label_text="Выбранная дата",
            confirm_text="Выбрать", cancel_text="Отмена", on_change=on_year_date_change,
        )
        if year_picker not in self.page.overlay:
            self.page.overlay.append(year_picker)
        year_date_button.on_click = lambda _: (setattr(year_picker, "open", True), self.page.update())

        def update_repeat_widgets(e=None, *, update=True):
            selected = repeat_type_dd.value
            entry_interval.visible = selected == "custom"
            weekday_picker.visible = selected == "week"
            month_day_entry.visible = selected == "month"
            year_date_button.visible = selected == "year"
            year_date_field.visible = selected == "year"
            # Переразметка ограничена формой редактирования правила.
            if update:
                self._update_control(dialog["Main Cont"])

        repeat_type_dd.on_select = update_repeat_widgets
        update_repeat_widgets(update=False)
        # Регистрацию новых DatePicker в overlay оставляем полному апдейту.
        self.page.update()

        @self._guard_attachment_quota
        def save(_):
            if not self._validate_text_length(entry):
                return
            selected = repeat_type_dd.value
            if selected == "custom":
                try:
                    backend_type, backend_value = "day", int(entry_interval.value)
                    if not 1 <= backend_value <= 367:
                        raise ValueError
                except (TypeError, ValueError):
                    entry_interval.label, entry_interval.border_color = "Введите число от 1 до 367", ft.Colors.RED
                    self._show_task_schedule_error(dialog, entry_interval)
                    return
            elif selected == "week":
                backend_type, backend_value = "week", weekday_values()
                if backend_value is None:
                    return
            elif selected == "month":
                try:
                    backend_type, backend_value = "month", int(month_day_entry.value)
                    if not 1 <= backend_value <= 31:
                        raise ValueError
                except (TypeError, ValueError):
                    month_day_entry.label, month_day_entry.border_color = "Введите число от 1 до 31", ft.Colors.RED
                    self._show_task_schedule_error(dialog, month_day_entry)
                    return
            elif selected == "year":
                if not year_date_field.value:
                    year_date_field.label, year_date_field.border_color = "Сначала выберите дату", ft.Colors.RED
                    self._show_task_schedule_error(dialog, year_date_field)
                    return
                backend_type, backend_value = "year", year_date_field.value
            else:
                backend_type, backend_value = "day", 1

            updated_metadata = metadata_values()
            if updated_metadata is None:
                return
            if self.back2.update_repeat_task(task_id, entry.value, backend_type, backend_value, group_dropdown.value or 'default', updated_metadata):
                self._refresh_special_task_lists()
                self.close_page()

        dialog["btn_create_task"].on_click = save
        entry.on_submit = save
        self.open_modified_dialog3(dialog["Header"], dialog["Main Cont"], dialog["cancel"])

    def open_edit_postponed_dialog(self, task, planned_date, group_id, task_id, metadata=None):
        """Открывает форму редактирования отложенного дела."""
        dialog = self.libs.widgets_for_ask_task(
            "Введите отложенное дело", "Сохранить", "Редактировать отложенное дело"
        )
        entry = dialog["entry_task"]
        entry.value = task.replace('{N}', '\n')
        self.libs.update_text_counter(entry)
        group_dropdown = self.create_group_dropdown()
        group_dropdown.value = group_id
        metadata_values = self._add_task_metadata_controls(
            dialog, metadata, deadline_as_days=True,
            task_id=task_id, attachment_section="postponed",
        )
        date_field = ft.TextField(
            label="Дата добавления",
            hint_text="Выберите дату в календаре",
            value=planned_date,
            width=self.libs.width_dialogs * 0.95,
            read_only=True,
        )
        date_button = self.libs.create_style_button("Выбрать дату", ft.Icons.CALENDAR_MONTH)

        def on_date_change(e):
            picker_value = self._picker_event_date(e)
            if picker_value is not None:
                date_field.value = picker_value.strftime("%d-%m-%Y")
                date_field.label = "Дата добавления"
                date_field.border_color = None
            # Редактор отложенного дела меняет только поле даты.
            self._update_control(date_field)

        picker = ft.DatePicker(
            first_date=date(local_today(self.web, self.page).year, 1, 1),
            current_date=local_today(self.web, self.page),
            value=local_today(self.web, self.page),
            help_text="Выберите дату дела",
            field_label_text="Дата добавления",
            confirm_text="Выбрать",
            cancel_text="Отмена",
            on_change=on_date_change,
            locale=ft.Locale("ru", "RU"),
        )
        if picker not in self.page.overlay:
            self.page.overlay.append(picker)

        def open_picker(_):
            picker.open = True
            self.page.update()

        date_button.on_click = open_picker
        metadata_values = self._postponed_schedule(
            dialog, group_dropdown, date_field, date_button, metadata_values, metadata,
        )
        content = dialog["Main Cont"].content.controls
        content.insert(4, dialog["schedule_settings"])

        @self._guard_attachment_quota
        def save(_):
            if not self._validate_text_length(entry):
                return
            if not date_field.value:
                date_field.label = "Сначала выберите дату"
                date_field.border_color = ft.Colors.RED
                self._show_task_schedule_error(dialog, date_field)
                return

            updated_metadata = metadata_values()
            if updated_metadata is None:
                return
            if self.back2.update_postponed_task(task_id, entry.value, date_field.value, group_dropdown.value or 'default', updated_metadata):
                self._refresh_special_task_lists()
                self.close_page()
            else:
                date_field.label = "Некорректная дата"
                date_field.border_color = ft.Colors.RED
                self._show_task_schedule_error(dialog, date_field)

        dialog["btn_create_task"].on_click = save
        entry.on_submit = save
        self.open_modified_dialog3(dialog["Header"], dialog["Main Cont"], dialog["cancel"])

    def _stop_loading_game(self, loading_token=None):
        """Stop only the owner of a completion; stale callbacks are harmless."""
        current = getattr(self, "_loading_token", None)
        if loading_token is not None:
            matches = current is loading_token if self.web else current == loading_token
            if not matches:
                return
        loading = getattr(self, "_loading_widget", None)
        self._loading_widget = self._loading_token = None
        if loading is not None:
            loading.stop()

    def open_loading_game(self):
        async def exit_game(_):
            if self._loading_widget is loading:
                self._close_loading_view(token)

        loading = self.main_widgets.build_loading_widget(
            on_exit=exit_game, on_catch=self._record_loading_game_catch,
        )
        token = self._open_loading_view(loading)

    def _record_loading_game_catch(self, streak):
        try:
            improved = self.back.record_loading_game_catch(streak)
        except (OSError, RuntimeError, ValueError):
            self.libs.open_dialog(
                "Игра при загрузке", "Не удалось сохранить пойманную карточку. Попробуйте ещё раз.",
                self.page,
            )
            return False
        if improved and (self.back.is_authenticated() or self.cloud.guest_in_leaderboard() is True):
            self.cloud.alg_for_redact()
        return True

    def _open_loading_view(self, loading=None):
        """Открывает загрузку подходящим для платформы способом."""
        self._stop_loading_game()
        if loading is None:
            loading = self.main_widgets.build_loading_widget()
        self._loading_widget = loading
        if self.web:
            self._loading_token = loading
            self._set_screen(loading, push=True)
            return loading
        # View depth is reused after Back; a previous completion must never
        # close a newly opened loading screen at that same depth.
        self._loading_sequence += 1
        loading_route = f"/loading-{self._loading_sequence}"
        self._loading_token = loading_route
        self.page.views.append(
            self.libs.view(
                route=loading_route,
                controls=[loading],
                padding=self.page_edge_padding,
            )
        )
        asyncio.create_task(self.page.push_route(loading_route))
        self.page.update()
        return loading_route

    def _close_loading_view(self, loading_token):
        """Закрывает экран загрузки, если он всё ещё открыт."""
        self._stop_loading_game(loading_token)
        if self.web:
            if self.screen_stack and self.screen_stack[-1] is loading_token:
                if len(self.screen_stack) > 1:
                    self.close_page()
                else:
                    self.show_groups()
            else:
                self.screen_stack[:] = [s for s in self.screen_stack if s is not loading_token]
            return
        for index, view in enumerate(self.page.views):
            if view.route == loading_token:
                was_top = index == len(self.page.views) - 1
                del self.page.views[index]
                if was_top:
                    if not self.wallpaper.view_controls(self.page.views[-1]):
                        self.show_groups()
                        return
                    asyncio.create_task(self.page.push_route(self.page.views[-1].route))
                self.page.update()
                break

    def login(self, login, password):
        """Функция для начала авторизации"""
        loading = self._open_loading_view()

        async def do_login():
            try:
                vosvr = await asyncio.to_thread(self.cloud.alg_for_login, login, password)
            except Exception:
                self.libs.open_dialog(
                    "Авторизация", "Не удалось подключиться к Dropbox. Проверьте настройки хранилища и интернет.",
                    self.page,
                )
                return
            finally:
                self._close_loading_view(loading)

            connect = vosvr["Connect"]
            found_account = vosvr["Have account"]
            if not connect:
                self.libs.open_dialog(
                    "Авторизация", "Нет подключения, авторизация не удалась", self.page
                )
            elif not found_account:
                self.libs.open_dialog(
                    "Авторизация",
                    "Этот аккаунт не найден. Возможно неверный логин или пароль",
                    self.page,
                )
            else:
                self.libs.open_dialog(
                    "Авторизация", "Вы успешно вошли в аккаунт", self.page
                )

                # Данные аккаунта уже скачаны при входе. Обновляем интерфейс
                # и общие группы без повторной загрузки личных дел.
                self.update_tasks(self.show_groups, refresh_cloud=False)

        self.page.run_task(do_login)

    def register(self, login, password):
        """Функция для начала регистрации"""
        loading = self._open_loading_view()

        async def do_register():
            try:
                vosvr = await asyncio.to_thread(
                    self.cloud.alg_for_regist, login, password
                )
            except Exception:
                self.libs.open_dialog(
                    "Авторизация", "Не удалось подключиться к Dropbox. Проверьте настройки хранилища и интернет.",
                    self.page,
                )
                return
            finally:
                self._close_loading_view(loading)

            connect = vosvr["Connect"]
            found_account = vosvr["Already have account"]
            if not connect:
                self.libs.open_dialog(
                    "Авторизация", "Нет подключения, авторизация не удалась", self.page
                )
            elif found_account:
                self.libs.open_dialog(
                    "Авторизация", "Такой аккаунт уже существует", self.page
                )
            else:
                self.libs.open_dialog(
                    "Авторизация",
                    "Вы успешно создали и вошли в аккаунт.\nДанные из локального аккаунта перенесены в новый",
                    self.page,
                )
                self.close_page()
                self.update_tasks()

        self.page.run_task(do_register)

    def check_and_add_repeat_task(self):
        """Проверяет все ежедневные дела и добавляет наступившие в хранилище."""
        tasks, _ = self.back2.check_repeat_tasks()
        return bool(tasks)

    def render_daily_repeat_tasks(self):
        """Перестраивает список дел текущей группы без смены экрана."""
        self.back.migrate_groups_storage()
        self._task_render_generation += 1
        for _ in self._iter_task_render():
            pass

    @timed
    async def _render_tasks_async(self, *, loading_widget=None, is_visible=None):
        """Build controls on the page loop, yielding after a small CPU budget."""
        self._task_render_generation += 1
        generation = self._task_render_generation
        data_generation = self._task_data_generation

        def is_current():
            return (generation == self._task_render_generation
                    and (loading_widget is None or self._loading_widget is loading_widget)
                    and (is_visible is None
                         or (data_generation == self._task_data_generation and is_visible())))

        render_data = await asyncio.to_thread(self._read_task_render_data, self.current_group_id)
        if not is_current():
            return False
        steps = self._iter_task_render(render_data=render_data)
        started = monotonic()
        try:
            for _ in steps:
                if monotonic() - started >= self.UI_BUILD_BUDGET:
                    await asyncio.sleep(0)
                    # Navigation or an edit may have made this snapshot stale.
                    if not is_current():
                        return False
                    started = monotonic()
        finally:
            steps.close()
        return True

    def _read_task_render_data(self, group_id):
        """Read/decrypt storage before constructing controls on the page loop."""
        groups = self.back.get_groups()
        group_id = self._available_task_group(group_id, groups)
        notes_group = any(group["id"] == group_id and group.get("type") == "notes"
                          for group in groups)
        group_settings = self.back.get_group_settings(None if group_id == ALL_TASKS_GROUP_ID else group_id)
        if notes_group:
            records = self.back.read_notes(group_id)
        else:
            records = [task for task in self.back.read_tasks()
                       if group_id == ALL_TASKS_GROUP_ID or (task.get("group") or "default") == group_id]
        return groups, group_settings, records

    def _iter_task_render(self, *, render_data=None):
        groups, group_settings, records = (
            render_data if render_data is not None else self._read_task_render_data(self.current_group_id)
        )
        self._ensure_current_group(groups)
        all_tasks = self.current_group_id == ALL_TASKS_GROUP_ID
        notes_group = any(group["id"] == self.current_group_id and group.get("type") == "notes"
                          for group in groups)
        # Returning from a dialog should retain mounted cards and scroll state
        # when the data, presentation settings and deadline colors are current.
        signature = (id(self.tasks_cont), self.current_group_id, self.current_sort,
                     self.current_status_sort, group_settings, groups, records,
                     local_today(self.web, self.page))
        controls = self.tasks_cont.content.controls
        structure = (id(self.tasks_cont.content), id(controls), tuple(id(c) for c in controls))
        if (signature == getattr(self, "_task_render_signature", None)
                and structure == getattr(self, "_task_render_structure", None)):
            self.apply_search_filter(self.current_search)
            self._refresh_group_tabs(groups)
            return
        # Keep the mounted list interactive until every new card is ready.
        new_controls = [self.search_row_widget] if self.phone else []
        cards = (self._iter_note_cards(group_settings, notes=records) if notes_group
                 else self._iter_task_cards(group_settings, groups=groups, tasks=records))
        for card in cards:
            new_controls.append(card)
            yield
        self._cancel_reordering()
        self.tasks_cont.content.controls = new_controls
        self._notes_group = notes_group
        self.filter_btn.visible = not notes_group
        self.button_add_task.tooltip = "Добавить заметку" if notes_group else "Добавить новое дело"
        self.search_field.hint_text = "Найти заметку…" if notes_group else "Найти дело…"
        self.empty_state.content.controls[0].icon = (
            ft.Icons.NOTES_ROUNDED if notes_group else ft.Icons.CHECKLIST_ROUNDED
        )
        self.show_completion_counter = group_settings["show_completion_counter"]
        self.task_heading.visible = group_settings["show_group_title"]
        self.task_heading.value = next(
            (g["name"] for g in groups if g["id"] == self.current_group_id),
            "Все дела" if all_tasks else "Мои дела",
        )
        self._task_render_signature = signature
        self.apply_search_filter(self.current_search)
        self._refresh_group_tabs(groups)
        controls = self.tasks_cont.content.controls
        self._task_render_structure = (
            id(self.tasks_cont.content), id(controls), tuple(id(c) for c in controls),
        )

    def check_and_add_postponed_task(self):
        """Добавляет отложенные дела в основной список, когда наступила их дата."""
        return bool(self.back2.check_postponed_tasks())

    def _iter_task_cards(self, group_settings, *, groups, tasks):
        tasks = self._sort_tasks(
            task for task in tasks
            if self._task_group_is_visible(task.get("group", "default"))
        )
        settings_by_group = {
            group["id"]: group for group in groups
        } if self.current_group_id == ALL_TASKS_GROUP_ID else {}
        split_by_dates = group_settings["split_by_dates"]
        split_by_dates = (
            split_by_dates
            and self.current_sort is None
            and self.current_status_sort is None
        )
        last_date = None
        is_first = True
        for data in tasks:
            name = data.get("name")
            if not isinstance(name, str) or not name.strip():
                continue
            status = data.get("status")
            created_date = data.get("created_date")
            if split_by_dates and not is_first and created_date != last_date:
                yield self.create_date_divider()
            is_first = False
            last_date = created_date
            yield self._create_main_task_row(
                name, status, data["id"], created_date=created_date,
                deadline=data.get("deadline", ""), priority=data.get("priority", "Неважно"),
                info_type=data.get("info_type", "created_date"),
                execution_start=data.get("execution_start"), execution_end=data.get("execution_end"),
                group_id=data.get("group") or "default",
                group_settings=settings_by_group.get(data.get("group", "default"), group_settings),
                attachments=data.get("attachments"), subtasks=data.get("subtasks"),
                collapse=data.get("collapse", False),
            )

    def show_groups(self, e=None):
        """Показывает список дел с вкладками групп на корневом экране."""
        if self._app_locked:
            return
        self._stop_loading_game()
        self._ensure_current_group()
        self._load_default_task_filter()
        self.render_daily_repeat_tasks()
        if self.web:
            self._set_screen(self.main_cont, reset=True)
            return
        self.root_view.route = "/groups"
        self.wallpaper.clear_view(self.root_view)
        self.root_view.controls = [self.main_cont]
        self.wallpaper.wrap_view(self.root_view)
        self.page.views[:] = [self.root_view]
        asyncio.create_task(self.page.push_route("/groups"))
        self.page.update()
        ft.context.disable_auto_update()

    def _ensure_current_group(self, groups=None):
        groups = self.back.get_groups() if groups is None else groups
        group_id = self._available_task_group(self.current_group_id, groups)
        if self.current_group_id != group_id:
            self.current_group_id = group_id
            self.current_search = self.search_field.value = ""
            self._load_default_task_filter()

    def _available_task_group(self, group_id, groups):
        if group_id == ALL_TASKS_GROUP_ID or any(
            group["id"] == group_id for group in self._visible_groups(groups)
        ):
            return group_id
        return ALL_TASKS_GROUP_ID

    def _task_group_is_visible(self, group_id):
        return self.current_group_id == ALL_TASKS_GROUP_ID or (group_id or "default") == self.current_group_id

    @staticmethod
    def _visible_groups(groups):
        # Служебная группа продолжает хранить дела без отдельной группы.
        # На новом аккаунте их представляет общая вкладка «Все дела».
        return [group for group in groups if not (
            group["id"] == "default" and group["name"] == "Без группы"
            and group.get("type", "tasks") == "tasks" and not group.get("is_shared")
        )]

    def _refresh_group_tabs(self, groups=None):
        groups = self.back.get_groups() if groups is None else groups
        groups = [{"id": ALL_TASKS_GROUP_ID, "name": "Все дела", "type": "tasks"},
                  *self._visible_groups(groups)]
        signature = [(group["id"], group["name"], group.get("type"), group.get("is_shared"))
                     for group in groups]
        if signature != getattr(self, "_group_tabs_signature", None):
            self._cancel_reordering()
            self._group_tabs_signature = signature
            self._group_tab_icons = {}
            self.group_tab_bar.tabs = [
                ft.Tab(
                    label=self._group_tab_label(group),
                    data=group["id"], tooltip=group["name"], height=40,
                ) for group in groups
            ]
            self.group_tab_bar.tabs.append(ft.Tab(label=self.group_add_btn, height=40))
            self.group_tabs.length = len(groups) + 1
        self.group_tabs.selected_index = next(
            (index for index, group in enumerate(groups) if group["id"] == self.current_group_id), 0,
        )
        if self._group_tab_icons:
            selected_color = contrast_color(self.ProgressColor)
            for group_id, icon in self._group_tab_icons.items():
                icon.color = selected_color if group_id == self.current_group_id else None

    def _group_tab_label(self, group):
        icon = ft.Icon(ft.Icons.NOTES_ROUNDED if group.get("type") == "notes"
                       else ft.Icons.CHECKLIST_ROUNDED, size=18)
        label = ft.Row([
            icon,
            ft.Text(group["name"] if len(group["name"]) <= 24
                    else group["name"][:23] + "…", max_lines=1),
            *([ft.Icon(ft.Icons.LINK_ROUNDED, size=16)] if group.get("is_shared") else []),
        ], spacing=8, tight=True)
        if not self.phone and group["id"] != ALL_TASKS_GROUP_ID:
            # The context menu's local Theme overrides the TabBar's inherited icon color.
            self._group_tab_icons[group["id"]] = icon
            _, items = self._group_menu_actions(group, self._refresh_groups_from_tab)
            label = ft.Container(
                content=ft.ContextMenu(content=label, secondary_items=items, tertiary_trigger=None),
                theme=self.utils._task_menu_appearance()[0],
            )
        return self._wrap_group_tab(group["id"], label)

    def _refresh_groups_from_tab(self):
        self._ensure_current_group()
        self.render_daily_repeat_tasks()
        self._refresh_group_management()
        self._update_control(self.main_cont)

    def _wrap_task_group_swipe(self, content):
        origin = None

        def start(event):
            nonlocal origin
            origin = ((event.global_position, self.current_group_id)
                      if event.kind == ft.PointerDeviceType.TOUCH else None)
            ft.context.disable_auto_update()

        def end(event):
            nonlocal origin
            swipe, origin = origin, None
            ft.context.disable_auto_update()
            if swipe is None or swipe[1] != self.current_group_id:
                return
            position, group_id = swipe
            dx = event.global_position.x - position.x
            dy = event.global_position.y - position.y
            if abs(dx) >= 48 and abs(dx) > abs(dy):
                self._step_group_tab(group_id, 1 if dx < 0 else -1)

        detector = ft.GestureDetector(
            content=content, expand=content.expand,
            on_horizontal_drag_start=start, on_horizontal_drag_end=end,
        )
        content.expand = None
        return detector

    def _step_group_tab(self, group_id, direction):
        group_ids = [tab.data for tab in self.group_tab_bar.tabs if tab.data is not None]
        if group_id in group_ids:
            index = group_ids.index(group_id) + direction
            if 0 <= index < len(group_ids):
                self._select_task_group(group_ids[index])

    def _on_group_tab_change(self, event):
        if self._app_locked:
            return
        index = event.control.selected_index
        if not 0 <= index < len(self.group_tab_bar.tabs):
            return
        group_id = self.group_tab_bar.tabs[index].data
        if group_id is None:
            self._refresh_group_tabs()
            self._update_control(self.group_tabs)
            self._open_create_group()
            return
        self._select_task_group(group_id)

    def _select_task_group(self, group_id):
        if self._app_locked or group_id == self.current_group_id:
            return
        self.current_group_id = group_id
        self.current_search = self.search_field.value = ""
        self._load_default_task_filter()
        self.render_daily_repeat_tasks()
        self._update_control(self.main_cont)

    def open_group_management(self, e=None):
        """Управление группами открывается отдельно от переключения вкладок."""
        if self._app_locked:
            return
        self._stop_loading_game()

        if self._groups_screen is None:
            self._groups_column = LazyListView(
                scroll=ft.ScrollMode.AUTO, spacing=10, expand=True,
                build_controls_on_demand=True)
            header = self.libs.create_style_header("Управление группами", on_back=self.close_page)
            self._group_ordering = False
            self._order_button = ActionIconButton(
                ft.Icons.SWAP_VERT_ROUNDED, tooltip="Порядок групп", icon_color=self.TxtColor,
                on_click=self._toggle_group_order,
            )
            header.content.controls.append(self._order_button)
            self._groups_screen = self._build_groups_body(header, self._groups_column)

        self._refresh_group_management()
        if self.web:
            self._set_screen(self._groups_screen, push=True)
        else:
            self.page.views.append(self.libs.view(
                route=f"/group-management-{len(self.page.views)}",
                controls=[self._groups_screen], padding=self.dialog_padding,
            ))
            asyncio.create_task(self.page.push_route(self.page.views[-1].route))
            self.page.update()
            ft.context.disable_auto_update()

    def _refresh_group_management(self):
        if self._groups_column is None:
            return
        self._cancel_reordering()
        self._settings_screens.clear()
        self._ensure_current_group()
        self._refresh_group_tabs()
        self._groups_column.controls.clear()
        self._expanded_group = None
        counts = self._group_task_counts()
        for group in self._visible_groups(self.back.get_groups()):
            self._append_group_row(self._groups_column, group,
                                   self._refresh_group_management, counts)
        try:
            self._update_control(self._groups_screen)
        except RuntimeError:
            pass

    def _finish_group_edit(self):
        """После сохранения возвращает к управлению или выбранной вкладке."""
        self._settings_screens.clear()
        self._ensure_current_group()
        self.render_daily_repeat_tasks()
        self.close_page()
        self._refresh_group_management()

    def _build_groups_body(self, header, groups_column):
        actions = self._build_group_actions()
        header.width = None
        groups_column.expand = True
        main = self.libs.create_style_cont([groups_column], framed=True)
        main.width = None
        main.content.scroll = None
        self.groups_btns_cont = ft.Container(content=ft.Column([
            actions, self.groups_progress_cont,
        ], spacing=0), bgcolor=self.libs.ContBgColor,
            border=ft.Border.all(1, self.libs.colors["SoftBorderColor"]),
            border_radius=32, padding=6)
        if self.libs.glass or self.libs.glass_toolbar:
            self.libs.style_glass_toolbar_surface(self.groups_btns_cont)
        self.groups_progress_cont.padding = ft.Padding.only(left=20, right=20)
        self.groups_btns_cont.height = 64
        self.groups_btns_cont.content.tight = True
        if self.phone:
            main.expand = None
            main.left = main.top = main.right = main.bottom = 0
            groups_column.padding = ft.Padding.only(bottom=100)
            body = ft.Stack([
                main, ft.Container(content=self.groups_btns_cont, left=8, right=8, bottom=12),
            ], fit=ft.StackFit.EXPAND, expand=True)
        else:
            main.content.controls.append(ft.Row([self.groups_btns_cont], alignment=ft.MainAxisAlignment.CENTER))
            body = main
        top_padding = self.libs.height_for_dlg_spacer + 10 if self.phone and not self.web else 0
        frame = self.libs.host(content=ft.Column([
            header,
            body,
            ft.Container(height=20, visible=self.border.visible),
        ], spacing=10, horizontal_alignment=ft.CrossAxisAlignment.STRETCH),
            width=None if self.phone else self.libs.width_dialogs,
            padding=ft.Padding.only(top=top_padding), expand=True)
        return self.libs.host(content=frame, alignment=ft.Alignment.TOP_CENTER, expand=True)

    def _build_group_actions(self):
        self.groups_undo_btn = ActionIconButton(
            ft.Icons.UNDO_ROUNDED, tooltip="Отменить последнее действие", icon_color=self.TxtColor,
            disabled=not self.back.can_undo(), on_click=self.undo_last_action, width=44, height=44,
        )
        self.groups_add_btn = self.libs.create_style_button("Новая группа", ft.Icons.ADD_ROUNDED, primary=True)
        self.groups_add_btn.bgcolor = self.libs.colors["PrimaryColor"]
        ink = contrast_color(self.groups_add_btn.bgcolor)
        self.groups_add_btn.icon_color = self.groups_add_btn.style.color = ink
        self.groups_add_btn.height = 46
        self.groups_add_btn.expand = True if self.phone else None
        self.groups_add_btn.style.padding = ft.Padding.symmetric(horizontal=8, vertical=4)
        self.groups_add_btn.on_click = self._open_create_group
        join = ActionIconButton(ft.Icons.LINK_ROUNDED, tooltip="Подключить общую группу", icon_color=self.TxtColor,
                                on_click=self._open_join_group, width=44, height=44)
        return ft.Row([self.groups_undo_btn, self.groups_add_btn, join], spacing=4, tight=not self.phone,
                      alignment=ft.MainAxisAlignment.CENTER)

    def _open_join_group(self, _):
        header = self.libs.create_style_header("Подключить общую группу")
        back = self.libs.create_style_button("Назад")
        tile = self.utils.build_shared_groups_tile(self.page, on_connected=self._finish_group_edit)
        self.open_modified_dialog(header, self.libs.create_style_cont([tile, back], framed=True), back)

    def _toggle_group_order(self, _):
        self._group_ordering = not self._group_ordering
        self._order_button.icon = ft.Icons.CHECK_ROUNDED if self._group_ordering else ft.Icons.SWAP_VERT_ROUNDED
        self._order_button.tooltip = "Готово" if self._group_ordering else "Порядок групп"
        self._refresh_group_management()

    def _move_group(self, group_id, direction):
        ids = [row.key for row in self._group_reorder_items()]
        index = ids.index(group_id)
        destination = index + direction
        if 0 <= destination < len(ids):
            ids.insert(destination, ids.pop(index))
            self._save_group_order(ids)

    def _group_task_counts(self):
        counts = {}
        for task in self.back.read_tasks():
            total, done = counts.get(task.get("group", "default"), (0, 0))
            counts[task.get("group", "default")] = (total + 1, done + bool(task.get("status")))
        return counts

    def _group_handlers(self, group, refresh_groups):
        """Общие действия для меню управления группой и ПКМ по вкладке."""
        group_id = group["id"]
        group_name = group["name"]

        def edit_group(_=None, ident=group_id, old_name=group_name):
            dialog = self.libs.widgets_for_ask_task(
                "Введите новое название группы", "Сохранить", "Редактирование группы",
                max_length=MAX_GROUP_NAME_LENGTH,
            )
            entry = dialog["entry_task"]
            entry.value = old_name
            self.libs.update_text_counter(entry, MAX_GROUP_NAME_LENGTH)

            def save(_):
                if not self._validate_text_length(entry, max_length=MAX_GROUP_NAME_LENGTH):
                    return
                if self.back.rename_group(ident, entry.value):
                    self.cloud.alg_for_redact()
                    self._finish_group_edit()
                else:
                    entry.label = "Введите корректное название"
                    entry.border_color = ft.Colors.RED
                    self._update_control(entry)

            dialog["btn_create_task"].on_click = save
            entry.on_submit = save
            self.open_modified_dialog(dialog["Header"], dialog["Main Cont"], dialog["cancel"])

        def delete_group(_=None, ident=group_id):
            if self.back.delete_group(ident):
                self.cloud.alg_for_redact()
                refresh_groups()
                if not self.web:
                    self.page.update()

        return edit_group, delete_group

    def _group_menu_actions(self, group, refresh_groups):
        edit_group, delete_group = self._group_handlers(group, refresh_groups)
        group_id = group["id"]
        return edit_group, [
            *([] if group.get("is_shared") else [
                ft.PopupMenuItem(content="Редактировать", icon=ft.Icons.EDIT_ROUNDED,
                                 on_click=edit_group),
            ]),
            *([] if group_id == 'default' else [
                ft.PopupMenuItem(content="Отключить" if group.get("is_shared") else "Удалить",
                                 icon=ft.Icons.LINK_OFF_ROUNDED if group.get("is_shared") else ft.Icons.DELETE_ROUNDED,
                                 on_click=delete_group)
            ]),
            *([ft.PopupMenuItem(
                content="Сделать группу общей",
                icon=ft.Icons.GROUP_ADD_ROUNDED,
                on_click=lambda _: self._open_share_group_dialog(group),
            )] if not group.get("is_shared") else []),
        ]

    def _append_group_row(self, groups_column, group, refresh_groups, counts=None):
        """Добавляет одну строку в уже существующий экран групп."""
        group_id = group["id"]
        group_name = group["name"]
        is_notes = group.get('type') == 'notes'
        shared = group.get("is_shared")
        can_expand = not shared or group_id != "default"
        ordering = getattr(self, "_group_ordering", False)
        actions = ft.Row(visible=False, wrap=True, spacing=6, run_spacing=6,
                         alignment=ft.MainAxisAlignment.CENTER)
        arrow = ft.Icon(ft.Icons.EXPAND_MORE_ROUNDED, color=self.libs.colors["MutedColor"], visible=can_expand)

        def confirm(handler, disconnect):
            def accept(e):
                self.page.pop_dialog()
                handler(e)

            title = "Отключить группу?" if disconnect else "Удалить группу?"
            self.page.show_dialog(self.libs.prepare(ft.AlertDialog(
                title=self.libs.create_dialog_title(title), content=ft.Text(group_name),
                actions=[ft.TextButton("Отмена", on_click=lambda _: self.page.pop_dialog()),
                         ft.TextButton("Отключить" if disconnect else "Удалить", on_click=accept)],
            )))

        def toggle(_):
            previous = getattr(self, "_expanded_group", None)
            if previous and previous is not row:
                previous.controls[1].visible = False
                previous._group_arrow.icon = ft.Icons.EXPAND_MORE_ROUNDED
            if not actions.controls:
                edit, delete = self._group_handlers(group, refresh_groups)

                def add(label, icon, handler):
                    button = self.libs.create_style_button(label, None if self.phone else icon)
                    button.style.padding = ft.Padding.symmetric(horizontal=10, vertical=6)
                    button.on_click = handler
                    actions.controls.append(button)

                if not shared:
                    add("Изменить", ft.Icons.EDIT_ROUNDED, edit)
                    add("Поделиться", ft.Icons.LINK_ROUNDED, lambda _: self._open_share_group_dialog(group))
                if group_id != "default":
                    if shared:
                        add("Отключить", ft.Icons.LINK_OFF_ROUNDED, lambda _: confirm(delete, True))
                    else:
                        actions.controls.append(ActionIconButton(
                            ft.Icons.DELETE_OUTLINE_ROUNDED, tooltip="Удалить группу", icon_color=ft.Colors.RED,
                            on_click=lambda _: confirm(delete, False),
                        ))
            actions.visible = not actions.visible
            arrow.icon = ft.Icons.KEYBOARD_ARROW_UP_ROUNDED if actions.visible else ft.Icons.EXPAND_MORE_ROUNDED
            self._expanded_group = row if actions.visible else None
            self._update_control(groups_column)
        total, done = (counts if counts is not None else self._group_task_counts()).get(group_id, (0, 0))
        subtitle = (f"Заметок: {group.get('note_count', 0)}" if is_notes else
                    f"Выполнено {done} из {total}" if total else "Пока нет дел")
        group_btn = ft.Container(border_radius=16, padding=10, ink=True,
                                 on_click=toggle if not ordering and can_expand else None)
        group_btn.content = ft.Row([
            ft.Container(
                content=ft.Icon(ft.Icons.NOTES_ROUNDED if is_notes else ft.Icons.FOLDER_OPEN_ROUNDED,
                                size=22, color=self.libs.FletIconColor),
                padding=10,
            ),
            ft.Column([
                ft.Text(group_name, size=self.libs.text_size(16), weight=ft.FontWeight.W_600,
                        color=self.TxtColor, max_lines=2, overflow=ft.TextOverflow.ELLIPSIS),
                ft.Text(subtitle,
                        size=self.libs.text_size(12), color=self.libs.colors["MutedColor"],
                        visible=group.get("show_completion_counter", True)),
            ], spacing=4, expand=True, tight=True),
            *([ft.Icon(ft.Icons.LINK_ROUNDED, size=18, color=self.libs.FletIconColor,
                       tooltip="Подключена общая группа")] if group.get("is_shared") else []),
            *([ActionIconButton(ft.Icons.KEYBOARD_ARROW_UP_ROUNDED, tooltip="Выше",
                                on_click=lambda _: self._move_group(group_id, -1)),
               ActionIconButton(ft.Icons.KEYBOARD_ARROW_DOWN_ROUNDED, tooltip="Ниже",
                                on_click=lambda _: self._move_group(group_id, 1))] if ordering else [arrow]),
        ], spacing=8)
        row = ft.Column([group_btn, actions], key=group_id, spacing=2,
                        horizontal_alignment=ft.CrossAxisAlignment.STRETCH)
        row._group_arrow = arrow
        group_btn.bgcolor = self.libs.BtnColor
        self._bind_group_reordering(row, group_btn)
        groups_column.controls.append(row)

    def _open_share_group_dialog(self, group):
        password = ft.TextField(label="Пароль общей группы", password=True,
                                can_reveal_password=True, color=self.TxtColor)
        shared_content = "заметки и их вложения" if group.get("type") == "notes" else "только обычные дела"
        message = ft.Text(f"Общими станут {shared_content}. Для подключения нужны название группы и пароль.",
                          size=self.libs.text_size(14), color=self.TxtColor)
        warning = ft.Text("После создания общей группы её нельзя редактировать: название изменить не получится.",
                          size=self.libs.text_size(14), color=self.TxtColor)
        copy_status = ft.Text(size=self.libs.text_size(12), color=self.TxtColor, visible=False)

        async def copy_name(_):
            try:
                clipboard = getattr(self, "_group_name_clipboard", None)
                if not isinstance(clipboard, ft.Clipboard):
                    clipboard = self._group_name_clipboard = ft.Clipboard()
                    if clipboard not in self.page.services:
                        self.page.services.append(clipboard)
                    self.page.update()
                await clipboard.set(group["name"])
                copy_status.value = "Название группы скопировано"
                copy_status.color = self.TxtColor
            except Exception:
                copy_status.value = "Не удалось скопировать название. Выделите и скопируйте его вручную."
                copy_status.color = ft.Colors.RED
            copy_status.visible = True
            # Результат копирования меняет только текст статуса.
            self._update_control(copy_status)

        create = self.libs.create_style_button("Сделать общей")
        cancel = self.libs.create_style_button("Назад")
        progress = ft.ProgressRing(width=20, height=20, visible=False)

        async def share(_):
            if create.disabled:
                return
            create.disabled = password.disabled = cancel.disabled = True
            progress.visible = True
            # Индикатор и доступность кнопок находятся внутри формы общей группы.
            self._update_control(content)
            success = False
            try:
                await asyncio.to_thread(self.back.make_group_shared, group["id"], password.value or "")
                success = True
            except ValueError as exc:
                message.value = str(exc)
                message.color = ft.Colors.RED
            except Exception:
                message.value = "Не удалось создать общую группу. Проверьте подключение к Dropbox и повторите."
                message.color = ft.Colors.RED
            finally:
                create.disabled = password.disabled = cancel.disabled = False
                progress.visible = False
            if success:
                password.value = ""
                self._finish_group_edit()
            else:
                # Ошибка и восстановленные кнопки относятся к той же форме.
                self._update_control(content)

        create.on_click = share
        password.on_submit = share
        content = self.libs.create_style_cont([
            ft.Row([
                ft.Text(group["name"], size=self.libs.text_size(18), color=self.TxtColor,
                        selectable=True, expand=True),
                ft.IconButton(icon=ft.Icons.COPY_ROUNDED, tooltip="Скопировать название группы",
                              icon_color=self.libs.FletIconColor, on_click=copy_name),
            ]),
            password, message, warning, copy_status, ft.Row([create, progress], wrap=True), cancel,
        ], framed=True)
        self.open_modified_dialog(self.libs.create_style_header("Общая группа"), content, cancel)

    def _open_create_group(self, _=None):
        """Открывает форму создания группы."""
        dialog = self.libs.widgets_for_ask_task(
            "Введите название группы",
            "Создать",
            "Новая группа",
            warning_text="Не создавайте одинаковые группы",
            max_length=MAX_GROUP_NAME_LENGTH,
        )
        entry = dialog["entry_task"]
        entry.label = "Название группы"
        group_type = ft.Dropdown(
            label="Тип группы", value="tasks",
            options=[
                ft.dropdown.Option(key="tasks", text="Дела"),
                ft.dropdown.Option(key="notes", text="Заметки"),
            ],
            width=self.libs.width_dialogs * 0.95,
        )
        dialog['Main Cont'].content.controls.insert(-1, group_type)

        def save(_):
            if not self._validate_text_length(entry, max_length=MAX_GROUP_NAME_LENGTH):
                return
            group_id = self.back.create_group(entry.value, group_type=group_type.value)
            if group_id:
                self.cloud.alg_for_redact()
                self.current_group_id = group_id
                self.current_search = self.search_field.value = ""
                self._load_default_task_filter()
                self._finish_group_edit()
            else:
                entry.label = "Введите корректное название"
                entry.border_color = ft.Colors.RED
                self._update_control(entry)

        dialog["btn_create_task"].on_click = save
        entry.on_submit = save
        self.open_modified_dialog(dialog["Header"], dialog["Main Cont"], dialog["cancel"])


    def _refresh_task_data(self, refresh_cloud):
        """Network and storage preparation before building the task controls."""
        if refresh_cloud:
            self.cloud.alg_for_start_app()
        else:
            self.cloud.sync_shared_groups()
        self.back.migrate_groups_storage()
        self.notification_service.data_changed()
        self.check_and_add_repeat_task()
        self.check_and_add_postponed_task()

    def update_tasks(self, on_complete=None, *, refresh_cloud=True):
        """Функция для обновления дел.

        on_complete вызывается после завершения обновления интерфейса.
        refresh_cloud=False используется после входа с уже загруженными делами.
        """
        if self._app_locked:
            return
        self.back.clear_undo()
        self.sets = self.back2.read_settings()

        self.load_screen = self.sets["load_screen"]

        self.status_border = self.sets["border"]
        self.border.visible = self.status_border
        self.notification_service.start()

        if self.load_screen:
            preparing_data = True
            pending_streak = 0

            def record_catch(streak):
                nonlocal pending_streak
                if not preparing_data:
                    return self._record_loading_game_catch(streak)
                # Writing a record during download could invalidate the cloud snapshot.
                pending_streak = max(pending_streak, streak)
                return True

            loading_widget = self.main_widgets.build_loading_widget(on_catch=record_catch)
            loading_token = self._open_loading_view(loading_widget)

            async def do_update_and_finish():
                nonlocal preparing_data
                try:
                    await asyncio.to_thread(self._refresh_task_data, refresh_cloud)
                    if self._loading_widget is not loading_widget:
                        return
                    preparing_data = False
                    if pending_streak:
                        self._record_loading_game_catch(pending_streak)
                    if on_complete in (self.show_groups, self.show_start_screen):
                        # These screens restore the saved filter. Do that before
                        # the cooperative build to avoid a second synchronous one.
                        self._load_default_task_filter()
                    if not await self._render_tasks_async(loading_widget=loading_widget):
                        return
                    if self._loading_widget is not loading_widget:
                        return

                    self._stop_loading_game(loading_token)
                    if on_complete:
                        on_complete()
                    print("end")
                except Exception:
                    if preparing_data and pending_streak and self._loading_widget is loading_widget:
                        self._record_loading_game_catch(pending_streak)
                    self.libs.open_dialog(
                        "Обновление дел",
                        "Не удалось загрузить дела. Проверьте подключение и попробуйте ещё раз.",
                        self.page,
                    )
                finally:
                    self._close_loading_view(loading_token)

            self.page.run_task(do_update_and_finish)
        else:
            self._refresh_task_data(refresh_cloud)
            self.render_daily_repeat_tasks()
            if on_complete:
                on_complete()
            else:
                try:
                    self._update_control(self.main_cont)
                except RuntimeError:
                    self.page.update()
            

    async def _refresh_postponed(self):
        if self._app_locked or not self.check_and_add_postponed_task():
            return
        self.notification_service.data_changed()
        if hasattr(self.utils2, "cont_with_postponed_task"):
            container = self.utils2.cont_with_postponed_task
            container.content.controls.clear()
            self.utils2.read_postponed_tasks_and_add_to_cont()
            # The postponed list may already be detached from the current view.
            self.page.update()
        await self.refresh_tasks_silent(local_only=True)

    async def refresh_tasks_silent(self, *, local_only=False):
        """Обновляет данные в фоне и применяет карточки к открытому списку."""
        def list_is_visible():
            if self._app_locked or self.current_group_id is None:
                return False
            if self.web:
                return bool(self.screen_stack) and self.screen_stack[-1] is self.main_cont
            return bool(self.page.views) and self.wallpaper.view_controls(self.page.views[-1]) == [self.main_cont]

        if self._app_locked or self._silent_refresh_running:
            return
        self._silent_refresh_running = True
        try:
            if not local_only:
                await asyncio.to_thread(self.cloud.alg_for_start_app)
                self.notification_service.data_changed()
                if not list_is_visible():
                    return
                self.check_and_add_repeat_task()
                await asyncio.sleep(0)
                if not list_is_visible():
                    return
                self.check_and_add_postponed_task()
                await asyncio.to_thread(self.back.migrate_groups_storage)
            if not list_is_visible():
                return
            previous_controls = self.tasks_cont.content.controls
            if await self._render_tasks_async(is_visible=list_is_visible):
                self._refresh_undo_buttons()
                if self.tasks_cont.content.controls is not previous_controls:
                    self._update_control(self.main_cont)
        finally:
            self._silent_refresh_running = False

    def update_and_show_groups(self, e=None):
        """Обновляет данные и вкладки, сохраняя выбранную группу."""
        self.update_tasks(self.show_groups)
