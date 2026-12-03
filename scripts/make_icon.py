#!/usr/bin/env python3
"""Draws the launcher icon (a "V" monogram) of the app.

Outputs:
  app/src/main/res/drawable/qmobile_launcher_foreground.xml   adaptive foreground (vector)
  app/src/main/res/drawable/qmobile_launcher_monochrome.xml   themed icon (vector)
  app/src/main/res/mipmap-*/ic_launcher*.png                  legacy icons (API 24-25) and the unused raster copies

The adaptive background is the colour qmobile_launcher_background. Run from the repository root: python3 scripts/make_icon.py
"""
from pathlib import Path

from PIL import Image, ImageDraw

RES = Path("app/src/main/res")

# The V in the 108 x 108 viewport of an adaptive icon, inside the 66 x 66 safe zone.
LEFT_ARM = [(29, 27), (41.5, 27), (54, 62.5), (60.5, 81), (47.5, 81)]
RIGHT_ARM = [(79, 27), (66.5, 27), (54, 62.5), (60.5, 81)]
WHOLE = [(29, 27), (41.5, 27), (54, 62.5), (66.5, 27), (79, 27), (60.5, 81), (47.5, 81)]

TOP = (255, 255, 255, 255)
BOTTOM = (184, 184, 190, 255)
BACKGROUND = (5, 5, 6, 255)

DENSITIES = {"mdpi": 1, "hdpi": 1.5, "xhdpi": 2, "xxhdpi": 3, "xxxhdpi": 4}

VECTOR_FOREGROUND = """<vector xmlns:android="http://schemas.android.com/apk/res/android"
    xmlns:aapt="http://schemas.android.com/aapt"
    android:width="108dp"
    android:height="108dp"
    android:viewportWidth="108"
    android:viewportHeight="108">
    <!-- The left arm folds under the right one along the seam from the notch to the bottom right corner. -->
    <path android:pathData="M29 27H41.5L54 62.5L60.5 81H47.5Z">
        <aapt:attr name="android:fillColor">
            <gradient
                android:type="linear"
                android:startX="29"
                android:startY="27"
                android:endX="54"
                android:endY="81">
                <item android:offset="0" android:color="#FFFFFFFF" />
                <item android:offset="1" android:color="#FFB8B8BE" />
            </gradient>
        </aapt:attr>
    </path>
    <path android:pathData="M79 27H66.5L54 62.5L60.5 81Z" android:fillColor="#FFFFFFFF" />
</vector>
"""

VECTOR_MONOCHROME = """<vector xmlns:android="http://schemas.android.com/apk/res/android"
    android:width="108dp"
    android:height="108dp"
    android:viewportWidth="108"
    android:viewportHeight="108">
    <path android:pathData="M29 27H41.5L54 62.5L66.5 27H79L60.5 81H47.5Z" android:fillColor="#FFFFFFFF" />
</vector>
"""


def gradient(size: int, top, bottom) -> Image.Image:
    """A vertical gradient image."""
    image = Image.new("RGBA", (1, size))
    for y in range(size):
        t = y / max(1, size - 1)
        image.putpixel((0, y), tuple(round(top[i] + (bottom[i] - top[i]) * t) for i in range(4)))
    return image.resize((size, size))


def polygon_mask(size: int, points, scale: float, offset: float) -> Image.Image:
    """An anti-aliased mask of a polygon in the 108 viewport, drawn 8 times larger and reduced."""
    factor = 8
    big = size * factor
    mask = Image.new("L", (big, big), 0)
    shifted = [((x - 54) * scale * factor + big / 2 + offset, (y - 54) * scale * factor + big / 2) for x, y in points]
    ImageDraw.Draw(mask).polygon(shifted, fill=255)
    return mask.resize((size, size), Image.LANCZOS)


def v_layer(size: int, scale: float, offset: float = 0.0) -> Image.Image:
    """The two arms of the V on a transparent canvas."""
    layer = Image.new("RGBA", (size, size), (0, 0, 0, 0))
    layer.paste(gradient(size, TOP, BOTTOM), (0, 0), polygon_mask(size, LEFT_ARM, scale, offset))
    layer.paste(Image.new("RGBA", (size, size), TOP), (0, 0), polygon_mask(size, RIGHT_ARM, scale, offset))
    return layer


def legacy_icon(size: int) -> Image.Image:
    """The rounded square of the legacy launcher icon."""
    factor = 8
    big = size * factor
    mask = Image.new("L", (big, big), 0)
    ImageDraw.Draw(mask).rounded_rectangle((0, 0, big - 1, big - 1), radius=int(big * 0.22), fill=255)
    mask = mask.resize((size, size), Image.LANCZOS)
    icon = Image.new("RGBA", (size, size), (0, 0, 0, 0))
    icon.paste(Image.new("RGBA", (size, size), BACKGROUND), (0, 0), mask)
    # The adaptive safe zone is 66 of 108; the legacy icon shows the V a little larger.
    v = v_layer(size, size / 76)
    icon.alpha_composite(v)
    return icon


def main() -> None:
    (RES / "drawable/qmobile_launcher_foreground.xml").write_text(VECTOR_FOREGROUND)
    (RES / "drawable/qmobile_launcher_monochrome.xml").write_text(VECTOR_MONOCHROME)
    for density, multiplier in DENSITIES.items():
        folder = RES / f"mipmap-{density}"
        folder.mkdir(parents=True, exist_ok=True)
        legacy_icon(int(48 * multiplier)).save(folder / "ic_launcher.png", optimize=True)
        # The raster copies of the adaptive layers (108 dp); the adaptive icon itself uses the vectors.
        foreground = v_layer(int(108 * multiplier), 1.0)
        foreground.save(folder / "ic_launcher_foreground.png", optimize=True)
        Image.new("RGBA", (int(108 * multiplier), int(108 * multiplier)), BACKGROUND).save(
            folder / "ic_launcher_background.png", optimize=True
        )
        mono = Image.new("RGBA", (int(108 * multiplier), int(108 * multiplier)), (0, 0, 0, 0))
        mono.paste(Image.new("RGBA", mono.size, TOP), (0, 0), polygon_mask(mono.size[0], WHOLE, 1.0, 0.0))
        mono.save(folder / "ic_launcher_monochrome.png", optimize=True)
    print("icon written")


if __name__ == "__main__":
    main()
