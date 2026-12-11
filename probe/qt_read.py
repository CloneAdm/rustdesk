import sys
from PySide6.QtGui import QGuiApplication

app = QGuiApplication(sys.argv)
cb = QGuiApplication.clipboard()
md = cb.mimeData()
print("  qt6 formats:", list(md.formats()))
img = cb.image()
if img.isNull():
    print("  qt6 image: NULL")
else:
    def px(x, y):
        c = img.pixelColor(x, y)
        return f"rgba({c.red()},{c.green()},{c.blue()},{c.alpha()})"
    print(f"  qt6 image: {img.width()}x{img.height()} px16={px(16, 16)} px48={px(48, 16)}")
