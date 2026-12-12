"""Portable file attachments stored inside encrypted task and note sections."""

import base64
import binascii
from io import BytesIO
from pathlib import PurePath
import uuid

from PIL import Image, ImageOps, UnidentifiedImageError


ATTACHMENT_LIMIT_MB = 50
MAX_FILE_BYTES = ATTACHMENT_LIMIT_MB * 1024 * 1024
MAX_TASK_BYTES = MAX_FILE_BYTES
MAX_ACCOUNT_BYTES = MAX_FILE_BYTES


class AttachmentQuotaError(ValueError):
    pass


def attachment_usage(data):
    """Count original bytes; generated tasks can reference the same attachment."""
    seen = set()
    total = 0
    collections = [data.get(section, []) for section in ("tasks", "repeat_tasks", "postponed")]
    collections.extend(group.get("notes", []) for group in data.get("groups", []))
    for items in collections:
        for task in items:
            for attachment in task.get("attachments") or []:
                content = attachment.get("content", "")
                key = (attachment.get("id"), content)
                if key in seen:
                    continue
                seen.add(key)
                # Count the actual payload, independently of the stored size field.
                total += len(content) * 3 // 4 - (len(content) - len(content.rstrip("=")))
    return total


def validate_account_quota(previous, data):
    usage = attachment_usage(data)
    # Existing oversized accounts can still edit tasks and remove attachments.
    if usage > MAX_ACCOUNT_BYTES and usage > attachment_usage(previous):
        raise AttachmentQuotaError(
            f"Общий объём вложений аккаунта не должен превышать {ATTACHMENT_LIMIT_MB} МБ. "
            "Удалите ненужные вложения или выберите файлы меньшего размера."
        )


def attachment_name(name):
    name = str(name or "").replace("\\", "/").rsplit("/", 1)[-1]
    name = "".join(c for c in name if ord(c) >= 32).strip()
    return name if name not in ("", ".", "..") else "file"


def make_attachment(name, content):
    if not isinstance(content, bytes):
        raise ValueError("Не удалось прочитать файл.")
    if len(content) > MAX_FILE_BYTES:
        raise ValueError(f"Размер одного файла не должен превышать {ATTACHMENT_LIMIT_MB} МБ.")
    is_image = False
    try:
        with Image.open(BytesIO(content)) as img:
            img.verify()
        is_image = True
    except (OSError, ValueError, SyntaxError, UnidentifiedImageError,
            Image.DecompressionBombError, Image.DecompressionBombWarning):
        pass
    return {
        "id": uuid.uuid4().hex,
        "name": attachment_name(name),
        "size": len(content),
        "is_image": is_image,
        "content": base64.b64encode(content).decode("ascii"),
    }


def attachment_bytes(attachment):
    try:
        return base64.b64decode(attachment["content"], validate=True)
    except (KeyError, TypeError, ValueError, binascii.Error) as error:
        raise ValueError("Содержимое вложения повреждено.") from error


def image_preview(attachment, quarter_turns=0):
    """Render even TIFFs as a bounded PNG; downloads retain the original bytes."""
    with Image.open(BytesIO(attachment_bytes(attachment))) as img:
        img = _orient_image(img, quarter_turns)
        img.thumbnail((1600, 1600))
        preview = BytesIO()
        img.convert("RGBA").save(preview, format="PNG")
        return preview.getvalue()


def _orient_image(image, quarter_turns):
    image = ImageOps.exif_transpose(image)
    if quarter_turns % 4:
        image = image.rotate(-90 * (quarter_turns % 4), expand=True)
    return image


def edit_image_attachment(attachment, quarter_turns=0, crop=None):
    """Transform the original pixels; crop coordinates are relative to the rotated image."""
    if not quarter_turns % 4 and crop is None:
        return attachment

    def transform(frame):
        frame = _orient_image(frame, quarter_turns)
        if crop is None:
            return frame
        left, top, right, bottom = crop
        if not (0 <= left < right <= 1 and 0 <= top < bottom <= 1):
            raise ValueError("Выберите область для обрезки.")
        width, height = frame.size
        x = min(width - 1, round(left * width))
        y = min(height - 1, round(top * height))
        return frame.crop((x, y, max(x + 1, round(right * width)),
                           max(y + 1, round(bottom * height))))

    name = attachment_name(attachment.get("name"))
    output = BytesIO()
    with Image.open(BytesIO(attachment_bytes(attachment))) as source:
        fmt = source.format
        frames = getattr(source, "n_frames", 1)
        if frames > 1:
            images, durations = [], []
            loop = source.info.get("loop", 1)
            if fmt == "GIF" and source.info.get("loop"):
                loop += 1  # GIF counts repeats; APNG counts total plays.
            default_image = source.info.get("default_image", False)
            pixels = 0
            for index in range(frames):
                source.seek(index)
                pixels += source.width * source.height
                if Image.MAX_IMAGE_PIXELS and pixels > Image.MAX_IMAGE_PIXELS:
                    raise ValueError("Слишком много пикселей для редактирования изображения.")
                images.append(transform(source).convert("RGBA"))
                if not (default_image and index == 0):
                    durations.append(source.info.get("duration", 100))
            if fmt == "TIFF":
                images[0].save(output, fmt, save_all=True, append_images=images[1:],
                               compression="tiff_deflate")
            else:
                name = PurePath(name).stem + ".png"
                images[0].save(output, "PNG", save_all=True, append_images=images[1:],
                               duration=durations, loop=loop, default_image=default_image)
        else:
            result = transform(source)
            options = {}
            if fmt == "JPEG":
                options = {"quality": 95}
                result = result.convert("RGB")
            elif fmt == "WEBP":
                options = {"lossless": True}
            elif fmt == "TIFF":
                options = {"compression": "tiff_deflate"}
            elif fmt != "PNG":
                fmt = "PNG"
                result = result.convert("RGBA")
                name = PurePath(name).stem + ".png"
            result.save(output, fmt, **options)

    return {**make_attachment(name, output.getvalue()), "id": attachment["id"]}
