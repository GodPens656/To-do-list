"""One-level checklist shared by task editors, cards and scheduled templates."""

import flet as ft

from Backend.validation import MAX_TEXT_LENGTH, normalize_subtasks
from .attachments import clipboard
from .task_actions import TaskAction, TaskActionsMenu


def confirm_completion(libs, checkbox, items, save):
    left = sum(not item["completed"] for item in items)
    if not checkbox.value or not left:
        save()
        return
    checkbox.value = False

    def accept(_):
        libs.page.pop_dialog()
        checkbox.value = True
        save()

    cancel = libs.create_style_button("Отмена")
    cancel.on_click = lambda _: libs.page.pop_dialog()
    confirm = libs.create_style_button("Завершить", primary=True)
    confirm.on_click = accept
    libs.page.show_dialog(libs.prepare(ft.AlertDialog(
        modal=True, title=libs.create_dialog_title("Завершить дело?"),
        content=ft.Text(f"Оставшиеся подзадачи ({left}) тоже будут выполнены."),
        actions=[cancel, confirm],
    )))


class SubtaskList:
    def __init__(self, libs, items=None, *, repeating=False, on_change=None, task_id=None):
        self.libs = libs
        self.repeating = repeating
        self.on_change = on_change
        self.items = normalize_subtasks(items, reset=repeating)
        self.control = ft.Column(spacing=3, tight=True)
        self.task_id = task_id
        self.expanded = task_id not in libs.collapsed_checklists
        self.render()

    def reset(self):
        self.items = []
        self.expanded = True
        self.render()

    def changed(self):
        self.render()
        if self.on_change:
            self.on_change(self.items)

    def toggle(self, _):
        self.expanded = not self.expanded
        if self.task_id:
            if self.expanded:
                self.libs.collapsed_checklists.discard(self.task_id)
            else:
                self.libs.collapsed_checklists.add(self.task_id)
        self.render()

    def edit(self, item=None):
        libs = self.libs
        field = ft.TextField(label="Название подзадачи", value=item["name"] if item else "",
                             max_length=MAX_TEXT_LENGTH, autofocus=True)

        def save(_):
            name = field.value.strip()
            if not name:
                field.error = "Введите название подзадачи"
                return
            if item is None:
                self.items.extend(normalize_subtasks([{"name": name}]))
            else:
                item["name"] = name
            libs.page.pop_dialog()
            self.expanded = True
            self.changed()

        cancel = libs.create_style_button("Отмена")
        cancel.on_click = lambda _: libs.page.pop_dialog()
        submit = libs.create_style_button("Сохранить", primary=True)
        submit.on_click = field.on_submit = save
        title = "Изменить подзадачу" if item else "Новая подзадача"
        libs.page.show_dialog(libs.prepare(ft.AlertDialog(
            modal=True, title=libs.create_dialog_title(title), content=field,
            actions=[cancel, submit],
        )))

    def row(self, index, item):
        libs = self.libs

        def move(delta):
            self.items.insert(index + delta, self.items.pop(index))
            self.changed()

        def delete(_):
            self.items.remove(item)
            self.changed()

        def check(event):
            item["completed"] = event.control.value
            self.changed()

        async def copy(_):
            await clipboard(libs.page).set(item["name"])

        menu = TaskActionsMenu(libs, item["id"], icon_color=libs.colors["MutedColor"],
                               show_checkbox=False, on_copy=copy)
        menu.tooltip = "Действия с подзадачей"
        menu.edit.on_click = lambda _: self.edit(item)
        menu.delete.on_click = delete
        if index:
            menu.actions.insert(-1, TaskAction("Переместить выше", ft.Icons.KEYBOARD_ARROW_UP, lambda _: move(-1)))
        if index < len(self.items) - 1:
            menu.actions.insert(-1, TaskAction("Переместить ниже", ft.Icons.KEYBOARD_ARROW_DOWN, lambda _: move(1)))
        controls = []
        if not self.repeating:
            controls.append(ft.Checkbox(value=item["completed"], on_change=check,
                                        semantics_label="Выполнено: " + item["name"]))
        controls.extend([ft.Text(item["name"], expand=True, size=libs.text_size(14),
                                 color=libs.TxtColor,
                                 style=ft.TextStyle(decoration=ft.TextDecoration.LINE_THROUGH)
                                 if item["completed"] else None), menu])
        return ft.Row(controls, spacing=4)

    def render(self):
        libs = self.libs
        rows = []
        total = len(self.items)
        if total:
            count = sum(item["completed"] for item in self.items)
            caption = str(total) if self.repeating else f"{count} из {total}"
            rows.append(ft.Container(ft.Row([
                ft.Text("Подзадачи · " + caption, expand=True, color=libs.colors["MutedColor"],
                        size=libs.text_size(14)),
                ft.Icon(ft.Icons.KEYBOARD_ARROW_UP if self.expanded else ft.Icons.EXPAND_MORE),
            ]), on_click=self.toggle, padding=6))
            if not self.repeating:
                rows.append(ft.ProgressBar(value=count / total, height=4, color=libs.colors["PrimaryColor"]))
            if self.expanded:
                rows.extend(self.row(i, item) for i, item in enumerate(self.items))
        if self.expanded or not total:
            add = libs.create_style_button("Подзадача", ft.Icons.ADD_ROUNDED)
            add.on_click = lambda _: self.edit()
            rows.append(add)
        self.control.controls = rows
