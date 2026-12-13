"""Shared achievement ranking for the Flet client."""
import asyncio

import flet as ft

from .controls import ActionIconButton


METRICS = {
    "awards": ("Награды", "Открыто наград", " / 16"),
    "points": ("Баллы", "Баллы за 7 дней", " б."),
    "best": ("Серия", "Лучшая серия", " дн."),
}


class LeaderboardView:
    def __init__(self, front):
        self.front = front
        self.libs = front.utils2.libs
        self.colors = self.libs.colors
        self.accent = "#FFAB66" if self.libs.icon_theme == "dark" else "#AD4500"
        self.header = self.libs.create_style_header("Таблица лидеров")
        self.back = self.libs.create_style_button("Назад")
        self.metric = "awards"
        self.data = None
        self.screen = None
        self.busy = False
        self.name = ft.TextField(label="Имя в рейтинге", max_length=24, color=self.colors["TxtColor"])
        self.feedback = ft.Text(color=ft.Colors.RED)
        self.progress = ft.ProgressRing(width=24, height=24, color=self.accent)
        self.body = ft.Column(tight=True, horizontal_alignment=ft.CrossAxisAlignment.STRETCH)
        self.content = self.libs.create_style_cont([
            self.progress, self.feedback, self.body, self.back,
        ], framed=True)

    def text(self, value, *, muted=False, bold=False, size=14, **kwargs):
        return ft.Text(value, size=self.libs.text_size(size),
                       color=self.colors["MutedColor" if muted else "TxtColor"],
                       weight=ft.FontWeight.W_600 if bold else ft.FontWeight.NORMAL, **kwargs)

    def action(self, label, handler, icon=None, primary=False):
        button = self.libs.create_style_button(label, icon, primary=primary)
        button.on_click = handler
        button.expand = None
        return button

    async def load(self, operation="open"):
        if self.busy:
            return
        self.busy = self.progress.visible = self.body.disabled = True
        self.feedback.visible = False
        self.update()
        try:
            self.data = await asyncio.to_thread(self.front.cloud.leaderboard, operation, self.name.value)
            self.name.value = self.data["name"]
            self.render()
        except ValueError as exc:
            self.feedback.value = str(exc)
            self.feedback.visible = True
        except Exception:
            self.feedback.value = "Не удалось обновить таблицу. Проверьте подключение к Dropbox."
            self.feedback.visible = True
        finally:
            self.busy = self.progress.visible = self.body.disabled = False
            if self.data is None:
                self.body.controls = [self.action("Повторить", lambda _: self.front.page.run_task(self.load))]
            self.update()

    def update(self):
        # A cloud request may finish after Back has already unmounted the page.
        if self.front.web and (not self.front.screen_stack or self.front.screen_stack[-1] is not self.screen):
            return
        self.front._update_control(self.content)

    def form(self, editing):
        def submit(_):
            self.front.page.run_task(self.load, "rename" if editing else "join")

        self.name.on_submit = submit
        self.name.value = self.data["name"]
        self.body.controls = [
            ft.Icon(ft.Icons.EMOJI_EVENTS_ROUNDED, size=40, color=self.accent),
            self.text("Изменить имя" if editing else "Как вас показывать в таблице?", size=18, bold=True),
            *([] if editing else [self.text(self.data["consent"], muted=True)]),
            self.name, self.action("Сохранить" if editing else "Участвовать", submit, primary=True),
        ]
        if editing:
            self.body.controls.append(self.action("Отмена", lambda _: self.render()))
        self.update()

    def render(self):
        self.feedback.visible = False
        if not self.data["name"]:
            return self.form(False)
        people = sorted(self.data["participants"], key=lambda p: (p["rank"][self.metric], p["name"].casefold()))
        me = next(p for p in people if p["me"])
        rank = me["rank"][self.metric]

        def switch(e):
            self.metric = e.control.selected[0]
            self.render()

        tabs = ft.SegmentedButton(
            segments=[ft.Segment(key, label=label) for key, (label, _, _) in METRICS.items()],
            selected=[self.metric], show_selected_icon=False, on_change=switch,
            style=ft.ButtonStyle(color=self.colors["TxtColor"], padding=ft.Padding.symmetric(horizontal=6),
                                 bgcolor={ft.ControlState.SELECTED: ft.Colors.with_opacity(.14, self.accent)},
                                 side=ft.BorderSide(1, self.colors["SoftBorderColor"])),
        )
        podium = ft.Row([self.person(people[i], True) for i in (1, 0, 2) if i < len(people)],
                        spacing=6, vertical_alignment=ft.CrossAxisAlignment.END)
        hint = me["hints"][self.metric]
        self.body.controls = [
            ft.Row([
                ft.Icon(ft.Icons.EMOJI_EVENTS_ROUNDED, color=self.accent, size=32),
                ft.Column([
                    self.text(f"Участников: {len(people)}", bold=True),
                    self.text(f"Ваше место: {rank} · {self.score(me)}", muted=True, size=13),
                ], expand=True, spacing=2),
                ActionIconButton(ft.Icons.REFRESH_ROUNDED, tooltip="Обновить таблицу",
                                 on_click=lambda _: self.front.page.run_task(self.load)),
            ]),
            tabs,
            ft.Row([self.text("Лидеры", muted=True, size=12),
                    self.text(METRICS[self.metric][1], muted=True, size=12)],
                   alignment=ft.MainAxisAlignment.SPACE_BETWEEN),
            podium, *[self.person(p, False) for p in people[3:]],
            self.text(hint, muted=True, size=13, text_align=ft.TextAlign.CENTER),
            ft.Row([self.action("Изменить имя", lambda _: self.form(True), ft.Icons.EDIT_ROUNDED),
                    self.action("Выйти из рейтинга", self.confirm_leave)], wrap=True),
        ]
        self.update()

    def score(self, person):
        return str(person[self.metric]) + METRICS[self.metric][2]

    def person(self, p, podium):
        rank = p["rank"][self.metric]
        label = p["name"] + (" (вы)" if p["me"] else "")
        tint = ft.Colors.with_opacity(.12, self.accent)
        initials = "".join(word[0].upper() for word in p["name"].split()[:2])
        avatar = ft.CircleAvatar(content=self.text(initials, size=13, bold=True), radius=22 if podium else 17,
                                 bgcolor=tint if p["me"] else self.colors["BtnColor"])
        name = self.text(label, size=13 if podium else 14, max_lines=1, bold=True,
                         overflow=ft.TextOverflow.ELLIPSIS, expand=None if podium else True)
        if p["me"]:
            name.color = self.accent
        score = self.text(self.score(p), bold=True, text_align=ft.TextAlign.CENTER)
        if podium:
            base = ft.Container(ft.Column([score, self.text(f"{rank} место", muted=True, size=12)],
                                          horizontal_alignment=ft.CrossAxisAlignment.CENTER, spacing=4),
                                padding=ft.Padding.only(top=9, bottom={1: 34, 2: 20}.get(rank, 9)),
                                bgcolor=tint if rank == 1 else self.colors["BtnColor"], border_radius=14)
            name.text_align = ft.TextAlign.CENTER
            content = ft.Column([
                *([ft.Icon(ft.Icons.EMOJI_EVENTS_ROUNDED, color=self.accent, size=22)] if rank == 1 else []),
                ft.Row([avatar], alignment=ft.MainAxisAlignment.CENTER), name, base,
            ], spacing=6, horizontal_alignment=ft.CrossAxisAlignment.STRETCH)
        else:
            content = ft.Row([self.text(str(rank), muted=True), avatar, name, score], spacing=10)
        return ft.Container(content, on_click=lambda _: self.detail(p, label), border_radius=12,
                            padding=0 if podium else 10, expand=True if podium else None,
                            bgcolor=None if podium else tint if p["me"] else self.colors["BgColor"])

    def dialog(self, title, content, confirm=None):
        page = self.front.page

        def close(_):
            page.pop_dialog()

        def leave(e):
            close(e)
            page.run_task(self.load, "leave")

        dialog = ft.AlertDialog(title=self.libs.create_dialog_title(title), content=self.text(content),
                                bgcolor=self.colors["ContBgColor"], actions=[
                                    ft.TextButton("Отмена" if confirm else "Закрыть", on_click=close),
                                    *([ft.TextButton(confirm, on_click=leave)] if confirm else []),
                                ])
        page.show_dialog(self.libs.prepare(dialog))

    def detail(self, p, label):
        b = p["breakdown"]
        self.dialog(label, f"Награды · {p['awards']} / 16\n\nЗа дела · {b['tasks']} / 6\n"
                           f"За дни подряд · {b['streak']} / 6\nЗа карточки · {b['cards']} / 4\n\n"
                           f"Баллы за 7 дней · {p['points']}\nЛучшая серия · {p['best']} дн.")

    def confirm_leave(self, _):
        self.dialog("Выйти из рейтинга?", "Ваша строка исчезнет из таблицы. Достижения сохранятся.", "Выйти")
