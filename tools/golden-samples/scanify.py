# implements: [T19, N7] — voorbereiding golden set met publieke en fictieve voorbeeldfacturen (geen echte facturen van de praktijk)
"""Maak een 'gefotografeerde' versie van pagina 1 van een PDF: scheef, perspectief, schaduw, onscherpte, ruis, JPEG."""
import sys, subprocess, tempfile, os, random
from PIL import Image, ImageFilter, ImageEnhance, ImageDraw
src, out, seed = sys.argv[1], sys.argv[2], int(sys.argv[3])
random.seed(seed)
d = tempfile.mkdtemp()
subprocess.run(["pdftoppm", "-r", "150", "-f", "1", "-l", "1", "-png", src, os.path.join(d, "p")], check=True)
img = Image.open(os.path.join(d, os.listdir(d)[0])).convert("RGB")
w, h = img.size
bg = Image.new("RGB", (int(w * 1.12), int(h * 1.08)), (92, 84, 74))   # houten tafel-achtig
bg.paste(img, (int(w * 0.06), int(h * 0.04)))
img = bg.rotate(2.7, resample=Image.BICUBIC, expand=False, fillcolor=(92, 84, 74))
W, H = img.size   # lichte perspectief (foto van boven, iets schuin)
img = img.transform((W, H), Image.QUAD, (int(W*.02), 0, int(W*.005), H, W, int(H*.985), int(W*.97), int(H*.01)), Image.BICUBIC)
shade = Image.new("L", (W, H), 0); dr = ImageDraw.Draw(shade)
for i in range(W):  # schaduw van links naar rechts
    dr.line([(i, 0), (i, H)], fill=int(70 * (1 - i / W) ** 2))
img = Image.composite(Image.new("RGB", (W, H), (0, 0, 0)), img, shade)
img = img.filter(ImageFilter.GaussianBlur(1.1))
img = ImageEnhance.Contrast(img).enhance(0.85)
px = img.load()
for _ in range(W * H // 12):
    x, y = random.randrange(W), random.randrange(H); r, g, b = px[x, y]; n = random.randint(-28, 28)
    px[x, y] = (max(0, min(255, r + n)), max(0, min(255, g + n)), max(0, min(255, b + n)))
img = img.resize((int(W * .8), int(H * .8)), Image.BILINEAR)
img.save(out, "JPEG", quality=58)
print(out, img.size, os.path.getsize(out))
