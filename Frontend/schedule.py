"""Monthly task calendar shared by desktop, Android, and the web client."""

import calendar
from datetime import date

import flet as ft

from Backend.core import local_today


MONTHS = (
    "Январь", "Февраль", "Март", "Апрель", "Май", "Июнь",
    "Июль", "Август", "Сентябрь", "Октябрь", "Ноябрь", "Декабрь",
)
WEEKDAYS = ("Понедельник", "Вторник", "Среда", "Четверг", "Пятница", "Суббота", "Воскресенье")
SHORT_WEEKDAYS = ("Пн", "Вт", "Ср", "Чт", "Пт", "Сб", "Вс")
KINDS = {
    "repeat": ("Повтор", ft.Icons.REPEAT_ROUNDED),
    "postponed": ("Отложено", ft.Icons.SCHEDULE_ROUNDED),
    "deadline": ("Дедлайн", ft.Icons.FLAG_OUTLINED),
    "execution_period": ("По времени", ft.Icons.ACCESS_TIME_ROUNDED),
    "generated": ("Запланировано", ft.Icons.EVENT_AVAILABLE_ROUNDED),
}


def schedule_cell_fills(libs):
    body = libs.colors["ContBgColor"]
    secondary = libs.colors["BgColor"]
    if libs.glass or libs.glass_toolbar:
        return ft.Colors.with_opacity(0.42, body), ft.Colors.with_opacity(0.56, secondary)
    return body, secondary


def schedule_width(front):
    viewport = front.page.width
    if not viewport or (front.phone and viewport < 260):
        # The web client can initially report physical pixels scaled twice.
        viewport = 360 if front.phone else 1280
    padding = front.page_edge_padding
    inset = padding.left + padding.right if isinstance(padding, ft.Padding) else 2 * padding
    return min(1200, max(260, viewport - inset))


def schedule_mode_switch(libs, mode, on_switch):
    return ft.SegmentedButton(
        segments=[ft.Segment("day", label="День"), ft.Segment("month", label="Месяц")],
        selected=[mode], show_selected_icon=False,
        style=ft.ButtonStyle(
            color=libs.colors["TxtColor"],
            bgcolor={ft.ControlState.SELECTED: ft.Colors.with_opacity(0.16, libs.colors["ProgressColor"])},
            side=ft.BorderSide(1, libs.colors["SoftBorderColor"]),
            text_style=ft.TextStyle(size=libs.text_size(13)),
        ),
        on_change=lambda event: on_switch() if event.control.selected != [mode] else None,
    )


def show_schedule_entries(view, read_entries, title, key):
    """Open a bounded page of entries from a month day or an hourly cell."""
    if not read_entries():
        return
    page_index = 0
    listing = ft.ListView(expand=True, spacing=8, build_controls_on_demand=True)
    counter = ft.Text(size=view.libs.text_size(12), color=view.colors["MutedColor"])
    previous = ft.IconButton(
        ft.Icons.CHEVRON_LEFT_ROUNDED, tooltip="Предыдущие дела",
        icon_color=view.colors["TxtColor"],
    )
    next_button = ft.IconButton(
        ft.Icons.CHEVRON_RIGHT_ROUNDED, tooltip="Следующие дела",
        icon_color=view.colors["TxtColor"],
    )

    def render(offset=0):
        nonlocal page_index
        entries = read_entries()
        last_page = max(0, (len(entries) - 1) // view.DAY_PAGE_SIZE)
        page_index = min(last_page, max(0, page_index + offset))
        start = page_index * view.DAY_PAGE_SIZE
        end = min(start + view.DAY_PAGE_SIZE, len(entries))
        listing.controls = [view.entry_card(entry) for entry in entries[start:end]]
        listing.key = f"{key}-{page_index}"
        counter.value = f"{start + 1}–{end} из {len(entries)}" if entries else "Нет дел"
        previous.disabled = page_index == 0
        next_button.disabled = end == len(entries)

    def move(offset):
        render(offset)
        view.front.page.update()

    previous.on_click = lambda _: move(-1)
    next_button.on_click = lambda _: move(1)
    render()
    dialog = ft.AlertDialog(
        title=view.libs.create_dialog_title(title),
        content=ft.Container(
            ft.Column([
                listing,
                ft.Row([previous, counter, next_button],
                       alignment=ft.MainAxisAlignment.CENTER, spacing=4),
            ], spacing=8),
            width=min(560, max(220, view.width - 48)),
            height=min(520, max(180, (view.front.page.height or 800) * 0.6)),
        ),
        actions=[ft.TextButton("Закрыть", on_click=lambda _: view.front.page.pop_dialog())],
        bgcolor=view.colors["ContBgColor"], inset_padding=16,
    )
    view.front.page.show_dialog(view.libs.prepare(dialog))
    return dialog, render


class TaskSchedule:
    DAY_PREVIEW_LIMIT = 3
    DAY_PAGE_SIZE = 40
    TODAY_SCROLL_KEY = ft.ScrollKey("schedule-today")

    def __init__(self, front, *, back_tooltip="Назад к расписаниям", day=None, group_id="", status_sort=None):
        self.front = front
        self.libs = front.libs
        self.colors = self.libs.colors
        self.cell_fill, self.secondary_cell_fill = schedule_cell_fills(self.libs)
        self.today = local_today(front.web, front.page)
        self.selected_day = day or self.today
        self.month = self.selected_day.replace(day=1)
        self.width = schedule_width(front)
        self.compact = front.phone or self.width < 680
        self.cell_width = max(146, (self.width - 32) / 7)
        dark = str(front.theme).endswith("dark")
        self.accents = {
            "repeat": "#C4B5FD" if dark else "#6D47B1",
            "postponed": "#86BFFA" if dark else "#2466A9",
            "deadline": "#F5BD80" if dark else "#A45119",
            "execution_period": self.colors["ProgressColor"],
            "generated": self.colors["MutedColor"],
        }
        self.groups = {
            group["id"]: group["name"] for group in front.back.get_groups()
            if group.get("type") != "notes"
        }
        self.header = self.libs.create_style_header(
            "Расписание на месяц", width=self.width, back_tooltip=back_tooltip,
        )
        self.back = self.header._nd_dialog_back
        self.month_title = ft.Text(size=self.libs.text_size(17 if front.phone else 21),
                                   color=self.colors["TxtColor"],
                                   weight=ft.FontWeight.W_600, no_wrap=True, expand=True,
                                   text_align=ft.TextAlign.CENTER)
        self.previous = ft.IconButton(
            icon=ft.Icons.CHEVRON_LEFT_ROUNDED, tooltip="Предыдущий месяц",
            icon_color=self.colors["TxtColor"], on_click=lambda _: self.move_month(-1),
        )
        self.next = ft.IconButton(
            icon=ft.Icons.CHEVRON_RIGHT_ROUNDED, tooltip="Следующий месяц",
            icon_color=self.colors["TxtColor"], on_click=lambda _: self.move_month(1),
        )
        self.today_button = ft.TextButton(
            "Сегодня", width=112 if self.libs.glass else None, on_click=self.go_today,
            style=ft.ButtonStyle(
                padding=ft.Padding.symmetric(horizontal=8), color=self.colors["TxtColor"],
                text_style=ft.TextStyle(size=self.libs.text_size(12)),
            ),
        )
        self.group_filter = ft.Dropdown(
            value=group_id if group_id in self.groups else "", label="Группа дел",
            width=None if self.compact else 240, expand=True if self.compact else None,
            options=[ft.dropdown.Option(key="", text="Все группы"), *[
                ft.dropdown.Option(key=ident, text=name) for ident, name in self.groups.items()
            ]],
            text_size=self.libs.text_size(13), color=self.colors["TxtColor"],
            border_color=self.colors["BorderColor"],
            dense=True, on_select=lambda _: self.refresh(),
        )
        self.summary = ft.Text(size=self.libs.text_size(12), color=self.colors["MutedColor"])
        self.empty = ft.Text(
            "На этот месяц дел в расписании нет. Выберите другой месяц или группу.",
            size=self.libs.text_size(13), color=self.colors["MutedColor"], visible=False,
        )
        self.grid = ft.Column(spacing=0, tight=True)
        self.grid._nd_glass_disabled = True
        self.table = ft.Row([self.grid], scroll=ft.ScrollMode.AUTO, spacing=0)
        self.day_listing = ft.Column(spacing=8)
        self.mode_switch = schedule_mode_switch(
            self.libs, "month", lambda: front.open_day_schedule(
                day=self.selected_day, group_id=self.group_filter.value,
                back_tooltip=back_tooltip, status_sort=status_sort, replace=True,
            ),
        )
        navigation = ft.Row(
            [self.previous, self.month_title, self.next], spacing=0,
            width=None if self.compact else 330,
        )
        toolbar = ([navigation, ft.Row([self.mode_switch, self.today_button], spacing=8, wrap=True),
                    ft.Row([self.group_filter])]
                   if self.compact else [
            ft.Row([navigation, self.mode_switch, self.today_button, self.group_filter],
                   spacing=12, run_spacing=8, wrap=True),
        ])
        calendar_body = [self.grid, self.day_listing] if self.compact else [self.table]
        self.content = self.libs.host(
            content=ft.Column([
                ft.Container(ft.Column(toolbar, spacing=14), padding=ft.Padding.only(top=8)),
                self.summary, *([self.empty] if not self.compact else []), *calendar_body,
            ], spacing=14, scroll=ft.ScrollMode.AUTO),
            width=self.width, expand=True, padding=14,
            bgcolor=self.colors["ContBgColor"], border_radius=16,
            border=ft.Border.all(1, self.colors["SoftBorderColor"]),
        )
        self.refresh(update=False)

    def move_month(self, offset):
        number = self.month.year * 12 + self.month.month - 1 + offset
        year, month = divmod(number, 12)
        if 1900 <= year <= 9998:
            self.month = date(year, month + 1, 1)
            last = calendar.monthrange(year, month + 1)[1]
            self.selected_day = self.month.replace(day=min(self.selected_day.day, last))
            self.refresh()

    def go_today(self, _=None):
        self.refresh(show_today=True)

    async def _scroll_to_today(self, event):
        # Wait for the rebuilt calendar cell to be laid out before scrolling.
        event.control.on_size_change = None
        await self.table.scroll_to(scroll_key=self.TODAY_SCROLL_KEY, duration=250)

    def show_entry(self, entry):
        label = KINDS[entry.kind][0]
        details = [entry.name, f"{label} · {entry.date:%d.%m.%Y}",
                   f"Группа: {self.groups.get(entry.group, 'Без группы')}"]
        if entry.detail:
            details.append(entry.detail)
        if entry.completed:
            details.append("Выполнено")
        self.libs.open_dialog(
            "Дело в расписании", "\n\n".join(details), self.front.page, linkify=True,
        )

    def show_day(self, day):
        """Build only one page of a busy day, including events beyond the preview."""
        entries = self._entries_for_day(day)
        show_schedule_entries(self, lambda: entries, f"Дела · {day:%d.%m.%Y}", f"schedule-day-{day}")

    def _entries_for_day(self, day):
        return sorted(self.entries.get(day, []),
                      key=lambda entry: (entry.execution_start is None, entry.execution_start))

    def select_day(self, day):
        if not 1900 <= day.year <= 9998:
            return
        self.month = day.replace(day=1)
        self.selected_day = day
        self.refresh()

    def entry_card(self, entry):
        color = self.accents[entry.kind]
        label, icon = KINDS[entry.kind]
        group = self.groups.get(entry.group, "Без группы")
        return ft.Container(
            content=ft.Column([
                ft.Row([
                    ft.Icon(ft.Icons.CHECK_ROUNDED if entry.completed else icon, size=12, color=color),
                    ft.Text(entry.detail if entry.kind == "execution_period" else label,
                            size=self.libs.text_size(10), color=color),
                ], spacing=4),
                self.libs.linked_text(entry.name, size=self.libs.text_size(12), color=self.colors["TxtColor"],
                        max_lines=2, overflow=ft.TextOverflow.ELLIPSIS, weight=ft.FontWeight.W_500),
            ], spacing=4, tight=True),
            padding=8, bgcolor=ft.Colors.with_opacity(0.10, color),
            border=ft.Border(left=ft.BorderSide(3, color)), border_radius=6,
            opacity=0.55 if entry.completed else 1,
            tooltip=f"{entry.name}\n{label} · {entry.date:%d.%m.%Y}\n{group}",
            on_click=lambda _: self.show_entry(entry), data=entry,
        )

    def refresh(self, update=True, *, show_today=False):
        self.today = local_today(self.front.web, self.front.page)
        if show_today:
            self.month = self.today.replace(day=1)
            self.selected_day = self.today
        weeks = calendar.Calendar(firstweekday=0).monthdatescalendar(self.month.year, self.month.month)
        self.entries = self.front.back2.read_schedule(
            weeks[0][0], weeks[-1][-1], self.group_filter.value or None, today=self.today,
        )
        self.month_title.value = f"{MONTHS[self.month.month - 1]} {self.month.year}"
        self.previous.disabled = self.month == date(1900, 1, 1)
        self.next.disabled = self.month == date(9998, 12, 1)
        month_days = {day: entries for day, entries in self.entries.items()
                      if day.year == self.month.year and day.month == self.month.month}
        count = sum(len(entries) for entries in month_days.values())
        self.summary.value = f"Событий в месяце: {count}   ·   Дней с делами: {len(month_days)}"
        self.empty.visible = count == 0
        if self.compact:
            self._render_compact(weeks)
        else:
            self._render_table(weeks, show_today)
        if update:
            self.front.page.update()

    def _render_compact(self, weeks):
        self.grid.controls = [ft.Row([
            ft.Text(name, expand=True, text_align=ft.TextAlign.CENTER,
                    size=self.libs.text_size(12), color=self.colors["MutedColor"])
            for name in SHORT_WEEKDAYS
        ], spacing=2), *[ft.Row([self._day_button(day) for day in week], spacing=2) for week in weeks]]
        day = self.selected_day
        entries = self._entries_for_day(day)
        self.day_listing.controls = [ft.Text(
            f"{day:%d.%m.%Y} · {WEEKDAYS[day.weekday()]}",
            size=self.libs.text_size(16), color=self.colors["TxtColor"], weight=ft.FontWeight.W_600,
        )]
        self.day_listing.controls.extend(self.entry_card(entry) for entry in entries[:self.DAY_PAGE_SIZE])
        if len(entries) > self.DAY_PAGE_SIZE:
            self.day_listing.controls.append(ft.TextButton(
                f"Все дела за день ({len(entries)})", on_click=lambda _: self.show_day(day),
            ))
        if not entries:
            self.day_listing.controls.append(ft.Text(
                "На этот день ничего не запланировано.",
                size=self.libs.text_size(13), color=self.colors["MutedColor"],
            ))

    def _day_button(self, day):
        selected = day == self.selected_day
        today = day == self.today
        in_month = day.month == self.month.month
        entries = self.entries.get(day, [])
        kinds = list(dict.fromkeys(entry.kind for entry in entries))[:3]
        accent = self.colors["ProgressColor"]
        label = ft.Text(str(day.day), color=self.colors["TxtColor" if in_month else "MutedColor"],
                        size=self.libs.text_size(13),
                        weight=ft.FontWeight.W_700 if selected or today else ft.FontWeight.W_400)
        marks = ft.Row([
            ft.Container(width=4, height=4, border_radius=2, bgcolor=self.accents[kind])
            for kind in kinds
        ], spacing=2, height=4, alignment=ft.MainAxisAlignment.CENTER)
        button = ft.TextButton(
            ft.Column([label, marks], spacing=3, tight=True,
                      horizontal_alignment=ft.CrossAxisAlignment.CENTER),
            expand=True, height=44, data=day, disabled=not 1900 <= day.year <= 9998,
            tooltip=f"{day:%d.%m.%Y} · Событий: {len(entries)}" + (" · Выбрано" if selected else ""),
            style=ft.ButtonStyle(
                padding=0, shape=ft.RoundedRectangleBorder(radius=8),
                bgcolor=ft.Colors.with_opacity(0.18, accent) if selected else None,
                side=ft.BorderSide(1, accent) if selected or today else None,
            ),
            on_click=lambda _: self.select_day(day),
        )
        button._nd_planner_corner_radius = 8
        return button

    def _render_table(self, weeks, show_today):
        rows = [ft.Row([
            ft.Container(
                ft.Text(name, size=self.libs.text_size(12), weight=ft.FontWeight.W_600,
                        color=self.colors["MutedColor"]),
                width=self.cell_width, padding=ft.Padding.symmetric(horizontal=10, vertical=12),
            ) for name in WEEKDAYS
        ], spacing=0)]
        for week in weeks:
            cells = []
            for day in week:
                current = day == self.today
                selected = day == self.selected_day
                in_month = day.month == self.month.month
                entries = self._entries_for_day(day)
                day_header = ft.Row([
                    ft.Container(
                        ft.Text(str(day.day), size=self.libs.text_size(13),
                                weight=ft.FontWeight.W_600,
                                color=self.colors["BgColor"] if selected else self.colors["TxtColor"]),
                        padding=5, border_radius=8,
                        bgcolor=self.colors["TxtColor"] if selected else None,
                        tooltip=f"Выбрать {day:%d.%m.%Y}",
                        on_click=lambda _, chosen_day=day: self.select_day(chosen_day),
                    ),
                    ft.Text("сегодня" if current else (day.strftime("%m") if not in_month else ""),
                            size=self.libs.text_size(10), color=self.colors["MutedColor"]),
                ], spacing=5)
                cells.append(ft.Container(
                    key=self.TODAY_SCROLL_KEY if current else None,
                    on_size_change=self._scroll_to_today if current and show_today else None,
                    content=ft.Column([
                        day_header,
                        *[self.entry_card(entry) for entry in entries[:self.DAY_PREVIEW_LIMIT]],
                        *([ft.TextButton(
                            f"Ещё {len(entries) - self.DAY_PREVIEW_LIMIT}",
                            tooltip="Все дела за день",
                            on_click=lambda _, selected_day=day: self.show_day(selected_day),
                        )] if len(entries) > self.DAY_PREVIEW_LIMIT else []),
                        *([ft.Container(height=42)] if not entries else []),
                    ], spacing=6, tight=True),
                    width=self.cell_width, padding=8,
                    bgcolor=ft.Colors.with_opacity(0.06, self.colors["TxtColor"]) if current else (
                        self.cell_fill if in_month else self.secondary_cell_fill),
                    border=ft.Border.all(0.5, self.colors["SoftBorderColor"]),
                    data=day,
                ))
            rows.append(ft.Row(cells, spacing=0, intrinsic_height=True,
                               vertical_alignment=ft.CrossAxisAlignment.STRETCH))
        self.grid.controls = rows
