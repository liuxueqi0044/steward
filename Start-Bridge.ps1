[CmdletBinding()]
param(
    [string] $ComputerIP = '127.0.0.1',
    [string] $PhoneIP = '',
    [switch] $TestOnly,
    [switch] $WithEdge
)
$ErrorActionPreference = 'Stop'
$bridge = Join-Path $PSScriptRoot 'PcBridge'
$python = Join-Path $bridge '.venv\Scripts\python.exe'
if (-not (Test-Path -LiteralPath $python)) {
    & py -3.12 -m venv (Join-Path $bridge '.venv')
    if ($LASTEXITCODE -ne 0) { throw 'Could not create the Python 3.12 environment' }
}
$requirements = if ($TestOnly) { 'requirements-dev.txt' } else { 'requirements.txt' }
$packages = @('-r', (Join-Path $bridge $requirements))
if ($WithEdge) { $packages += @('-r', (Join-Path $bridge 'requirements-browser.txt')) }
$hash = ((Get-ChildItem -Path (Join-Path $bridge 'requirements*.txt') | Sort-Object Name | Get-FileHash).Hash -join '') + $requirements + $WithEdge
$stamp = Join-Path $bridge '.venv\installed.txt'
if (-not (Test-Path -LiteralPath $stamp) -or (Get-Content -LiteralPath $stamp -Raw).Trim() -ne $hash) {
    & $python -m pip install --index-url https://pypi.org/simple --disable-pip-version-check @packages
    if ($LASTEXITCODE -ne 0) { throw 'Dependency installation failed' }
    Set-Content -LiteralPath $stamp -Value $hash -Encoding ASCII
}
$keys = @('STEWARD_PHONE_URL','STEWARD_BIND','STEWARD_PORT','STEWARD_BROWSER','STEWARD_TOKEN')
$previous = @{}
foreach ($k in $keys) { $previous[$k] = [Environment]::GetEnvironmentVariable($k, 'Process') }
try {
    if ($WithEdge) { $env:STEWARD_BROWSER = 'msedge' }
    if ($TestOnly) {
        & $python -m pytest -q -p no:cacheprovider (Join-Path $bridge 'test_pcbridge.py')
        if ($LASTEXITCODE -ne 0) { throw 'PcBridge tests failed' }
    } else {
        $env:STEWARD_BIND = $ComputerIP
        $env:STEWARD_PORT = '8788'
        $env:STEWARD_PHONE_URL = if ($PhoneIP) { "http://$($PhoneIP):8787" } else { '' }
        if (-not $env:STEWARD_TOKEN) {
            $secret = Read-Host 'Pairing token (32-256 ASCII characters)' -AsSecureString
            $env:STEWARD_TOKEN = [System.Net.NetworkCredential]::new('', $secret).Password
        }
        & $python -B (Join-Path $bridge 'pcbridge.py')
        if ($LASTEXITCODE -ne 0) { throw 'PcBridge stopped unexpectedly' }
    }
} finally {
    foreach ($k in $keys) { [Environment]::SetEnvironmentVariable($k, $previous[$k], 'Process') }
}
