$path = 'd:\project\java_project\hmall\docker\healthcheck-all.ps1'
$content = Get-Content -Path $path -Raw -Encoding UTF8
$enc = New-Object System.Text.UTF8Encoding($true)
[System.IO.File]::WriteAllText($path, $content, $enc)
Write-Host "Rewritten with UTF-8 BOM:"
# 验证 BOM
$bytes = [System.IO.File]::ReadAllBytes($path)
if ($bytes.Length -ge 3 -and $bytes[0] -eq 0xEF -and $bytes[1] -eq 0xBB -and $bytes[2] -eq 0xBF) {
    Write-Host "OK: BOM present"
} else {
    Write-Host "FAIL: no BOM"
}
