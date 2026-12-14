import uuid

MAX_TEXT_LENGTH = 1000
MAX_GROUP_NAME_LENGTH = 100
TASK_COLLAPSE_THRESHOLD = 500


def should_collapse_task(text, collapse=False):
    """Enable folding for long original text or an explicit user selection."""
    return bool(collapse or len(text or "") > TASK_COLLAPSE_THRESHOLD)


def text_length_error(text, max_length=MAX_TEXT_LENGTH):
    """Count the original text, including whitespace, before storage encoding."""
    length = len(text or "")
    if length > max_length:
        return f"Максимум {max_length} символов. Сейчас: {length}."
    return None


def normalize_subtasks(items, *, reset=False):
    """Keep only one level of named checklist items, with IDs local to the task."""
    if items is None:
        return []
    if not isinstance(items, list):
        raise ValueError("Ожидается список подзадач.")
    result = []
    seen = set()
    for item in items:
        name = item.get("name") if isinstance(item, dict) else None
        if not isinstance(name, str) or not name.strip():
            raise ValueError("Введите название подзадачи.")
        if error := text_length_error(name):
            raise ValueError(error)
        ident = item.get("id")
        if not isinstance(ident, str) or not ident or ident in seen:
            ident = uuid.uuid4().hex
        seen.add(ident)
        result.append({"id": ident, "name": name.strip(),
                       "completed": not reset and item.get("completed") is True})
    return result
