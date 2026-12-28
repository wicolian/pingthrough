#!/usr/bin/env python3
"""Copies the pictures of ../design into the app as WebP. Needs Pillow. Run it after a picture changed."""
import pathlib, shutil
from PIL import Image

here = pathlib.Path(__file__).resolve().parent
design, res = here.parent / "design", here / "app/src/main/res"
day, night = res / "drawable-nodpi", res / "drawable-night-nodpi"
for folder in (day, night): folder.mkdir(exist_ok=True)

def save(source, folder, name):
    Image.open(source).convert("RGB").save(folder / f"{name}.webp", quality=84, method=6)

for name in ("empty", "top", "out", "on", "paused", "many", "in", "peek", "gate"):
    save(design / f"pictures/{name}.jpg", day, f"tube_{name}")
    save(design / f"pictures/{'night' if name == 'on' else name + '-night'}.jpg", night, f"tube_{name}")
save(design / "pictures/alarm.jpg", day, "tube_alarm")  # the same by night
for i in range(24):
    shutil.copy(design / f"motion/day-{i:02}.webp", day / f"move_{i:02}.webp")
    shutil.copy(design / f"motion/night-{i:02}.webp", night / f"move_{i:02}.webp")
