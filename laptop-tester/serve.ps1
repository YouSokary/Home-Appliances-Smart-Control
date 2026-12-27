param(
    [int]$Port = 8765
)

$htmlPath = Join-Path $PSScriptRoot "HomeControl_Laptop.html"
if (-not (Test-Path $htmlPath)) {
    Write-Host "ERROR: HomeControl_Laptop.html not found!" -ForegroundColor Red
    exit 1
}

$listener = [System.Net.Sockets.TcpListener]::new([System.Net.IPAddress]::Loopback, $Port)
$listener.Start()

$url = "http://127.0.0.1:$Port/"
Write-Host "==========================================================" -ForegroundColor Cyan
Write-Host " Home Control Laptop Bluetooth Tester running at:" -ForegroundColor Green
Write-Host "   $url" -ForegroundColor Yellow
Write-Host " Opening in your browser (Edge / Chrome required for Web Serial)." -ForegroundColor Cyan
Write-Host " Keep this window open while testing. Press Ctrl+C to stop." -ForegroundColor Gray
Write-Host "==========================================================" -ForegroundColor Cyan

Start-Process $url

try {
    while ($true) {
        $client = $listener.AcceptTcpClient()
        try {
            $stream = $client.GetStream()
            $stream.ReadTimeout = 2000
            $reader = New-Object System.IO.StreamReader($stream, [System.Text.Encoding]::ASCII, $false, 1024, $true)
            $requestLine = $reader.ReadLine()
            while ($true) {
                $hdr = $reader.ReadLine()
                if ([string]::IsNullOrEmpty($hdr)) { break }
            }

            $bodyBytes = [System.IO.File]::ReadAllBytes($htmlPath)
            $headers = "HTTP/1.1 200 OK`r`nContent-Type: text/html; charset=utf-8`r`nContent-Length: $($bodyBytes.Length)`r`nConnection: close`r`n`r`n"
            $headerBytes = [System.Text.Encoding]::ASCII.GetBytes($headers)
            $stream.Write($headerBytes, 0, $headerBytes.Length)
            $stream.Write($bodyBytes, 0, $bodyBytes.Length)
            $stream.Flush()
        } catch {
            # Ignore cancelled browser connections
        } finally {
            $client.Close()
        }
    }
} finally {
    $listener.Stop()
}
