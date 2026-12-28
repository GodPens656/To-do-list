"""Settings values shared by the Flet and Compose clients."""

import re


THEME_STYLE_OPTIONS = (
    ("chatgpt", "Минималистичная (по умолчанию)"),
    ("improved", "Минималистичная (синяя)"),
    ("improved_green", "Минималистичная (зеленая)"),
    ("improved_purple", "Минималистичная (фиолетовая)"),
    ("nord", "Nord"),
    ("oled", "OLED"),
    ("oled_green", "OLED (зеленая)"),
)
THEME_STYLES = {key for key, _ in THEME_STYLE_OPTIONS}
THEME_EFFECT_OPTIONS = (
    ("none", "Нет"),
    ("liquid_glass", "Liquid glass"),
    ("liquid_glass_half", "Liquid glass 0,5x"),
)
THEME_EFFECTS = {key for key, _ in THEME_EFFECT_OPTIONS}
BUTTON_BACKGROUND_MODES = {
    "default", "custom", "red", "pink", "purple", "deep_purple", "indigo", "blue",
    "light_blue", "cyan", "teal", "green", "light_green", "lime", "yellow", "amber",
    "orange", "deep_orange", "brown", "blue_grey", "grey", "black", "white",
}

FONT_FAMILY_OPTIONS = (
    ("default", "Системный (по умолчанию)"),
    ("Monocraft", "Minecraft (Monocraft)"),
    ("PT Sans", "PT Sans"),
    ("PT Serif", "PT Serif"),
    ("Ubuntu", "Ubuntu"),
    ("MonoSpace", "MonoSpace (regular)"),
)
FONT_ASSETS = {
    "Monocraft": "fonts/Monocraft.ttf",
    "PT Sans": "fonts/PTSans-Regular.ttf",
    "PT Serif": "fonts/PTSerif-Regular.ttf",
    "Ubuntu": "fonts/Ubuntu-Regular.ttf",
    "MonoSpace": "fonts/RobotoMono-Regular.ttf",
}
FONT_SIZE_OPTIONS = (("small", "Маленький"), ("medium", "Средний"), ("large", "Большой"))
FONT_SCALES = {"small": 0.85, "medium": 1.0, "large": 1.2}

WALLPAPER_OPTIONS = (
    ("none", "Без обоев"),
    ("aurora", "Северное сияние"),
    ("bubbles", "Пузыри"),
    ("stars", "Звёзды"),
    ("waves", "Волны"),
    ("gradient", "Переливы"),
)
WALLPAPER_MODES = {key for key, _ in WALLPAPER_OPTIONS}

ACTION_PANEL_OPTIONS = (
    ("top", "Сверху"), ("bottom", "Снизу"),
    ("left", "Слева"), ("right", "Справа"),
)
GROUP_PANEL_OPTIONS = ACTION_PANEL_OPTIONS[:2]


def normalize_theme_style(value):
    return value if value in THEME_STYLES else "chatgpt"


def normalize_theme_effect(value, *, phone=None):
    effect = value if value in THEME_EFFECTS else "none"
    return "liquid_glass_half" if phone is True and effect == "liquid_glass" else effect


def normalize_button_background_mode(value):
    return value if value in BUTTON_BACKGROUND_MODES else "default"


def normalize_custom_color(value, fallback="#5659F0"):
    color = str(value or "").strip().upper()
    if not color.startswith("#"):
        color = f"#{color}"
    if re.fullmatch(r"#[0-9A-F]{8}", color):
        color = f"#{color[-6:]}"
    return color if re.fullmatch(r"#[0-9A-F]{6}", color) else fallback


def normalize_font_family(value):
    return value if isinstance(value, str) and value in FONT_ASSETS else "default"


def normalize_font_size(value):
    return value if isinstance(value, str) and value in FONT_SCALES else "medium"


def normalize_wallpaper(value):
    return value if isinstance(value, str) and value in WALLPAPER_MODES else "none"


def normalize_new_year(value):
    return value if value in ("on", "off") else "auto"


def normalize_wallpaper_intensity(value):
    try:
        return max(10, min(100, round(float(value))))
    except (TypeError, ValueError, OverflowError):
        return 60


def normalize_action_panel_position(value, *, phone=False):
    if value in dict(ACTION_PANEL_OPTIONS):
        return value
    return "bottom" if phone else "left"


def normalize_group_panel_position(value):
    return value if value in dict(GROUP_PANEL_OPTIONS) else "top"
