"""Builds the LUTs in app/src/main/assets/luts.

The original grades are made from the settings in GRADES, and the Sera set from its written recipes.
The film stocks are converted from the downloads listed in CREDITS.md, so put those files in one folder
first. Needs numpy, scipy and pillow.

    python -I tools/build_luts.py --sources <folder>

The picker shows a thumbnail without reading the LUT. This makes one for every bundled LUT, including
the LUT ARCHIVE set in luts/archive, plus the plain scene for imported LUTs, and changes no LUT:

    python -I tools/build_luts.py --thumbnails
"""

import argparse
import hashlib
import json
import struct
from dataclasses import dataclass, field
from pathlib import Path

import numpy as np
from PIL import Image
from scipy.interpolate import PchipInterpolator
from scipy.ndimage import gaussian_filter, map_coordinates

SIZE = 33
OUTPUT = Path(__file__).resolve().parent.parent / "app/src/main/assets/luts"
THUMBNAILS = OUTPUT / "thumbnails"
ARCHIVE = OUTPUT / "archive"
THUMBNAIL_SIZE = 128

SRGB_TO_LMS = np.array([
    [0.4122214708, 0.5363325363, 0.0514459929],
    [0.2119034982, 0.6806995451, 0.1073969566],
    [0.0883024619, 0.2817188376, 0.6299787005],
])
LMS_TO_LAB = np.array([
    [0.2104542553, 0.7936177850, -0.0040720468],
    [1.9779984951, -2.4285922050, 0.4505937099],
    [0.0259040371, 0.7827717662, -0.8086757660],
])


@dataclass(frozen=True)
class Hue:
    """Changes the colours near one OKLab hue. The effect fades out at `width` degrees."""

    center: float
    width: float
    rotate: float = 0.0
    chroma: float = 1.0
    lightness: float = 0.0


@dataclass(frozen=True)
class Grade:
    """One original grade. Triples are red, green, blue. Tints are OKLab (a, b) offsets."""

    name: str
    gains: tuple = (1.0, 1.0, 1.0)
    crosstalk: float = 0.06
    contrast: tuple = (3.0, 3.0, 3.0)
    pivot: tuple = (0.48, 0.48, 0.48)
    black: tuple = (0.08, 0.08, 0.08)
    white: tuple = (0.96, 0.96, 0.96)
    saturation: float = 0.9
    shadow_chroma: float = 1.0
    highlight_chroma: float = 0.8
    density: float = 0.15
    shadow_tint: tuple = (0.0, 0.0)
    mid_tint: tuple = (0.0, 0.0)
    highlight_tint: tuple = (0.0, 0.0)
    hues: tuple = field(default=())


# OKLab hues, roughly: red 29, skin 55, yellow 110, green 142, cyan 195, blue 264, magenta 328.
GRADES = [
    # Hazy and teal.
    Grade(
        "Kasumi",
        gains=(0.97, 1.0, 1.03),
        crosstalk=0.12,
        contrast=(2.3, 2.2, 1.9),
        pivot=(0.45, 0.44, 0.42),
        black=(0.135, 0.175, 0.195),
        white=(0.965, 0.955, 0.925),
        saturation=0.82,
        highlight_chroma=0.6,
        shadow_tint=(-0.010, -0.008),
        mid_tint=(-0.007, -0.005),
        highlight_tint=(0.004, 0.006),
        hues=(
            Hue(264, 60, rotate=-28, chroma=0.85),
            Hue(142, 50, rotate=22, chroma=0.6),
            Hue(50, 35, chroma=1.1, lightness=0.015),
        ),
    ),
    Grade(
        "Sea Glass",
        gains=(0.97, 1.0, 1.02),
        crosstalk=0.16,
        contrast=(2.0, 1.8, 1.7),
        pivot=(0.42, 0.405, 0.395),
        black=(0.135, 0.195, 0.215),
        white=(0.925, 0.965, 0.945),
        saturation=0.72,
        highlight_chroma=0.65,
        mid_tint=(-0.009, -0.004),
        hues=(
            Hue(264, 70, rotate=-40, chroma=0.8, lightness=0.02),
            Hue(142, 55, rotate=28, chroma=0.7),
            Hue(45, 45, chroma=1.5, lightness=0.025),
        ),
    ),
    Grade(
        "Blue Hour",
        gains=(0.90, 0.99, 1.11),
        crosstalk=0.10,
        contrast=(3.4, 3.0, 2.6),
        pivot=(0.53, 0.50, 0.46),
        black=(0.10, 0.14, 0.185),
        white=(0.90, 0.925, 0.925),
        saturation=0.8,
        highlight_chroma=0.75,
        density=0.2,
        shadow_tint=(-0.006, -0.010),
        mid_tint=(-0.008, -0.006),
        hues=(
            Hue(264, 60, rotate=-24, chroma=1.05, lightness=-0.02),
            Hue(50, 45, chroma=1.5, lightness=0.02),
        ),
    ),
    Grade(
        "Powder",
        gains=(1.02, 0.99, 1.01),
        crosstalk=0.18,
        contrast=(1.7, 1.6, 1.5),
        pivot=(0.39, 0.39, 0.37),
        black=(0.185, 0.20, 0.235),
        white=(0.985, 0.945, 0.955),
        saturation=0.8,
        highlight_chroma=0.7,
        density=0.05,
        shadow_tint=(-0.008, -0.010),
        highlight_tint=(0.012, -0.004),
        hues=(
            Hue(264, 60, rotate=-14, chroma=0.85, lightness=0.03),
            Hue(142, 60, rotate=24, chroma=0.6, lightness=0.02),
            Hue(29, 40, rotate=-6, chroma=0.85, lightness=0.02),
        ),
    ),
    # Moody and animated.
    Grade(
        "Third Signal",
        gains=(0.96, 1.0, 1.04),
        crosstalk=0.04,
        contrast=(4.2, 3.8, 3.3),
        pivot=(0.52, 0.505, 0.475),
        black=(0.075, 0.11, 0.13),
        white=(0.975, 0.935, 0.86),
        saturation=0.92,
        shadow_chroma=0.8,
        highlight_chroma=0.85,
        density=0.3,
        shadow_tint=(-0.012, -0.010),
        mid_tint=(-0.006, -0.004),
        highlight_tint=(0.010, 0.014),
        hues=(
            Hue(29, 40, chroma=1.12, lightness=-0.015),
            Hue(264, 60, rotate=-45, chroma=0.75),
            Hue(142, 55, rotate=26, chroma=0.65, lightness=-0.02),
        ),
    ),
    Grade(
        "Red Tide",
        gains=(1.06, 0.98, 0.95),
        crosstalk=0.05,
        contrast=(3.6, 3.9, 3.4),
        pivot=(0.47, 0.53, 0.52),
        black=(0.085, 0.065, 0.125),
        white=(0.985, 0.905, 0.80),
        saturation=0.78,
        highlight_chroma=0.95,
        density=0.28,
        shadow_tint=(0.004, -0.018),
        mid_tint=(0.010, 0.006),
        highlight_tint=(0.016, 0.018),
        hues=(
            Hue(264, 70, rotate=26, chroma=0.75, lightness=-0.02),
            Hue(142, 60, rotate=-34, chroma=0.5),
            Hue(40, 45, rotate=5, chroma=1.1),
        ),
    ),
    Grade(
        "Violet Shift",
        gains=(1.0, 0.96, 1.07),
        crosstalk=0.08,
        contrast=(3.1, 3.4, 2.5),
        pivot=(0.49, 0.50, 0.45),
        black=(0.115, 0.08, 0.175),
        white=(0.91, 0.95, 0.90),
        saturation=0.85,
        density=0.2,
        shadow_tint=(0.018, -0.030),
        mid_tint=(0.006, -0.008),
        highlight_tint=(-0.010, 0.010),
        hues=(
            Hue(264, 60, rotate=20, chroma=1.05),
            Hue(142, 50, rotate=-10, chroma=1.1),
            Hue(50, 35, rotate=-6, chroma=0.95, lightness=0.01),
        ),
    ),
    Grade(
        "Cicada",
        gains=(1.01, 1.0, 0.98),
        crosstalk=0.03,
        contrast=(3.0, 2.8, 2.5),
        pivot=(0.44, 0.43, 0.41),
        black=(0.09, 0.125, 0.145),
        white=(0.985, 0.98, 0.945),
        saturation=0.92,
        highlight_chroma=0.85,
        density=0.12,
        shadow_tint=(-0.008, -0.012),
        hues=(
            Hue(255, 70, rotate=-22, chroma=1.05, lightness=0.02),
            Hue(142, 60, rotate=4, chroma=0.75, lightness=0.02),
            Hue(110, 45, rotate=4, chroma=0.85),
        ),
    ),
    Grade(
        "Last Train",
        gains=(0.97, 1.01, 0.98),
        crosstalk=0.08,
        contrast=(3.8, 3.2, 3.1),
        pivot=(0.515, 0.495, 0.50),
        black=(0.08, 0.12, 0.125),
        white=(0.93, 0.955, 0.86),
        saturation=0.78,
        density=0.22,
        shadow_tint=(-0.010, -0.002),
        mid_tint=(-0.008, 0.002),
        highlight_tint=(-0.006, 0.012),
        hues=(
            Hue(264, 70, rotate=-50, chroma=0.7),
            Hue(55, 45, chroma=1.45, lightness=0.015),
            Hue(29, 35, chroma=1.1),
        ),
    ),
    # Washed and minimal.
    Grade(
        "Bone",
        gains=(1.03, 1.0, 0.95),
        crosstalk=0.22,
        contrast=(2.3, 2.3, 2.2),
        pivot=(0.43, 0.44, 0.45),
        black=(0.155, 0.145, 0.135),
        white=(0.955, 0.93, 0.885),
        saturation=0.46,
        highlight_chroma=0.7,
        density=0.08,
        mid_tint=(0.002, 0.010),
        highlight_tint=(0.002, 0.006),
        hues=(
            Hue(264, 80, chroma=0.5),
            Hue(142, 70, rotate=-30, chroma=0.5),
            Hue(50, 40, chroma=1.35),
        ),
    ),
    Grade(
        "Clay",
        gains=(1.07, 0.99, 0.90),
        crosstalk=0.14,
        contrast=(2.9, 3.0, 2.8),
        pivot=(0.46, 0.49, 0.51),
        black=(0.125, 0.095, 0.085),
        white=(0.94, 0.885, 0.81),
        saturation=0.5,
        density=0.22,
        shadow_tint=(0.008, 0.004),
        mid_tint=(0.010, 0.014),
        hues=(
            Hue(264, 80, rotate=-10, chroma=0.4, lightness=-0.02),
            Hue(142, 70, rotate=-40, chroma=0.55, lightness=-0.02),
            Hue(45, 45, rotate=8, chroma=1.1),
        ),
    ),
    Grade(
        "Ash",
        gains=(0.98, 1.01, 0.99),
        crosstalk=0.22,
        contrast=(2.8, 2.7, 2.6),
        pivot=(0.49, 0.48, 0.48),
        black=(0.105, 0.12, 0.115),
        white=(0.885, 0.895, 0.87),
        saturation=0.38,
        density=0.12,
        mid_tint=(-0.006, 0.006),
        hues=(
            Hue(264, 80, rotate=-30, chroma=0.7),
            Hue(50, 45, chroma=1.5),
        ),
    ),
    Grade(
        "Salt Flat",
        gains=(1.03, 1.0, 0.97),
        crosstalk=0.2,
        contrast=(1.8, 1.7, 1.6),
        pivot=(0.37, 0.375, 0.385),
        black=(0.20, 0.205, 0.205),
        white=(0.985, 0.965, 0.93),
        saturation=0.55,
        highlight_chroma=0.55,
        density=0.04,
        shadow_tint=(-0.006, -0.004),
        highlight_tint=(0.002, 0.008),
        hues=(
            Hue(255, 70, rotate=-24, chroma=0.95, lightness=0.02),
            Hue(142, 70, rotate=-20, chroma=0.5),
            Hue(50, 40, chroma=1.2),
        ),
    ),
]

SPEKTRAFILM_CREDIT = [
    "Derived from spektrafilm by Andrea Volpato",
    "https://github.com/andreavolpato/spektrafilm",
    "Licensed CC BY-SA 4.0: https://creativecommons.org/licenses/by-sa/4.0/",
    "Modified by NicePhoto: mid-grey matched, resampled to 33 points at 16 bits",
    "Modified for Kasumi: highlights and blacks lifted, converted to .cube",
]
T3MUJIN_CREDIT = [
    "From t3mujinpack, Copyright (c) 2017 Joao Almeida, MIT License (see licenses/t3mujinpack-MIT.txt)",
    "https://github.com/t3mujinpack/t3mujinpack",
    "Modified for Kasumi: smoothed, resampled from 144 to 33 points, blacks lifted, converted to .cube",
]


@dataclass(frozen=True)
class Stock:
    """A film stock converted from a download."""

    name: str
    file: str
    sha256: str
    white: float
    credit: list


STOCKS = [
    Stock(
        "Portrait 400",
        "olut_P09_sk.lut16",
        "aabebbf1adece84929900d4ac57c4fa5d27fe1658c101458277b3f99bd49e5dd",
        0.95,
        SPEKTRAFILM_CREDIT,
    ),
    Stock(
        "Gold 200",
        "olut_D17_sk.lut16",
        "7cca07d47c8668423f9d1eddd4eaee647dc3ea1ab8d97491472eefc37c3034b4",
        0.95,
        SPEKTRAFILM_CREDIT,
    ),
    Stock(
        "Cine 500T",
        "olut_C13_sk.lut16",
        "c2ab04db3cb1e78be9f33a96a8f81dd8d852067c8a2b95ce30e5a3d50204721e",
        0.93,
        SPEKTRAFILM_CREDIT,
    ),
    Stock(
        "Vivid 100",
        "olut_P05_sk.lut16",
        "181ce4aaa68e3ef77e6a4bf6ca014dbabaa5800d8c78ce76724a98a9e67d2be5",
        0.95,
        SPEKTRAFILM_CREDIT,
    ),
    Stock(
        "Chrome 64",
        "t3mujin_kodachrome64.png",
        "6f1fbabd6ca87e599b2302bddbf8488bc7ba10e01cf66695bdd3b57702a4978d",
        0.97,
        T3MUJIN_CREDIT,
    ),
]


def to_linear(c):
    return np.where(c <= 0.04045, c / 12.92, ((np.maximum(c, 0) + 0.055) / 1.055) ** 2.4)


def to_display(c):
    c = np.maximum(c, 0)
    return np.where(c <= 0.0031308, c * 12.92, 1.055 * c ** (1 / 2.4) - 0.055)


def to_oklab(linear):
    return np.cbrt(np.maximum(linear @ SRGB_TO_LMS.T, 0)) @ LMS_TO_LAB.T


def from_oklab(lab):
    return ((lab @ np.linalg.inv(LMS_TO_LAB).T) ** 3) @ np.linalg.inv(SRGB_TO_LMS).T


def smoothstep(low, high, x):
    t = np.clip((x - low) / (high - low), 0, 1)
    return t * t * (3 - 2 * t)


def roll_off(linear, knee=0.8):
    """Bends values above the knee towards 1, so white balance gains don't clip."""
    excess = np.maximum(linear - knee, 0)
    return np.where(linear > knee, knee + (1 - knee) * np.tanh(excess / (1 - knee)), linear)


def film_curve(x, contrast, pivot):
    """An S-curve through (0, 0) and (1, 1) with a soft toe and shoulder."""
    contrast, pivot = np.array(contrast), np.array(pivot)

    def sigmoid(value):
        return 1 / (1 + np.exp(-contrast * (value - pivot)))

    return (sigmoid(x) - sigmoid(0.0)) / (sigmoid(1.0) - sigmoid(0.0))


def largest_chroma(lightness, hue):
    """The most chroma that sRGB can show at each lightness and hue."""
    low, high = np.zeros_like(lightness), np.full_like(lightness, 0.4)
    for _ in range(24):
        middle = (low + high) / 2
        lab = np.stack([lightness, middle * np.cos(hue), middle * np.sin(hue)], axis=-1)
        rgb = from_oklab(lab)
        inside = np.all((rgb >= -1e-5) & (rgb <= 1 + 1e-5), axis=-1)
        low, high = np.where(inside, middle, low), np.where(inside, high, middle)
    return low


def compress_chroma(chroma, limit, knee=0.75):
    """Bends chroma towards the sRGB limit and keeps the hue."""
    start = knee * limit
    room = np.maximum(limit - start, 1e-6)
    return np.where(chroma > start, start + room * np.tanh((chroma - start) / room), chroma)


def apply_grade(grade, rgb):
    linear = roll_off(to_linear(rgb) * np.array(grade.gains))
    mix = (1 - grade.crosstalk) * np.eye(3) + grade.crosstalk / 3
    toned = film_curve(to_display(linear @ mix.T), grade.contrast, grade.pivot)
    black, white = np.array(grade.black), np.array(grade.white)
    lab = to_oklab(to_linear(black + (white - black) * toned))

    # Keep the tint of the neutral axis, and change only the colour around it.
    neutral_rgb = np.repeat(to_display(linear @ mix.T).mean(axis=-1, keepdims=True), 3, axis=-1)
    neutral = black + (white - black) * film_curve(neutral_rgb, grade.contrast, grade.pivot)
    neutral_ab = to_oklab(to_linear(neutral))[..., 1:]
    color = lab[..., 1:] - neutral_ab
    lightness = lab[..., 0]
    chroma = np.hypot(color[..., 0], color[..., 1])
    hue = np.arctan2(color[..., 1], color[..., 0])

    colored = smoothstep(0.0, 0.06, chroma)
    scale, turn, lift = np.ones_like(hue), np.zeros_like(hue), np.zeros_like(hue)
    for shift in grade.hues:
        distance = np.abs((np.degrees(hue) - shift.center + 180) % 360 - 180)
        weight = np.where(distance < shift.width, 0.5 + 0.5 * np.cos(np.pi * distance / shift.width), 0)
        weight = weight * colored
        scale += weight * (shift.chroma - 1)
        turn += weight * np.radians(shift.rotate)
        lift += weight * shift.lightness

    by_tone = np.where(
        lightness < 0.5,
        grade.shadow_chroma + (1 - grade.shadow_chroma) * smoothstep(0.0, 0.5, lightness),
        1 + (grade.highlight_chroma - 1) * smoothstep(0.5, 1.0, lightness),
    )
    chroma = chroma * scale * by_tone * grade.saturation
    hue = hue + turn
    lightness = lightness + lift - grade.density * chroma * lightness

    shadow = (1 - lightness) ** 2
    highlight = lightness ** 2
    middle = np.clip(4 * lightness * (1 - lightness), 0, 1)
    tint = sum(
        weight[..., None] * np.array(value)
        for weight, value in (
            (shadow, grade.shadow_tint),
            (middle, grade.mid_tint),
            (highlight, grade.highlight_tint),
        )
    )
    ab = np.stack([chroma * np.cos(hue), chroma * np.sin(hue)], axis=-1) + neutral_ab + tint

    final_chroma = np.hypot(ab[..., 0], ab[..., 1])
    final_hue = np.arctan2(ab[..., 1], ab[..., 0])
    lightness = np.clip(lightness, 0.0, 0.999)
    final_chroma = compress_chroma(final_chroma, largest_chroma(lightness, final_hue))
    final = np.stack(
        [lightness, final_chroma * np.cos(final_hue), final_chroma * np.sin(final_hue)],
        axis=-1,
    )
    return np.clip(to_display(from_oklab(final)), 0, 1)


# The Sera set. Recipes: serafin-modes-and-luts.md, part B.
# It works on display values, with HSV hue angles: red 0, yellow 60, green 120, cyan 180, blue 240.
# Plus or minus 1 on the temperature and tint axes changes a channel by 0.5%.

LUMA = np.array([0.2126, 0.7152, 0.0722])
AXIS_STEP = 0.005


@dataclass(frozen=True)
class Recipe:
    name: str
    apply: object
    """Expected outputs for neutral inputs, as (input, red, green, blue)."""
    greys: tuple


def tone(x, *points):
    """A smooth curve through the points. It never reverses."""
    inputs, outputs = zip(*points)
    return PchipInterpolator(inputs, outputs)(np.clip(x, 0, 1))


def hue_of(rgb):
    red, green, blue = rgb[..., 0], rgb[..., 1], rgb[..., 2]
    high, low = rgb.max(axis=-1), rgb.min(axis=-1)
    span = np.maximum(high - low, 1e-9)
    sector = np.where(
        high == red,
        (green - blue) / span % 6,
        np.where(high == green, (blue - red) / span + 2, (red - green) / span + 4),
    )
    return np.where(high - low < 1e-9, 0, sector * 60)


def pure_hue(degrees):
    """The fully saturated colour at a hue."""
    sector = np.asarray(degrees, dtype=np.float64)[..., None] / 60
    return np.clip(np.abs((sector + np.array([0.0, 4.0, 2.0])) % 6 - 3) - 1, 0, 1)


def recolor(hue, chroma, luma):
    """Builds a colour with this brightness, and cuts its saturation only if RGB can't show it."""
    color = pure_hue(hue)
    direction = color - (color @ LUMA)[..., None]
    luma = np.clip(luma, 0, 1)
    room = np.where(
        direction > 0,
        (1 - luma[..., None]) / np.maximum(direction, 1e-9),
        luma[..., None] / np.maximum(-direction, 1e-9),
    ).min(axis=-1)
    return luma[..., None] + direction * np.minimum(chroma, room)[..., None]


def saturate(rgb, factor):
    """Changes saturation and keeps brightness. It stops where RGB can't show a stronger colour."""
    luma = (rgb @ LUMA)[..., None]
    color = rgb - luma
    room = np.where(color > 0, (1 - luma) / np.maximum(color, 1e-9), luma / np.maximum(-color, 1e-9))
    limit = np.maximum(room.min(axis=-1), 1)
    return luma + color * np.minimum(factor, limit)[..., None]


def near(hue, center, width):
    """1 at the centre hue, fading smoothly to 0 at `width` degrees away."""
    distance = np.abs((hue - center + 180) % 360 - 180)
    return np.where(distance < width, 0.5 + 0.5 * np.cos(np.pi * distance / width), 0)


def adjust_hues(rgb, saturation, *changes):
    """
    Each change is (centre, width, degrees to turn, saturation, brightness). Turning keeps the highest
    and lowest channel, so a pure colour stays as vivid as it was.
    """
    hue, low = hue_of(rgb), rgb.min(axis=-1)
    chroma = rgb.max(axis=-1) - low
    turn, scale, light = np.zeros_like(hue), np.ones_like(hue) * saturation, np.ones_like(hue)
    for center, width, degrees, factor, brightness in changes:
        # Near-greys have no clear hue, so they change less.
        weight = near(hue, center, width) * smoothstep(0, 0.08, chroma)
        turn += weight * degrees
        scale *= 1 + weight * (factor - 1)
        light *= 1 + weight * (brightness - 1)
    turned = low[..., None] + chroma[..., None] * pure_hue(hue + turn)
    return saturate(turned, scale) * light[..., None]


def split_tone(rgb, shadow, shadow_strength, highlight, highlight_strength):
    """Mixes shadows and highlights towards two hues without changing brightness."""
    luma = rgb @ LUMA
    shadow_weight = shadow_strength * (1 - smoothstep(0.1, 0.6, luma))
    highlight_weight = highlight_strength * smoothstep(0.4, 0.9, luma)
    for hue, weight in ((shadow, shadow_weight), (highlight, highlight_weight)):
        target = recolor(np.full_like(luma, hue), np.full_like(luma, 0.5), luma)
        rgb = rgb + (target - rgb) * weight[..., None]
    return rgb


def white_balance(rgb, temperature):
    return np.clip(rgb * (1 + AXIS_STEP * temperature * np.array([1.0, 0.0, -1.0])), 0, 1)


def sera_cobalt(rgb):
    rgb = white_balance(rgb, -6)
    rgb = adjust_hues(
        rgb,
        1.05,
        (240, 50, -8, 1.35, 1.0),
        (120, 50, 12, 0.85, 1.0),
        (0, 25, 0, 1.05, 1.0),
        (27.5, 20, 0, 0.9, 1.0),
    )
    rgb = tone(rgb, (0, 0.03), (0.25, 0.2475), (0.5, 0.505), (0.75, 0.76), (0.9, 0.895), (1, 0.97))
    luma = (rgb @ LUMA)[..., None]
    rgb = rgb + (1 - smoothstep(0.0, 0.5, luma)) * np.array([0.0, 0.0, 0.04])
    return rgb + smoothstep(0.5, 1.0, luma) * np.array([0.02, 0.0, 0.03])


def sera_mono_crush(rgb):
    luma = rgb @ np.array([0.60, 0.30, 0.10])
    grey = tone(luma, (0, 0), (0.05, 0), (0.12, 0.04), (0.5, 0.5), (0.88, 0.96), (0.95, 1), (1, 1))
    return np.repeat(grey[..., None], 3, axis=-1)


def sera_neon_noir(rgb):
    skin = (27.5, 20, 0, 0.85 / 1.25, 1.0)
    rgb = adjust_hues(
        rgb,
        1.25,
        (240, 45, 10, 1.0, 1.0),
        (0, 25, -8, 1.0, 1.0),
        (120, 50, 15, 1.0, 1.0),
        (60, 25, -5, 1.0, 1.0),
        skin,
    )
    rgb = tone(rgb, (0, 0.02), (0.12, 0.065), (0.3, 0.26), (0.5, 0.5), (0.7, 0.74), (0.85, 0.9), (1, 0.965))
    rgb = split_tone(rgb, 190, 0.18, 320, 0.14)
    luma = (rgb @ LUMA)[..., None]
    return rgb + (1 - smoothstep(0.0, 0.25, luma)) * np.array([0.01, 0.03, 0.06])


def sera_chungking(rgb):
    rgb = white_balance(rgb, 10)
    luma = (rgb @ LUMA)[..., None]
    middle = np.clip(4 * luma * (1 - luma), 0, 1)
    rgb = np.clip(rgb * (1 + middle * 6 * AXIS_STEP * np.array([-0.5, 1.0, -0.5])), 0, 1)
    rgb = adjust_hues(
        rgb,
        1.1,
        (0, 35, -5, 1.3, 1.0),
        (120, 50, -15, 1.15, 1.0),
        (240, 55, 0, 0.7, 0.8),
    )
    rgb = tone(rgb, (0, 0.04), (0.25, 0.26), (0.4, 0.405), (0.5, 0.505), (0.6, 0.605), (0.8, 0.79), (1, 0.94))
    return split_tone(rgb, 160, 0.12, 40, 0.16)


def sera_olive_dark(rgb):
    rgb = to_display(to_linear(rgb) * 2 ** -0.4)
    rgb = adjust_hues(
        rgb,
        0.95,
        (285, 40, 0, 1.2, 0.8),
        (0, 30, 0, 1.1, 0.9),
        (60, 25, 12, 0.8, 1.0),
    )
    rgb = tone(rgb, (0, 0.005), (0.12, 0.06), (0.25, 0.19), (0.5, 0.49), (0.75, 0.7775), (0.9, 0.92))
    rgb = split_tone(rgb, 145, 0.15, 0, 0.0)
    luma = (rgb @ LUMA)[..., None]
    return rgb + smoothstep(0.5, 0.9, luma) * np.array([0.03, 0.0, 0.0])


RECIPES = [
    Recipe("Sera Cobalt", sera_cobalt, ((0.0, 0.03, 0.03, 0.07),)),
    Recipe(
        "Sera Mono Crush",
        sera_mono_crush,
        tuple((x, y, y, y) for x, y in ((0, 0), (0.04, 0), (0.12, 0.04), (0.5, 0.5), (0.88, 0.96), (0.97, 1))),
    ),
    Recipe("Sera Neon Noir", sera_neon_noir, ((0.0, 0.0264, 0.0512, 0.0839),)),
    Recipe("Sera Chungking", sera_chungking, ((0.0, 0.0352, 0.0416, 0.0384),)),
    Recipe("Sera Olive Dark", sera_olive_dark, ((0.0, 0.0043, 0.0053, 0.0047),)),
]


def identity_grid(size):
    """RGB values shaped [blue, green, red, channel], in the same order as a .cube file."""
    steps = np.linspace(0, 1, size)
    blue, green, red = np.meshgrid(steps, steps, steps, indexing="ij")
    return np.stack([red, green, blue], axis=-1)


def read_lut16(path):
    data = path.read_bytes()
    if data[:4] != b"LUT1":
        raise ValueError(f"{path.name} is not a lut16 file")
    size = struct.unpack("<I", data[4:8])[0]
    values = np.frombuffer(data, dtype="<u2", offset=8, count=size**3 * 3)
    return values.reshape(size, size, size, 3) / 65535


def read_hald(path):
    """Reads a Hald CLUT and smooths its 8-bit steps before it is resampled."""
    pixels = np.asarray(Image.open(path).convert("RGB"), dtype=np.float64) / 255
    size = round(pixels[..., 0].size ** (1 / 3))
    grid = pixels.reshape(size, size, size, 3)
    identity = identity_grid(size)
    change = gaussian_filter(grid - identity, sigma=(1.5, 1.5, 1.5, 0), mode="nearest")
    positions = np.moveaxis(identity_grid(SIZE)[..., ::-1], -1, 0) * (size - 1)
    resampled = np.stack(
        [map_coordinates(change[..., channel], positions, order=1) for channel in range(3)],
        axis=-1,
    )
    return identity_grid(SIZE) + resampled


def convert_stock(stock, sources):
    path = sources / stock.file
    digest = hashlib.sha256(path.read_bytes()).hexdigest()
    if digest != stock.sha256:
        raise ValueError(f"{stock.file} does not match its SHA-256")
    grid = read_lut16(path) if path.suffix == ".lut16" else read_hald(path)

    peak = grid[-1, -1, -1].mean()
    grid = grid + max(0.0, stock.white - peak) * (grid / peak) ** 4
    lift = 0.045
    return np.clip(lift + (1 - lift) * grid, 0, 1)


def write_cube(index, name, grid, comments, with_domain=False):
    lines = [f'TITLE "{name}"', *(f"# {comment}" for comment in comments), f"LUT_3D_SIZE {SIZE}"]
    lines += ["DOMAIN_MIN 0 0 0", "DOMAIN_MAX 1 1 1"] if with_domain else []
    lines += [f"{r:.5f} {g:.5f} {b:.5f}" for r, g, b in grid.reshape(-1, 3)]
    path = OUTPUT / f"{index:02d} {name}.cube"
    path.write_text("\n".join(lines) + "\n", encoding="ascii", newline="\n")
    return path


def read_cube(path):
    rows = [line.split() for line in path.read_text(encoding="utf-8-sig").splitlines() if line[:1].isdigit()]
    return np.array(rows, dtype=np.float64).reshape(SIZE, SIZE, SIZE, 3)


def look_up(grid, rgb):
    """Trilinear lookup, the same as on the GPU."""
    positions = np.moveaxis(rgb[..., ::-1], -1, 0) * (SIZE - 1)
    return np.stack([map_coordinates(grid[..., c], positions, order=1) for c in range(3)], axis=-1)


def validate(recipe, path):
    """Loads the file back, then checks its header, corners, grey ramp and known greys."""
    text = path.read_text(encoding="ascii")
    for line in (f'TITLE "{recipe.name}"', f"LUT_3D_SIZE {SIZE}", "DOMAIN_MIN 0 0 0", "DOMAIN_MAX 1 1 1"):
        if line not in text:
            raise ValueError(f"{path.name} has no line: {line}")
    grid = read_cube(path)
    if grid.min() < 0 or grid.max() > 1:
        raise ValueError(f"{path.name} has values outside 0 to 1")
    ramp = look_up(grid, np.repeat(np.linspace(0, 1, 256)[:, None], 3, axis=1)) @ LUMA
    if np.any(np.diff(ramp) < -1e-6):
        raise ValueError(f"{recipe.name}: the grey ramp goes backwards")
    for value, *expected in recipe.greys:
        actual = look_up(grid, np.full((1, 3), float(value)))[0]
        if np.abs(actual - expected).max() > 0.006:
            raise ValueError(f"{recipe.name}: grey {value} gives {actual.round(4)}, expected {expected}")
    corners = {
        "black": (0, 0, 0), "red": (1, 0, 0), "yellow": (1, 1, 0), "green": (0, 1, 0),
        "cyan": (0, 1, 1), "blue": (0, 0, 1), "magenta": (1, 0, 1), "white": (1, 1, 1),
    }
    values = [f"{n} {np.round(look_up(grid, np.array([c], dtype=float))[0], 2).tolist()}" for n, c in corners.items()]
    print(f"  validated {path.name}: {'  '.join(values)}")


def test_image(size):
    """A drawn scene with a sky, skin tones, neon lights, leaves and a grey ramp."""
    y, x = np.mgrid[0:size, 0:size] / (size - 1)
    image = np.stack([0.30 + 0.45 * (1 - y), 0.42 + 0.38 * (1 - y), 0.62 + 0.28 * (1 - y)], axis=-1)

    def paint(mask, color):
        soft = np.clip(mask * size / 2, 0, 1)[..., None]
        image[:] = image * (1 - soft) + np.asarray(color) * soft

    paint(y - 0.62, np.stack([0.10 + 0.10 * x, 0.10 + 0.07 * x, 0.12 + 0.03 * x], axis=-1))
    shade = (0.55 + 0.45 * np.clip(1 - np.hypot(x - 0.36, y - 0.36) / 0.36, 0, 1))[..., None]
    paint(0.23 - np.hypot(x - 0.42, y - 0.45), shade * np.array([0.93, 0.70, 0.56]))
    paint(0.12 - np.hypot(x - 0.78, y - 0.30), [0.95, 0.12, 0.45])
    paint(0.075 - np.hypot(x - 0.78, y - 0.30), [1.0, 0.86, 0.92])
    paint(0.11 - np.hypot(x - 0.80, (y - 0.66) * 1.3), [0.16, 0.50, 0.20])
    paint(0.09 - np.hypot(x - 0.14, (y - 0.70) * 1.2), [0.86, 0.10, 0.08])
    paint(0.07 - np.hypot(x - 0.36, (y - 0.78) * 1.2), [0.96, 0.82, 0.12])
    paint(0.08 - np.hypot(x - 0.58, (y - 0.77) * 1.2), [0.08, 0.22, 0.92])
    paint(y - 0.91, np.repeat(x[..., None], 3, axis=-1))
    return np.clip(image, 0, 1)


def write_thumbnail(name, grid):
    THUMBNAILS.mkdir(exist_ok=True)
    pixels = look_up(grid, test_image(THUMBNAIL_SIZE))
    Image.fromarray((pixels * 255 + 0.5).clip(0, 255).astype(np.uint8)).save(THUMBNAILS / f"{name}.png")


def report(name, grid):
    """Prints the neutral ramp, and fails if it ever gets darker. It may be flat where it clips."""
    ramp = np.array([grid[i, i, i] for i in range(SIZE)])
    luma = ramp @ LUMA
    if np.any(np.diff(luma) < -1e-9):
        raise ValueError(f"{name}: the grey ramp goes backwards")
    bends = [np.abs(np.diff(grid, n=2, axis=axis)).max(axis=-1) for axis in range(3)]
    roughness = max(bend.max() for bend in bends)
    typical = max(np.percentile(bend, 99) for bend in bends)
    tones = " ".join(
        "#" + "".join(f"{round(value * 255):02x}" for value in ramp[i]) for i in (0, SIZE // 2, SIZE - 1)
    )
    print(f"{name:14} {tones}  bend: 99% below {typical:.3f}, largest {roughness:.3f}")


def write_all_thumbnails():
    """The LUT ARCHIVE files are named by id, so their names come from its looks.json.

    The plain scene is kept too. The app draws an imported LUT's thumbnail from it.
    """
    scene = test_image(THUMBNAIL_SIZE)
    Image.fromarray((scene * 255 + 0.5).clip(0, 255).astype(np.uint8)).save(OUTPUT / "thumbnail scene.png")
    for path in sorted(OUTPUT.glob("*.cube")):
        write_thumbnail(path.stem.split(" ", 1)[1], read_cube(path))
    looks = json.loads((ARCHIVE / "looks.json").read_text(encoding="utf-8"))["looks"]
    for look in looks:
        write_thumbnail(look["nameEn"], read_cube(ARCHIVE / f"{look['id']}.cube"))
    print(f"thumbnails: {len(list(OUTPUT.glob('*.cube'))) + len(looks)}")


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--sources", type=Path)
    parser.add_argument("--thumbnails", action="store_true")
    arguments = parser.parse_args()
    if arguments.thumbnails:
        write_all_thumbnails()
        return
    if arguments.sources is None:
        parser.error("--sources is required")
    sources = arguments.sources

    OUTPUT.mkdir(parents=True, exist_ok=True)
    for old in OUTPUT.glob("*.cube"):
        old.unlink()

    identity = identity_grid(SIZE)
    luts = [(grade.name, apply_grade(grade, identity), ["Original grade for Kasumi"]) for grade in GRADES]
    luts += [(stock.name, convert_stock(stock, sources), stock.credit) for stock in STOCKS]
    for index, (name, grid, comments) in enumerate(luts, start=1):
        report(name, grid)
        write_cube(index, name, grid, comments)
    for index, recipe in enumerate(RECIPES, start=len(luts) + 1):
        grid = np.clip(recipe.apply(identity), 0, 1)
        report(recipe.name, grid)
        path = write_cube(index, recipe.name, grid, ["Sera set for Kasumi"], with_domain=True)
        validate(recipe, path)
        write_thumbnail(recipe.name, read_cube(path))


if __name__ == "__main__":
    main()
