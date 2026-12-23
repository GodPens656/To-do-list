"""Parsing and presentation of task execution periods."""

from datetime import datetime, timedelta


def parse_execution_datetime(value):
    try:
        parsed = datetime.strptime(value, "%Y-%m-%dT%H:%M")
        return parsed if parsed.isoformat(timespec="minutes") == value else None
    except (TypeError, ValueError):
        return None


def execution_period_bounds(metadata):
    start = parse_execution_datetime(metadata.get("execution_start"))
    end = parse_execution_datetime(metadata.get("execution_end"))
    return (start, end) if start and end and end > start else None


def repeat_execution_bounds(period, appearance_date):
    if not isinstance(period, dict):
        return None
    days = period.get("days")
    if type(days) is not int or days < 0:
        return None
    try:
        day = appearance_date + timedelta(days=days)
        start = parse_execution_datetime(f"{day}T{period.get('start')}")
        end = parse_execution_datetime(f"{day}T{period.get('end')}")
        if start is None or end is None or start == end:
            return None
        if period["end"] == "00:00":
            end += timedelta(days=1)
    except OverflowError:
        return None
    return (start, end) if start < end else None


def describe_execution_period(metadata, *, prefix="Период:"):
    bounds = execution_period_bounds(metadata)
    if not bounds:
        return "Период выполнения не задан"
    start, end = bounds
    end_text = end.strftime("%H:%M" if start.date() == end.date() else "%d-%m-%Y %H:%M")
    return f"{prefix} {start:%d-%m-%Y %H:%M} – {end_text}"
