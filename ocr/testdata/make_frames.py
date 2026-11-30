"""產生測試用的 1080p 影片畫面（雜亂背景＋半透明黑底白字字幕），和電腦版測試同一種畫法。"""
import subprocess, sys
import numpy as np
from PIL import Image, ImageDraw, ImageFont

out = sys.argv[1]
font = subprocess.run(["fc-match", "-f", "%{file}", ":lang=ja"], capture_output=True, text=True).stdout
rng = np.random.default_rng(1)
bg = np.array(Image.fromarray((rng.random((54, 96, 3)) * 255).astype(np.uint8)).resize((1920, 1080), Image.BILINEAR))
cases = {"ja": "今日はとても楽しかったです。また会いましょう", "en": "I can't believe we finally made it here",
         "zh": "这个视频的软件质量很好", "ko": "오늘 정말 즐거웠어요 다음에 또 만나요",
         "fr": "Bonjour, comment allez-vous aujourd'hui", "ru": "Сегодня очень хорошая погода"}
for lang, txt in cases.items():
    img = Image.fromarray(bg.copy()).convert("RGBA")
    ov = Image.new("RGBA", img.size, (0, 0, 0, 0))
    d = ImageDraw.Draw(ov)
    f = ImageFont.truetype(font, 40)
    w = d.textlength(txt, font=f)
    x = (1920 - w) / 2
    d.rectangle([x - 10, 954, x + w + 10, 1012], fill=(0, 0, 0, 190))
    d.text((x, 960), txt, fill="white", font=f)
    Image.alpha_composite(img, ov).convert("RGB").save(f"{out}/{lang}.png")
    open(f"{out}/{lang}.txt", "w", encoding="utf-8").write(txt)
