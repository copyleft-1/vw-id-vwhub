Add-Type -AssemblyName System.Drawing
$out = 'C:\Users\QHB\Desktop\VW\dvr-panel\agent\plugin-manager.png'
$bmp = New-Object System.Drawing.Bitmap 128, 128
$g = [System.Drawing.Graphics]::FromImage($bmp)
$g.SmoothingMode = [System.Drawing.Drawing2D.SmoothingMode]::AntiAlias
$g.Clear([System.Drawing.Color]::Transparent)

# 圆角深灰底（和原厂「充电」图标同款）
$path = New-Object System.Drawing.Drawing2D.GraphicsPath
$r = 22; $x = 5; $y = 5; $w = 118; $h = 118; $d = $r * 2
$path.AddArc($x, $y, $d, $d, 180, 90)
$path.AddArc($x + $w - $d, $y, $d, $d, 270, 90)
$path.AddArc($x + $w - $d, $y + $h - $d, $d, $d, 0, 90)
$path.AddArc($x, $y + $h - $d, $d, $d, 90, 90)
$path.CloseFigure()
$tile = [System.Drawing.Color]::FromArgb(255, 58, 60, 64)
$g.FillPath((New-Object System.Drawing.SolidBrush $tile), $path)

$white = New-Object System.Drawing.SolidBrush ([System.Drawing.Color]::FromArgb(255, 245, 246, 248))
# 齿轮：中心圆 + 8 个齿
$cx = 60; $cy = 62
$g.FillEllipse($white, $cx - 27, $cy - 27, 54, 54)
for ($i = 0; $i -lt 8; $i++) {
    $state = $g.Save()
    $g.TranslateTransform($cx, $cy)
    $g.RotateTransform($i * 45)
    $g.FillRectangle($white, -8, -36, 16, 16)
    $g.Restore($state)
}
# 齿轮中心孔（露出底色）
$g.FillEllipse((New-Object System.Drawing.SolidBrush $tile), $cx - 11, $cy - 11, 22, 22)

# 插头（右下角）：圆角方块 + 两根插脚
$g.FillRectangle($white, 76, 74, 30, 24)
$g.FillRectangle($white, 82, 62, 6, 14)
$g.FillRectangle($white, 94, 62, 6, 14)
$g.Dispose()
$bmp.Save($out, [System.Drawing.Imaging.ImageFormat]::Png)
$bmp.Dispose()
Write-Output 'ICON_OK'