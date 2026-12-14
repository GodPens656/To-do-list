"""Factories for the application's main and loading widgets.

``Utils3`` owns these factories together with informational dialogs because
they share the same theme/layout state.  This alias provides the architectural
entry point without duplicating that state.
"""

import flet as ft
from .controls import LazyListView

from Backend.core import local_today
from .info import Utils3
from .attachments import AttachmentEditor
from .subtasks import SubtaskList
from .execution_period import ExecutionPeriodEditor
from .loading import LoadingScreen


ALL_TASKS_GROUP_ID = "__all_tasks__"


class MainWidgets(Utils3):
    """Main-screen widget factory facade."""

    def build_static_input(self, front):
        """Функция для постройки статического GUI
        для раздела с входными данными"""
        self = front

        self.task_heading = self.main_widgets.task_heading
        self.task_summary = self.main_widgets.task_summary
        self.task_progress = self.main_widgets.task_progress
        self.task_overview = self.main_widgets.task_overview
        self.empty_title = ft.Text(
            " Здесь пока нет дел", size=self.libs.text_size(20), weight=ft.FontWeight.W_600,
            color=self.TxtColor, text_align=ft.TextAlign.CENTER,
        )
        self.empty_hint = ft.Text(
            "Добавьте первое дело — начните с самого простого.",
            size=self.libs.text_size(14), color=self.libs.colors["MutedColor"],
            text_align=ft.TextAlign.CENTER,
        )
        self.empty_state = ft.Container(
            content=ft.Column([
                ft.Icon(ft.Icons.CHECKLIST_ROUNDED, size=40,
                        color=self.libs.colors["MutedColor"]),
                self.empty_title,
                self.empty_hint,
            ], spacing=12, horizontal_alignment=ft.CrossAxisAlignment.CENTER),
            padding=ft.Padding.symmetric(horizontal=16, vertical=40),
            alignment=ft.Alignment.CENTER,
            visible=False,
        )

        self.button_add_task= self.libs.build_button_with_image(
            'plusS', 'Добавить новое дело', size=48, compact=False
        )
        self.button_add_task._nd_planner_primary = True

        self.settings = self.libs.build_button_with_image(
            'settings', 'Настройки', size=48, compact=False
        )

        self.auth_btn = self.libs.build_button_with_image(
            'auth', 'Авторизация', size=48, compact=False
        )

        self.today_btn = self.libs.build_button_with_image(
            'today', 'Расписание на сегодня', size=48, compact=False
        )
        self.today_btn.on_click = lambda _: self.open_day_schedule(back_tooltip="Назад к делам")
        if not self.phone:
            self.upd_btn = self.libs.build_button_with_image(
                'update', 'Обновить дела', size=48, compact=False
            )
            self.upd_btn.on_click = self.update_and_show_groups
        self.undo_btn = self.libs.build_button_with_image(
            'undo', 'Отменить последнее действие', size=48, compact=False
        )
        self.undo_btn.disabled = not self.back.can_undo()
        self.undo_btn.on_click = self.undo_last_action
        self.back.on_undo_change = self._refresh_undo_buttons
        self.group_settings_btn = ft.IconButton(
            icon=ft.Icons.TUNE_ROUNDED, tooltip="Управление вкладками",
            icon_size=20, icon_color=self.libs.FletIconColor,
            width=32, height=32, padding=4, bgcolor=ft.Colors.TRANSPARENT,
            style=ft.ButtonStyle(visual_density=ft.VisualDensity.COMPACT),
            on_click=self.open_group_management,
        )
        self.group_add_btn = ft.IconButton(
            icon=ft.Icons.ADD_ROUNDED, tooltip="Новая группа",
            icon_size=20, icon_color=self.libs.FletIconColor,
            width=32, height=32, padding=4, bgcolor=ft.Colors.TRANSPARENT,
            style=ft.ButtonStyle(visual_density=ft.VisualDensity.COMPACT),
            on_click=self._open_create_group,
        )
        self._group_tabs_signature = None
        self.group_tab_bar = ft.TabBar(
            tabs=[ft.Tab(label="Все дела", data=ALL_TASKS_GROUP_ID),
                  ft.Tab(label=self.group_add_btn, height=40)],
            scrollable=True, tab_alignment=ft.TabAlignment.START,
            indicator_color=self.ProgressColor,
            label_color=self.TxtColor,
            unselected_label_color=self.libs.colors["MutedColor"],
            divider_color=self.libs.colors["SoftBorderColor"],
            label_text_style=ft.TextStyle(size=self.libs.text_size(14)),
            label_padding=ft.Padding.symmetric(horizontal=10),
            expand=True, height=40,
        )
        self.group_tabs = ft.Tabs(
            content=ft.Row([
                self.group_settings_btn, self.group_tab_bar,
            ], spacing=2),
            length=2, height=40, on_change=self._on_group_tab_change,
        )
        self.main_cont.content.controls.insert(0, self.group_tabs)

        self.settings.on_click = self.open_settings
        self.auth_btn.on_click = self.open_auth_dialog

        progress_width = float("inf") if self.libs.glass_mobile else None
        # Keep the indicator inside the capsule's curved lower corners.
        progress_inset = (20 if self.phone and self.libs.glass_toolbar
                          and self.action_panel_position in {"top", "bottom"} else 0)
        progress_padding = ft.Padding.only(left=progress_inset, top=8, right=progress_inset)
        if self.phone:
            self.upload_progress = ft.ProgressBar(
                visible=False,
                width=progress_width,
                color=self.ProgressColor,
                bgcolor=self.ProgressBgColor,
                height=4,
            )
        else:
            self.upload_progress = ft.ProgressRing(
                visible=False,
                width=22,
                height=22,
                stroke_width=2.5,
                color=self.TxtColor,
            )
        self.upload_progress_cont = ft.Container(
            content=self.upload_progress,
            width=progress_width,
            padding=progress_padding,
            visible=False,
        )
        self.groups_progress = ft.ProgressBar(
            visible=False,
            width=progress_width,
            height=4,
            color=self.ProgressColor,
            bgcolor=self.ProgressBgColor,
            expand=True,
        )
        self.groups_progress_cont = ft.Container(
            content=self.groups_progress,
            width=progress_width,
            padding=progress_padding,
            visible=False,
        )
        self.cloud.set_upload_state_callback(self._set_upload_indicator)

        if self.phone:
            stxt = 'Поиск'
        else:
            stxt = 'Поиск'
        
        """Поле поиска по названию дела"""
        self.current_search = ""
        self.search_btn = self.libs.create_style_button(
            icon=ft.Icons.SEARCH,
            text=stxt,
        )
        self.search_btn.on_click=self.open_search
        self.search_btn.style.icon_size = 24
        self.search_field = ft.TextField(
            value="",
            hint_text="Найти дело…",
            color=self.TxtColor,
            border_color=self.BorderColor,
            bgcolor=self.ContBgColor,
            content_padding=12,
            border_radius=12,
            prefix_icon=ft.Icons.SEARCH_ROUNDED,
            text_size=self.libs.text_size(14),
            expand=True,
            visible=False,
            on_change=self.filter_tasks,
        )
        self.search_close_btn = ft.IconButton(
            icon=ft.Icons.CLOSE,
            icon_color=self.TxtColor,
            tooltip="Закрыть поиск",
            visible=False,
            on_click=self.close_search,
            width=44, height=44,
            icon_size=28 if self.phone else 32,
            style=ft.ButtonStyle(padding=4),
        )
        self.filter_btn = ft.IconButton(
            icon=ft.Icons.FILTER_ALT,
            icon_color=self.libs.FletIconColor,
            tooltip="Фильтр дел",
            on_click=self.open_task_filter_dialog,
            width=44, height=44,
            icon_size=24,
            style=ft.ButtonStyle(padding=4),
        )
        if self.phone:
            # На телефоне — первая строка в контейнере с делами.
            # Изначально показываем кнопку поиска, растянутую на всю ширину
            # контейнера с делами. После нажатия на неё в этой же строке
            # появляются поле ввода и кнопка-крестик для закрытия поиска.
            self.search_field.height = 45
            self.search_btn.expand = True
            self.search_row_widget = ft.Row(
                controls=[
                    self.search_btn,
                    self.search_field,
                    self.search_close_btn,
                    self.filter_btn,
                ],
                spacing=5,
                alignment=ft.MainAxisAlignment.SPACE_BETWEEN,
            )
            # НЕ добавляем здесь — update_tasks добавит при первом запуске
        else:
            # В Row(wrap=True) нельзя создавать Expanded, даже с flex=0:
            # Flet преобразует expand=False именно в Expanded(flex=0).
            self.search_field.expand = None
            self.search_field.width = 220

        widgets = self.libs.widgets_for_ask_task("", "Добавить дело", "Новое дело")
        self.entry_task = widgets["entry_task"]
        self.entry_task.autofocus = True
        self.collapse_task = self.libs.add_task_collapse_control(widgets)
        update_task_text = self.entry_task.on_change
        reminder = self.libs.task_reminder_checkbox()
        group = self.libs.create_task_dropdown(label="Группа дел", data="new-task-group")
        duplicate = ft.Text(
            "В этой группе уже есть дело с таким названием.",
            color=self.libs.colors["WarnTextColor"], size=self.libs.text_size(13),
            visible=False, data="new-task-duplicate",
        )
        task_names = set()

        def normalized_name(value):
            return " ".join((value or "").split()).casefold()

        def check_duplicate(_=None):
            name = normalized_name(self.entry_task.value)
            duplicate.visible = bool(name) and (group.value, name) in task_names
            self._update_control(duplicate)

        def on_title_change(event):
            update_task_text(event)
            check_duplicate()

        self.entry_task.on_change = on_title_change
        group.on_select = check_duplicate

        extra_info_label = ft.Text(
            "Выберите дополнительную информацию о деле",
            size=self.libs.text_size(16),
            weight=ft.FontWeight.W_500,
            color=self.TxtColor,
        )
        extra_info_dropdown = self.libs.create_task_dropdown(
            value="created_date",
            options=[
                ft.dropdown.Option(key="created_date", text="Дата создания дела"),
                ft.dropdown.Option(key="deadline", text="Дедлайн дела"),
                ft.dropdown.Option(key="priority", text="Важность дела"),
                ft.dropdown.Option(key="execution_period", text="Период выполнения"),
            ],
        )
        deadline_field = ft.TextField(
            label="Дедлайн дела",
            hint_text="Не выбран",
            width=self.libs.width_dialogs * 0.95,
            read_only=True,
            visible=False,
        )
        priority_dropdown = self.libs.create_task_dropdown(
            label="Важность дела",
            value="Неважно",
            options=[
                ft.dropdown.Option(key=value, text=value)
                for value in ("Неважно", "Важно", "Очень важно")
            ],
            visible=False,
        )
        priority_row = ft.Row([priority_dropdown], visible=False)
        period = ExecutionPeriodEditor(self)
        planning_day = None

        def set_deadline(picked):
            extra_info_dropdown.value = "deadline"
            deadline_picker.value = picked
            deadline_field.value = picked.strftime("%d-%m-%Y")
            deadline_field.error = None
            update_extra_controls()
            self.page.update()

        def pick_deadline(event):
            picked = self._picker_event_date(event)
            if picked:
                set_deadline(picked)

        deadline_picker = ft.DatePicker(
            current_date=local_today(self.web, self.page),
            on_change=pick_deadline, locale=ft.Locale("ru", "RU"),
        )
        self.page.overlay.append(deadline_picker)

        def open_deadline_picker(_):
            deadline_picker.current_date = planning_day or local_today(self.web, self.page)
            deadline_picker.open = True
            self.page.update()

        def select_time(_):
            if not period.date_field.value:
                period.reset(deadline_picker.value or planning_day or local_today(self.web, self.page))
            extra_info_dropdown.value = "execution_period"
            extra_section.expanded = True
            update_extra_controls()
            self.page.update()

        def clear_schedule(_):
            extra_info_dropdown.value = "created_date"
            deadline_field.value = ""
            deadline_field.error = None
            deadline_picker.value = None
            period.reset()
            extra_section.expanded = False
            update_extra_controls()
            self.page.update()

        today_button = self.libs.create_style_button("Сегодня")
        today_button.tooltip = "Дедлайн на сегодня"
        today_button.on_click = lambda _: set_deadline(local_today(self.web, self.page))
        date_button = self.libs.create_style_button("Дата")
        date_button.tooltip = "Выбрать дедлайн"
        date_button.on_click = open_deadline_picker
        time_button = self.libs.create_style_button("Время")
        time_button.tooltip = "Задать время выполнения"
        time_button.on_click = select_time
        for button in (today_button, date_button, time_button):
            button.style.padding = ft.Padding.symmetric(horizontal=12, vertical=8)
        clear_button = ft.IconButton(
            ft.Icons.CLOSE_ROUNDED, tooltip="Убрать дату и время", on_click=clear_schedule,
        )

        def update_extra_controls():
            selected = extra_info_dropdown.value
            deadline_field.visible = selected == "deadline"
            priority_dropdown.visible = selected == "priority"
            priority_row.visible = priority_dropdown.visible
            period.control.visible = selected == "execution_period"
            clear_button.visible = selected in ("deadline", "execution_period")
            sync_important()

        def select_extra_info(_):
            update_extra_controls()
            self.page.update()

        extra_info_dropdown.on_select = select_extra_info
        important_button, sync_important = self.libs.task_important_button(
            extra_info_dropdown, priority_dropdown, select_extra_info,
        )
        quick_actions = ft.Row([today_button, date_button, time_button, clear_button, important_button],
                               spacing=6, run_spacing=6, wrap=True)
        form_controls = widgets["Main Cont"].content.controls
        first_option = form_controls.index(self.entry_task) + 1
        form_controls[first_option:first_option] = [
            duplicate, ft.Row([group]), quick_actions,
        ]
        subtasks = SubtaskList(self.libs)
        attachments = AttachmentEditor(self.libs, back=self.back)
        sections = self.libs.create_task_form_sections(
            [reminder, extra_info_label, ft.Row([extra_info_dropdown]), priority_row, period.control],
            attachments.control,
        )
        form_controls[-1:-1] = [ft.Row([deadline_field], wrap=True), subtasks.control, *sections]
        extra_section = sections[0]
        if not isinstance(extra_section, ft.ExpansionTile):
            extra_section = extra_section.content

        self.create_task = widgets["btn_create_task"]
        refresh_parent = None

        def create_task(e):
            if extra_info_dropdown.value == "deadline" and not deadline_field.value:
                deadline_field.error = "Выберите дату дедлайна"
                self.page.update()
                return False
            period_values = period.values() if extra_info_dropdown.value == "execution_period" else {}
            if period_values is None:
                return False
            return self.add_task(
                e, self.entry_task.value, False, True, False,
                group_id=group.value,
                deadline=deadline_field.value if extra_info_dropdown.value == "deadline" else None,
                priority=priority_dropdown.value if extra_info_dropdown.value == "priority" else "Неважно",
                info_type=extra_info_dropdown.value,
                attachments=attachments.values(), subtasks=subtasks.items,
                collapse=self.collapse_task.value,
                reminder=reminder.value,
                refresh_parent=refresh_parent,
                **period_values,
            )
        self.create_task.on_click = create_task
        self.cancel = widgets["cancel"]
        self.cancel.on_click = self.close_dlg
        self.entry_task.on_submit = self.create_task.on_click
        cont_AC = widgets.get("Main Cont")
        cont_H = widgets.get("Header")

        self.new_task_dialog = None  # страница создаётся при каждом переходе

        def open_new_task(e=None, *, execution_date=None, execution_times=None, group_id=None,
                          refresh_schedule=None):
            nonlocal planning_day, refresh_parent, task_names
            if group_id is None and self.back.get_group_type(self.current_group_id) == 'notes':
                self.open_note_editor()
                return
            groups = {item["id"]: item["name"] for item in self.back.get_groups()
                      if item.get("type") != "notes"}
            group.options = [ft.dropdown.Option(key=ident, text=name) for ident, name in groups.items()]
            target = group_id or self.current_group_id
            group.value = target if target in groups else "default"
            task_names = {(task.get("group") or "default", normalized_name(task.get("name")))
                          for task in self.back.read_tasks() if isinstance(task.get("name"), str)}
            duplicate.visible = False
            planning_day = execution_date
            refresh_parent = refresh_schedule
            scheduled = execution_date is not None
            self.entry_task.value = ""
            self.entry_task.label = "Название дела"
            self.entry_task.hint_text = None
            self.entry_task.border_color = None
            self.entry_task.error = None
            self.collapse_task.value = False
            reminder.value = False
            self.libs.update_text_counter(self.entry_task)
            extra_info_dropdown.value = "execution_period" if scheduled else "created_date"
            extra_section.expanded = scheduled
            deadline_field.value = ""
            deadline_field.error = None
            deadline_picker.value = None
            deadline_picker.open = False
            period.reset(execution_date, times=execution_times)
            priority_dropdown.value = "Неважно"
            attachments.reset()
            subtasks.reset()
            update_extra_controls()
            self.open_page(cont_H, cont_AC, self.cancel, "new-task")

        self.open_new_task = open_new_task
        self.button_add_task.on_click = open_new_task

    def build_status_border(self, visible):
        """Создаёт нижний разделитель главного контейнера."""
        return ft.Container(
            content=ft.Column([]),
            height=20,
            visible=visible,
        )

    def build_main_conts(self, page):
        """Задание контейнеров"""
        pustoy_row = ft.Row(
            [], spacing=8, wrap=not self.phone, run_spacing=8,
            alignment=ft.MainAxisAlignment.SPACE_BETWEEN if self.phone else ft.MainAxisAlignment.START,
        )
        self.btns_cont = ft.Container(
            content=pustoy_row,
            bgcolor=self.ContBgColor,
            border=ft.Border.all(1, self.colors["SoftBorderColor"]),
            border_radius=16,
            padding=12,
            
            # expand = True
        )
        if self.phone:
            pustoy_row.scroll=ft.ScrollMode.AUTO

            
        spacer = ft.Row(
            [ft.Container(), ft.Container()],
            alignment=ft.MainAxisAlignment.SPACE_BETWEEN,
            height=0,
        )

        self.tasks_cont = self.libs.host(
            content=LazyListView(
                [spacer], spacing=8, scroll=ft.ScrollMode.AUTO,
                build_controls_on_demand=True, expand=True,
                # The screen edge padding is the only horizontal card inset.
                padding=0,
            ),
            padding=ft.Padding.symmetric(vertical=10 if self.phone else 16),
            expand=True,
        )

        self.task_heading = ft.Text(
            "Мои дела", size=self.libs.text_size(24 if self.phone else 28),
            weight=ft.FontWeight.W_600, color=self.TxtColor,
            max_lines=2, overflow=ft.TextOverflow.ELLIPSIS,
        )
        self.task_summary = ft.Text("", size=self.libs.text_size(13), color=self.colors["MutedColor"])
        self.task_progress = ft.ProgressBar(
            value=0, height=6, border_radius=3,
            color=self.colors["ProgressColor"],
            bgcolor=self.colors["ProgressBgColor"],
        )
        overview = ft.Container(
            content=ft.Column([
                self.task_heading, self.task_summary, self.task_progress,
            ], spacing=8),
            padding=ft.Padding.symmetric(horizontal=4, vertical=10),
        )
        self.task_overview = overview

        # На сайте не добавляем искусственный верхний spacer. В нативных
        # клиентах сохраняем прежний отступ.
        leading_controls = [] if self.libs.web else [ft.Container(height=5)]

        if self.phone:
            self.main_cont = self.libs.host(
                # На сайте дополнительный отступ над вкладками не нужен.
                padding=ft.Padding.only(top=0 if self.libs.web else self.libs.height_for_dlg_spacer),
                content=ft.Column(
                    controls=leading_controls + [
                        overview,
                        self.tasks_cont,
                        self.btns_cont,
                    ],
                    alignment=ft.MainAxisAlignment.SPACE_BETWEEN,
                    horizontal_alignment=ft.CrossAxisAlignment.STRETCH,
                ),
                expand=True,
            )
        else:
            self.main_cont = self.libs.host(
                content=ft.Column(
                    controls=leading_controls + [
                        self.btns_cont,
                        overview,
                        self.tasks_cont,
                    ],
                    alignment=ft.MainAxisAlignment.SPACE_BETWEEN,
                    horizontal_alignment=ft.CrossAxisAlignment.STRETCH,
                ),
                expand=True,
            )
        return self.main_cont, self.btns_cont, self.tasks_cont

    def build_loading_widget(self, *, on_exit=None, on_catch=None):
        """Индикатор с отдельной декоративной игрой для долгой загрузки."""
        return LoadingScreen(self.libs, on_exit=on_exit, on_catch=on_catch)

__all__ = ["MainWidgets", "Utils3"]
