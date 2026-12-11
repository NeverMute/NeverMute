param(
    [string]$Target = '',
    [string]$JavaHome = $env:JAVA_HOME
)
$ErrorActionPreference = 'Stop'
if (-not $JavaHome) { throw 'Set JAVA_HOME to a JDK 17 or newer, or pass -JavaHome.' }
$androidRoot = Split-Path -Parent $PSScriptRoot
$classes = Join-Path $androidRoot '.local\dht-probe-classes'
New-Item -ItemType Directory -Force -Path $classes | Out-Null
$cacheRoot = Join-Path $env:USERPROFILE '.gradle\caches\modules-2\files-2.1'
$gson = Get-ChildItem -LiteralPath (Join-Path $cacheRoot 'com.google.code.gson\gson\2.11.0') -Recurse -Filter '*.jar' | Select-Object -First 1 -ExpandProperty FullName
$bc = Get-ChildItem -LiteralPath (Join-Path $cacheRoot 'org.bouncycastle\bcprov-jdk18on\1.79') -Recurse -Filter '*.jar' | Select-Object -First 1 -ExpandProperty FullName
$classpath = @((Join-Path $androidRoot 'core\build\classes\java\main'), (Join-Path $androidRoot 'app\build\intermediates\javac\debug\compileDebugJavaWithJavac\classes'), $gson, $bc) -join ';'
& (Join-Path $JavaHome 'bin\javac.exe') -cp $classpath -d $classes (Join-Path $PSScriptRoot 'LiveDhtProbe.java')
if ($LASTEXITCODE -ne 0) { exit $LASTEXITCODE }
$classpath = $classes + ';' + $classpath
$probeArgs = @('-cp', $classpath, 'org.nevermute.tools.LiveDhtProbe')
if ($Target) { $probeArgs += $Target }
& (Join-Path $JavaHome 'bin\java.exe') @probeArgs | Tee-Object -FilePath (Join-Path $androidRoot '.local\public-dht-probe-receipt.json')
exit $LASTEXITCODE
