#!/usr/bin/env python3
"""logo.webp.b64 থেকে সব density-র launcher আইকন বানায় (CI-তে চলে)।"""
import base64, io, os
from PIL import Image
here = os.path.dirname(os.path.abspath(__file__))
data = base64.b64decode(open(os.path.join(here, "logo.webp.b64")).read())
img = Image.open(io.BytesIO(data)).convert("RGB")
res = os.path.join(here, "..", "app", "src", "main", "res")
for name, size in [("mdpi",48),("hdpi",72),("xhdpi",96),("xxhdpi",144),("xxxhdpi",192)]:
    d = os.path.join(res, "mipmap-" + name); os.makedirs(d, exist_ok=True)
    icon = img.resize((size, size), Image.LANCZOS)
    icon.save(os.path.join(d, "ic_launcher.png"))
    icon.save(os.path.join(d, "ic_launcher_round.png"))
    print(name, size)
