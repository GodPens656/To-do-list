"""Parsing and presentation of task execution periods."""

from datetime import datetime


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


def describe_execution_period(metadata, *, prefix="Период:"):
    bounds = execution_period_bounds(metadata)
    if not bounds:
        return "Период выполнения не задан"
    start, end = bounds
    end_text = end.strftime("%H:%M" if start.date() == end.date() else "%d-%m-%Y %H:%M")
    return f"{prefix} {start:%d-%m-%Y %H:%M} – {end_text}"
