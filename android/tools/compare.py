"""Side by side: iOS | Android. py -3 android/tools/compare.py <ios.png> <android.png> <out.png>"""
import sys
from PIL import Image
a, b = (Image.open(p).convert("RGB") for p in sys.argv[1:3])
b = b.resize(a.size)
sheet = Image.new("RGB", (a.width * 2 + 40, a.height), "magenta")
sheet.paste(a, (0, 0)); sheet.paste(b, (a.width + 40, 0))
sheet.resize((sheet.width // 2, sheet.height // 2)).save(sys.argv[3])
