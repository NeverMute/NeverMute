param(
    [ValidateSet('debug','release')][string]$Configuration = 'debug',
    [string]$JdkHome = $env:JAVA_HOME,
    [string]$AndroidSdk = $env:ANDROID_HOME,
    [ValidateSet('arm64-v8a','x86_64','universal')][string]$Abi = 'arm64-v8a',
    [switch]$SkipTests
)
$ErrorActionPreference = 'Stop'
Push-Location $PSScriptRoot
try {
    if ($JdkHome) { $env:JAVA_HOME = $JdkHome }
    if (-not $env:JAVA_HOME -or -not (Test-Path -LiteralPath (Join-Path $env:JAVA_HOME 'bin\javac.exe'))) {
        throw 'Set JAVA_HOME or pass -JdkHome with a JDK 17 or newer.'
    }
    if ($AndroidSdk) {
        $sdkValue = $AndroidSdk.Replace('\','/')
        Set-Content -LiteralPath 'local.properties' -Value "sdk.dir=$sdkValue" -Encoding ascii
    }
    if (-not (Test-Path -LiteralPath 'local.properties')) {
        throw 'Set ANDROID_HOME or pass -AndroidSdk with an Android SDK containing platform 35.'
    }
    $buildTasks = @()
    if (-not $SkipTests) { $buildTasks += ':core:test', ':app:testDebugUnitTest' }
    $buildTasks += ':app:assemble' + (Get-Culture).TextInfo.ToTitleCase($Configuration)
    if ($Abi -ne 'universal') { $buildTasks += "-PpreviewAbi=$Abi" }
    & .\gradlew.bat --no-daemon @buildTasks
    if ($LASTEXITCODE -ne 0) { throw "Gradle failed with exit code $LASTEXITCODE" }
    $apkPath = Join-Path $PSScriptRoot "app\build\outputs\apk\$Configuration\app-$Configuration.apk"
    $artifactDir = Join-Path $PSScriptRoot 'artifacts'
    New-Item -ItemType Directory -Force -Path $artifactDir | Out-Null
    $artifactPath = Join-Path $artifactDir 'NeverMute-0.1.0-preview.1.apk'
    Copy-Item -LiteralPath $apkPath -Destination $artifactPath -Force
    Get-FileHash -Algorithm SHA256 -LiteralPath $artifactPath | Format-List
    Write-Output $artifactPath
} finally { Pop-Location }
