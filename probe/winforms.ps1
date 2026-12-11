Add-Type -AssemblyName System.Windows.Forms, System.Drawing
$c = [System.Windows.Forms.Clipboard]
$img = $c::GetImage()
if ($img) {
  $b = [System.Drawing.Bitmap]$img
  $p1 = $b.GetPixel(16, 16); $p2 = $b.GetPixel(48, 16)
  "  winforms image: $($b.Width)x$($b.Height) px16=rgba($($p1.R),$($p1.G),$($p1.B),$($p1.A)) px48=rgba($($p2.R),$($p2.G),$($p2.B),$($p2.A)) ContainsData(PNG)=$($c::ContainsData('PNG'))"
} else {
  "  winforms image: NULL ContainsImage=$($c::ContainsImage()) ContainsData(PNG)=$($c::ContainsData('PNG'))"
}
