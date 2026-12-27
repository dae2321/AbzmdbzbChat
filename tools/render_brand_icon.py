from pathlib import Path
from shutil import copyfile

from PIL import Image

ROOT = Path(__file__).resolve().parents[1]
DESKTOP = ROOT / "composeApp/src/desktopMain/resources"
ANDROID = ROOT / "composeApp/src/androidMain/res/mipmap-xxxhdpi"
SOURCE = DESKTOP / "brand-icon.png"


def main() -> None:
    with Image.open(SOURCE) as master:
        if master.width != master.height or master.width < 432:
            raise ValueError("YunRuan requires a square source PNG at least 432 pixels wide")
        sizes = [(s, s) for s in (16, 24, 32, 48, 64, 96, 128, 256)]
        master.save(DESKTOP / "app-icon.ico", format="ICO", sizes=sizes)
        master.resize((432, 432), Image.Resampling.LANCZOS).save(ANDROID / "ic_launcher_foreground.png")
    output = ROOT / "build/release"
    output.mkdir(parents=True, exist_ok=True)
    copyfile(SOURCE, output / "YunRuan-logo.png")


if __name__ == "__main__":
    main()
