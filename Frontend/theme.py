import flet as ft
from Backend.palette import DIARY_THEME_COLORS
from Backend.preferences import (
    BUTTON_BACKGROUND_MODES, THEME_EFFECT_OPTIONS, THEME_EFFECTS,
    THEME_STYLE_OPTIONS, THEME_STYLES, normalize_button_background_mode,
    normalize_custom_color, normalize_theme_effect, normalize_theme_style,
)
from .glass import configure_glass_theme, is_glass, is_toolbar_glass, mix_color
from .dayplanner import color_rgb, configure_widget_theme, contrast_color


def theme_effect_options(phone=False):
    return tuple(option for option in THEME_EFFECT_OPTIONS
                 if not phone or option[0] != "liquid_glass")


THEME_COLORS = {
    **DIARY_THEME_COLORS,
    "dark": {
        "BorderColor": "#fc8787ff",
        "ContBgColor": "#FF12121F",
        "BgColor": "#141424",
        "TxtColor": ft.Colors.WHITE,
        "BtnColor": "#5659f0",
        "ProgressColor": "#2196F3",
        "ProgressBgColor": "#000000",
        "LoadColor": "#141424",
        "DialogOverlayColor": "#141424",
        "WarnTextColor": ft.Colors.YELLOW_ACCENT,
        "WarnBgColor": "#2b260d",
        "WarnBorderColor": ft.Colors.YELLOW_ACCENT,
        "AlertOverlayColor": "#801111FF",
        "BtnBorderColor": "#7477ed"
    },
    "light": {
        "BorderColor": ft.Colors.DEEP_PURPLE_900,
        "ContBgColor": "#d9e8ff",
        "BgColor": ft.Colors.WHITE,
        "TxtColor": ft.Colors.BLACK,
        "BtnColor": "#829af5",
        "ProgressColor": "#2196F3",
        "ProgressBgColor": "#FFFFFF",
        "LoadColor": "#87aade",
        "DialogOverlayColor": "#141424",
        "WarnTextColor": "#FFb89900",
        "WarnBgColor": "#FFd4ca98",
        "WarnBorderColor": "#FFb89900",
        "AlertOverlayColor": "#801111FF",
        "BtnBorderColor": "#344791"
    },
}

THEME_COLORS.update({
    "liquid_glass_dark": {
        "BorderColor": "#557F9DBD", "ContBgColor": "#34425B7C",
        "BgColor": "#142337", "TxtColor": "#F0F5FF",
        "BtnColor": "#386A8AB8", "BtnBorderColor": "#557F9DBD",
        "ProgressColor": "#B1D8FF", "ProgressBgColor": "#305F86AE",
        "LoadColor": "#34425B7C", "DialogOverlayColor": "#D921334D",
        "WarnTextColor": "#FFE0A3", "WarnBgColor": "#405D4723",
        "WarnBorderColor": "#808D7346", "AlertOverlayColor": "#66050E21",
    },
    "liquid_glass_light": {
        "BorderColor": "#99FFFFFF", "ContBgColor": "#66FFFFFF",
        "BgColor": "#DCE8F5", "TxtColor": "#203553",
        "BtnColor": "#75FFFFFF", "BtnBorderColor": "#BBFFFFFF",
        "ProgressColor": "#3B69B0", "ProgressBgColor": "#406B8FBE",
        "LoadColor": "#66FFFFFF", "DialogOverlayColor": "#E6E6EFFA",
        "WarnTextColor": "#795012", "WarnBgColor": "#66FFF0CB",
        "WarnBorderColor": "#99C4A165", "AlertOverlayColor": "#3D263E62",
    },
})

BUTTON_BACKGROUND_OPTIONS = (
    ("red", "Красный", ft.Colors.RED),
    ("pink", "Розовый", ft.Colors.PINK),
    ("purple", "Фиолетовый", ft.Colors.PURPLE),
    ("deep_purple", "Тёмно-фиолетовый", ft.Colors.DEEP_PURPLE),
    ("indigo", "Индиго", ft.Colors.INDIGO),
    ("blue", "Синий", ft.Colors.BLUE),
    ("light_blue", "Голубой", ft.Colors.LIGHT_BLUE),
    ("cyan", "Бирюзовый", ft.Colors.CYAN),
    ("teal", "Тёмно-бирюзовый", ft.Colors.TEAL),
    ("green", "Зелёный", ft.Colors.GREEN),
    ("light_green", "Светло-зелёный", ft.Colors.LIGHT_GREEN),
    ("lime", "Лаймовый", ft.Colors.LIME),
    ("yellow", "Жёлтый", ft.Colors.YELLOW),
    ("amber", "Янтарный", ft.Colors.AMBER),
    ("orange", "Оранжевый", ft.Colors.ORANGE),
    ("deep_orange", "Тёмно-оранжевый", ft.Colors.DEEP_ORANGE),
    ("brown", "Коричневый", ft.Colors.BROWN),
    ("blue_grey", "Серо-синий", ft.Colors.BLUE_GREY),
    ("grey", "Серый", ft.Colors.GREY),
    ("black", "Чёрный", ft.Colors.BLACK),
    ("white", "Белый", ft.Colors.WHITE),
)
BUTTON_BACKGROUND_COLORS = {
    key: color for key, _, color in BUTTON_BACKGROUND_OPTIONS
}


def resolve_button_color(theme, mode="default", custom_color="#5659F0"):
    mode = normalize_button_background_mode(mode)
    if mode == "custom":
        return normalize_custom_color(custom_color)
    if mode in BUTTON_BACKGROUND_COLORS:
        return BUTTON_BACKGROUND_COLORS[mode]
    # None means that both the button and accent colors come from the theme.
    return None


def _base_theme(theme):
    return str(theme).removeprefix("liquid_glass_half_").removeprefix("liquid_glass_")


def get_theme_colors(theme, button_color=None):
    base_theme = theme
    if is_glass(theme) and theme not in THEME_COLORS:
        base_theme = _base_theme(theme)
    colors = dict(THEME_COLORS.get(base_theme, THEME_COLORS["light"]))
    dark = str(theme).endswith("dark")
    colors.update({
        "InputBgColor": colors["BtnColor"],
        "MutedColor": ft.Colors.with_opacity(0.68, colors["TxtColor"]),
        "SoftBorderColor": ft.Colors.with_opacity(0.38, colors["BorderColor"]),
        "HoverColor": ft.Colors.with_opacity(0.08, colors["TxtColor"]),
        "DangerColor": "#F28B82" if dark else "#D64545",
        "SuccessColor": "#2E9E5B",
    })
    if _base_theme(theme).startswith("chatgpt_"):
        colors["DangerColor"] = "#F28B82" if dark else "#B42318"
        colors["SuccessColor"] = "#9BC5A5" if dark else "#28734A"
    if _base_theme(theme).startswith(("chatgpt_", "nord_")):
        # Keep settings icons readable over buttons, glass and wallpapers.
        colors["CategoryIconColor"] = colors["TxtColor"]
        colors["CategoryIconBgColor"] = mix_color(colors["BgColor"], colors["ProgressColor"], 0.18)
    if button_color is not None:
        colors["BtnColor"] = button_color
        colors["ProgressColor"] = button_color
    colors["PrimaryColor"] = colors["ProgressColor"]
    if button_color is not None:
        # Preserve the emphasis of primary actions when regular buttons also
        # use the selected accent. Reverse the shade near black/white so that
        # even the end points of the picker retain two distinct fills.
        target, fallback = ("#FFFFFF", "#000000") if dark else ("#000000", "#FFFFFF")
        primary = mix_color(button_color, target, 0.45)
        if max(abs(a - b) for a, b in zip(color_rgb(button_color), color_rgb(primary))) < 32:
            primary = mix_color(button_color, fallback, 0.25)
        colors["PrimaryColor"] = primary
        colors["CategoryIconColor"] = primary
        colors["CategoryIconBgColor"] = mix_color(
            "#161616" if dark else "#FFFFFF", button_color, 0.12,
        )
    elif is_glass(theme):
        # Opaque badges keep settings icons distinct from the wallpaper and
        # glass reflections, in both collapsed and expanded categories.
        icon = colors.get("CategoryIconColor", colors["PrimaryColor"]) if dark else colors["PrimaryColor"]
        colors["CategoryIconColor"] = mix_color(
            icon, "#FFFFFF" if dark else "#000000",
            0.30 if dark else 0.28,
        )
        colors["CategoryIconBgColor"] = mix_color(
            "#161616" if dark else "#FFFFFF", colors["ProgressColor"], 0.12,
        )
    colors.setdefault("CategoryIconColor", colors["ProgressColor"])
    colors.setdefault("CategoryIconBgColor", ft.Colors.with_opacity(0.18, colors["ProgressColor"]))
    if is_glass(theme):
        surface = colors["ContBgColor"]
        accent = colors["ProgressColor"]
        colors.update({
            "GlassEdgeColor": ft.Colors.with_opacity(0.30 if dark else 0.85, "#FFFFFF"),
            "GlassInputColor": ft.Colors.with_opacity(0.52 if dark else 0.65, surface),
            "GlassHoverColor": ft.Colors.with_opacity(0.20, accent),
            "GlassPressedColor": ft.Colors.with_opacity(0.30, accent),
            "GlassDisabledColor": ft.Colors.with_opacity(0.18, surface),
            "GlassPopupColor": ft.Colors.with_opacity(0.96, mix_color(surface, colors["BgColor"], 0.25)),
            "GlassButtonTint": None,
        })
        if button_color is not None:
            colors["GlassButtonTint"] = ft.Colors.with_opacity(0.30, button_color)
            if not is_toolbar_glass(theme):
                colors["BtnColor"] = colors["GlassButtonTint"]
    colors["ButtonTextColor"] = (
        colors["TxtColor"] if is_glass(theme) and not is_toolbar_glass(theme)
        else contrast_color(colors["BtnColor"])
    )
    return colors


def resolve_theme(theme_style, platform_brightness, effect="none"):
    """Объединяет выбранный стиль с системной светлой/тёмной схемой."""
    brightness = str(platform_brightness).lower()
    brightness = "dark" if brightness.endswith("dark") else "light"
    style = normalize_theme_style(theme_style)
    effect = normalize_theme_effect(effect)
    if effect != "none":
        return f"{effect}_{style}_{brightness}"
    return f"{style}_{brightness}"


def build_flet_theme(theme, button_color=None):
    """Настраивает стандартные контролы Flet в цветах выбранной палитры."""
    colors = get_theme_colors(theme, button_color)
    on_primary = contrast_color(colors["ProgressColor"])
    result = ft.Theme(
        use_material3=True,
        color_scheme=ft.ColorScheme(
            primary=colors["ProgressColor"],
            on_primary=on_primary,
            secondary=colors["ProgressColor"],
            surface=colors["BgColor"],
            on_surface=colors["TxtColor"],
            surface_container=colors["ContBgColor"],
            surface_container_high=colors["BtnColor"],
            outline=colors["BorderColor"],
        ),
        scaffold_bgcolor=colors["BgColor"],
        canvas_color=colors["BgColor"],
        card_bgcolor=colors["ContBgColor"],
        divider_color=colors["BorderColor"],
        dropdown_theme=ft.DropdownTheme(
            text_style=ft.TextStyle(color=colors["TxtColor"]),
        ),
    )
    configure_widget_theme(result, colors)
    return configure_glass_theme(result, theme, colors)
