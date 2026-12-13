"""Opt-in ranking shared by all clients using the same Dropbox app folder."""
import io
import json
import re
import unicodedata
from datetime import timedelta
from uuid import uuid4

from .achievements import POINTS_PER_TASK, _count_word, achievement_summary, completion_history
from .crypto import decrypt_bytes, encrypt_bytes, read_text, write_text


BOARD = "/For_to-do/leaderboard.v1.json"
PROFILE_ID = "leaderboard-id.json"
CONSENT = ("Участники увидят ваше имя, число наград, баллы за последние 7 дней "
           "и рекорд серии. Дела и заметки останутся личными. Выйти можно в любой момент.")


def display_name(value):
    name = value.strip() if isinstance(value, str) else ""
    if not 1 <= len(name) <= 24 or any(unicodedata.category(c).startswith("C") or c in "\u2028\u2029" for c in name):
        raise ValueError("Введите имя от 1 до 24 символов в одну строку.")
    return name


def scores(data, today):
    summary = achievement_summary(data, today)
    days = {}
    start = (today - timedelta(days=6)).isoformat()
    for entry in completion_history(data):
        day = entry["date"]
        if day and start <= day <= today.isoformat():
            days[day] = days.get(day, 0) + POINTS_PER_TASK
    awards = {kind: sum(a["unlocked"] for a in summary["awards"] if a["kind"] == kind)
              for kind in ("tasks", "streak", "cards")}
    return {"awards": summary["unlocked_count"], "best": summary["best_streak"],
            "breakdown": awards, "days": days}


def participants(board, identity, today):
    first = (today - timedelta(days=6)).isoformat()
    rows = []
    for key, record in board.items():
        days = record["days"]
        rows.append({"name": record["name"], "me": key == identity,
                     "awards": record["awards"], "best": record["best"],
                     "breakdown": record["breakdown"],
                     "points": sum(n for day, n in days.items() if first <= day <= today.isoformat())})
    for metric in ("awards", "points", "best"):
        previous = None
        for index, row in enumerate(sorted(rows, key=lambda p: -p[metric]), 1):
            if row[metric] != previous:
                place = index
                previous = row[metric]
            row.setdefault("rank", {})[metric] = place
    mine = next(p for p in rows if p["me"])
    mine["hints"] = {}
    for metric, units in (("awards", ("награда", "награды", "наград")),
                          ("points", ("балл", "балла", "баллов")), ("best", ("день", "дня", "дней"))):
        ahead = [p for p in rows if p[metric] > mine[metric]]
        if not ahead:
            hint = "Вы на первом месте!" if len(rows) > 1 else "Вы первый участник. Здесь появятся остальные."
        else:
            target = min(ahead, key=lambda p: p[metric])
            delta = target[metric] - mine[metric]
            hint = f"До {target['rank'][metric]}-го места — ещё {delta} {_count_word(delta, units)}"
        mine["hints"][metric] = hint
    return rows


class LeaderboardMixin:
    """Only explicit enrollment may add a row. A stale device cannot rejoin on sync."""

    def guest_in_leaderboard(self):
        return bool(self._ranking_ids().get("guest"))

    def _ranking_ids(self):
        if self.web:
            raw = self.web_store.read_meta_text("leaderboard_ids")
        else:
            path = self.user_data_dir / "leaderboard_ids.json"
            raw = read_text(path, encoding="utf-8") if path.exists() else ""
        if not raw:
            return {}
        try:
            values = json.loads(raw)
        except ValueError:
            return {}
        if not isinstance(values, dict):
            return {}
        return {key: value for key, value in values.items()
                if isinstance(value, str) and re.fullmatch("[a-f0-9]{32}", value)}

    def _remember_ranking_id(self, scope, identity):
        ids = self._ranking_ids()
        if ids.get(scope) == identity:
            return
        if identity:
            ids[scope] = identity
        else:
            ids.pop(scope, None)
        raw = json.dumps(ids)
        if self.web:
            self.web_store.write_meta_text("leaderboard_ids", raw)
        else:
            write_text(self.user_data_dir / "leaderboard_ids.json", raw, encoding="utf-8")

    def _ranking_identity(self, account, create):
        # The random identifier is independent of the login, password and nickname.
        if not account:
            return self._ranking_ids().get("guest") or (uuid4().hex if create else None)
        path = self.cloud_path("/For_to-do", account, PROFILE_ID)
        for _ in range(3):
            buffer = io.BytesIO()
            try:
                self.disk.download(path, buffer)
            except FileNotFoundError:
                if not create:
                    return None
                identity = uuid4().hex
                try:
                    self.disk.upload(io.BytesIO(encrypt_bytes(identity.encode())), path)
                except FileExistsError:
                    continue
                return identity
            identity = decrypt_bytes(buffer.getvalue(), allow_plaintext=False).decode()
            if re.fullmatch("[a-f0-9]{32}", identity):
                return identity
            raise ValueError("Не удалось прочитать профиль рейтинга.")
        raise ValueError("Профиль обновляется. Повторите попытку.")

    def _ranking_board(self):
        buffer = io.BytesIO()
        try:
            meta = self.disk.download(BOARD, buffer)
        except FileNotFoundError:
            return {}, None
        board = json.loads(decrypt_bytes(buffer.getvalue(), allow_plaintext=False))
        if not isinstance(board, dict) or not meta.rev or not all(
                isinstance(person, dict) and isinstance(person.get("name"), str)
                and isinstance(person.get("breakdown"), dict) and isinstance(person.get("days"), dict)
                and all(type(n) is int and n >= 0 for n in (
                    person.get("awards"), person.get("best"), *person["days"].values(),
                    *(person["breakdown"].get(k) for k in ("tasks", "streak", "cards"))))
                for person in board.values()):
            raise ValueError("Не удалось прочитать таблицу лидеров.")
        return board, meta.rev

    def leaderboard(self, operation="open", name=None, *, expected_account=None):
        if operation not in ("open", "join", "rename", "leave", "sync"):
            raise ValueError("Неизвестная операция рейтинга.")
        if operation in ("join", "rename"):
            name = display_name(name)
        with self._ranking_lock:
            with self.file_lock():
                account = self.read_user_data_text().split("~~")[0]
                if expected_account is not None and account != expected_account:
                    return
                scope = self._account_key(account.casefold()) if account else "guest"
                cached = self._ranking_ids().get(scope)
                if operation == "sync" and not cached and scope != self._ranking_account:
                    return
                today = self.ranking_today()
                stats = scores(self._shared_load(), today) if operation != "leave" else None
            empty = {"name": "", "participants": [], "consent": CONSENT}
            if operation == "sync" and self._ranking_last == (scope, stats):
                return
            identity = cached if operation == "sync" and cached else self._ranking_identity(account, operation == "join")
            if not identity:
                return empty
            if operation == "join":
                self._remember_ranking_id(scope, identity)
                self.create_folder_on_cloud("/For_to-do")
            for _ in range(5):
                board, revision = self._ranking_board()
                current = board.get(identity)
                if current is None and operation != "join":
                    self._remember_ranking_id(scope, None)
                    self._ranking_last = None
                    self._ranking_account = None
                    return empty
                if operation == "leave":
                    del board[identity]
                    updated = None
                else:
                    updated = {"name": name if operation in ("join", "rename") else current["name"], **stats}
                    board[identity] = updated
                if current != updated:
                    payload = encrypt_bytes(json.dumps(board, ensure_ascii=False).encode())
                    try:
                        self.disk.upload(io.BytesIO(payload), BOARD, revision=revision)
                    except (FileExistsError, FileNotFoundError):
                        continue
                self._remember_ranking_id(scope, identity if updated else None)
                self._ranking_last = (scope, stats) if updated else None
                if not updated:
                    self._ranking_account = None
                if operation == "sync":
                    return
                if not updated:
                    return empty
                return {"name": updated["name"], "participants": participants(board, identity, today)}
            raise ValueError("Таблица обновляется. Повторите попытку.")
