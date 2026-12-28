"""Read-only calendar projections of special tasks and deadlines."""

from dataclasses import dataclass
from datetime import date, datetime, time, timedelta

from .execution_period import execution_period_bounds


@dataclass(frozen=True)
class ScheduleEntry:
    date: date
    name: str
    kind: str
    group: str
    task_id: str
    completed: bool = False
    detail: str = ""
    execution_start: datetime | None = None


@dataclass(frozen=True)
class DailyScheduleEntry:
    start: datetime
    end: datetime
    name: str
    group: str
    task_id: str
    completed: bool = False

    def hours_on(self, day):
        """Hours intersecting [start, end), clipped to the displayed date."""
        midnight = datetime.combine(day, time.min)
        start = max(self.start, midnight)
        end = min(self.end, midnight + timedelta(days=1))
        if start >= end:
            return range(0)
        return range(start.hour, (end - timedelta(microseconds=1)).hour + 1)


def build_daily_schedule(tasks, day, group_ids=None):
    """Read actual tasks with execution periods intersecting the client's day."""
    entries = []
    allowed_groups = set(group_ids) if group_ids is not None else None
    midnight = datetime.combine(day, time.min)
    next_midnight = midnight + timedelta(days=1)
    for task in tasks:
        if not isinstance(task, dict) or task.get("info_type") != "execution_period":
            continue
        bounds = execution_period_bounds(task)
        if not bounds:
            continue
        start, end = bounds
        if start >= next_midnight or end <= midnight:
            continue
        group = task.get("group") or "default"
        name = str(task.get("name") or "").replace("{N}", "\n")
        if not name.strip() or (allowed_groups is not None and group not in allowed_groups):
            continue
        entries.append(DailyScheduleEntry(
            start, end, name, group, task.get("id", ""), bool(task.get("status", False)),
        ))
    return sorted(entries, key=lambda entry: (entry.start, entry.end, entry.name.casefold()))


def parse_date(value):
    try:
        return datetime.strptime(value, "%d-%m-%Y").date()
    except (TypeError, ValueError):
        return None


def _deadline_tasks(tasks, group_ids):
    for task in tasks:
        if not isinstance(task, dict) or task.get("info_type", "deadline") != "deadline":
            continue
        due = parse_date(task.get("deadline"))
        group = task.get("group") or "default"
        name = task.get("name") or ""
        if due and group in group_ids and isinstance(name, str) and name.strip():
            yield task, ScheduleEntry(due, name.replace("{N}", "\n"), "deadline",
                                      group, task.get("id", ""), bool(task.get("status")))


def build_overdue_schedule(tasks, day, group_ids):
    entries = [entry for _, entry in _deadline_tasks(tasks, group_ids)
               if not entry.completed and entry.date < day]
    return sorted(entries, key=lambda entry: (entry.date, entry.name.casefold()))


def build_daily_deadlines(tasks, day, group_ids, *, include_tomorrow=False):
    """Show deadlines on the due date and on the day the task was added."""
    cutoff = day + timedelta(days=1) if include_tomorrow else day
    entries = []
    for task, entry in _deadline_tasks(tasks, group_ids):
        if entry.date < day:
            continue
        if entry.date <= cutoff:
            entries.append(entry)
            continue
        origin = task.get("schedule_origin")
        origin = origin if isinstance(origin, dict) else {}
        if origin.get("kind") == "postponed":
            continue  # The calendar already supplies the activation day.
        added = parse_date(origin.get("date")) if origin.get("kind") == "repeat" else None
        if (added or parse_date(task.get("created_date"))) == day:
            entries.append(entry)
    return sorted(entries, key=lambda entry: (entry.date, entry.completed, entry.name.casefold()))


def normalize_weekdays(value):
    """Read both legacy single weekdays and lists of selected weekdays."""
    values = value if isinstance(value, (list, tuple, set)) else [value]
    weekdays = set()
    for item in values:
        try:
            weekdays.add(max(1, min(7, int(item))))
        except (TypeError, ValueError, OverflowError):
            continue
    return sorted(weekdays) or [1]


def repeat_pauses(item):
    """Keep earlier pauses so the calendar never projects skipped occurrences."""
    periods = item.get("pauses")
    if not isinstance(periods, list):
        return
    for period in periods:
        if isinstance(period, dict):
            start, end = parse_date(period.get("from")), parse_date(period.get("until"))
            if start and end and start < end:
                yield start, end


def repeat_status(item, today):
    until = next((end for start, end in repeat_pauses(item) if start <= today < end), None)
    return {"disabled": bool(item.get("disabled") or until),
            "paused_until": until.strftime("%d-%m-%Y") if until else ""}


def stored_deadline_days(item):
    """Keep an explicit zero distinct from a missing relative deadline."""
    value = item.get("deadline_days")
    return value if value or (type(value) is int and value == 0) else ""


def deadline_offset(item):
    try:
        days = int(stored_deadline_days(item))
    except (TypeError, ValueError):
        return None
    return days if 0 <= days <= 3650 else None


def repeat_dates(item, start, end, today):
    """Project a normalized rule, preserving the daily generator's cadence.

    Overdue daily rules restart today, just as check_repeat_tasks does.
    Calendar rules skip nonexistent dates (31st, February 29), without rolling.
    """
    created = parse_date(item.get("created_date"))
    anchor = parse_date(item.get("last_date")) or created or today
    if created:
        start = max(start, created)
    kind, value = item["repeat_type"], item["repeat_value"]
    weekdays = normalize_weekdays(value) if kind == "week" else []
    pauses = list(repeat_pauses(item))
    if kind == "day":
        next_due = max(today, anchor + timedelta(days=value))
        for paused, resume in pauses:
            if paused <= next_due < resume:
                next_due = resume
    current = start
    while current <= end:
        if kind == "week":
            due = current.isoweekday() in weekdays
        elif kind == "month":
            due = current.day == value
        elif kind == "year":
            due = current.strftime("%d-%m") == value
        else:
            base = anchor if current < today or anchor == today == current else next_due
            due = current >= base and (current - base).days % value == 0
            if current < today:
                due = (current - anchor).days % value == 0
        if due and not (pauses and any(paused <= current < resume for paused, resume in pauses)):
            yield current
        current += timedelta(days=1)


def build_schedule(data, start, end, today, generated_deadline, group_id=None):
    """Return entries by date without creating tasks or updating last_date."""
    days = {}
    actual_deadlines = set()
    materialized = set()
    legacy_instances = {}
    shown = set()

    def matches_group(item):
        return (isinstance(item, dict) and
                (group_id is None or (item.get("group") or "default") == group_id))

    def add(item, when, kind, detail="", *, execution_start=None):
        if when is None or not start <= when <= end:
            return
        name = str(item.get("name") or "").replace("{N}", "\n")
        group = item.get("group") or "default"
        if not name.strip() or (group_id is not None and group != group_id):
            return
        days.setdefault(when, []).append(ScheduleEntry(
            when, name, kind, group, item.get("id", ""),
            bool(item.get("status", False)), detail, execution_start=execution_start,
        ))
        shown.add((when, item.get("id")))

    def add_occurrence(item, when, kind):
        group = item.get("group") or "default"
        if (kind, item.get("id"), when, group) in materialized:
            return
        instances = legacy_instances.get((when, item.get("name"), group))
        add(instances.pop() if instances else item, when, kind)

    # Existing tasks are authoritative, including completed deadlines.
    for item in data.get("tasks", []):
        if not matches_group(item):
            continue
        group = item.get("group") or "default"
        if item.get("info_type") == "execution_period":
            bounds = execution_period_bounds(item)
            if bounds:
                begins, finishes = bounds
                last = (finishes - timedelta(microseconds=1)).date()
                for ordinal in range(max(start, begins.date()).toordinal(),
                                     min(end, last).toordinal() + 1):
                    day = date.fromordinal(ordinal)
                    begin_format = "%H:%M" if day == begins.date() else "%d.%m %H:%M"
                    end_format = "%H:%M" if day == finishes.date() else "%d.%m %H:%M"
                    add(item, day, "execution_period", f"{begins:{begin_format}}–{finishes:{end_format}}",
                        execution_start=begins)
        deadline = parse_date(item.get("deadline"))
        if deadline and item.get("info_type", "deadline") == "deadline":
            actual_deadlines.add((item.get("name"), group, deadline))
            add(item, deadline, "deadline")
        origin = item.get("schedule_origin")
        if isinstance(origin, dict) and origin.get("kind") in ("repeat", "postponed"):
            planned = parse_date(origin.get("date"))
            kind = origin["kind"]
            if isinstance(origin.get("template_id"), str) and origin["template_id"]:
                materialized.add((kind, origin["template_id"], planned, group))
            if planned:
                activated = parse_date(item.get("created_date")) or planned
                event_day = max(planned, activated) if kind == "postponed" else planned
                if (event_day, item.get("id")) not in shown:
                    add(item, event_day, kind)
        elif item.get("is_repeat"):
            created = parse_date(item.get("created_date"))
            if created and start <= created <= end:
                key = (created, item.get("name"), group)
                legacy_instances.setdefault(key, []).append(item)

    def add_deadline(item, occurrence, source):
        deadline = parse_date(generated_deadline(item, occurrence))
        key = (item.get("name"), item.get("group") or "default", deadline)
        if key not in actual_deadlines:
            add(item, deadline, "deadline", f"{source} · {occurrence:%d.%m.%Y}")

    for item in data.get("postponed", []):
        if not matches_group(item):
            continue
        planned = parse_date(item.get("date"))
        if planned:
            add_occurrence(item, planned, "postponed")
            if item.get("info_type") == "deadline":
                add_deadline(item, planned, "Отложено")

    for item in data.get("repeat_tasks", []):
        if not matches_group(item) or item.get("disabled", False):
            continue
        for occurrence in repeat_dates(item, start, end, today):
            add_occurrence(item, occurrence, "repeat")
        if item.get("info_type") != "deadline":
            continue
        offset = deadline_offset(item)
        if offset is not None:
            shifted_start = date.fromordinal(max(1, start.toordinal() - offset))
            shifted_end = date.fromordinal(max(1, end.toordinal() - offset))
            for occurrence in repeat_dates(item, shifted_start, shifted_end, today):
                add_deadline(item, occurrence, "Повтор")
        elif parse_date(item.get("deadline")):
            # Legacy templates use one absolute deadline.
            add_deadline(item, today, "Повтор")

    # Older generated tasks do not retain their source template.
    for (created, _, _), instances in legacy_instances.items():
        for item in instances:
            if (created, item.get("id")) not in shown:
                add(item, created, "generated")

    order = {"execution_period": 0, "deadline": 1, "postponed": 2, "repeat": 3, "generated": 4}
    for entries in days.values():
        entries.sort(key=lambda entry: (entry.completed, order[entry.kind], entry.name.casefold()))
    return days
