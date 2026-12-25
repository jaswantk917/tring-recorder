#!/usr/bin/env python3
"""
Frame Tring++ Android CLI Compose preview renders into clean 1080x1920 store screenshots.

Usage:
  python3 tools/frame_store_assets.py --raw-dir /tmp/tringpp_raw_previews
"""

from __future__ import annotations

import argparse
from dataclasses import dataclass
from pathlib import Path
from PIL import Image, ImageDraw, ImageFilter, ImageFont

ROOT = Path(__file__).resolve().parent.parent
FONT_CANDIDATES = [
    ROOT / "tools/google_sans_flex.ttf",
    ROOT.parent / "chitthi-ghanti/app/src/main/res/font/google_sans_flex.ttf",
    ROOT.parent / "samay/app/src/main/res/font/google_sans_flex.ttf",
]
FASTLANE_SHOTS = ROOT / "fastlane/metadata/android/en-US/images/phoneScreenshots"


@dataclass(frozen=True)
class SlideSpec:
    output_name: str
    preview_token: str
    eyebrow: str
    headline: str
    bg: tuple[int, int, int]
    arc: tuple[int, int, int]
    ink: tuple[int, int, int]
    accent: tuple[int, int, int]
    dark_backdrop: bool


SLIDES = [
    SlideSpec(
        output_name="01_welcome.png",
        preview_token="01_welcome",
        eyebrow="OPEN SOURCE · 100% OFFLINE",
        headline="The private add-on\nfor Tring calls.",
        bg=(0xFC, 0xEC, 0xEA),
        arc=(0xF6, 0xDF, 0xDC),
        ink=(0x3D, 0x15, 0x13),
        accent=(0x9D, 0x41, 0x4C),
        dark_backdrop=False,
    ),
    SlideSpec(
        output_name="02_calls.png",
        preview_token="02_calls",
        eyebrow="ON-DEVICE RECAPS",
        headline="Every call kept.\nRecapped locally.",
        bg=(0xE6, 0xEE, 0xFE),
        arc=(0xD8, 0xE5, 0xFD),
        ink=(0x0B, 0x1A, 0x38),
        accent=(0x00, 0x5B, 0xBF),
        dark_backdrop=False,
    ),
    SlideSpec(
        output_name="03_call_transcript.png",
        preview_token="03_call_transcript",
        eyebrow="HINDI & ENGLISH TRANSCRIPTS",
        headline="Searchable notes.\nNever leaves your phone.",
        bg=(0x0A, 0x16, 0x2B),
        arc=(0x11, 0x23, 0x44),
        ink=(0xF2, 0xF6, 0xFF),
        accent=(0x8A, 0xB8, 0xFF),
        dark_backdrop=True,
    ),
    SlideSpec(
        output_name="04_screening.png",
        preview_token="04_screening",
        eyebrow="LIVE CALL SCREENING",
        headline="Read unknown callers\nbefore you pick up.",
        bg=(0xEA, 0xEF, 0xFE),
        arc=(0xDD, 0xE5, 0xFC),
        ink=(0x13, 0x1E, 0x3B),
        accent=(0x3C, 0x5C, 0xAA),
        dark_backdrop=False,
    ),
    SlideSpec(
        output_name="05_screening_rings.png",
        preview_token="05_screening_rings",
        eyebrow="SMART BREAKTHROUGH",
        headline="Important calls ring.\nSpam stays silent.",
        bg=(0xFB, 0xEE, 0xE6),
        arc=(0xF5, 0xE1, 0xD5),
        ink=(0x3A, 0x1B, 0x06),
        accent=(0x9B, 0x46, 0x20),
        dark_backdrop=False,
    ),
]


def resolve_font_path() -> Path:
    for p in FONT_CANDIDATES:
        if p.exists():
            return p
    raise FileNotFoundError("google_sans_flex.ttf not found in expected paths")


def make_font(size: int, wght: int = 500, opsz: int | None = None, rond: int = 0) -> ImageFont.FreeTypeFont:
    font = ImageFont.truetype(str(resolve_font_path()), size)
    axes = font.get_variation_axes()
    values: list[float] = []
    for ax in axes:
        name = ax["name"].decode("utf-8", errors="ignore").lower()
        lo, hi, default = ax["minimum"], ax["maximum"], ax["default"]
        if "optical" in name:
            v = opsz if opsz is not None else size
        elif "weight" in name:
            v = wght
        elif "round" in name:
            v = rond
        else:
            v = default
        values.append(max(lo, min(hi, v)))
    if values:
        font.set_variation_by_axes(values)
    return font


def find_raw_png(raw_dir: Path, token: str) -> Path:
    matches = sorted(raw_dir.rglob(f"*{token}*.png"))
    if not matches:
        raise FileNotFoundError(f"No rendered preview PNG matching '{token}' under {raw_dir}")
    return matches[0]


def frame_slide(raw_path: Path, out_path: Path, spec: SlideSpec) -> None:
    W, H = 1080, 1920
    canvas = Image.new("RGBA", (W, H), spec.bg + (255,))
    draw = ImageDraw.Draw(canvas)

    draw.ellipse([-150, 620, W + 150, H + 540], fill=spec.arc + (255,))

    f_eye = make_font(24, wght=740, opsz=24, rond=20)
    eb = draw.textbbox((0, 0), spec.eyebrow, font=f_eye)
    ew = eb[2] - eb[0]
    draw.text(((W - ew) // 2 - eb[0], 82 - eb[1]), spec.eyebrow, font=f_eye, fill=spec.accent)

    f_head = make_font(66, wght=740, opsz=48, rond=45)
    y_cursor = 136
    for line in spec.headline.split("\n"):
        lb = draw.textbbox((0, 0), line, font=f_head)
        lw = lb[2] - lb[0]
        draw.text(((W - lw) // 2 - lb[0], y_cursor - lb[1]), line, font=f_head, fill=spec.ink)
        y_cursor += 78

    raw = Image.open(raw_path).convert("RGBA")
    rw, rh = raw.size
    aspect = rw / rh

    target_screen_h = 1446
    target_screen_w = int(round(target_screen_h * aspect))
    max_screen_w = 754
    if target_screen_w > max_screen_w:
        target_screen_w = max_screen_w
        target_screen_h = int(round(target_screen_w / aspect))

    screen = raw.resize((target_screen_w, target_screen_h), Image.Resampling.LANCZOS)

    bezel = 15
    phone_w = target_screen_w + bezel * 2
    phone_h = target_screen_h + bezel * 2
    px0 = (W - phone_w) // 2
    py0 = 368 + max(0, (1486 - phone_h) // 2)
    px1 = px0 + phone_w
    py1 = py0 + phone_h

    outer_r = 66
    inner_r = outer_r - bezel

    shadow_layer = Image.new("RGBA", (W, H), (0, 0, 0, 0))
    sdraw = ImageDraw.Draw(shadow_layer)
    shadow_alpha = 128 if spec.dark_backdrop else 58
    sdraw.rounded_rectangle(
        [px0 - 2, py0 + 28, px1 + 2, py1 + 32],
        radius=outer_r,
        fill=(6, 10, 20, shadow_alpha),
    )
    shadow_layer = shadow_layer.filter(ImageFilter.GaussianBlur(radius=34))
    canvas.alpha_composite(shadow_layer)

    draw = ImageDraw.Draw(canvas)
    rim_col = (0x3D, 0x45, 0x58, 255) if spec.dark_backdrop else (0x2A, 0x2E, 0x3A, 255)
    body_col = (0x12, 0x14, 0x1A, 255)
    draw.rounded_rectangle([px0 - 2, py0 - 2, px1 + 2, py1 + 2], radius=outer_r + 2, fill=rim_col)
    draw.rounded_rectangle([px0, py0, px1, py1], radius=outer_r, fill=body_col)

    btn_col = (0x34, 0x3B, 0x4C, 255) if spec.dark_backdrop else (0x25, 0x29, 0x34, 255)
    draw.rounded_rectangle([px1 + 1, py0 + 258, px1 + 6, py0 + 342], radius=3, fill=btn_col)
    draw.rounded_rectangle([px1 + 1, py0 + 388, px1 + 6, py0 + 538], radius=3, fill=btn_col)

    sx0, sy0 = px0 + bezel, py0 + bezel
    smask = Image.new("L", (target_screen_w, target_screen_h), 0)
    ImageDraw.Draw(smask).rounded_rectangle([0, 0, target_screen_w - 1, target_screen_h - 1], radius=inner_r, fill=255)
    canvas.paste(screen, (sx0, sy0), smask)

    cam_cx = sx0 + target_screen_w // 2
    cam_cy = sy0 + 26
    cam_r = 10
    draw.ellipse([cam_cx - cam_r, cam_cy - cam_r, cam_cx + cam_r, cam_cy + cam_r], fill=(0x10, 0x11, 0x16, 255))
    draw.ellipse([cam_cx - 4, cam_cy - 4, cam_cx + 4, cam_cy + 4], fill=(0x24, 0x27, 0x35, 255))

    bar_w, bar_h = 152, 7
    bx0 = sx0 + (target_screen_w - bar_w) // 2
    by0 = sy0 + target_screen_h - 20
    sample = screen.getpixel((target_screen_w // 2, target_screen_h - 32))
    lum = 0.2126 * sample[0] + 0.7152 * sample[1] + 0.0722 * sample[2]
    bar_col = (242, 246, 255, 130) if lum < 128 else (22, 28, 42, 95)
    bar_overlay = Image.new("RGBA", (W, H), (0, 0, 0, 0))
    ImageDraw.Draw(bar_overlay).rounded_rectangle([bx0, by0, bx0 + bar_w, by0 + bar_h], radius=4, fill=bar_col)
    canvas.alpha_composite(bar_overlay)

    out_path.parent.mkdir(parents=True, exist_ok=True)
    canvas.convert("RGB").save(out_path, format="PNG", optimize=True)


def main() -> None:
    parser = argparse.ArgumentParser(description="Frame Tring++ store screenshots from Android CLI preview renders.")
    parser.add_argument("--raw-dir", required=True, help="Directory containing PNGs output by `android preview render`.")
    parser.add_argument("--out-dir", default=str(FASTLANE_SHOTS), help="Destination directory for framed 1080x1920 PNGs.")
    args = parser.parse_args()

    raw_dir = Path(args.raw_dir)
    out_dir = Path(args.out_dir)

    for spec in SLIDES:
        raw_png = find_raw_png(raw_dir, spec.preview_token)
        out_png = out_dir / spec.output_name
        frame_slide(raw_png, out_png, spec)
        print(f"Framed {out_png} <- {raw_png.name}")


if __name__ == "__main__":
    main()
