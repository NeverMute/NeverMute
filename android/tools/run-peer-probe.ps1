param(
    [Parameter(Mandatory=$true)][string]$Infohash,
    [string]$JavaHome=$env:JAVA_HOME
)
$ErrorActionPreference='Stop'
if (-not $JavaHome) { throw 'Set JAVA_HOME or pass -JavaHome.' }
$androidRoot=Split-Path -Parent $PSScriptRoot
$classes=Join-Path $androidRoot '.local\peer-probe-classes'
New-Item -ItemType Directory -Force -Path $classes | Out-Null
$cacheRoot=Join-Path $env:USERPROFILE '.gradle\caches\modules-2\files-2.1'
$gson=Get-ChildItem -LiteralPath (Join-Path $cacheRoot 'com.google.code.gson\gson\2.11.0') -Recurse -Filter '*.jar' | Select-Object -First 1 -ExpandProperty FullName
$bc=Get-ChildItem -LiteralPath (Join-Path $cacheRoot 'org.bouncycastle\bcprov-jdk18on\1.79') -Recurse -Filter '*.jar' | Select-Object -First 1 -ExpandProperty FullName
$classpath=@((Join-Path $androidRoot 'core\build\classes\java\main'),(Join-Path $androidRoot 'app\build\intermediates\javac\debug\compileDebugJavaWithJavac\classes'),$gson,$bc) -join ';'
& (Join-Path $JavaHome 'bin\javac.exe') -cp $classpath -d $classes (Join-Path $PSScriptRoot 'PeerDiscoveryProbe.java')
if ($LASTEXITCODE -ne 0) { exit $LASTEXITCODE }
$classpath=$classes+';'+$classpath
& (Join-Path $JavaHome 'bin\java.exe') -cp $classpath org.nevermute.tools.PeerDiscoveryProbe $Infohash | Tee-Object -FilePath (Join-Path $androidRoot '.local\peer-discovery-receipt.json')
exit $LASTEXITCODE
