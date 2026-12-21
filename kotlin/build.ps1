[CmdletBinding()]
param(
    [ValidateSet('Both', 'Android', 'Windows')]
    [string]$Target = 'Both',
    [ValidateRange(1, 2100000000)]
    [int]$VersionCode,
    [switch]$Offline
)

$ErrorActionPreference = 'Stop'
$root = Split-Path -Parent $PSScriptRoot
$python = (Resolve-Path "$root\.venv-kotlin\Scripts\python.exe").Path
$version = & $python -c "import runpy, sys; print(runpy.run_path(sys.argv[1])['APP_VERSION'])" "$root\Backend\version.py"
if ($LASTEXITCODE -ne 0 -or $version -notmatch '^\d+\.\d+\.\d+$') {
    throw 'Check APP_VERSION in Backend/version.py'
}

$gradleArgs = @('-p', $PSScriptRoot, "-PdiaryPython=$python", '-PdiaryIncludeSecret=false')
if ($Offline) { $gradleArgs += '--offline' }
$files = @{}
$name = "Diary-Compose-$version"
if ($Target -ne 'Windows') {
    if (!$VersionCode) { throw 'Specify -VersionCode for Android builds.' }
    if (!$env:ANDROID_HOME) { $env:ANDROID_HOME = "$env:LOCALAPPDATA\Android\Sdk" }
    $gradleArgs += @(':app:assembleArm64Debug', "-PdiaryVersionCode=$VersionCode")
    $files["$name-arm64-v8a.apk"] = 'outputs\apk\arm64\debug\app-arm64-debug.apk'
}
if ($Target -ne 'Android') {
    $compiler = $env:INNO_SETUP_COMPILER
    if (!$compiler) {
        $key = 'Microsoft\Windows\CurrentVersion\Uninstall\Inno Setup 6_is1'
        foreach ($hive in 'HKCU:\Software', 'HKLM:\Software', 'HKLM:\Software\WOW6432Node') {
            $path = "$hive\$key"
            $dir = Get-ItemPropertyValue $path InstallLocation -ErrorAction SilentlyContinue
            if ($dir -and (Test-Path "$dir\ISCC.exe")) {
                $compiler = Join-Path $dir 'ISCC.exe'
                break
            }
        }
    }
    if (!$compiler) { $compiler = (Get-Command ISCC.exe).Source }
    $gradleArgs += @(':app:packageWindowsInstaller', "-PinnoSetupCompiler=$compiler")
    $files["$name-x64-Setup.exe"] = "compose\binaries\main\exe\$name-x64-Setup.exe"
}

& "$PSScriptRoot\gradlew.bat" @gradleArgs
if ($LASTEXITCODE -ne 0) { throw "Gradle failed with exit code $LASTEXITCODE" }

$output = "$root\artifacts\diary-compose-$version\$(Get-Date -Format 'yyyyMMdd-HHmmss')"
New-Item -Path $output -ItemType Directory | Out-Null
foreach ($file in $files.Keys) {
    Copy-Item -LiteralPath "$PSScriptRoot\app\build\$($files[$file])" -Destination "$output\$file" -PassThru |
        Select-Object -ExpandProperty FullName
}
