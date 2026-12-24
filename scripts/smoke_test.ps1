param(
    [string]$ServerDir = '',
    [string]$JarPath = ''
)

$ErrorActionPreference = 'Stop'
$projectRoot = Split-Path -Parent $PSScriptRoot
if ([string]::IsNullOrWhiteSpace($ServerDir)) {
    throw '请用 -ServerDir 指定全新的本机测试服目录。不要使用现有服务器。'
}
$ServerDir = (Resolve-Path -LiteralPath $ServerDir).ProviderPath
$modsDir = Join-Path $ServerDir 'mods'
foreach ($name in @('world_stress','reports','logs')) {
    if (Test-Path -LiteralPath (Join-Path $ServerDir $name)) { throw "测试服已有 $name，已停止。请改用空白测试服。" }
}
if (Get-ChildItem -LiteralPath $modsDir -Filter 'stressbench-*.jar') {
    throw '测试服已有 StressBench，已停止以免覆盖。'
}
$settings = Get-Content -LiteralPath (Join-Path $ServerDir 'server.properties') -Raw -Encoding UTF8
if ($settings -notmatch '(?m)^server-ip=127\.0\.0\.1\r?$' -or $settings -notmatch '(?m)^level-name=world_stress\r?$') {
    throw '请将测试服 server.properties 设置为 server-ip=127.0.0.1 和 level-name=world_stress。'
}
if ([string]::IsNullOrWhiteSpace($JarPath)) {
    $jars = @(Get-ChildItem -LiteralPath (Join-Path $projectRoot 'build\libs') -Filter 'stressbench-*-neoforge-*.jar' -File)
    if ($jars.Count -gt 1) {
        $properties = Get-Content -LiteralPath (Join-Path $projectRoot 'gradle.properties') -Raw -Encoding UTF8
        $version = [regex]::Match($properties, '(?m)^mod_version\s*=\s*([^\s#]+)').Groups[1].Value
        $jars = @($jars | Where-Object { $_.Name -eq "stressbench-$version-neoforge-1.21.1.jar" })
    }
    if ($jars.Count -ne 1) { throw '请先执行 gradlew.bat build 或用 -JarPath 指定唯一的待测 JAR。' }
    $JarPath = $jars[0].FullName
}

$javaExe = Join-Path $ServerDir 'jre-21\bin\java.exe'
$jvmArgsFile = Join-Path $ServerDir 'user_jvm_args.txt'
$latestLog = Join-Path $ServerDir 'logs\latest.log'
$reportDir = Join-Path $ServerDir 'reports'
$origJvmBytes = [System.IO.File]::ReadAllBytes($jvmArgsFile)
$origJvmArgs = [System.IO.File]::ReadAllText($jvmArgsFile, [System.Text.Encoding]::UTF8)
$tempJvmArgs = (($origJvmArgs -replace '(?m)^\s*-Xms\S+', '-Xms2G') -replace '(?m)^\s*-Xmx\S+', '-Xmx4G') -replace '(?m)^\s*-XX:G1HeapRegionSize=\S+', '-XX:G1HeapRegionSize=8M'

$psi = New-Object System.Diagnostics.ProcessStartInfo
$psi.FileName = $javaExe
$psi.Arguments = '@user_jvm_args.txt @libraries/net/neoforged/neoforge/21.1.268/win_args.txt nogui'
$psi.WorkingDirectory = $ServerDir
$psi.UseShellExecute = $false
$psi.RedirectStandardInput = $true
$psi.RedirectStandardOutput = $true
$psi.RedirectStandardError = $true
$psi.CreateNoWindow = $true

$proc = New-Object System.Diagnostics.Process
$proc.StartInfo = $psi
$started = $false

function Read-LogLines() {
    if (-not (Test-Path -LiteralPath $latestLog)) { return @() }
    $fs = [System.IO.FileStream]::new($latestLog, [System.IO.FileMode]::Open, [System.IO.FileAccess]::Read, [System.IO.FileShare]::ReadWrite)
    $sr = [System.IO.StreamReader]::new($fs, [System.Text.Encoding]::UTF8)
    try {
        $text = $sr.ReadToEnd()
        if ([string]::IsNullOrEmpty($text)) { return @() }
        return ($text -split "`r?`n")
    } finally { $sr.Dispose(); $fs.Dispose() }
}

function Wait-ForLog([string]$pattern, [int]$timeoutSec, [int]$fromLine = 0) {
    $sw = [System.Diagnostics.Stopwatch]::StartNew()
    while ($sw.Elapsed.TotalSeconds -lt $timeoutSec) {
        if ($proc.HasExited) { return @{ Ok = $false; Reason = "Exited early code=$($proc.ExitCode)"; Line = $null } }
        $lines = Read-LogLines
        for ($i = $fromLine; $i -lt $lines.Length; $i++) {
            if ($lines[$i] -match $pattern) { return @{ Ok = $true; Reason = 'Matched'; Line = $lines[$i] } }
        }
        Start-Sleep -Milliseconds 500
    }
    return @{ Ok = $false; Reason = "Timeout ${timeoutSec}s waiting for '$pattern'"; Line = $null }
}

try {
    Copy-Item -LiteralPath $JarPath -Destination $modsDir
    [System.IO.File]::WriteAllText($jvmArgsFile, $tempJvmArgs, [System.Text.UTF8Encoding]::new($false))
    Write-Host "[SMOKE] Testing $(Split-Path -Leaf $JarPath) on fresh world..."
    $started = $proc.Start()
    $proc.BeginOutputReadLine()
    $proc.BeginErrorReadLine()

    $boot = Wait-ForLog 'Done \(' 240 0
    if (-not $boot.Ok) { throw $boot.Reason }
    Start-Sleep -Seconds 2

    # 1. Fresh world explore -> should start immediately
    $mark = [math]::Max(0, (Read-LogLines).Length - 1)
    $proc.StandardInput.WriteLine('stresstest mode explore')
    $proc.StandardInput.WriteLine('stresstest start 2 2 2 5 4')
    $proc.StandardInput.Flush()
    $r1 = Wait-ForLog 'StressBench 压测完成' 90 $mark
    if (-not $r1.Ok) { throw "Case 1 (fresh explore) failed: $($r1.Reason)" }
    Write-Host "[PASS] 1. Fresh world explore completed" -ForegroundColor Green

    # 2. Dirty world explore -> blocked with warning
    $mark = [math]::Max(0, (Read-LogLines).Length - 1)
    $proc.StandardInput.WriteLine('stresstest start 2 2 2 5 4')
    $proc.StandardInput.Flush()
    $r2 = Wait-ForLog '强烈警告：未清空地图' 20 $mark
    if (-not $r2.Ok) { throw "Case 2 (dirty explore block) failed: $($r2.Reason)" }
    Write-Host "[PASS] 2. Dirty world explore blocked with strong warning" -ForegroundColor Green

    # 3. Cancel pending explore
    $mark = [math]::Max(0, (Read-LogLines).Length - 1)
    $proc.StandardInput.WriteLine('stresstest cancel')
    $proc.StandardInput.Flush()
    $r3 = Wait-ForLog '已取消在旧图上启动 explore' 15 $mark
    if (-not $r3.Ok) { throw "Case 3 (cancel) failed: $($r3.Reason)" }
    Write-Host "[PASS] 3. Cancel pending explore OK" -ForegroundColor Green

    # 4. Trigger again & confirm
    $mark = [math]::Max(0, (Read-LogLines).Length - 1)
    $proc.StandardInput.WriteLine('stresstest start 2 2 2 5 4')
    $proc.StandardInput.Flush()
    if (-not (Wait-ForLog '强烈警告：未清空地图' 20 $mark).Ok) { throw "Case 4a failed" }
    $mark = [math]::Max(0, (Read-LogLines).Length - 1)
    $proc.StandardInput.WriteLine('stresstest confirm')
    $proc.StandardInput.Flush()
    if (-not (Wait-ForLog 'StressBench 压测完成' 90 $mark).Ok) { throw "Case 4b (confirm explore) failed" }
    Write-Host "[PASS] 4. Second-confirm explore on dirty world OK" -ForegroundColor Green

    # 5. Idle on dirty world -> starts immediately
    $mark = [math]::Max(0, (Read-LogLines).Length - 1)
    $proc.StandardInput.WriteLine('stresstest mode idle')
    $proc.StandardInput.WriteLine('stresstest start 2 2 2 5 4')
    $proc.StandardInput.Flush()
    if (-not (Wait-ForLog 'StressBench 压测完成' 90 $mark).Ok) { throw "Case 5 (idle) failed" }
    Write-Host "[PASS] 5. Idle on dirty world starts directly OK" -ForegroundColor Green

    $proc.StandardInput.WriteLine('stop')
    $proc.StandardInput.Flush()
    if (-not $proc.WaitForExit(180000)) { throw '测试服未按时退出。' }
    if ($proc.ExitCode -ne 0) { throw "测试服退出码 $($proc.ExitCode)" }
    $tables = @(Get-ChildItem -LiteralPath $reportDir -Filter 'stress_results_*.csv' | Sort-Object Name)
    $reports = @(Get-ChildItem -LiteralPath $reportDir -Filter 'stress_report_*.md' | Sort-Object Name)
    if ($tables.Count -ne 3 -or $reports.Count -ne 3) { throw '应生成三组 CSV 和 Markdown 报告。' }
    foreach ($i in 0..2) {
        $rows = @(Import-Csv -LiteralPath $tables[$i].FullName -Encoding UTF8)
        $report = Get-Content -LiteralPath $reports[$i].FullName -Raw -Encoding UTF8
        $mode = @('explore','explore','idle')[$i]
        $map = @('空白新图','旧图强制跑图','稳态定居测试')[$i]
        if ($rows.Count -ne 1 -or $rows[0].'实际假人数' -ne '2' -or $rows[0].'测试模式' -ne $mode -or
            $rows[0].'完整采样' -ne 'true' -or [int]$rows[0].'最低假人数' -ne 2 -or
            [int]$rows[0].'采样Tick数' -lt 2 -or [int]$rows[0].'间隔样本数' -ne ([int]$rows[0].'采样Tick数' - 1) -or
            ($mode -eq 'explore' -and ([int]$rows[0].'步行假人数' -ne 2 -or [int]$rows[0].'位移达标人数' -lt 1)) -or
            ($mode -eq 'idle' -and [int]$rows[0].'步行假人数' -ne 0) -or
            $report.Contains('真人折算') -or $report.Contains('Tick间任务') -or !$report.Contains($map) -or !$report.Contains($tables[$i].Name)) {
            throw "报告内容异常: $($tables[$i].Name)"
        }
    }
    Write-Host '[CHECK] 3 CSV/Markdown report pairs verified'
    Write-Host "[DONE] ExitCode=$($proc.ExitCode)" -ForegroundColor Cyan
}
finally {
    if ($started -and -not $proc.HasExited) {
        try {
            $proc.StandardInput.WriteLine('stop')
            $proc.StandardInput.Flush()
        } catch {}
        if (-not $proc.WaitForExit(120000)) {
            Write-Warning "测试服仍在运行，PID $($proc.Id)。请检查测试服日志与保存进度。"
        }
    }
    $proc.Dispose()
    [System.IO.File]::WriteAllBytes($jvmArgsFile, $origJvmBytes)
}
