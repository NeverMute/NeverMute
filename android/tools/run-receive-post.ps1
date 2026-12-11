param(
    [Parameter(Mandatory=$true)][string]$NetworkId,
    [Parameter(Mandatory=$true)][string]$AuthorId,
    [Parameter(Mandatory=$true)][string]$SearchKey,
    [string]$OutputDirectory = '',
    [long]$MaxBytes = 268435456,
    [int]$ListenPort = 48081,
    [string]$ListenAddress = '0.0.0.0',
    [string]$OutgoingInterface = '',
    [string[]]$Peers = @(),
    [string]$JavaHome = $env:JAVA_HOME,
    [string]$NativeDirectory = ''
)
$ErrorActionPreference = 'Stop'
if (-not $JavaHome) { throw 'Set JAVA_HOME to a JDK 17 or newer, or pass -JavaHome.' }
$androidRoot = Split-Path -Parent $PSScriptRoot
if (-not $OutputDirectory) { $OutputDirectory = Join-Path $androidRoot '.local\received-S26' }
if (-not $NativeDirectory) { $NativeDirectory = Join-Path $androidRoot '.local\windows-transport' }
$wrapperJar = Join-Path $NativeDirectory 'jlibtorrent-2.1.3.2.jar'
$nativeJar = Join-Path $NativeDirectory 'jlibtorrent-windows-2.1.3.2.jar'
foreach ($jar in @($wrapperJar,$nativeJar)) { if (-not (Test-Path -LiteralPath $jar)) { throw "Missing official dependency: $jar" } }
$cacheRoot = Join-Path $env:USERPROFILE '.gradle\caches\modules-2\files-2.1'
$gson = Get-ChildItem -LiteralPath (Join-Path $cacheRoot 'com.google.code.gson\gson\2.11.0') -Recurse -Filter '*.jar' | Select-Object -First 1 -ExpandProperty FullName
$bc = Get-ChildItem -LiteralPath (Join-Path $cacheRoot 'org.bouncycastle\bcprov-jdk18on\1.79') -Recurse -Filter '*.jar' | Select-Object -First 1 -ExpandProperty FullName
$classes = Join-Path $androidRoot '.local\receive-post-classes'
New-Item -ItemType Directory -Force -Path $classes | Out-Null
$classpath = @((Join-Path $androidRoot 'core\build\classes\java\main'),$gson,$bc,$wrapperJar,$nativeJar) -join ';'
$sources = @(
    (Join-Path $androidRoot 'app\src\main\java\org\nevermute\android\transport\DhtClient.java'),
    (Join-Path $androidRoot 'app\src\main\java\org\nevermute\android\transport\TorrentEngine.java'),
    (Join-Path $PSScriptRoot 'ReceivePost.java')
)
& (Join-Path $JavaHome 'bin\javac.exe') --release 17 -cp $classpath -d $classes @sources
if ($LASTEXITCODE -ne 0) { exit $LASTEXITCODE }
$outgoingArgument = if ($OutgoingInterface) { $OutgoingInterface } else { '-' }
$launchArgs = @('-cp',($classes+';'+$classpath),'org.nevermute.tools.ReceivePost',$NetworkId,$AuthorId,$SearchKey,$OutputDirectory,[string]$MaxBytes,[string]$ListenPort,$ListenAddress,$outgoingArgument)
$launchArgs += $Peers
& (Join-Path $JavaHome 'bin\java.exe') @launchArgs
exit $LASTEXITCODE
