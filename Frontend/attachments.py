"""Attachment editor and shared preview, download and external-app actions."""

import asyncio
import base64
from copy import deepcopy
from io import BytesIO
import mimetypes
from pathlib import Path
from types import SimpleNamespace

import flet as ft
from PIL import Image

from Backend.attachments import (
    ATTACHMENT_LIMIT_MB, MAX_FILE_BYTES, MAX_TASK_BYTES, attachment_bytes, attachment_name,
    edit_image_attachment, image_preview, make_attachment,
)
from Backend.clipboard import (
    clipboard_export_path, clipboard_image_png, copy_windows_image, desktop_clipboard_image,
)
from Backend.file_open import open_linux_file, open_windows_file


def file_picker(page):
    picker = getattr(page, "_nd_attachment_picker", None)
    if not isinstance(picker, ft.FilePicker):
        picker = ft.FilePicker()
        page._nd_attachment_picker = picker
        if picker not in page.services:
            page.services.append(picker)
        page.update()
    return picker


def clipboard(page):
    service = getattr(page, "_nd_attachment_clipboard", None)
    if not isinstance(service, ft.Clipboard):
        service = page._nd_attachment_clipboard = ft.Clipboard()
        if service not in page.services:
            page.services.append(service)
        page.update()
    return service


def prepare_clipboard_files(paths, existing):
    selected = []
    for value in paths:
        path = Path(value)
        if not path.is_file():
            raise ValueError("Из буфера можно прикрепить только файлы, не папки.")
        selected.append(SimpleNamespace(name=path.name, path=str(path), size=path.stat().st_size, bytes=None))
    return prepare_attachments(selected, existing, web=False)


async def copy_attachment(libs, attachment):
    page = libs.page
    if not page.web and not page.platform.is_mobile():
        path = await asyncio.to_thread(clipboard_export_path, attachment)
        if attachment.get("is_image") and page.platform == ft.PagePlatform.WINDOWS:
            await asyncio.to_thread(copy_windows_image, attachment, path)
        elif not await clipboard(page).set_files([path]):
            raise RuntimeError("Не удалось скопировать файл в буфер обмена.")
    else:
        # Browser/mobile clipboard APIs accept image data, not arbitrary file objects.
        if not attachment.get("is_image"):
            raise ValueError("Копирование файлов в буфер доступно в приложении для ПК.")
        content = await asyncio.to_thread(clipboard_image_png, attachment)
        await clipboard(page).set_image(content)


async def open_attachment(libs, attachment):
    """Export original bytes only when the user requests an external app."""
    page = libs.page
    if page.web:
        raise NotImplementedError("Сначала скачайте файл на устройство.")
    if page.platform in (ft.PagePlatform.WINDOWS, ft.PagePlatform.LINUX):
        path = await asyncio.to_thread(clipboard_export_path, attachment)
        opener = open_windows_file if page.platform == ft.PagePlatform.WINDOWS else open_linux_file
        await asyncio.to_thread(opener, path)
        return
    share = getattr(page, "_nd_attachment_share", None)
    if not isinstance(share, ft.Share):
        share = page._nd_attachment_share = ft.Share()
        page.services.append(share)
        page.update()
    name = attachment_name(attachment.get("name"))
    content = await asyncio.to_thread(attachment_bytes, attachment)
    await share.share_files(
        [ft.ShareFile.from_bytes(content, name=name,
                                mime_type=mimetypes.guess_type(name)[0] or "application/octet-stream")],
        title="Открыть в другом приложении",
        share_position_origin=ft.Offset((page.width or 360) / 2, (page.height or 800) / 2),
        download_fallback_enabled=False,
    )


def prepare_attachments(selected, existing, *, web):
    """Validate metadata before reading local files; keep reads bounded."""
    for item in selected:
        if item.size and item.size > MAX_FILE_BYTES:
            raise ValueError(f"Размер одного файла не должен превышать {ATTACHMENT_LIMIT_MB} МБ.")
    pending = []
    total = sum(item.get("size", 0) for item in existing)
    for item in selected:
        content = item.bytes
        if not web and item.path:
            with Path(item.path).open("rb") as source:
                content = source.read(MAX_FILE_BYTES + 1)
        attachment = make_attachment(item.name, content)
        total += attachment["size"]
        if total > MAX_TASK_BYTES:
            raise ValueError(f"Общий размер вложений одной записи не должен превышать {ATTACHMENT_LIMIT_MB} МБ.")
        pending.append(attachment)
    return pending


def preview_source(content, *, web):
    # MessagePack binary values can be views into a larger byte buffer. Flutter's
    # fallback web decoder (Firefox/Safari) may try to decode that entire buffer.
    # A data URI gives the decoder its own PNG bytes, including after rotation.
    if web:
        return "data:image/png;base64," + base64.b64encode(content).decode("ascii")
    return content


def show_image_editor(libs, attachment, on_save):
    page = libs.page
    image_errors = (OSError, ValueError, SyntaxError, Image.DecompressionBombError,
                    Image.DecompressionBombWarning, RuntimeError)
    try:
        content = image_preview(attachment)
    except image_errors as error:
        libs.open_dialog("Не удалось открыть изображение", str(error), page)
        return

    width = min(840, max(120, (page.width or 360) - 64))
    height = min(560, max(60, (page.height or 800) - 300))
    image = ft.Image(src="", fit=ft.BoxFit.FILL)
    shade = ft.Colors.with_opacity(0.55, ft.Colors.BLACK)
    masks = [ft.Container(bgcolor=shade) for _ in range(4)]
    frame = ft.Container(border=ft.Border.all(1, ft.Colors.with_opacity(0.7, ft.Colors.WHITE)))
    stroke = ft.BorderSide(3, ft.Colors.WHITE)
    corners = [ft.Container(border=border) for border in (
        ft.Border(top=stroke, left=stroke), ft.Border(top=stroke, right=stroke),
        ft.Border(bottom=stroke, right=stroke), ft.Border(bottom=stroke, left=stroke),
    )]
    sides = [ft.Container(bgcolor=ft.Colors.WHITE) for _ in range(4)]
    crop_overlay = ft.Stack([*masks, frame, *corners, *sides], width=width, height=height)
    canvas = ft.Stack([
        ft.Container(width=width, height=height, bgcolor=ft.Colors.BLACK),
        image, crop_overlay,
    ], width=width, height=height, clip_behavior=ft.ClipBehavior.HARD_EDGE)
    status = ft.Text(color=ft.Colors.RED_400, size=libs.text_size(12), visible=False)
    full_image = (0, 0, 1, 1)
    turns = 0
    crop = full_image
    fitted_width = fitted_height = 0
    zoom = 1.0
    drag = None
    dismissed = False

    def place(control, left, top, right, bottom):
        control.left, control.top = left, top
        control.width, control.height = right - left, bottom - top

    def draw_crop():
        left, top, right, bottom = crop
        x, y = image.left, image.top
        left, right = x + left * image.width, x + right * image.width
        top, bottom = y + top * image.height, y + bottom * image.height
        place(frame, left, top, right, bottom)
        place(masks[0], x, y, x + image.width, top)
        place(masks[1], x, bottom, x + image.width, y + image.height)
        place(masks[2], x, top, left, bottom)
        place(masks[3], right, top, x + image.width, bottom)

        handle_width = min(20, frame.width / 3)
        handle_height = min(20, frame.height / 3)
        place(corners[0], left, top, left + handle_width, top + handle_height)
        place(corners[1], right - handle_width, top, right, top + handle_height)
        place(corners[2], right - handle_width, bottom - handle_height, right, bottom)
        place(corners[3], left, bottom - handle_height, left + handle_width, bottom)
        middle_x, middle_y = (left + right) / 2, (top + bottom) / 2
        thickness_x, thickness_y = min(3, frame.width), min(3, frame.height)
        place(sides[0], middle_x - handle_width / 2, top, middle_x + handle_width / 2, top + thickness_y)
        place(sides[1], right - thickness_x, middle_y - handle_height / 2, right, middle_y + handle_height / 2)
        place(sides[2], middle_x - handle_width / 2, bottom - thickness_y, middle_x + handle_width / 2, bottom)
        place(sides[3], left, middle_y - handle_height / 2, left + thickness_x, middle_y + handle_height / 2)

    def set_view(left, top):
        image.width, image.height = fitted_width * zoom, fitted_height * zoom
        image.left = ((width - image.width) / 2 if image.width <= width
                      else max(width - image.width, min(0, left)))
        image.top = ((height - image.height) / 2 if image.height <= height
                     else max(height - image.height, min(0, top)))
        draw_crop()

    def draw_image(png):
        nonlocal fitted_width, fitted_height, zoom
        with Image.open(BytesIO(png)) as preview:
            scale = min(width / preview.width, height / preview.height)
            fitted_width, fitted_height = preview.width * scale, preview.height * scale
        image.src = preview_source(png, web=page.web)
        zoom = 1.0
        set_view(0, 0)

    def near_edge(value, start, end, across, across_start, across_end):
        hit_slop = 16
        if across_start - hit_slop <= across <= across_end + hit_slop:
            if start < value < end:
                hit_slop = min(hit_slop, (end - start) / 3)
            start_distance, end_distance = abs(value - start), abs(value - end)
            if min(start_distance, end_distance) <= hit_slop:
                return -1 if start_distance <= end_distance else 1
        return 0

    async def start_drag(e):
        nonlocal drag
        ft.context.disable_auto_update()
        if gesture.disabled:
            return
        x, y = e.local_position.x, e.local_position.y
        left, top = frame.left, frame.top
        right, bottom = left + frame.width, top + frame.height
        horizontal = near_edge(x, left, right, y, top, bottom)
        vertical = near_edge(y, top, bottom, x, left, right)
        drag = (x, y, horizontal, vertical, crop, image.left, image.top)

    async def drag_to(e):
        nonlocal crop
        # Resizing the crop only redraws the overlay, leaving the preview and task list alone.
        ft.context.disable_auto_update()
        if gesture.disabled or drag is None:
            return
        x, y, horizontal, vertical, bounds, image_left, image_top = drag
        dx, dy = e.local_position.x - x, e.local_position.y - y
        if not (horizontal or vertical):
            if zoom > 1:
                previous_position = image.left, image.top
                set_view(image_left + dx, image_top + dy)
                if (image.left, image.top) != previous_position:
                    page.update(canvas)
            return

        left, top, right, bottom = bounds
        min_width = min(right - left, 20 / image.width)
        min_height = min(bottom - top, 20 / image.height)
        if horizontal < 0:
            left = max(0, min(right - min_width, left + dx / image.width))
        elif horizontal > 0:
            right = min(1, max(left + min_width, right + dx / image.width))
        if vertical < 0:
            top = max(0, min(bottom - min_height, top + dy / image.height))
        elif vertical > 0:
            bottom = min(1, max(top + min_height, bottom + dy / image.height))
        next_crop = left, top, right, bottom
        if next_crop == crop:
            return
        crop = next_crop
        draw_crop()

        changed = [crop_overlay]
        if status.visible:
            status.visible = False
            changed.append(status)
        disabled = not (turns or crop != full_image)
        if save_button.disabled != disabled:
            save_button.disabled = disabled
            changed.append(save_button)
        page.update(*changed)

    async def cancel_drag(_):
        nonlocal drag
        ft.context.disable_auto_update()
        drag = None

    async def end_drag(e):
        await drag_to(e)
        await cancel_drag(e)

    async def scroll(e):
        nonlocal zoom, drag
        ft.context.disable_auto_update()
        delta = e.scroll_delta.y
        if gesture.disabled or not delta:
            return
        new_zoom = max(1.0, min(8.0, zoom * 1.2 ** max(-4, min(4, -delta / 100))))
        if new_zoom == zoom:
            return
        x, y = e.local_position.x, e.local_position.y
        ratio = new_zoom / zoom
        zoom = new_zoom
        drag = None
        set_view(x - (x - image.left) * ratio, y - (y - image.top) * ratio)
        page.update(canvas)

    def set_busy(busy):
        gesture.disabled = left_button.disabled = right_button.disabled = busy
        reset_button.disabled = cancel_button.disabled = busy
        save_button.disabled = busy or not (turns or crop != full_image)
        page.update()

    async def rotate(step):
        nonlocal crop, turns, drag
        if gesture.disabled:
            return
        drag = None
        set_busy(True)
        try:
            next_turns = (turns + step) % 4
            png = await asyncio.to_thread(image_preview, attachment, next_turns)
            if dismissed:
                return
            left, top, right, bottom = crop
            crop = ((1 - bottom, left, 1 - top, right) if step == 1
                    else (top, 1 - right, bottom, 1 - left))
            turns = next_turns
            draw_image(png)
            status.visible = False
        except image_errors as error:
            status.value, status.visible = str(error), True
        finally:
            if not dismissed:
                set_busy(False)

    async def rotate_left(_):
        await rotate(-1)

    async def rotate_right(_):
        await rotate(1)

    async def reset(_):
        nonlocal crop, turns, drag
        if gesture.disabled:
            return
        crop, turns, drag = full_image, 0, None
        status.visible = False
        draw_image(content)
        save_button.disabled = True
        page.update()

    async def save(_):
        if save_button.disabled:
            return
        set_busy(True)
        try:
            replacement = await asyncio.to_thread(
                edit_image_attachment, attachment, turns, crop if crop != full_image else None,
            )
            if dismissed:
                return
            on_save(attachment, replacement)
        except image_errors as error:
            if dismissed:
                return
            status.value, status.visible = str(error), True
            set_busy(False)
        else:
            page.pop_dialog()
            page.update()

    async def cancel(_):
        if not gesture.disabled:
            page.pop_dialog()

    async def dismiss(_):
        nonlocal dismissed
        dismissed = True

    gesture = ft.GestureDetector(
        content=canvas, mouse_cursor=ft.MouseCursor.PRECISE,
        on_pan_down=start_drag, on_pan_update=drag_to, on_pan_end=end_drag,
        on_pan_cancel=cancel_drag, on_scroll=scroll,
    )
    left_button = ft.IconButton(ft.Icons.ROTATE_LEFT_ROUNDED, tooltip="Повернуть влево на 90°",
                                icon_color=libs.FletIconColor, on_click=rotate_left)
    right_button = ft.IconButton(ft.Icons.ROTATE_RIGHT_ROUNDED, tooltip="Повернуть вправо на 90°",
                                 icon_color=libs.FletIconColor, on_click=rotate_right)
    reset_button = ft.TextButton("Сбросить", on_click=reset)
    cancel_button = ft.TextButton("Отмена", on_click=cancel)
    save_button = ft.TextButton("Применить", on_click=save, disabled=True)
    draw_image(content)
    page.show_dialog(libs.prepare(ft.AlertDialog(
        modal=True, on_dismiss=dismiss,
        inset_padding=ft.Padding.symmetric(horizontal=16, vertical=16),
        content_padding=ft.Padding.symmetric(horizontal=16, vertical=8),
        title=libs.create_dialog_title("Редактирование изображения"),
        content=ft.Container(width=width, content=ft.Column([
            ft.Text("Потяните за угол или сторону рамки." if libs.phone else
                    "Потяните за угол или сторону рамки. Колесо мыши меняет масштаб.",
                    size=libs.text_size(12), color=libs.TxtColor),
            ft.Container(height=height, alignment=ft.Alignment.CENTER, content=gesture),
            ft.Row([left_button, right_button, reset_button], alignment=ft.MainAxisAlignment.CENTER),
            status,
        ], tight=True, spacing=4)),
        actions=[cancel_button, save_button],
    )))


def attachment_controls(libs, attachments, on_remove=None, *, on_image_save=None):
    page = libs.page
    copied = ft.Text("", color=libs.TxtColor, size=libs.text_size(12), visible=False)

    async def copy(attachment, status=None):
        status = copied if status is None else status
        try:
            await copy_attachment(libs, attachment)
            status.value = "Файл скопирован в буфер обмена"
            status.color = libs.TxtColor
        except (OSError, ValueError, RuntimeError, NotImplementedError) as error:
            status.value = f"Не удалось скопировать файл: {error}"
            status.color = ft.Colors.RED_400
        status.visible = True
        page.update()

    async def download(attachment):
        try:
            content = attachment_bytes(attachment)
            path = await file_picker(page).save_file(
                dialog_title="Сохранить вложение",
                file_name=attachment_name(attachment.get("name")),
                src_bytes=content,
            )
            # Mobile and browser clients save the supplied bytes themselves.
            if path and not page.web and not page.platform.is_mobile():
                Path(path).write_bytes(content)
        except (OSError, ValueError, RuntimeError) as error:
            libs.open_dialog("Не удалось скачать файл", str(error), page)

    async def open_in_app(attachment):
        if page.web:
            async def save_and_close(_):
                page.pop_dialog()
                await download(attachment)

            page.show_dialog(libs.prepare(ft.AlertDialog(
                title=libs.create_dialog_title("Открыть в другом приложении"),
                content=ft.Text(
                    "Скачайте файл, затем откройте его из загрузок устройства. "
                    "Чтобы выбрать программу, используйте «Открыть с помощью».",
                    color=libs.TxtColor,
                ),
                actions=[
                    ft.TextButton("Скачать файл", icon=ft.Icons.DOWNLOAD_ROUNDED,
                                  on_click=save_and_close),
                    ft.TextButton("Отмена", on_click=lambda _: page.pop_dialog()),
                ],
            )))
            return
        try:
            await open_attachment(libs, attachment)
        except (OSError, ValueError, RuntimeError, NotImplementedError) as error:
            libs.open_dialog("Не удалось открыть файл", str(error), page)

    def preview(attachment):
        try:
            content = image_preview(attachment)
        except (OSError, ValueError, SyntaxError) as error:
            libs.open_dialog("Не удалось открыть изображение", str(error), page)
            return
        # Native mobile clients must use the compact toolbar even when the
        # legacy device detector hasn't recognised their storage environment.
        phone = libs.phone or page.platform in (ft.PagePlatform.ANDROID, ft.PagePlatform.IOS)
        preview_width = min(900, max(200, (page.width or 360) - 80))
        preview_height = max(150, min(650, (page.height or 800) - (380 if phone else 220)))
        image = ft.Image(src=preview_source(content, web=page.web), fit=ft.BoxFit.CONTAIN,
                         width=preview_width, height=preview_height)
        # Leave alignment unset: Flet 0.82 forwards it without decoding.
        viewer = ft.InteractiveViewer(
            content=image, expand=True,
            min_scale=0.25, max_scale=8,
            boundary_margin=max(preview_width, preview_height) * 2,
            trackpad_scroll_causes_scale=True,
        )

        async def zoom_in(_):
            await viewer.zoom(1.25)

        async def zoom_out(_):
            await viewer.zoom(1 / 1.25)

        async def fit_image(_):
            await viewer.reset()

        zoom_controls = ft.Row([
            ft.IconButton(ft.Icons.ZOOM_OUT_ROUNDED, tooltip="Уменьшить",
                          icon_color=libs.FletIconColor, on_click=zoom_out),
            ft.TextButton("Сбросить положение", tooltip="Сбросить масштаб и положение",
                          expand=phone,
                          style=ft.ButtonStyle(color=libs.TxtColor), on_click=fit_image),
            ft.IconButton(ft.Icons.ZOOM_IN_ROUNDED, tooltip="Увеличить",
                          icon_color=libs.FletIconColor, on_click=zoom_in),
        ], alignment=ft.MainAxisAlignment.CENTER, spacing=4)
        zoom_hint = ft.Text(
            "Масштаб — двумя пальцами. Фото можно перетаскивать." if phone else
            "Масштаб — колёсиком мыши. Фото можно перетаскивать.",
            size=libs.text_size(12), color=libs.TxtColor, text_align=ft.TextAlign.CENTER,
        )
        preview_status = ft.Text("", color=libs.TxtColor, size=libs.text_size(12), visible=False)
        turns = 0

        async def rotate(_):
            nonlocal turns
            if rotate_button.disabled:
                return
            rotate_button.disabled = True
            page.update()
            try:
                rotated = await asyncio.to_thread(image_preview, attachment, (turns + 1) % 4)
                image.src = preview_source(rotated, web=page.web)
                turns = (turns + 1) % 4
            except (OSError, ValueError, SyntaxError) as error:
                libs.open_dialog("Не удалось повернуть изображение", str(error), page)
            finally:
                rotate_button.disabled = False
                page.update()

        rotate_button = ft.TextButton("Повернуть на 90°", icon=ft.Icons.ROTATE_RIGHT_ROUNDED,
                                      style=ft.ButtonStyle(color=libs.TxtColor), on_click=rotate)
        copy_button = ft.TextButton("В буфер обмена", icon=ft.Icons.COPY_ROUNDED,
                                    style=ft.ButtonStyle(color=libs.TxtColor),
                                    on_click=lambda _: page.run_task(copy, attachment, preview_status))
        download_button = ft.TextButton("Скачать", style=ft.ButtonStyle(color=libs.TxtColor),
                                        on_click=lambda _: page.run_task(download, attachment))
        close_button = ft.TextButton("Закрыть", style=ft.ButtonStyle(color=libs.TxtColor),
                                     on_click=lambda _: page.pop_dialog())
        preview_controls = [viewer, preview_status]
        actions = [rotate_button, copy_button, download_button, close_button]
        if phone:
            rotate_button.expand = copy_button.expand = True
            actions = [ft.Container(
                content=ft.Column([
                    ft.Row([rotate_button, download_button], spacing=4),
                    ft.Row([copy_button, close_button], spacing=4),
                    zoom_controls,
                    zoom_hint,
                ], tight=True, spacing=4, horizontal_alignment=ft.CrossAxisAlignment.STRETCH),
                width=preview_width,
            )]
        else:
            preview_controls.extend([zoom_controls, zoom_hint])
        page.show_dialog(libs.prepare(ft.AlertDialog(
            title=libs.create_dialog_title(attachment.get("name", "Изображение")),
            content=ft.Container(
                content=ft.Column(preview_controls, spacing=4),
                width=preview_width,
                height=preview_height,
            ),
            actions=actions,
        )))

    rows = []
    for attachment in attachments or []:
        buttons = []
        if attachment.get("is_image") and on_image_save is not None:
            buttons.append(ft.IconButton(
                icon=ft.Icons.EDIT_ROUNDED, tooltip="Редактировать изображение",
                icon_color=libs.FletIconColor,
                on_click=lambda _, a=attachment: show_image_editor(libs, a, on_image_save),
            ))
        elif attachment.get("is_image"):
            buttons.append(ft.IconButton(
                icon=ft.Icons.VISIBILITY_OUTLINED, tooltip="Показать изображение",
                icon_color=libs.FletIconColor,
                on_click=lambda _, a=attachment: preview(a),
            ))
        buttons.append(ft.IconButton(
            icon=ft.Icons.DOWNLOAD_ROUNDED, tooltip="Скачать файл",
            icon_color=libs.FletIconColor,
            on_click=lambda _, a=attachment: page.run_task(download, a),
        ))
        if not attachment.get("is_image"):
            buttons.append(ft.IconButton(
                icon=ft.Icons.OPEN_IN_NEW_ROUNDED, tooltip="Открыть в другом приложении",
                icon_color=libs.FletIconColor,
                on_click=lambda _, a=attachment: page.run_task(open_in_app, a),
            ))
        if attachment.get("is_image") or (not page.web and not libs.phone):
            buttons.append(ft.IconButton(
                icon=ft.Icons.COPY_ROUNDED, tooltip="Скопировать файл в буфер обмена",
                icon_color=libs.FletIconColor,
                on_click=lambda _, a=attachment: page.run_task(copy, a),
            ))
        if on_remove is not None:
            buttons.append(ft.IconButton(
                icon=ft.Icons.CLOSE_ROUNDED, tooltip="Убрать вложение",
                icon_color=libs.FletIconColor,
                on_click=lambda _, a=attachment: on_remove(a),
            ))
        name = ft.Text(attachment.get("name", "Файл"), no_wrap=False,
                       size=libs.text_size(13), color=libs.TxtColor)
        actions = ft.Row(
            buttons, spacing=10 if not libs.phone and (libs.glass or libs.glass_toolbar) else 0,
            tight=True,
        )
        if libs.phone:
            name.expand = True
            rows.append(ft.Row([name, actions], spacing=4))
        else:
            # Keep desktop actions directly under the filename, at the left edge.
            rows.append(ft.Column([name, actions], spacing=0, tight=True))
    return ft.Column([*rows, copied], spacing=2, tight=True, visible=bool(rows))


class AttachmentEditor:
    def __init__(self, libs, attachments=None, *, back=None, task_id=None, section="tasks", group_id=None):
        self.libs = libs
        self.back = back
        self.task_id = task_id
        self.section = section
        self.group_id = group_id
        self.item_label = "заметку" if section == "notes" else "дело"
        self.attachments = deepcopy(attachments or [])
        self.error = ft.Text("", color=ft.Colors.RED_400, visible=False,
                             size=libs.text_size(12))
        self.files = ft.Column(spacing=2, tight=True)
        self.add = ft.TextButton("Прикрепить файлы", icon=ft.Icons.ATTACH_FILE_ROUNDED,
                                 icon_color=libs.FletIconColor,
                                 style=ft.ButtonStyle(color=libs.TxtColor),
                                 tooltip=f"До {ATTACHMENT_LIMIT_MB} МБ на {self.item_label}",
                                 on_click=self.pick)
        self.paste_button = ft.TextButton("Вставить из буфера", icon=ft.Icons.CONTENT_PASTE_ROUNDED,
                                         icon_color=libs.FletIconColor,
                                         style=ft.ButtonStyle(color=libs.TxtColor), on_click=self.paste,
                                         tooltip="Вставить файлы или изображение из буфера обмена (Ctrl+V)")
        self.limit = ft.Text(f"Общий лимит вложений аккаунта — {ATTACHMENT_LIMIT_MB} МБ",
                             size=libs.text_size(12), color=libs.TxtColor, visible=False)
        self.control = ft.Column([self.add, self.files, self.error, self.limit, self.paste_button],
                                 spacing=4, data=self)
        self.refresh()

    def values(self):
        return deepcopy(self.attachments)

    def reset(self):
        self.attachments = []
        self.error.visible = False
        self.refresh()

    def refresh(self):
        self.limit.visible = self.back is not None and self.back.is_authenticated()
        self.add.tooltip = (
            f"Общий объём вложений аккаунта — до {ATTACHMENT_LIMIT_MB} МБ"
            if self.limit.visible
            else f"До {ATTACHMENT_LIMIT_MB} МБ на {self.item_label}"
        )
        self.files.controls = attachment_controls(
            self.libs, self.attachments, self.remove,
            on_image_save=self.replace_image if self.section != "notes" else None,
        ).controls
        self.files.visible = bool(self.attachments)

    def remove(self, attachment):
        self.attachments.remove(attachment)
        self.error.visible = False
        self.refresh()
        self.libs.page.update()

    def _validate(self, attachments):
        if sum(item["size"] for item in attachments) > MAX_TASK_BYTES:
            raise ValueError(f"Общий размер вложений одной записи не должен превышать {ATTACHMENT_LIMIT_MB} МБ.")
        if self.back is not None:
            kwargs = {"group_id": self.group_id} if self.section == "notes" else {}
            self.back.validate_attachment_selection(
                attachments, self.task_id, self.section, **kwargs,
            )

    def replace_image(self, original, replacement):
        if original not in self.attachments:
            raise ValueError("Изображение уже было изменено или удалено.")
        proposed = self.attachments.copy()
        proposed[proposed.index(original)] = replacement
        self._validate(proposed)
        self.attachments = proposed
        self.error.visible = False
        self.refresh()

    def _accept(self, pending):
        self._validate(self.attachments + pending)
        self.attachments.extend(pending)
        self.refresh()

    async def paste(self, _, quiet=False):
        if self.add.disabled or self.paste_button.disabled:
            return
        self.add.disabled = self.paste_button.disabled = True
        self.error.visible = False
        page = self.libs.page
        page.update()
        try:
            service = clipboard(page)
            desktop = not page.web and not page.platform.is_mobile()
            paths = await service.get_files() if desktop else []
            if paths:
                pending = await asyncio.to_thread(prepare_clipboard_files, paths, self.values())
            else:
                content = (await asyncio.to_thread(desktop_clipboard_image) if desktop
                           else await service.get_image())
                if not content:
                    if not quiet:
                        raise ValueError("В буфере обмена нет файлов или изображения.")
                    return
                selected = [SimpleNamespace(name="Изображение из буфера.png", bytes=content,
                                            path=None, size=len(content))]
                pending = await asyncio.to_thread(prepare_attachments, selected, self.values(), web=True)
            self._accept(pending)
        except (OSError, ValueError, RuntimeError, NotImplementedError) as error:
            self.error.value = str(error)
            self.error.visible = True
        finally:
            self.add.disabled = self.paste_button.disabled = False
            page.update()

    async def pick(self, _):
        if self.add.disabled:
            return
        self.add.disabled = self.paste_button.disabled = True
        self.error.visible = False
        self.libs.page.update()
        try:
            selected = await file_picker(self.libs.page).pick_files(
                dialog_title="Прикрепить файлы к заметке" if self.section == "notes" else "Прикрепить файлы к делу",
                allow_multiple=True,
                # Native paths are readable by Python. Sending file bytes through
                # Flet first can stall/disconnect the client before size validation.
                with_data=self.libs.page.web,
            )
            if not selected:
                return
            pending = await asyncio.to_thread(
                prepare_attachments, selected, self.values(), web=self.libs.page.web,
            )
            self._accept(pending)
        except (OSError, ValueError, RuntimeError) as error:
            self.error.value = str(error)
            self.error.visible = True
        finally:
            self.add.disabled = self.paste_button.disabled = False
            self.libs.page.update()
