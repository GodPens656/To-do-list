"""Shared controls and colors for task execution periods."""

import asyncio
from datetime import datetime, timedelta
import re

import flet as ft

from Backend.core import local_today
from Backend.execution_period import parse_execution_datetime


class ExecutionPeriodColor:
    """Apply the theme's period colors at the same times on each screen."""

    def __init__(self, bounds, colors, now):
        self._now = now
        self._initial_color = colors["MutedColor"]
        self._transitions = ()
        self._worker = None
        if bounds:
            start, end = bounds
            duration = end - start
            self._transitions = (
                (start, colors["SuccessColor"]),
                (start + duration / 2, colors["WarnTextColor"]),
                (start + duration * 4 / 5, colors["DangerColor"]),
            )

    def current(self):
        # Stored execution periods are local wall times without timezone offsets.
        now = self._now().replace(tzinfo=None)
        color = self._initial_color
        for threshold, next_color in self._transitions:
            if now < threshold:
                return color, (threshold - now).total_seconds()
            color = next_color
        return color, None

    def start(self, page, applied_color, apply, workers=None):
        color, delay = self.current()
        if delay is None and color == applied_color:
            return
        self._worker = page.run_task(self._watch, applied_color, apply)
        if workers is not None:
            workers.add(self._worker)
            self._worker.add_done_callback(workers.discard)

    def stop(self):
        if self._worker is not None:
            self._worker.cancel()
            self._worker = None

    async def _watch(self, applied_color, apply):
        while True:
            color, delay = self.current()
            if color != applied_color:
                apply(color)
                applied_color = color
            if delay is None:
                return
            await asyncio.sleep(delay)


def format_clock_field(front, field, previous):
    value = field.value or ""
    formatted = value
    if not re.fullmatch(r"[0-9]{0,2}:[0-9]{0,2}", value):
        digits = value.replace(":", "")[:4]
        formatted = f"{digits[:2]}:{digits[2:]}" if len(digits) >= 2 else digits
        # Backspace immediately after the automatically inserted colon erases an hour digit.
        if len(value) == 2 and formatted == previous:
            formatted = digits[:1]
    if formatted != value:
        field.value = formatted
        caret = 2 if formatted == previous else len(formatted)
        field.selection = ft.TextSelection(base_offset=caret, extent_offset=caret)
        front._update_control(field)
    return formatted


class ExecutionPeriodEditor:
    def __init__(self, front, metadata=None, *, visible=False):
        self.front = front
        metadata = metadata or {}
        selected_date = (parse_execution_datetime(metadata.get("execution_start"))
                         or parse_execution_datetime(metadata.get("execution_end")))
        self.date_field = ft.TextField(
            value=selected_date.strftime("%d-%m-%Y") if selected_date else "",
            label="Дата выполнения", hint_text="Не выбрана", read_only=True,
            width=front.libs.width_dialogs * 0.95, data="execution_date",
        )
        self.picker = ft.DatePicker(
            current_date=local_today(front.web, front.page),
            value=selected_date.date() if selected_date else None,
            locale=ft.Locale("ru", "RU"),
        )

        def select_date(event):
            picked = front._picker_event_date(event)
            if picked:
                self.date_field.value = picked.strftime("%d-%m-%Y")
                self.date_field.error = None
                front._update_control(self.date_field)

        self.picker.on_change = select_date
        front.page.overlay.append(self.picker)
        button = front.libs.create_style_button("Выбрать дату", ft.Icons.CALENDAR_MONTH)

        def open_picker(event):
            self.picker.open = True
            front.page.update()

        button.on_click = open_picker
        controls = [self.date_field, button]
        self.time_fields = {}
        self._typed_times = {}
        for key, title in (("execution_start", "Начало выполнения"),
                           ("execution_end", "Конец выполнения")):
            value = parse_execution_datetime(metadata.get(key))
            time_field = ft.TextField(
                value=value.strftime("%H:%M") if value else "",
                hint_text="ЧЧ:ММ", max_length=5, data=f"{key}_time",
                width=front.libs.width_dialogs * 0.95,
                keyboard_type=ft.KeyboardType.NUMBER,
                input_filter=ft.InputFilter(regex_string="[0-9:]"),
                on_change=lambda _, key=key: self._format_time(key),
            )
            controls.extend([
                ft.Text(title, size=front.libs.text_size(16), color=front.TxtColor),
                time_field,
            ])
            self.time_fields[key] = time_field
            self._typed_times[key] = time_field.value
        self.control = ft.Column(controls, spacing=8, visible=visible)

    def _format_time(self, key):
        self._typed_times[key] = format_clock_field(self.front, self.time_fields[key], self._typed_times[key])

    def reset(self, selected_date=None, *, times=None):
        self.date_field.value = selected_date.strftime("%d-%m-%Y") if selected_date else ""
        self.date_field.error = None
        for (key, field), value in zip(self.time_fields.items(), times or (None, None)):
            field.value = value.strftime("%H:%M") if value is not None else ""
            self._typed_times[key] = field.value
            field.selection = None
            field.error = None
        self.picker.value = selected_date
        self.picker.open = False

    def values(self):
        parsed_values = []
        invalid = []
        self.date_field.error = None
        try:
            date_value = datetime.strptime(self.date_field.value or "", "%d-%m-%Y")
        except (TypeError, ValueError):
            self.date_field.error = "Выберите дату"
            invalid.append(self.date_field)
            date_value = None
        for time_field in self.time_fields.values():
            time_field.error = None
            time_value = time_field.value or ""
            if not re.fullmatch(r"(?:[01][0-9]|2[0-3]):[0-5][0-9]", time_value):
                time_field.error = "Введите время в формате ЧЧ:ММ (00:00–23:59)"
                invalid.append(time_field)
            elif date_value:
                parsed_values.append(datetime.combine(
                    date_value.date(), datetime.strptime(time_value, "%H:%M").time(),
                ))
        if not invalid:
            start, end = parsed_values
            if end < start and not (end.hour or end.minute) and end.date() < datetime.max.date():
                end += timedelta(days=1)
            if end <= start:
                end_time = self.time_fields["execution_end"]
                end_time.error = "Конец выполнения должен быть позже начала"
                invalid.append(end_time)
        # Refresh errors after correcting the date or either time.
        self.front._update_control(self.date_field, *self.time_fields.values())
        if invalid:
            return None
        return {"execution_start": start.isoformat(timespec="minutes"),
                "execution_end": end.isoformat(timespec="minutes")}
