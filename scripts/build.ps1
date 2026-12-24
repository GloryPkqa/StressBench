param(
    [string]$Version = '',
    [string]$JdkBin = '',
    [string]$ServerDir = '',
    [string]$OutputDir = ''
)

$ErrorActionPreference = 'Stop'
$projectRoot = Split-Path -Parent $PSScriptRoot
if ([string]::IsNullOrWhiteSpace($ServerDir)) {
    $ServerDir = Join-Path (Split-Path -Parent $projectRoot) 'stress_server_v1.2'
}
if ([string]::IsNullOrWhiteSpace($JdkBin)) {
    if (!$env:JAVA_HOME) { throw '请设置 JAVA_HOME 或用 -JdkBin 指定 JDK 21+ 的 bin 目录。' }
    $JdkBin = Join-Path $env:JAVA_HOME 'bin'
}
if ([string]::IsNullOrWhiteSpace($Version)) {
    $properties = Get-Content -LiteralPath (Join-Path $projectRoot 'gradle.properties') -Raw -Encoding UTF8
    $Version = [regex]::Match($properties, '(?m)^mod_version\s*=\s*([^\s#]+)').Groups[1].Value
}
if ($Version -notmatch '^[0-9A-Za-z][0-9A-Za-z.+_-]*$') { throw '无效的 mod_version 或 -Version。' }
if ([string]::IsNullOrWhiteSpace($OutputDir)) {
    $OutputDir = Join-Path $projectRoot 'dist'
}

$javac = Join-Path $JdkBin 'javac.exe'
$jarExe = Join-Path $JdkBin 'jar.exe'
if (-not (Test-Path -LiteralPath $javac)) {
    throw "找不到 javac.exe: $javac（请通过 -JdkBin 指定 JDK 21+ 的 bin 目录）"
}

$nfServerJar = Join-Path $ServerDir 'libraries\net\neoforged\neoforge\21.1.268\neoforge-21.1.268-server.jar'
$mcSrgJar = Join-Path $ServerDir 'libraries\net\minecraft\server\1.21.1-20240808.144430\server-1.21.1-20240808.144430-srg.jar'
$nfUniversalJar = Join-Path $ServerDir 'libraries\net\neoforged\neoforge\21.1.268\neoforge-21.1.268-universal.jar'

foreach ($req in @($nfServerJar, $mcSrgJar, $nfUniversalJar)) {
    if (-not (Test-Path -LiteralPath $req)) {
        throw "找不到编译依赖库: $req（请通过 -ServerDir 指定 NeoForge 21.1.268 服务端目录）"
    }
}

$buildDir = Join-Path $projectRoot 'build\legacy'
$classesDir = Join-Path $buildDir 'classes'
if (Test-Path -LiteralPath $classesDir) { Remove-Item -LiteralPath $classesDir -Recurse -Force }
New-Item -ItemType Directory -Path $classesDir -Force | Out-Null
New-Item -ItemType Directory -Path $OutputDir -Force | Out-Null

# 关键：Mojang-mapped 服务端核心 JAR 必须排在前面，且必须排除原始混淆的 server-1.21.1.jar / slim / unpacked
$cpList = New-Object System.Collections.Generic.List[string]
$cpList.Add($nfServerJar)
$cpList.Add($mcSrgJar)
$cpList.Add($nfUniversalJar)

Get-ChildItem -LiteralPath (Join-Path $ServerDir 'libraries') -Recurse -Filter '*.jar' | Where-Object {
    $_.Name -notmatch '^server-1\.21\.1(\.jar|.*-(slim|unpacked)\.jar)$'
} | ForEach-Object {
    if (-not $cpList.Contains($_.FullName)) { $cpList.Add($_.FullName) }
}
Get-ChildItem -LiteralPath (Join-Path $ServerDir 'mods') -Filter 'bedsheet*.jar' | ForEach-Object {
    $cpList.Add($_.FullName)
}

$cpFile = Join-Path $buildDir 'cp.argfile'
$cpArg = ($cpList -join ';') -replace '\\', '/'
$srcFiles = Get-ChildItem -LiteralPath (Join-Path $projectRoot 'src\main\java') -Recurse -Filter '*.java' | ForEach-Object {
    $_.FullName -replace '\\', '/'
}

$argsText = @(
    '--release', '21',
    '-encoding', 'UTF-8',
    '-d', ($classesDir -replace '\\', '/'),
    '-cp', "`"$cpArg`""
) + ($srcFiles | ForEach-Object { "`"$_`"" })
[System.IO.File]::WriteAllLines($cpFile, $argsText, [System.Text.UTF8Encoding]::new($false))

Write-Host "[StressBench Build] Compiling $($srcFiles.Count) Java files (--release 21)..." -ForegroundColor Cyan
& $javac "@$cpFile"
if ($LASTEXITCODE -ne 0) { throw "javac 编译失败，退出码 $LASTEXITCODE" }

Copy-Item -Path (Join-Path $projectRoot 'src\main\resources\*') -Destination $classesDir -Recurse -Force
$metadata = Join-Path $classesDir 'META-INF\neoforge.mods.toml'
$template = [System.IO.File]::ReadAllText($metadata)
if (!$template.Contains('${mod_version}')) { throw 'neoforge.mods.toml 缺少版本占位符。' }
[System.IO.File]::WriteAllText($metadata, $template.Replace('${mod_version}', $Version), [System.Text.UTF8Encoding]::new($false))
Copy-Item -LiteralPath (Join-Path $projectRoot 'LICENSE') -Destination (Join-Path $classesDir 'LICENSE-StressBench.txt')

$outJar = Join-Path $OutputDir "stressbench-$Version-neoforge-1.21.1.jar"
if (Test-Path -LiteralPath $outJar) { Remove-Item -LiteralPath $outJar -Force }
& $jarExe cf $outJar -C $classesDir .
if ($LASTEXITCODE -ne 0) { throw "jar 打包失败，退出码 $LASTEXITCODE" }

$fi = Get-Item -LiteralPath $outJar
Write-Host ("[StressBench Build] 成功: {0} ({1:N0} bytes)" -f $fi.FullName, $fi.Length) -ForegroundColor Green
