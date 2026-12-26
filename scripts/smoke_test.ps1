param(
    [string]$ServerDir = '',
    [string]$JarPath = '',
    [switch]$Extended,
    [ValidateRange(0,200)][int]$ClusterMax = 0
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
if ($ClusterMax -gt 0) {
    $maxPlayers = [int][regex]::Match($settings, '(?m)^max-players=(\d+)\s*$').Groups[1].Value
    if ($ClusterMax -lt 20 -or $ClusterMax -gt $maxPlayers) { throw '请将 ClusterMax 设为 20 到测试服 max-players 之间。' }
}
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
$configFile = Join-Path $ServerDir 'config\stressbench.toml'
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
        Start-Sleep -Milliseconds 400
    }
    return @{ Ok = $false; Reason = "Timeout ${timeoutSec}s waiting for '$pattern'"; Line = $null }
}

function Send-TestCommand([string]$command) {
    $proc.StandardInput.WriteLine($command)
    $proc.StandardInput.Flush()
}

function Assert-TestLog([string]$pattern, [int]$mark, [int]$timeout = 45) {
    $result = Wait-ForLog $pattern $timeout $mark
    if (!$result.Ok) { throw "Expected '$pattern'. $($result.Reason)" }
    return $result
}

function Current-Mark() {
    return [math]::Max(0, (Read-LogLines).Length - 1)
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
    $mark = Current-Mark
    Send-TestCommand 'stresstest mode explore'
    Send-TestCommand 'stresstest start 2 2 2 5 4'
    Send-TestCommand 'stresstest status'
    if (-not (Wait-ForLog '实时状态.*准备假人' 20 $mark).Ok) { throw '启动后无法在假人准备阶段响应 status' }
    $r1 = Wait-ForLog 'StressBench 压测完成' 150 $mark
    if (-not $r1.Ok) { throw "Case 1 (fresh explore) failed: $($r1.Reason)" }
    Write-Host "[PASS] 1. Fresh world explore completed" -ForegroundColor Green

    # 2. Dirty world explore -> blocked with warning
    $mark = Current-Mark
    Send-TestCommand 'stresstest start 2 2 2 5 4'
    $r2 = Wait-ForLog '强烈警告：未清空地图' 20 $mark
    if (-not $r2.Ok) { throw "Case 2 (dirty explore block) failed: $($r2.Reason)" }
    Write-Host "[PASS] 2. Dirty world explore blocked with strong warning" -ForegroundColor Green

    # 3. Cancel pending explore
    $mark = Current-Mark
    Send-TestCommand 'stresstest cancel'
    $r3 = Wait-ForLog '已取消在旧图上启动 explore' 15 $mark
    if (-not $r3.Ok) { throw "Case 3 (cancel) failed: $($r3.Reason)" }
    Write-Host "[PASS] 3. Cancel pending explore OK" -ForegroundColor Green

    # 4. Trigger again & confirm
    $mark = Current-Mark
    Send-TestCommand 'stresstest start 2 2 2 5 4'
    if (-not (Wait-ForLog '强烈警告：未清空地图' 20 $mark).Ok) { throw "Case 4a failed" }
    $mark = Current-Mark
    Send-TestCommand 'stresstest confirm'
    if (-not (Wait-ForLog 'StressBench 压测完成' 90 $mark).Ok) { throw "Case 4b (confirm explore) failed" }
    Write-Host "[PASS] 4. Second-confirm explore on dirty world OK" -ForegroundColor Green

    # 5. Idle on dirty world -> starts immediately
    $mark = Current-Mark
    Send-TestCommand 'stresstest mode idle'
    Send-TestCommand 'stresstest start 2 2 2 5 4'
    if (-not (Wait-ForLog 'StressBench 压测完成' 90 $mark).Ok) { throw "Case 5 (idle) failed" }
    Write-Host "[PASS] 5. Idle on dirty world starts directly OK" -ForegroundColor Green

    if ($Extended) {
        # 6. Cancel pending chunk requests and remove existing bots
        $mark = Current-Mark
        Send-TestCommand 'stresstest start 8 1 8 5 4'
        Assert-TestLog 'sb_bot_\d+ joined the game' $mark | Out-Null
        Send-TestCommand 'stresstest stop'
        Assert-TestLog '准备中止' $mark | Out-Null
        Assert-TestLog 'StressBench 压测完成' $mark | Out-Null
        $mark = Current-Mark
        Start-Sleep -Seconds 2
        Send-TestCommand 'stresstest status'
        Assert-TestLog '在线: 0假人' $mark | Out-Null
        if ((Read-LogLines | Select-Object -Skip $mark) -match 'sb_bot_\d+ joined the game') { throw 'Late login after cancellation' }
        Write-Host '[PASS] 6. Cancel pending chunk requests and remove existing bots' -ForegroundColor Green

        # 7. Overload pause (15 TPS) and continue to next tier
        $mark = Current-Mark
        Send-TestCommand 'stresstest mode cluster'
        Send-TestCommand 'tick rate 15'
        Send-TestCommand 'stresstest start 2 2 4 6 3'
        Assert-TestLog '过载警告 .*压测已暂停' $mark | Out-Null
        Send-TestCommand 'tick rate 20'
        Send-TestCommand 'stresstest continue'
        Assert-TestLog '已确认继续压测' $mark | Out-Null
        Assert-TestLog '已完成全部设定档位.*已清理 4 个假人' $mark 60 | Out-Null
        Write-Host '[PASS] 7. Overload pause (15 TPS) and continue to next tier' -ForegroundColor Green

        # 8. Emergency stop during sampling (5 TPS)
        $mark = Current-Mark
        Send-TestCommand 'stresstest start 2 2 4 30 3'
        Assert-TestLog '正式采样' $mark | Out-Null
        Send-TestCommand 'tick rate 5'
        Assert-TestLog '采样阶段触发紧急熔断.*已清理 2 个假人' $mark 22 | Out-Null
        Send-TestCommand 'tick rate 20'
        Write-Host '[PASS] 8. Emergency stop during sampling, before planned end' -ForegroundColor Green

        # 9. Reuse controller and confirm mixed scenario after emergency
        $mark = Current-Mark
        Send-TestCommand 'stresstest mode mixed'
        Send-TestCommand 'stresstest start 4 1 4 5 3'
        Assert-TestLog '强烈警告：未清空地图' $mark | Out-Null
        Send-TestCommand 'stresstest confirm'
        Assert-TestLog '已完成全部设定档位.*已清理 4 个假人' $mark 150 | Out-Null
        Write-Host '[PASS] 9. Reuse controller and confirm mixed scenario after emergency' -ForegroundColor Green

        # --- StressBench 1.2.0 Regression Cases ---

        # 10. Issue 1: startBots > maxBots directly rejected with zero bots joined
        $mark = Current-Mark
        Send-TestCommand 'stresstest start 3 1 1 5 3'
        Assert-TestLog '起始假人数 \(3\) 不能大于上限假人数 \(1\)' $mark 15 | Out-Null
        Send-TestCommand 'list'
        Assert-TestLog 'There are 0 of a max' $mark 15 | Out-Null
        Write-Host '[PASS] 10. Invalid bot limit (3 > 1) directly rejected with 0 bots' -ForegroundColor Green

        # 11. Issue 4 & 6: Config typo rejected with line/suggestion + hot config edit applies 3s warmup on first start
        $badCfg = @"
[default_ladder]
default_start_bots = 1
default_max_bot = 2
default_mode = "cluser"
"@
        [System.IO.File]::WriteAllText($configFile, $badCfg, [System.Text.UTF8Encoding]::new($false))
        $mark = Current-Mark
        Send-TestCommand 'stresstest reload'
        Assert-TestLog 'default_max_bot.*default_max_bots' $mark 15 | Out-Null
        Assert-TestLog 'cluser.*cluster' $mark 15 | Out-Null
        $mark = Current-Mark
        Send-TestCommand 'stresstest start'
        Assert-TestLog '校验失败' $mark 15 | Out-Null

        # Now write valid config with default_warmup_seconds = 3 WITHOUT running reload -> first 4-arg start uses 3s!
        $goodCfg = @"
[general]
language = "zh_cn"
allow_exceed_max_players = false

[default_ladder]
default_start_bots = 1
default_step_bots = 1
default_max_bots = 1
default_hold_seconds = 5
default_warmup_seconds = 3
default_mode = "explore"
samples_per_tier = 1

[placement]
preload_concurrency = 2
preload_timeout_seconds = 90

[overload_policy]
default_auto_stop_consecutive_overloads = 2
custom_pause_on_overload = true
custom_confirm_timeout_seconds = 0
"@
        [System.IO.File]::WriteAllText($configFile, $goodCfg, [System.Text.UTF8Encoding]::new($false))
        $mark = Current-Mark
        Send-TestCommand 'stresstest mode cluster'
        Send-TestCommand 'stresstest start 1 1 1 5'
        Assert-TestLog '每轮预热 3s \+ 采样 5s' $mark 20 | Out-Null
        Assert-TestLog 'StressBench 压测完成' $mark 60 | Out-Null
        Write-Host '[PASS] 11. Config typo diagnostics & first-start 3s warmup hot snapshot verified' -ForegroundColor Green

        # 12. Issue 3: Manual mode 'idle' respected by parameterless start & survives reload
        $mark = Current-Mark
        Send-TestCommand 'stresstest mode idle'
        Send-TestCommand 'stresstest reload'
        Assert-TestLog '仍保持手动指定场景.*idle' $mark 15 | Out-Null
        $mark = Current-Mark
        Send-TestCommand 'stresstest start'
        Assert-TestLog '模式: 分散驻留 \(idle\)' $mark 20 | Out-Null
        Assert-TestLog 'StressBench 压测完成' $mark 60 | Out-Null
        Write-Host '[PASS] 12. Manual mode idle respected by parameterless start and reload' -ForegroundColor Green

        # 13. Issue 5: Pending dirty confirmation visible in status & blocks silent replacement by second start
        $mark = Current-Mark
        Send-TestCommand 'stresstest mode explore'
        Send-TestCommand 'stresstest start 1 1 1 5 3'
        Assert-TestLog '待确认启动 · 计划 #' $mark 15 | Out-Null
        $mark = Current-Mark
        Send-TestCommand 'stresstest status'
        Assert-TestLog '待确认启动 #' $mark 15 | Out-Null
        $mark = Current-Mark
        Send-TestCommand 'stresstest start 2 1 2 5 3'
        Assert-TestLog '禁止静默覆盖' $mark 15 | Out-Null
        $mark = Current-Mark
        Send-TestCommand 'stresstest cancel'
        Assert-TestLog '已取消在旧图上启动 explore' $mark 15 | Out-Null
        Write-Host '[PASS] 13. Pending confirmation visible in status and blocks silent overwrite' -ForegroundColor Green

        # 14. Issue 7: 'no' during active HOLD sampling rejected; 'stop' produces partial report with 采样未完成
        $mark = Current-Mark
        Send-TestCommand 'stresstest mode cluster'
        Send-TestCommand 'stresstest start 2 1 2 12 3'
        Assert-TestLog '正式采样' $mark 30 | Out-Null
        Start-Sleep -Seconds 2
        $mark = Current-Mark
        Send-TestCommand 'stresstest no'
        Assert-TestLog 'no / cancel 仅用于取消待确认启动或过载暂停' $mark 15 | Out-Null
        $mark = Current-Mark
        Send-TestCommand 'stresstest stop'
        Assert-TestLog '采样未完成' $mark 20 | Out-Null
        Assert-TestLog '管理员手动停止' $mark 20 | Out-Null
        Assert-TestLog 'StressBench 压测完成' $mark 20 | Out-Null
        Write-Host '[PASS] 14. Active-sampling no rejected; manual stop logs partial Sampling Incomplete' -ForegroundColor Green

        # 15. Phase 2: Preview read-only, heavy & slot overlimit anti-bypass
        $mark = Current-Mark
        Send-TestCommand 'stresstest preview quick'
        Assert-TestLog '计划预览（只读' $mark 15 | Out-Null
        Assert-TestLog '2 → 4 → 6' $mark 15 | Out-Null
        Assert-TestLog 'stresstest start preview [0-9a-f-]{36}' $mark 15 | Out-Null
        $mark = Current-Mark
        Send-TestCommand 'stresstest heavy'
        Assert-TestLog '高负载预设' $mark 15 | Out-Null
        $mark = Current-Mark
        Send-TestCommand 'stresstest confirm'
        Assert-TestLog '包含高风险项.*普通确认不会绕过' $mark 15 | Out-Null
        Send-TestCommand 'stresstest cancel'
        Assert-TestLog '已取消待确认计划' $mark 15 | Out-Null
        Write-Host '[PASS] 15. Preview read-only and heavy/overlimit high-risk anti-bypass verified' -ForegroundColor Green

        # 16. Issue 2: Pause-phase 5s emergency cleanup even with custom_confirm_timeout_seconds = 0
        $mark = Current-Mark
        Send-TestCommand 'stresstest mode cluster'
        Send-TestCommand 'tick rate 15'
        Send-TestCommand 'stresstest start 1 1 2 5 3'
        Assert-TestLog '过载警告 — 压测已暂停' $mark 45 | Out-Null
        Assert-TestLog '当前仍保留在线假人: 1 人' $mark 15 | Out-Null
        $mark = Current-Mark
        Send-TestCommand 'tick rate 5'
        Assert-TestLog '过载暂停等待确认阶段触发紧急熔断.*已清理 1 个假人' $mark 25 | Out-Null
        Send-TestCommand 'tick rate 20'
        Start-Sleep -Seconds 2
        $mark = Current-Mark
        Send-TestCommand 'list'
        Assert-TestLog 'There are 0 of a max' $mark 15 | Out-Null
        Write-Host '[PASS] 16. Pause-phase 5s emergency cleanup (timeout=0) and tick recovery OK' -ForegroundColor Green

        # 17. Phase 3: Naming, last, history, compare (incl. path traversal block), and English mode run
        $mark = Current-Mark
        Send-TestCommand 'stresstest compare "../server.properties" 20261224_161227_012'
        Assert-TestLog '无效的报告编号' $mark 15 | Out-Null
        $mark = Current-Mark
        Send-TestCommand 'stresstest last'
        Assert-TestLog '最近一次 StressBench 报告' $mark 15 | Out-Null
        $mark = Current-Mark
        Send-TestCommand 'stresstest history'
        Assert-TestLog '历史压测记录' $mark 15 | Out-Null
        $mark = Current-Mark
        Send-TestCommand 'stresstest compare'
        Assert-TestLog '历史测试同档对比' $mark 15 | Out-Null

        # Switch to English, name a run, verify English output & report, then restore zh_cn
        $mark = Current-Mark
        Send-TestCommand 'stresstest lang en_us'
        Assert-TestLog 'Language switched to English' $mark 15 | Out-Null
        Send-TestCommand 'stresstest name smoke-en-v121'
        Assert-TestLog 'Test run name set to: smoke-en-v121' $mark 15 | Out-Null
        Send-TestCommand 'stresstest'
        Assert-TestLog 'StressBench 1\.2\.1 Console Menu' $mark 15 | Out-Null
        Send-TestCommand 'stresstest start 1 1 1 5 3'
        Assert-TestLog 'StressBench Benchmark Finished' $mark 60 | Out-Null
        Send-TestCommand 'stresstest lang zh_cn'
        Assert-TestLog '语言已切换为 简体中文' $mark 15 | Out-Null
        Write-Host '[PASS] 17. Naming, last/history/compare, path security, and English bilingual run OK' -ForegroundColor Green

        # --- StressBench 1.2.1 Regression Cases ---

        # 18. 1.2.1: Speed-adjusted 40 TPS uncapped, cross-phase 5s emergency guard, orphan HTML skip & report pagination
        $mark = Current-Mark
        Send-TestCommand 'stresstest mode cluster'
        Send-TestCommand 'tick rate 40'
        Send-TestCommand 'stresstest start 1 1 1 6 3'
        Assert-TestLog '调速实验' $mark 45 | Out-Null
        Assert-TestLog 'StressBench 压测完成' $mark 30 | Out-Null
        Send-TestCommand 'tick rate 20'

        # Cross-phase rolling 5s emergency guard: tick rate 5 from start across warmup (3s) -> hold
        $mark = Current-Mark
        Send-TestCommand 'tick rate 5'
        Send-TestCommand 'stresstest start 1 1 1 30 3'
        Assert-TestLog '阶段触发紧急熔断.*已清理 1 个假人' $mark 25 | Out-Null
        Send-TestCommand 'tick rate 20'

        # Orphan HTML must be skipped by last/history/compare, and report <id> 1 works
        $orphanHtml = Join-Path $reportDir 'stress_report_20990101_000001_000.html'
        [System.IO.File]::WriteAllText($orphanHtml, '<html><body>orphan</body></html>', [System.Text.UTF8Encoding]::new($false))
        $latestValidMeta = Get-ChildItem -LiteralPath $reportDir -Filter 'stress_meta_*.json' | Sort-Object Name -Descending | Select-Object -First 1
        $latestValidId = [regex]::Match($latestValidMeta.Name, 'stress_meta_(.+)\.json').Groups[1].Value
        $mark = Current-Mark
        Send-TestCommand 'stresstest last'
        Assert-TestLog ([regex]::Escape($latestValidId)) $mark 15 | Out-Null
        Assert-TestLog '已跳过 1 条损坏/孤立记录' $mark 15 | Out-Null
        $mark = Current-Mark
        Send-TestCommand "stresstest report $latestValidId 1"
        Assert-TestLog "报告 $([regex]::Escape($latestValidId))" $mark 15 | Out-Null
        Remove-Item -LiteralPath $orphanHtml -Force
        Write-Host '[PASS] 18. 1.2.1 speed-adjusted 40 TPS, cross-phase 5s guard, orphan HTML skip, and report paging OK' -ForegroundColor Green
    }

    if ($ClusterMax -gt 0) {
        $mark = Current-Mark
        Send-TestCommand 'stresstest mode cluster'
        Send-TestCommand "stresstest start 20 20 $ClusterMax 8 4"
        Assert-TestLog 'StressBench 压测完成|过载警告 .*压测已暂停' $mark 300 | Out-Null
        if ((Read-LogLines | Select-Object -Skip $mark) -match '过载警告 .*压测已暂停') {
            Send-TestCommand 'stresstest stop'
            Assert-TestLog 'StressBench 压测完成' $mark | Out-Null
            throw 'Cluster test paused on overload. Review the last valid tier.'
        }
        Assert-TestLog "已完成全部设定档位.*已清理 $ClusterMax 个假人" $mark 5 | Out-Null
        Send-TestCommand 'list'
        Assert-TestLog 'There are 0 of a max|Online Players \(0/' $mark | Out-Null
        Write-Host "[PASS] Cluster test up to $ClusterMax bots, all removed" -ForegroundColor Green
    }

    $mark = Current-Mark
    Send-TestCommand 'list'
    Assert-TestLog 'There are 0 of a max' $mark 15 | Out-Null
    Send-TestCommand 'stop'
    if (-not $proc.WaitForExit(180000)) { throw '测试服未按时退出。' }
    if ($proc.ExitCode -ne 0) { throw "测试服退出码 $($proc.ExitCode)" }

    $tables = @(Get-ChildItem -LiteralPath $reportDir -Filter 'stress_results_*.csv' | Sort-Object Name)
    $reports = @(Get-ChildItem -LiteralPath $reportDir -Filter 'stress_report_*.md' | Sort-Object Name)
    $htmls = @(Get-ChildItem -LiteralPath $reportDir -Filter 'stress_report_*.html' | Sort-Object Name)
    $metas = @(Get-ChildItem -LiteralPath $reportDir -Filter 'stress_meta_*.json' | Sort-Object Name)
    $expected = 3
    if ($Extended) { $expected += 11 } # 6,7,8,9 (4) + 11,12,14,16,17 (5) + 18a/18b (2) = 11 extended runs => 14 total
    if ($ClusterMax -gt 0) { $expected++ }
    if ($tables.Count -ne $expected -or $reports.Count -ne $expected -or $htmls.Count -ne $expected -or $metas.Count -ne $expected) {
        throw "应生成 $expected 组 CSV/MD/HTML/Meta 报告，实际 CSV=$($tables.Count) MD=$($reports.Count) HTML=$($htmls.Count) META=$($metas.Count)。"
    }

    # Verify every generated HTML is offline (zero http:// or https://) and every CSV has 55 columns
    for ($k = 0; $k -lt $expected; $k++) {
        $csvHeader = (Get-Content -LiteralPath $tables[$k].FullName -TotalCount 1 -Encoding UTF8)
        if ($csvHeader.Split(',').Count -ne 55) { throw "CSV 列数不是 55: $($tables[$k].Name)" }
        $htmlText = Get-Content -LiteralPath $htmls[$k].FullName -Raw -Encoding UTF8
        if ($htmlText -match 'https?://') { throw "HTML 包含外部 URL: $($htmls[$k].Name)" }
        $metaText = Get-Content -LiteralPath $metas[$k].FullName -Raw -Encoding UTF8
        if (!$metaText.Contains('"schemaVersion": "1.2.1"')) { throw "Meta 缺少 schemaVersion 1.2.1: $($metas[$k].Name)" }
    }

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
            !$report.Contains('最长单次处理') -or $report.Contains('真人折算') -or $report.Contains('Tick间任务') -or !$report.Contains($map) -or !$report.Contains($tables[$i].Name)) {
            throw "报告内容异常: $($tables[$i].Name)"
        }
    }
    if ($Extended) {
        $cancel = @(Import-Csv -LiteralPath $tables[3].FullName -Encoding UTF8)
        $resume = @(Import-Csv -LiteralPath $tables[4].FullName -Encoding UTF8)
        $cut = @(Import-Csv -LiteralPath $tables[5].FullName -Encoding UTF8)
        $mixed = @(Import-Csv -LiteralPath $tables[6].FullName -Encoding UTF8)
        $hot3s = Get-Content -LiteralPath $reports[7].FullName -Raw -Encoding UTF8
        $idleDef = @(Import-Csv -LiteralPath $tables[8].FullName -Encoding UTF8)
        $partialStop = @(Import-Csv -LiteralPath $tables[9].FullName -Encoding UTF8)
        $pauseEmergMd = Get-Content -LiteralPath $reports[10].FullName -Raw -Encoding UTF8
        $enMd = Get-Content -LiteralPath $reports[11].FullName -Raw -Encoding UTF8
        $enHtml = Get-Content -LiteralPath $htmls[11].FullName -Raw -Encoding UTF8
        $speed40Rows = @(Import-Csv -LiteralPath $tables[12].FullName -Encoding UTF8)
        $speed40Meta = Get-Content -LiteralPath $metas[12].FullName -Raw -Encoding UTF8
        $crossPhaseMeta = Get-Content -LiteralPath $metas[13].FullName -Raw -Encoding UTF8

        if ($cancel.Count -ne 0 -or !(Get-Content $reports[3].FullName -Raw -Encoding UTF8).Contains('中断') -or
            $resume.Count -ne 2 -or $resume[1].'实际假人数' -ne '4' -or
            $cut.Count -ne 1 -or $cut[0].'完整采样' -ne 'false' -or [double]$cut[0].'采样秒数' -ge 18 -or
            $mixed.Count -ne 1 -or $mixed[0].'测试模式' -ne 'mixed' -or $mixed[0].'步行假人数' -ne '2') {
            throw '扩展回归测试 (Cases 6-9) 报告不符合预期。'
        }
        if (!$hot3s.Contains('预热 `3s`') -or
            $idleDef.Count -ne 1 -or $idleDef[0].'测试模式' -ne 'idle' -or
            $partialStop.Count -ne 1 -or $partialStop[0].'完整采样' -ne 'false' -or $partialStop[0].'本轮评级' -ne '采样未完成' -or
            !$pauseEmergMd.Contains('过载暂停等待确认阶段触发紧急熔断') -or
            !$enMd.Contains('Server Stress Report') -or !$enMd.Contains('smoke-en-v121') -or !$enHtml.Contains('<html lang="en">')) {
            throw 'StressBench 1.2.0 新增扩展报告 (Cases 11-17) 不符合预期。'
        }
        if ($speed40Rows.Count -ne 1 -or [double]$speed40Rows[0].'平均TPS' -le 25.0 -or
            !$speed40Meta.Contains('"speedAdjusted": true') -or !$speed40Meta.Contains('"verifiedOptimalBots": 0') -or
            !$crossPhaseMeta.Contains('"stopKind": "EMERGENCY_GUARD"')) {
            throw 'StressBench 1.2.1 扩展报告 (Case 18) 不符合预期。'
        }
    }
    if ($ClusterMax -gt 0) {
        $rows = @(Import-Csv -LiteralPath $tables[-1].FullName -Encoding UTF8)
        if ($rows.Count -ne [math]::Ceiling($ClusterMax / 20.0)) { throw '聚集测试档位缺失。' }
        foreach ($row in $rows) {
            if ($row.'最低假人数' -ne $row.'目标假人数' -or $row.'完整采样' -ne 'true') { throw '聚集采样不完整。' }
        }
    }
    Write-Host "[CHECK] $expected CSV/MD/HTML/Meta report sets verified"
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
