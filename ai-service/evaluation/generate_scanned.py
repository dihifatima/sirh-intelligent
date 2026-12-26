"""Make a real image-only evaluation PDF with the synthetic fixture text."""

import argparse
import json
from pathlib import Path

from PIL import Image, ImageDraw, ImageFont


def generate(output: Path) -> None:
    data = json.loads(Path(__file__).with_name("synthetic.json").read_text(encoding="utf-8"))
    profile = next(item for item in data["profiles"] if item["category"] == "scanned")
    image = Image.new("RGB", (1500, 1200), "white")
    ImageDraw.Draw(image).multiline_text(
        (85, 100), "\n\n".join(profile["lines"]), fill="black", font=ImageFont.load_default(size=30)
    )
    image.save(output, "PDF", resolution=150)


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("output", type=Path)
    args = parser.parse_args()
    generate(args.output)


if __name__ == "__main__":
    main()
