"""A day overview and an hourly table for scheduled execution periods."""

import asyncio
from datetime import date, time, timedelta
from math import ceil

import flet as ft
from PIL import ImageFont

from Backend.app_paths import get_assets_dir
from Backend.core import local_now
from Backend.execution_period import describe_execution_period
from Backend.schedule import build_daily_deadlines, build_daily_schedule, build_overdue_schedule
from .controls import ActionIconButton
from .execution_period import ExecutionPeriodColor
from .schedule import (
    KINDS, WEEKDAYS, schedule_cell_fills, schedule_mode_switch, schedule_width, show_schedule_entries,
)
from .typography import FONT_ASSETS
from .subtasks import confirm_completion


MONTH_NAMES = (
    "января", "февраля", "марта", "апреля", "мая", "июня",
    "июля", "августа", "сентября", "октября", "ноября", "декабря",
)


class _ScheduleLayout(ft.Column):
    def __init__(self, controls, on_minute):
        super().__init__(controls, spacing=12)
        self._on_minute = on_minute
        self._clock = None

    def did_mount(self):
        self._clock = self.page.run_task(self._run_clock)

    def will_unmount(self):
        if self._clock is not None:
            self._clock.cancel()
            self._clock = None

    async def _run_clock(self):
        page = self.page
        now = local_now(page.web, page)
        while True:
            await asyncio.sleep(60 - now.second - now.microsecond / 1_000_000)
            now = local_now(page.web, page)
            self._on_minute(now)


class _SchedulePeriodLabel(ft.Container):
    def __init__(self, content, period_color):
        self._period_color = period_color
        color, _ = period_color.current()
        super().__init__(content, border=self._period_border(color), padding=ft.Padding.only(left=5))

    @staticmethod
    def _period_border(color):
        return ft.Border(left=ft.BorderSide(3, color))

    def did_mount(self):
        self._period_color.start(self.page, self.border.left.color, self._apply_border_color)

    def will_unmount(self):
        self._period_color.stop()

    def _apply_border_color(self, color):
        self.border = self._period_border(color)
        self.update()


class DailyTaskSchedule:
    CELL_PREVIEW_LIMIT = 3
    DAY_PAGE_SIZE = 40
    TIME_WIDTH = 104
    NARROW_TIME_WIDTH = 84
    GROUP_WIDTH = 200
    MIN_GROUP_WIDTH = 180
    PANEL_PADDING = 14
    PANEL_BORDER_WIDTH = 1
    CELL_PADDING = 8
    CELL_BORDER_WIDTH = 0.5
    LAST_DAY = date.max - timedelta(days=1)  # The schedule also needs the following midnight.

    def __init__(self, front, *, back_tooltip="Назад", day=None, group_id="", status_sort=None):
        self.front = front
        self.libs = front.libs
        self.colors = self.libs.colors
        self.cell_fill, self.secondary_cell_fill = schedule_cell_fills(self.libs)
        self.width = schedule_width(front)
        compact = front.phone or self.width < 820
        self.groups = {}
        today = local_now(front.web, front.page).date()
        self.selected_day = day if day != today else None
        self._focus_card = None
        self._hour_dialog = None
        self.header = self.libs.create_style_header(
            "Расписание на день", width=self.width, back_tooltip=back_tooltip,
        )
        self.back = self.header._nd_dialog_back
        self.date_title = ft.Text(
            size=self.libs.text_size(15 if compact else 17), color=self.colors["TxtColor"],
            weight=ft.FontWeight.W_600, width=None if compact else 192,
            expand=True if compact else None,
        )
        self.previous = ActionIconButton(
            ft.Icons.CHEVRON_LEFT_ROUNDED, tooltip="Предыдущий день",
            icon_color=self.colors["TxtColor"], on_click=lambda _: self.move_day(-1),
        )
        self.next = ActionIconButton(
            ft.Icons.CHEVRON_RIGHT_ROUNDED, tooltip="Следующий день",
            icon_color=self.colors["TxtColor"], on_click=lambda _: self.move_day(1),
        )
        self.today_button = ActionIconButton(
            ft.Icons.TODAY_ROUNDED, tooltip="Перейти к сегодняшнему дню",
            icon_color=self.colors["TxtColor"], on_click=self.go_today,
        )
        self.group_filter = ft.Dropdown(
            value=group_id, label="Группа дел", width=None if compact else 240,
            expand=True if compact else None, options=[],
            text_size=self.libs.text_size(13), color=self.colors["TxtColor"],
            border_color=self.colors["BorderColor"], dense=True,
            on_select=lambda _: self.refresh(focus=True),
        )
        self.status_filter = self.libs.create_task_status_filter(
            front.current_status_sort if status_sort is None else status_sort,
            label="Дополнительный фильтр",
            width=self.width - 2 * (self.PANEL_PADDING + self.PANEL_BORDER_WIDTH) if compact else 250,
            text_size=self.libs.text_size(13), color=self.colors["TxtColor"],
            border_color=self.colors["BorderColor"], dense=True,
            on_select=lambda _: self.refresh(),
        )
        self.refresh_button = ActionIconButton(
            ft.Icons.REFRESH_ROUNDED, tooltip="Обновить расписание",
            icon_color=self.colors["TxtColor"], on_click=lambda _: self.refresh(),
        )
        self.back_button = self.libs.create_style_button("Назад", ft.Icons.ARROW_BACK_ROUNDED)
        self.back_button.tooltip = back_tooltip
        self.back_button.on_click = front.close_page
        self.add_task_button = self.libs.create_style_button("Добавить дело", ft.Icons.ADD_ROUNDED, primary=True)
        self.add_task_button.on_click = self.open_new_task
        if compact and not front.phone:
            self.add_task_button.style.padding = ft.Padding.symmetric(horizontal=12, vertical=8)
        self.mode_switch = schedule_mode_switch(
            self.libs, "day", lambda: front.open_month_schedule(
                day=self.day, group_id=self.group_filter.value, back_tooltip=back_tooltip,
                status_sort=self.status_filter.value, replace=True,
            ),
        )
        self.view_switch = ft.SegmentedButton(
            segments=[ft.Segment("list", label="Список"), ft.Segment("table", label="Таблица")],
            selected=["list"], show_selected_icon=False,
            style=ft.ButtonStyle(
                color=self.colors["TxtColor"],
                bgcolor={ft.ControlState.SELECTED: ft.Colors.with_opacity(0.16, self.colors["ProgressColor"])},
                side=ft.BorderSide(1, self.colors["SoftBorderColor"]),
                text_style=ft.TextStyle(size=self.libs.text_size(13)),
            ),
            on_change=self.switch_view,
        )
        self.summary = ft.Text(size=self.libs.text_size(12), color=self.colors["MutedColor"])
        self.empty = ft.Text(size=self.libs.text_size(13), color=self.colors["MutedColor"])
        self.listing = ft.Column(spacing=8, scroll=None if front.phone else ft.ScrollMode.AUTO)
        self.grid = ft.Column(spacing=0, tight=True)
        self.grid._nd_glass_disabled = True
        self.table = ft.Row([self.grid], scroll=ft.ScrollMode.AUTO, spacing=0)
        self.body = ft.Container(content=self.listing, expand=True)
        navigation = ft.Row(
            [self.date_title, self.previous, self.next, self.today_button],
            spacing=4,
        )
        toolbar = ([navigation, self.mode_switch, ft.Row([self.group_filter, self.refresh_button], spacing=8)]
                   if compact else [
                       ft.Row([navigation, self.mode_switch, ft.Container(expand=True),
                               self.group_filter, self.refresh_button], spacing=12),
                   ])
        self.undo_button = None
        view_controls = [self.view_switch] if front.phone else [self.back_button, self.add_task_button, self.view_switch]
        view_controls.append(ActionIconButton(
            ft.Icons.LEADERBOARD_ROUNDED, tooltip="Таблица лидеров", icon_color=self.colors["TxtColor"],
            on_click=lambda _: front.open_leaderboard(),
        ))
        self.layout = _ScheduleLayout([
            ft.Container(ft.Column(toolbar, spacing=14), padding=ft.Padding.only(top=8)),
            ft.Row([*view_controls, self.status_filter], spacing=8, run_spacing=8, wrap=True),
            self.summary, self.empty, self.body,
        ], self.refresh_clock)
        self.content = self.libs.host(
            content=self.layout, width=self.width, expand=True, padding=self.PANEL_PADDING,
            bgcolor=self.colors["ContBgColor"], border_radius=16,
            border=ft.Border.all(self.PANEL_BORDER_WIDTH, self.colors["SoftBorderColor"]),
        )
        self.screen_content = self.content
        if front.phone:
            self.undo_button = self.libs.create_style_button("Отмена", ft.Icons.UNDO_ROUNDED)
            self.undo_button.tooltip = "Отменить последнее действие"
            self.undo_button.disabled = not front.back.can_undo()
            self.undo_button.on_click = lambda _: front.undo_last_action(refresh_schedule=self.refresh)
            actions = ft.Row([self.back_button, self.add_task_button, self.undo_button])
            panel = ft.Container(
                ft.Column([actions]), bgcolor=self.colors["ContBgColor"],
                border=ft.Border.all(self.PANEL_BORDER_WIDTH, self.colors["SoftBorderColor"]),
            )
            self.libs.style_glass_toolbar(panel, actions, labels=("Назад", "Добавить дело", "Отмена"))
            if self.libs.glass_mobile:
                bottom = 16
                inset = self.libs.MOBILE_TOOLBAR_BUTTON_HEIGHT + 2 * panel.padding + bottom
                self.layout.controls.append(ft.Container(height=inset))
                self.content.expand = None
                self.screen_content = ft.Stack([
                    self.content, ft.Container(panel, left=10, right=10, bottom=bottom),
                ], expand=True, fit=ft.StackFit.EXPAND)
            else:
                self.screen_content = ft.Column([self.content, panel], expand=True, spacing=8,
                                                horizontal_alignment=ft.CrossAxisAlignment.STRETCH)
        self._layout_view()
        self.refresh(update=False, focus=True)

    def _layout_view(self):
        show_table = self.view_switch.selected == ["table"]
        self.body.content = self.table if show_table else self.listing
        scroll_together = self.front.phone or show_table
        self.layout.scroll = ft.ScrollMode.AUTO if scroll_together else None
        self.body.expand = None if scroll_together else True

    def switch_view(self, _):
        self._layout_view()
        self.refresh(focus=True)

    def move_day(self, offset):
        ordinal = self.day.toordinal() + offset
        if date.min.toordinal() <= ordinal <= self.LAST_DAY.toordinal():
            day = date.fromordinal(ordinal)
            self.selected_day = None if day == self.today else day
            self.refresh(focus=True)

    def go_today(self, _=None):
        self.selected_day = None
        self.refresh(focus=True)

    def open_new_task(self, _, *, hour=None, group_id=None):
        group_id = group_id or self.group_filter.value or self.front.current_group_id
        if group_id not in self.groups:
            group_id = "default"
        times = (time(hour), time((hour + 1) % 24)) if hour is not None else None
        self.front.open_new_task(
            execution_date=self.day,
            execution_times=times,
            group_id=group_id,
            refresh_schedule=lambda: self.refresh(update=False),
        )

    def show_entry(self, entry):
        period = describe_execution_period({
            "execution_start": entry.start.isoformat(timespec="minutes"),
            "execution_end": entry.end.isoformat(timespec="minutes"),
        })
        details = [entry.name, period, f"Группа: {self.groups[entry.group]}"]
        if entry.completed:
            details.append("Выполнено")
        self.libs.open_dialog(
            "Дело в расписании", "\n\n".join(details), self.front.page, linkify=True, scrollable=True,
        )

    def entry_card(self, entry, *, list_view=False, status=None, compact=False):
        color = self.colors["SuccessColor"] if entry.completed else self.colors["ProgressColor"]
        if compact:
            color = self.colors["TxtColor"]
        start_format = end_format = "%H:%M"
        if list_view:
            start_format = "%H:%M" if entry.start.date() == self.day else "%d.%m %H:%M"
            end_format = "%H:%M" if entry.end.date() == self.day else "%d.%m %H:%M"
        time_range = f"{entry.start:{start_format}}–{entry.end:{end_format}}"
        time_label = ft.Text(time_range, size=self.libs.text_size(12 if list_view else 11), color=color)
        if status:
            time_label = ft.Row([
                time_label,
                ft.Text(status, size=self.libs.text_size(11), weight=ft.FontWeight.W_600,
                        color=self.colors["TxtColor"]),
            ], spacing=8, run_spacing=4, wrap=True)
        details = [_SchedulePeriodLabel(time_label, ExecutionPeriodColor(
            (entry.start, entry.end), self.colors, lambda: local_now(self.front.web, self.front.page),
        ))]
        if list_view:
            details.append(ft.Text(self.groups[entry.group], size=self.libs.text_size(11),
                                   color=self.colors["MutedColor"], max_lines=1,
                                   overflow=ft.TextOverflow.ELLIPSIS))
        interactive = isinstance(entry.task_id, str) and bool(entry.task_id)
        task = self._tasks_by_id.get(entry.task_id, {}) if interactive else {}
        card, _, checkbox = self.front._create_task_card(
            entry.name, entry.completed, entry.task_id, on_saved=self._task_saved,
            subtasks=task.get("subtasks"), refresh_subtasks=self.refresh,
            on_deleted=self._task_deleted, before_open=self._close_hour_dialog,
            interactive=interactive, compact=compact, extra_details=details,
            attachments=None if compact else task.get("attachments"),
            collapse=not compact and task.get("collapse", False),
        )
        checkbox.semantics_label = f"Выполнено: {entry.name}"
        checkbox.on_change = lambda _: confirm_completion(
            self.libs, checkbox, task.get("subtasks") or [],
            lambda: self.set_completed(entry.task_id, checkbox.value),
        )
        card.tooltip = f"{entry.name}\n{time_range}\n{self.groups[entry.group]}"
        card.on_click = lambda _: self.show_entry(entry)
        card.data = entry
        return card

    def _agenda_card(self, entry, *, overdue=False):
        is_deadline = entry.kind == "deadline"
        label = f"До {entry.date:%d.%m.%Y}" if is_deadline else KINDS[entry.kind][0]
        group = self.groups[entry.group]
        details = [ft.Text(size=self.libs.text_size(12), color=self.colors["MutedColor"], spans=[
            ft.TextSpan(label, style=ft.TextStyle(color=self.front.utils.deadline_color(entry.date))
                        if is_deadline else None),
            ft.TextSpan(f" · {group}"),
        ])]

        def show_details(_):
            lines = [entry.name, f"{label} · {group}"]
            if entry.detail:
                lines.append(entry.detail)
            if entry.completed:
                lines.append("Выполнено")
            self.libs.open_dialog("Дело в расписании", "\n\n".join(lines), self.front.page,
                                  linkify=True, scrollable=True)

        task = self._tasks_by_id.get(entry.task_id)
        if task is None:
            return ft.Container(
                ft.Column([self.libs.linked_text(entry.name, color=self.colors["TxtColor"]), *details], spacing=4),
                padding=12, border_radius=12, bgcolor=self.colors["ContBgColor"],
                border=ft.Border.all(1, self.colors["SoftBorderColor"]),
                on_click=show_details, data=entry,
            )
        if overdue:
            card_options = {"extra_details": details}
        else:
            card_options = dict(
                created_date=task.get("created_date"), group_id=entry.group,
                group_settings=self._group_settings.get(entry.group),
                deadline=task.get("deadline"), priority=task.get("priority", "Неважно"),
                info_type="deadline" if is_deadline else task.get("info_type", "created_date"),
                execution_start=task.get("execution_start"), execution_end=task.get("execution_end"),
            )
        card, _, checkbox = self.front._create_task_card(
            entry.name, entry.completed, entry.task_id, on_saved=self._task_saved,
            subtasks=task.get("subtasks"), refresh_subtasks=self.refresh,
            on_deleted=self._task_deleted,
            attachments=task.get("attachments"), collapse=task.get("collapse", False),
            **card_options,
        )
        checkbox.semantics_label = f"Выполнено: {entry.name}"
        checkbox.on_change = lambda _: confirm_completion(
            self.libs, checkbox, task.get("subtasks") or [],
            lambda: self.set_completed(entry.task_id, checkbox.value),
        )
        card.on_click = show_details
        card.data = entry
        return card

    def _close_hour_dialog(self):
        if self._hour_dialog is not None and self._hour_dialog[0].open:
            self.front.page.pop_dialog()
            self._hour_dialog = None

    def _task_saved(self, _card, _name):
        self.refresh(update=False)
        self.front.close_page()
        self.front.cloud.alg_for_redact()

    def _task_deleted(self, _card):
        self.refresh()

    def set_completed(self, task_id, completed):
        try:
            self.front.back.redact_statusB(task_id, completed)
        except (OSError, RuntimeError, ValueError):
            self.refresh()
            self.libs.open_dialog(
                "Расписание на день", "Не удалось сохранить отметку. Попробуйте ещё раз.",
                self.front.page,
            )
            return
        self.refresh()
        self.front.cloud.alg_for_redact()

    def show_hour(self, hour, group):
        day = self.day
        self._hour_dialog = show_schedule_entries(
            self, lambda: self.hour_entries.get((hour, group), []) if self.day == day else [],
            f"{self.groups[group]} · {hour:02d}:00–{hour + 1:02d}:00 · {day:%d.%m.%Y}",
            f"schedule-hour-{day}-{hour}-{group}",
        )

    def _cell(self, content, width, *, header=False, padding=CELL_PADDING, data=None):
        return ft.Container(
            content=content, width=width, padding=padding, data=data,
            bgcolor=self.secondary_cell_fill if header else self.cell_fill,
            border=ft.Border.all(self.CELL_BORDER_WIDTH, self.colors["SoftBorderColor"]),
        )

    def _column_widths(self, groups, groups_with_entries, regular_width, heading_size):
        widths = dict.fromkeys(groups, regular_width)
        empty_groups = groups.keys() - groups_with_entries
        if not empty_groups:
            return widths

        family = self.front.page.theme.font_family
        relative_font_path = FONT_ASSETS.get(family, FONT_ASSETS["Ubuntu"])
        try:
            font = ImageFont.truetype(str(get_assets_dir() / relative_font_path), heading_size)
        except OSError:
            font = None

        horizontal_insets = 2 * (self.CELL_PADDING + self.CELL_BORDER_WIDTH)
        for group in empty_groups:
            lines = groups[group].splitlines() or [""]
            if font is None:
                text_width = max(map(len, lines)) * heading_size * 0.65
            else:
                text_width = max(font.getlength(line) for line in lines)
            # Allow for the semibold heading and differences in the platform's default font.
            widths[group] = min(regular_width, ceil(text_width * 1.1 + horizontal_insets))
        return widths

    def refresh(self, update=True, *, focus=False):
        now = local_now(self.front.web, self.front.page)
        self.today = now.date()
        self.day = self.selected_day or self.today
        is_today = self.day == self.today
        self.previous.disabled = self.day == date.min
        self.next.disabled = self.day >= self.LAST_DAY
        self.today_button.disabled = self.selected_day is None
        self.mode_switch.disabled = not 1900 <= self.day.year <= 9998
        self._group_settings = {
            group["id"]: group for group in self.front.back.get_groups()
            if group.get("type") != "notes"
        }
        self.groups = {group_id: group["name"] for group_id, group in self._group_settings.items()}
        if "default" not in self.groups:
            self.groups = {"default": "Без группы", **self.groups}
        self.group_filter.options = [
            ft.dropdown.Option(key="", text="Все группы"),
            *[ft.dropdown.Option(key=ident, text=name) for ident, name in self.groups.items()],
        ]
        if self.group_filter.value not in self.groups:
            self.group_filter.value = ""
        selected_groups = ({self.group_filter.value: self.groups[self.group_filter.value]}
                           if self.group_filter.value else self.groups)
        tasks = self.front.back.read_tasks()
        self.entries = build_daily_schedule(tasks, self.day, selected_groups)
        self._tasks_by_id = {
            task["id"]: task for task in tasks
            if isinstance(task, dict) and isinstance(task.get("id"), str)
        }
        self.date_title.value = (
            f"Сегодня, {self.day.day} {MONTH_NAMES[self.day.month - 1]}" if is_today
            else f"{self.day:%d.%m.%Y} · {WEEKDAYS[self.day.weekday()]}"
        )
        groups_with_entries = {entry.group for entry in self.entries}
        list_view = self.body.content is self.listing
        if list_view:
            self.overdue = build_overdue_schedule(tasks, self.day, selected_groups) if is_today else []
            shown = {entry.task_id for entry in (*self.entries, *self.overdue) if entry.task_id}
            tomorrow = self.day + timedelta(days=1)
            deadlines = build_daily_deadlines(
                tasks, self.day, selected_groups, include_tomorrow=is_today and tomorrow <= self.LAST_DAY,
            )
            self.due = []
            for entry in deadlines:
                if entry.task_id not in self._tasks_by_id or entry.task_id in shown:
                    continue
                self.due.append(entry)
                shown.add(entry.task_id)
            scheduled = self.front.back2.read_schedule(
                self.day, self.day, self.group_filter.value or None, today=self.today,
            ).get(self.day, [])
            for entry in scheduled:
                if (entry.kind in ("execution_period", "deadline") or entry.group not in selected_groups
                        or entry.task_id not in self._tasks_by_id or entry.task_id in shown):
                    continue
                self.due.append(entry)
                shown.add(entry.task_id)
        else:
            self.overdue = self.due = []
        other_entries = (*self.overdue, *self.due)
        count = len(self.entries) + len(other_entries)
        group_count = len(groups_with_entries | {entry.group for entry in other_entries})
        day_label = "на сегодня" if is_today else "на выбранный день"
        summary_label = "в расписании" if any(entry.kind == "deadline" and entry.date > self.day
                                              for entry in other_entries) else day_label
        self.summary.value = (
            f"Дел {summary_label}: {count}   ·   Групп с делами: {group_count}"
        )
        self.empty.value = (
            f"{day_label.capitalize()} ничего не запланировано." if list_view else
            f"{day_label.capitalize()} нет дел с периодом выполнения."
        )
        self.empty.visible = count == 0
        if list_view:
            self._render_list(self._list_statuses(now), focus=focus)
        else:
            self._focus_card = None
            self._render_table(selected_groups, groups_with_entries)
        if update:
            self.front.page.update()

    def _list_statuses(self, now):
        active = set()
        upcoming = None
        if now.date() == self.day:
            # Execution periods store local wall times without a timezone.
            now = now.replace(tzinfo=None)
            for index, entry in enumerate(self.entries):
                if entry.completed:
                    continue
                if entry.start <= now < entry.end:
                    active.add(index)
                elif entry.start > now and upcoming is None:
                    upcoming = index
        return active, upcoming

    def _render_list(self, statuses, *, focus=False):
        self._shown_statuses = statuses
        active, upcoming = statuses
        status_sort = self.status_filter.value
        cards = [self.entry_card(entry, list_view=True, status=(
            "Сейчас" if index in active else "Следующее" if index == upcoming else None
        )) for index, entry in enumerate(self.entries)]
        self._focus_card = None
        if (focus and not self.front.phone and cards and not (self.overdue or self.due)
                and status_sort == "disabled"):
            index = min(active) if active else upcoming
            self._focus_card = cards[index if index is not None else 0]
            self._focus_card.key = ft.ScrollKey("schedule-list-focus")
            self._focus_card.on_size_change = self._scroll_to_focus
        sections = (
            ("Просрочено", [self._agenda_card(entry, overdue=True) for entry in self.overdue]),
            ("По времени", cards),
            ("До конца дня", [self._agenda_card(entry) for entry in self.due]),
        )
        if status_sort in ("incomplete_first", "complete_first"):
            completed = [card for _, section in sections for card in section if card.data.completed]
            completed_section = ("Выполненные", completed)
            remaining = [(title, [card for card in section if not card.data.completed])
                         for title, section in sections]
            sections = ([completed_section, *remaining] if status_sort == "complete_first"
                        else [*remaining, completed_section])
        self.listing.controls = []
        for title, section_cards in sections:
            if section_cards:
                self.listing.controls.append(ft.Text(title, size=self.libs.text_size(15),
                                                     color=self.colors["TxtColor"],
                                                     weight=ft.FontWeight.W_600))
                self.listing.controls.extend(section_cards)

    async def _scroll_to_focus(self, event):
        if event.control is self._focus_card:
            self._focus_card = None
            event.control.on_size_change = None
            await self.listing.scroll_to(scroll_key=event.control.key, duration=200)

    def refresh_clock(self, now):
        if self.content.is_isolated():
            return
        if now.date() != self.today:
            self.refresh(focus=True)
        elif self.body.content is self.listing:
            statuses = self._list_statuses(now)
            if statuses != self._shown_statuses:
                self._render_list(statuses)
                self.front._update_control(self.listing)

    def _render_table(self, selected_groups, groups_with_entries):
        self.hour_entries = {}
        status_sort = self.status_filter.value
        entries = self.entries
        if status_sort in ("incomplete_first", "complete_first"):
            entries = sorted(entries, key=lambda entry: entry.completed, reverse=status_sort == "complete_first")
        for entry in entries:
            for hour in entry.hours_on(self.day):
                self.hour_entries.setdefault((hour, entry.group), []).append(entry)
        table_width = self.width - 2 * (self.PANEL_PADDING + self.PANEL_BORDER_WIDTH)
        time_width = min(self.TIME_WIDTH, max(self.NARROW_TIME_WIDTH, table_width - self.GROUP_WIDTH))
        group_space = table_width - time_width
        minimum_group_width = min(self.GROUP_WIDTH, max(self.MIN_GROUP_WIDTH, group_space))
        cell_width = max(minimum_group_width, group_space / len(selected_groups))
        heading_size = self.libs.text_size(12)
        column_widths = self._column_widths(selected_groups, groups_with_entries, cell_width, heading_size)

        def heading(text):
            return ft.Text(text, size=heading_size, weight=ft.FontWeight.W_600,
                           color=self.colors["MutedColor"])

        rows = [ft.Row([
            self._cell(heading("Время"), time_width, header=True),
            *[self._cell(heading(name), column_widths[ident], header=True, data=ident)
              for ident, name in selected_groups.items()],
        ], spacing=0, intrinsic_height=True, vertical_alignment=ft.CrossAxisAlignment.STRETCH)]
        occupied_hours = {hour for hour, _ in self.hour_entries}
        compact_padding = ft.Padding.only(left=6, top=4, bottom=4)
        for hour in range(24):
            occupied = hour in occupied_hours
            separator = "\n" if occupied else "–"
            cells = [self._cell(
                heading(f"{hour:02d}:00{separator}{hour + 1:02d}:00"), time_width,
                header=True, padding=self.CELL_PADDING if occupied else compact_padding,
            )]
            for group in selected_groups:
                entries = self.hour_entries.get((hour, group), [])
                controls = [self.entry_card(entry, compact=True) for entry in entries[:self.CELL_PREVIEW_LIMIT]]
                if len(entries) > self.CELL_PREVIEW_LIMIT:
                    controls.append(ft.TextButton(
                        f"Ещё {len(entries) - self.CELL_PREVIEW_LIMIT}", tooltip="Все дела за этот час",
                        on_click=lambda _, h=hour, g=group: self.show_hour(h, g),
                    ))
                cell = self._cell(
                    ft.Column(controls, spacing=6, tight=True), column_widths[group], data=(hour, group),
                )
                cell.on_click = lambda event, h=hour, g=group: self.open_new_task(event, hour=h, group_id=g)
                cells.append(cell)
            rows.append(ft.Row(cells, spacing=0, intrinsic_height=True,
                               vertical_alignment=ft.CrossAxisAlignment.STRETCH, data=hour))
        self.grid.controls = rows
        if self._hour_dialog is not None:
            dialog, render = self._hour_dialog
            if dialog.open:
                render()
            else:
                self._hour_dialog = None
