[CmdletBinding()]
param([switch] $PairedTest)
$ErrorActionPreference = 'Stop'
if (-not $env:JAVA_HOME -and (Test-Path -LiteralPath "$env:LOCALAPPDATA\Programs\Temurin-JDK-17\bin\java.exe")) {
    $env:JAVA_HOME = "$env:LOCALAPPDATA\Programs\Temurin-JDK-17"
}
if (-not $env:ANDROID_HOME) { $env:ANDROID_HOME = "$env:LOCALAPPDATA\Android\Sdk" }
$before = $env:STEWARD_BRIDGE_PYTHON
Push-Location (Join-Path $PSScriptRoot 'StewardApp')
try {
    if ($PairedTest) {
        $env:STEWARD_BRIDGE_PYTHON = Join-Path $PSScriptRoot 'PcBridge\.venv\Scripts\python.exe'
        if (-not (Test-Path -LiteralPath $env:STEWARD_BRIDGE_PYTHON)) { throw 'Run .\Start-Bridge.ps1 -TestOnly first.' }
    }
    & .\gradlew.bat --console plain :app:assembleDebug :app:testDebugUnitTest :app:lintDebug
    if ($LASTEXITCODE -ne 0) { throw 'Android build or tests failed' }
    Write-Output (Resolve-Path -LiteralPath '.\app\build\outputs\apk\debug\app-debug.apk').Path
} finally {
    Pop-Location
    $env:STEWARD_BRIDGE_PYTHON = $before
}
