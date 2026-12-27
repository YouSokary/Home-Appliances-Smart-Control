<#
  Fallback PowerShell Serial Terminal for TM4C123 + HC-05 (9600 baud, 8N1)
  Usage: Right-click -> Run with PowerShell, or run: .\Serial_Terminal.ps1
#>

$ports = [System.IO.Ports.SerialPort]::GetPortNames()
Write-Host "Available COM Ports on this laptop:" -ForegroundColor Cyan
if ($ports.Count -eq 0) {
    Write-Host "  (None found — pair HC-05 in Windows Bluetooth Settings first!)" -ForegroundColor Yellow
} else {
    $ports | ForEach-Object { Write-Host "  - $_" -ForegroundColor Green }
}

$com = Read-Host "`nEnter HC-05 Outgoing COM port (e.g. COM6)"
if ([string]::IsNullOrWhiteSpace($com)) { exit }

$sp = New-Object System.IO.Ports.SerialPort $com.Trim(), 9600, None, 8, One
$sp.NewLine = "`n"
$sp.ReadTimeout = 100
$sp.DtrEnable = $false
$sp.RtsEnable = $false

try {
    $sp.Open()
    Write-Host "`nConnected to $com at 9600 baud! Sending STATUS?..." -ForegroundColor Green
    Write-Host "Type commands (LAMP:1, LAMP:0, PLUG:1, PLUG:0, LIMIT:25, STATUS?) or 'exit' to quit.`n" -ForegroundColor Gray
    $sp.WriteLine("STATUS?")

    $inputBuf = ""
    while ($true) {
        # Print any incoming lines from TM4C123
        while ($sp.BytesToRead -gt 0) {
            try {
                $line = $sp.ReadLine().TrimEnd("`r")
                if ($line.Length -gt 0) {
                    Write-Host "`r<- $line" -ForegroundColor Cyan
                    if ($inputBuf.Length -gt 0) { Write-Host -NoNewline "> $inputBuf" }
                }
            } catch [TimeoutException] { break }
        }

        # Non-blocking keyboard input
        if ([Console]::KeyAvailable) {
            $key = [Console]::ReadKey($true)
            if ($key.Key -eq [ConsoleKey]::Enter) {
                Write-Host ""
                $cmd = $inputBuf.Trim()
                $inputBuf = ""
                if ($cmd -eq "exit") { break }
                if ($cmd.Length -gt 0) {
                    $sp.WriteLine($cmd)
                    Write-Host "-> $cmd" -ForegroundColor Green
                }
            } elseif ($key.Key -eq [ConsoleKey]::Backspace) {
                if ($inputBuf.Length -gt 0) {
                    $inputBuf = $inputBuf.Substring(0, $inputBuf.Length - 1)
                    Write-Host -NoNewline "`b `b"
                }
            } elseif ($key.KeyChar -ge 32) {
                if ($inputBuf.Length -eq 0) { Write-Host -NoNewline "> " }
                $inputBuf += $key.KeyChar
                Write-Host -NoNewline $key.KeyChar
            }
        }
        Start-Sleep -Milliseconds 20
    }
} finally {
    if ($sp.IsOpen) { $sp.Close() }
    Write-Host "`nDisconnected." -ForegroundColor Yellow
}
