#!/usr/bin/env python3
"""Makes the pictures in exports/: an export of Google Authenticator in three QR codes, with made-up accounts.

Run it with `uv run --with segno --with pillow make_exports.py`. The secrets come from a fixed number, so they are worth nothing."""
import base64, pathlib, random, urllib.parse
import segno
from PIL import Image, ImageDraw

names = """GitHub GitLab npm Docker Figma Notion Slack Linear Vercel Netlify Cloudflare Fastly Sentry Grafana Datadog
Bitbucket Heroku DigitalOcean Hetzner Linode Discord Zoom Dropbox Proton Fastmail Namecheap Gandi PyPI Mastodon Reddit""".split()
random.seed(20261228)

def varint(n):
    out = b""
    while True:
        n, low = n >> 7, n & 127
        out += bytes([low | (128 if n else 0)])
        if not n: return out

def number(field, n): return varint(field << 3) + varint(n)
def data(field, value): return varint(field << 3 | 2) + varint(len(value)) + value

def account(issuer, name="sam@example.com"):
    return data(1, data(1, random.randbytes(20)) + data(2, name.encode()) + data(3, issuer.encode()) + number(4, 1) + number(5, 1) + number(6, 2))

here = pathlib.Path(__file__).resolve().parent / "exports"; here.mkdir(exist_ok=True)
parts = [names[:10], names[10:20] + ["Example Bank"], names[20:]]
for i, part in enumerate(parts):
    message = b"".join(map(account, part)) + number(2, 1) + number(3, len(parts)) + number(4, i) + number(5, 1234567)
    link = "otpauth-migration://offline?data=" + urllib.parse.quote(base64.b64encode(message).decode(), safe="")
    qr = segno.make(link, error="l", micro=False)
    picture = Image.new("RGB", (1080, 2400), "#1b1b1f"); draw = ImageDraw.Draw(picture)
    rows = [list(row) for row in qr.matrix_iter(border=4)]
    code = Image.new("L", (len(rows), len(rows))); code.putdata([0 if dot else 255 for row in rows for dot in row])
    size = 860 // code.width * code.width
    picture.paste(code.convert("RGB").resize((size, size), Image.NEAREST), ((1080 - size) // 2, 700))
    draw.text((420, 560), f"Export {i + 1} of {len(parts)}", fill="white", font_size=40)
    picture.quantize(16).save(here / f"export-{i + 1}.png", optimize=True)
    print(qr.designator, len(link), size // code.width)
