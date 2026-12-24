"""Render Abzmdbzb AI brand icon assets and preview sheet.

The mark is defined on a 108x108 grid so it matches BrandLogo.kt and
ic_launcher_foreground.xml:
  - obsidian-blue gradient rounded tile with a cold cobalt glow and fine rim
  - faceted geometric A: ice-white left plane, cobalt-blue right plane
"""
from pathlib import Path
import math

from PIL import Image, ImageDraw, ImageFilter, ImageFont

ROOT = Path(__file__).resolve().parents[1]
OUT_ICO = ROOT / "composeApp" / "src" / "desktopMain" / "resources" / "app-icon.ico"
OUT_PNG = ROOT / "build" / "release" / "AbzmdbzbAI-logo.png"
OUT_PREVIEW = ROOT / "build" / "release" / "AbzmdbzbAI-logo-preview.png"

S = 1024
SS = 4
N = S * SS
U = N / 108.0

LEFT_POINTS = [
    (50.2, 20), (54, 20), (54, 43), (46.2, 61), (54, 61),
    (54, 70), (44.3, 70), (38, 82), (23, 82),
]
RIGHT_POINTS = [
    (54, 20), (57.8, 20), (85, 82), (70, 82), (63.7, 70),
    (54, 70), (54, 61), (61.8, 61), (54, 43),
]
HIGHLIGHT_POINTS = [(54, 20), (57.8, 20), (71.5, 53), (54, 43)]


def p(x: float, y: float) -> tuple[float, float]:
    return (x * U, y * U)


def poly_mask(points: list[tuple[float, float]]) -> Image.Image:
    m = Image.new("L", (N, N), 0)
    ImageDraw.Draw(m).polygon([p(x, y) for x, y in points], fill=255)
    return m


def gradient_rgba(c1: tuple[int, int, int], c2: tuple[int, int, int], c3: tuple[int, int, int] | None = None,
                  angle_deg: float = 35.0) -> Image.Image:
    # 低分辨率生成平滑线性渐变再放大，避免无 numpy 依赖
    gs = 192
    small = Image.new("RGB", (gs, gs))
    px = small.load()
    a = math.radians(angle_deg)
    ca, sa = math.cos(a), math.sin(a)
    corners = [0.0, (gs - 1) * ca, (gs - 1) * sa, (gs - 1) * (ca + sa)]
    lo, hi = min(corners), max(corners)
    span = max(1e-6, hi - lo)

    for y in range(gs):
        for x in range(gs):
            t = (x * ca + y * sa - lo) / span
            if c3 is None:
                px[x, y] = tuple(int(round(c1[i] * (1 - t) + c2[i] * t)) for i in range(3))
            elif t <= 0.55:
                k = t / 0.55
                px[x, y] = tuple(int(round(c1[i] * (1 - k) + c2[i] * k)) for i in range(3))
            else:
                k = (t - 0.55) / 0.45
                px[x, y] = tuple(int(round(c2[i] * (1 - k) + c3[i] * k)) for i in range(3))
    return small.resize((N, N), Image.BILINEAR).convert("RGBA")


def paste_masked(dst: Image.Image, src: Image.Image, mask: Image.Image) -> None:
    layer = Image.new("RGBA", (N, N), (0, 0, 0, 0))
    layer.paste(src, (0, 0), mask)
    dst.alpha_composite(layer)


def rounded_mask(radius: float) -> Image.Image:
    m = Image.new("L", (N, N), 0)
    ImageDraw.Draw(m).rounded_rectangle([0, 0, N - 1, N - 1], radius=radius * U, fill=255)
    return m


def render_icon(size: int, *, transparent_corners: bool = True) -> Image.Image:
    tile = Image.new("RGBA", (N, N), (0, 0, 0, 0))
    mask = rounded_mask(26)

    # Tile base gradient
    paste_masked(tile, gradient_rgba((29, 39, 64), (14, 20, 36), (7, 10, 19), 55), mask)

    # Cold cobalt bloom behind the mark
    glow = Image.new("RGBA", (N, N), (0, 0, 0, 0))
    gd = ImageDraw.Draw(glow)
    gd.ellipse([15 * U, 16 * U, 93 * U, 99 * U], fill=(61, 91, 255, 104))
    glow = glow.filter(ImageFilter.GaussianBlur(15 * U))
    paste_masked(tile, glow, mask)

    # Rim highlight
    rim = Image.new("RGBA", (N, N), (0, 0, 0, 0))
    rd = ImageDraw.Draw(rim)
    rd.rounded_rectangle(
        [1.0 * U, 1.0 * U, N - 1.0 * U, N - 1.0 * U],
        radius=25.2 * U,
        outline=(255, 255, 255, 62),
        width=max(1, int(1.1 * U)),
    )
    tile.alpha_composite(rim)

    left_mask = poly_mask(LEFT_POINTS)
    right_mask = poly_mask(RIGHT_POINTS)
    highlight_mask = poly_mask(HIGHLIGHT_POINTS)

    # Facet contact shadow
    shadow = Image.new("RGBA", (N, N), (0, 0, 0, 0))
    for pts, dx, dy in ((LEFT_POINTS, 1.1, 1.4), (RIGHT_POINTS, 1.1, 1.4)):
        m = poly_mask([(x + dx, y + dy) for x, y in pts])
        layer = Image.new("RGBA", (N, N), (0, 0, 0, 150))
        paste_masked(shadow, layer, m)
    shadow = shadow.filter(ImageFilter.GaussianBlur(0.8 * U))
    tile.alpha_composite(shadow)

    # Right plane: ice blue -> cobalt
    paste_masked(tile, gradient_rgba((156, 200, 255), (110, 149, 255), (61, 91, 255), 66), right_mask)
    # Top-left cut highlight on right plane
    paste_masked(tile, Image.new("RGBA", (N, N), (255, 255, 255, 100)), highlight_mask)
    # Left plane: white -> ice blue
    paste_masked(tile, gradient_rgba((255, 255, 255), (230, 238, 255), (173, 197, 255), 105), left_mask)

    # Crease / crossbar prism lines
    lines = Image.new("RGBA", (N, N), (0, 0, 0, 0))
    ld = ImageDraw.Draw(lines)
    ld.line([p(54, 20), p(54, 43)], fill=(255, 255, 255, 112), width=max(1, int(0.7 * U)))
    ld.line([p(46.2, 61), p(61.8, 61)], fill=(255, 255, 255, 42), width=max(1, int(0.7 * U)))
    tile.alpha_composite(lines)

    out = tile.resize((size, size), Image.LANCZOS)
    if not transparent_corners:
        bg = Image.new("RGBA", (size, size), (11, 16, 28, 255))
        bg.alpha_composite(out)
        out = bg
    return out


def font(size: int, cn: bool = False) -> ImageFont.FreeTypeFont:
    candidates = (
        [r"C:\Windows\Fonts\msyh.ttc", r"C:\Windows\Fonts\msyhbd.ttc"]
        if cn
        else [r"C:\Windows\Fonts\segoeui.ttf", r"C:\Windows\Fonts\segoeuib.ttf"]
    )
    for path in candidates:
        try:
            return ImageFont.truetype(path, size)
        except OSError:
            continue
    return ImageFont.load_default()


def make_preview(master: Image.Image) -> Image.Image:
    w, h = 1600, 1000
    sheet = Image.new("RGB", (w, h), "#E8ECF4")
    d = ImageDraw.Draw(sheet)

    # Dark hero panel
    d.rounded_rectangle([36, 36, 1090, 964], radius=40, fill="#070B14")
    # subtle blue halo inside hero panel
    halo = Image.new("RGBA", (w, h), (0, 0, 0, 0))
    hd = ImageDraw.Draw(halo)
    hd.ellipse([240, 80, 860, 700], fill=(45, 75, 255, 42))
    halo = halo.filter(ImageFilter.GaussianBlur(110))
    sheet.paste(Image.alpha_composite(sheet.convert("RGBA"), halo).convert("RGB"), (0, 0))
    d = ImageDraw.Draw(sheet)

    big = master.resize((500, 500), Image.LANCZOS)
    sheet.paste(big, (300, 120), big)

    d.text((88, 840), "Abzmdbzb AI", font=font(34), fill="#F4F7FF")
    d.text((88, 892), "Obsidian tile · split-facet A · cobalt prism", font=font(19), fill="#74839E")

    small_sizes = [128, 96, 64, 48, 32, 24]
    gap = 28
    strip_w = sum(small_sizes) + gap * (len(small_sizes) - 1)
    x = (36 + 1090 - strip_w) // 2
    for sz in small_sizes:
        icon = master.resize((sz, sz), Image.LANCZOS)
        sheet.paste(icon, (x, 720 - sz // 2), icon)
        d.text((x + 2, 800), str(sz), font=font(18), fill="#5F6E88")
        x += sz + gap

    # Light panel
    d.rounded_rectangle([1118, 36, 1564, 964], radius=40, fill="#F6F8FC")
    light_big = master.resize((270, 270), Image.LANCZOS)
    sheet.paste(light_big, (1206, 120), light_big)
    d.text((1180, 436), "Abzmdbzb AI", font=font(34), fill="#131824")
    d.text((1180, 490), "曜石底 · 折面 A", font=font(22, cn=True), fill="#5F6B82")
    light_sizes = [96, 64, 48, 32, 24]
    gap = 20
    strip_w = sum(light_sizes) + gap * (len(light_sizes) - 1)
    x = (1118 + 1564 - strip_w) // 2
    for sz in light_sizes:
        icon = master.resize((sz, sz), Image.LANCZOS)
        sheet.paste(icon, (x, 740 - sz // 2), icon)
        d.text((x + 2, 816), str(sz), font=font(18), fill="#778196")
        x += sz + gap
    d.text((1180, 900), "深浅背景与多尺寸预览", font=font(20, cn=True), fill="#6A7489")
    return sheet


def main() -> None:
    OUT_ICO.parent.mkdir(parents=True, exist_ok=True)
    OUT_PNG.parent.mkdir(parents=True, exist_ok=True)
    master = render_icon(1024)
    master.save(OUT_PNG)
    ico_sizes = [(s, s) for s in (16, 24, 32, 48, 64, 128, 256)]
    master.resize((256, 256), Image.LANCZOS).save(OUT_ICO, format="ICO", sizes=ico_sizes)
    make_preview(master).save(OUT_PREVIEW)
    print("wrote", OUT_ICO)
    print("wrote", OUT_PNG)
    print("wrote", OUT_PREVIEW)


if __name__ == "__main__":
    main()