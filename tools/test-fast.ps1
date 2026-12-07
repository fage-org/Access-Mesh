<#
.SYNOPSIS
    AccessMesh 分级快速测试入口（本地开发与提交前验证替代完整全量）。

.DESCRIPTION
    提供四档执行模式，并支持一键启停测试专用常驻 PG/Redis 容器（独立端口 55432/56379，不触碰开发库）：
      - unit      : 仅全仓非容器单测与架构测试（跳过 Testcontainers 与 E2E）
      - affected  : 按 git 变更自动选择受影响模块/测试类（DDL 变更自动强制纳入 Flyway/Schema PG 验收；
                     未映射到任何测试步骤的变更会告警并回退 unit 兜底，不会静默零测试通过）
      - standard  : 全仓单测 + 常规 PG/Redis 容器测试（跳过 E2E 与 heavy）
      - full      : 完整全量回归（mvn test -T 1C，含 heavy 与 E2E）

.EXAMPLE
    pwsh -File tools/test-fast.ps1 -Mode unit
    pwsh -File tools/test-fast.ps1 -Mode affected
    pwsh -File tools/test-fast.ps1 -Mode standard -UseLocalInfra -Forks 3
    pwsh -File tools/test-fast.ps1 -Mode full -UseLocalInfra
    pwsh -File tools/test-fast.ps1 -InfraAction up
#>
[CmdletBinding()]
param(
    [ValidateSet('unit', 'affected', 'standard', 'full')]
    [string] $Mode = 'affected',

    [ValidateSet('none', 'up', 'down', 'status')]
    [string] $InfraAction = 'none',

    [switch] $UseLocalInfra,

    [ValidateRange(1, 4)]
    [int] $Forks = 2,

    [ValidateRange(1, 3)]
    [int] $E2eForks = 3,

    [string] $BaseRef = '',

    [switch] $IncludeE2E,

    [switch] $DryRun
)

$ErrorActionPreference = 'Stop'
$workspaceRoot = (Resolve-Path -LiteralPath (Join-Path $PSScriptRoot '..')).Path

$pgContainerName = 'accessmesh-test-pg'
$redisContainerName = 'accessmesh-test-redis'
$pgPort = 55432
$redisPort = 56379

function Invoke-InfraAction {
    param([string] $Action)

    switch ($Action) {
        'status' {
            Write-Host '=== 本地测试专用基础设施状态 ==='
            docker ps -a --filter "name=^/$pgContainerName$" --filter "name=^/$redisContainerName$" `
                --format "table {{.Names}}\t{{.Image}}\t{{.Status}}\t{{.Ports}}"
        }
        'down' {
            Write-Host "停止并移除测试专用容器：$pgContainerName, $redisContainerName ..."
            docker rm -f $pgContainerName $redisContainerName 2>$null | Out-Null
            Write-Host '已完成。'
        }
        'up' {
            Ensure-LocalTestInfra
        }
    }
}

function Ensure-LocalTestInfra {
    $pgRunning = (docker ps --filter "name=^/$pgContainerName$" --filter "status=running" --format "{{.Names}}" 2>$null)
    if ($pgRunning -ne $pgContainerName) {
        $pgExists = (docker ps -a --filter "name=^/$pgContainerName$" --format "{{.Names}}" 2>$null)
        if ($pgExists -eq $pgContainerName) {
            Write-Host "启动已有测试 PG 容器 $pgContainerName (127.0.0.1:$pgPort)..."
            docker start $pgContainerName | Out-Null
        } else {
            Write-Host "创建测试专用常驻 PG 容器 $pgContainerName (127.0.0.1:$pgPort, fsync=off)..."
            docker run -d --name $pgContainerName `
                -p "127.0.0.1:${pgPort}:5432" `
                -e POSTGRES_DB=it_hub `
                -e POSTGRES_USER=perm `
                -e POSTGRES_PASSWORD=perm `
                postgres:16-alpine `
                postgres -c fsync=off -c synchronous_commit=off -c full_page_writes=off -c max_connections=300 | Out-Null
        }
        $ready = $false
        for ($i = 0; $i -lt 30; $i++) {
            docker exec $pgContainerName pg_isready -U perm -d it_hub 2>$null | Out-Null
            if ($LASTEXITCODE -eq 0) { $ready = $true; break }
            Start-Sleep -Milliseconds 500
        }
        if (-not $ready) { throw "测试 PG 容器 $pgContainerName 在 15 秒内未就绪。" }
    }

    $redisRunning = (docker ps --filter "name=^/$redisContainerName$" --filter "status=running" --format "{{.Names}}" 2>$null)
    if ($redisRunning -ne $redisContainerName) {
        $redisExists = (docker ps -a --filter "name=^/$redisContainerName$" --format "{{.Names}}" 2>$null)
        if ($redisExists -eq $redisContainerName) {
            Write-Host "启动已有测试 Redis 容器 $redisContainerName (127.0.0.1:$redisPort)..."
            docker start $redisContainerName | Out-Null
        } else {
            Write-Host "创建测试专用常驻 Redis 容器 $redisContainerName (127.0.0.1:$redisPort, databases=64)..."
            docker run -d --name $redisContainerName `
                -p "127.0.0.1:${redisPort}:6379" `
                redis:7-alpine `
                redis-server --requirepass accessmesh-test --databases 64 | Out-Null
        }
        $ready = $false
        for ($i = 0; $i -lt 20; $i++) {
            $pong = docker exec $redisContainerName redis-cli -a accessmesh-test --no-auth-warning ping 2>$null
            if ($pong -eq 'PONG') { $ready = $true; break }
            Start-Sleep -Milliseconds 300
        }
        if (-not $ready) { throw "测试 Redis 容器 $redisContainerName 在 6 秒内未就绪。" }
    }
    Write-Host "本地测试基础设施就绪：PG=127.0.0.1:$pgPort, Redis=127.0.0.1:$redisPort"
}

function Assert-Port9100Free {
    try {
        $listeners = Get-NetTCPConnection -LocalPort 9100 -State Listen -ErrorAction SilentlyContinue
        if ($listeners) {
            throw '检测到本机 9100 端口被占用（可能是 dev 版 access-service）。DualInstanceContainerTest 需要真实端口，请先停掉本机 9100 服务后再运行容器测试。'
        }
    } catch {
        if ($_.Exception.Message -like '*9100*') { throw }
    }
}

function Get-ChangedFiles {
    param([string] $Ref)
    $files = New-Object System.Collections.Generic.HashSet[string]([StringComparer]::OrdinalIgnoreCase)
    foreach ($line in (git status --porcelain)) {
        if ([string]::IsNullOrWhiteSpace($line) -or $line.Length -lt 4) { continue }
        $path = $line.Substring(3).Trim()
        if ($path -match ' -> (.+)$') { $path = $Matches[1].Trim() }
        $path = $path.Trim('"').Replace('\', '/')
        if ($path) { [void]$files.Add($path) }
    }
    if (-not [string]::IsNullOrWhiteSpace($Ref)) {
        foreach ($line in (git diff --name-only "$Ref...HEAD")) {
            $p = $line.Trim().Replace('\', '/')
            if ($p) { [void]$files.Add($p) }
        }
    }
    return @($files)
}

function Resolve-AffectedPlan {
    param([string[]] $Changed)

    $plan = [ordered]@{
        Modules         = New-Object System.Collections.Generic.HashSet[string]
        AccessPgTests   = New-Object System.Collections.Generic.HashSet[string]
        ExamplePgTests  = New-Object System.Collections.Generic.HashSet[string]
        RunAllAccessPg  = $false
        RunAllExamplePg = $false
        RunE2E          = $false
        FrontendTouched = $false
        DocsOnly        = $true
        Unmapped        = New-Object System.Collections.Generic.HashSet[string]
    }

    foreach ($p in $Changed) {
        if ($p -match '^frontend/') { $plan.FrontendTouched = $true; $plan.DocsOnly = $false; continue }
        if ($p -match '^(docs/|AGENTS\.md|\.claude/|\.agents/|README\.md)') {
            if ($p -eq 'docs/design/schema/example-service.sql') {
                $plan.DocsOnly = $false
                [void]$plan.Modules.Add('example-service')
                [void]$plan.ExamplePgTests.Add('ExampleSchemaPgIT')
            }
            continue
        }
        $plan.DocsOnly = $false

        if ($p -match '^pom\.xml$|^test-support/') {
            foreach ($m in @('common', 'perm-sdk', 'gateway', 'access-service', 'example-service')) {
                [void]$plan.Modules.Add($m)
            }
            $plan.RunAllAccessPg = $true
            continue
        }
        if ($p -match '^common/') {
            foreach ($m in @('common', 'gateway', 'access-service', 'example-service')) { [void]$plan.Modules.Add($m) }
            continue
        }
        if ($p -match '^perm-sdk/') {
            foreach ($m in @('perm-sdk', 'sdk-host-probe', 'sdk-host-probe-log4j2', 'gateway', 'access-service', 'example-service')) {
                [void]$plan.Modules.Add($m)
            }
            continue
        }
        if ($p -match '^sdk-host-probe-log4j2/') { [void]$plan.Modules.Add('sdk-host-probe-log4j2'); continue }
        if ($p -match '^sdk-host-probe/') { [void]$plan.Modules.Add('sdk-host-probe'); continue }
        if ($p -match '^gateway/') { [void]$plan.Modules.Add('gateway'); continue }
        if ($p -match '^e2e/') { $plan.RunE2E = $true; continue }
        if ($p -match '^example-service/') {
            [void]$plan.Modules.Add('example-service')
            if ($p -match 'src/test/.*/([^/]+PgIT)\.java$') {
                [void]$plan.ExamplePgTests.Add($Matches[1])
            } else {
                $plan.RunAllExamplePg = $true
            }
            continue
        }
        if ($p -match '^access-service/') {
            [void]$plan.Modules.Add('access-service')
            if ($p -match 'db/migration/V\d+.*\.sql$') {
                [void]$plan.AccessPgTests.Add('AccessServiceSchemaPostgresTest')
                [void]$plan.AccessPgTests.Add('FlywayEmptyDatabaseBootPgIT')
            } elseif ($p -match 'src/test/.*/([^/]+(?:PgIT|PostgresIT|PostgresTest|ContainerTest|RedisIT|SqlIT))\.java$') {
                [void]$plan.AccessPgTests.Add($Matches[1])
            } elseif ($p -match 'src/main/java/cn/ac/fage/accessmesh/access/([^/]+)/') {
                $pkg = $Matches[1]
                $pkgTests = Get-ChildItem -Path (Join-Path $workspaceRoot "access-service\src\test\java\cn\ac\fage\accessmesh\access\$pkg") `
                    -Recurse -Filter "*.java" -ErrorAction SilentlyContinue |
                    Where-Object { (Get-Content $_.FullName -Raw) -match '@Tag\("testcontainers"\)|extends SharedPgItBase' -and (Get-Content $_.FullName -Raw) -notmatch 'testcontainers-heavy' }
                foreach ($t in $pkgTests) { [void]$plan.AccessPgTests.Add($t.BaseName) }
                if ($pkgTests.Count -eq 0) {
                    $plan.RunAllAccessPg = $true
                }
            } elseif ($p -match 'src/main/resources/mapper/([^/]+)/') {
                $pkg = $Matches[1]
                [void]$plan.AccessPgTests.Add('QueryMapperPgIT')
                $pkgTests = Get-ChildItem -Path (Join-Path $workspaceRoot "access-service\src\test\java\cn\ac\fage\accessmesh\access\$pkg") `
                    -Recurse -Filter "*.java" -ErrorAction SilentlyContinue |
                    Where-Object { (Get-Content $_.FullName -Raw) -match '@Tag\("testcontainers"\)|extends SharedPgItBase' -and (Get-Content $_.FullName -Raw) -notmatch 'testcontainers-heavy' }
                foreach ($t in $pkgTests) { [void]$plan.AccessPgTests.Add($t.BaseName) }
            }
            continue
        }
        # 走到这里说明路径不属于上面任何分支（如 .github/、tools/、CHANGELOG.md、根目录文件）：
        # 无法判断受影响的测试范围，登记后由调用方告警并兜底，不得静默零测试通过
        [void]$plan.Unmapped.Add($p)
    }

    if ($IncludeE2E) { $plan.RunE2E = $true }
    return $plan
}

function Invoke-MavenStep {
    param(
        [string] $Label,
        [string[]] $Arguments,
        [string] $LogPath
    )
    $cmdDisplay = "mvn " + ($Arguments -join ' ')
    Write-Host "`n>>> [$Label] $cmdDisplay"
    if ($DryRun) { return 0 }

    $sw = [System.Diagnostics.Stopwatch]::StartNew()
    $prevPref = $ErrorActionPreference
    $ErrorActionPreference = 'Continue'
    try {
        & mvn @Arguments 2>&1 | ForEach-Object { "$_" } | Tee-Object -FilePath $LogPath -Append | Out-Null
        $exit = $LASTEXITCODE
    } finally {
        $ErrorActionPreference = $prevPref
    }
    $sw.Stop()

    $results = Select-String -Path $LogPath -Pattern 'Tests run: \d+, Failures: \d+, Errors: \d+, Skipped: \d+$'
    $totalRuns = 0; $totalFail = 0; $totalErr = 0; $totalSkip = 0
    foreach ($r in $results) {
        if ($r.Line -match 'Tests run: (\d+), Failures: (\d+), Errors: (\d+), Skipped: (\d+)') {
            $totalRuns += [int]$Matches[1]
            $totalFail += [int]$Matches[2]
            $totalErr  += [int]$Matches[3]
            $totalSkip += [int]$Matches[4]
        }
    }
    $status = if ($exit -eq 0) { 'PASS' } else { 'FAIL' }
    Write-Host ("<<< [$Label] {0} | 耗时 {1:N1}s | 用例 {2} / 失败 {3} / 错误 {4} / 跳过 {5}" -f `
        $status, $sw.Elapsed.TotalSeconds, $totalRuns, $totalFail, $totalErr, $totalSkip)
    if ($totalSkip -gt 0) {
        Write-Warning "检测到 Skipped=$totalSkip！按项目测试纪律，容器跳过不可计为通过，请检查日志：$LogPath"
    }
    if ($exit -ne 0) {
        Write-Host "--- 失败日志尾部（$LogPath）---"
        Get-Content $LogPath | Select-Object -Last 35 | ForEach-Object { Write-Host $_ }
    }
    return $exit
}

Push-Location $workspaceRoot
try {
    if ($InfraAction -ne 'none') {
        Invoke-InfraAction -Action $InfraAction
        return
    }

    $logDir = Join-Path $workspaceRoot '.tmp\test-fast'
    New-Item -ItemType Directory -Force -Path $logDir | Out-Null
    $stamp = Get-Date -Format 'yyyyMMdd-HHmmss'
    $logFile = Join-Path $logDir "$stamp-$Mode.log"

    $commonInfraArgs = @("-Dit.forkCount=$Forks", "-De2e.forkCount=$E2eForks")
    if ($UseLocalInfra) {
        if (-not $DryRun) { Ensure-LocalTestInfra }
        $commonInfraArgs += @(
            '-Dtest.useLocalInfra=true',
            "-Dtest.local.pg.port=$pgPort",
            "-Dtest.local.redis.port=$redisPort"
        )
    }

    $overallSw = [System.Diagnostics.Stopwatch]::StartNew()
    $exitCode = 0

    switch ($Mode) {
        'unit' {
            $exitCode = Invoke-MavenStep -Label '全仓非容器单测' `
                -Arguments @('test', '-T', '1C', '-DskipTestcontainers=true', '-DskipE2E=true') `
                -LogPath $logFile
        }
        'standard' {
            if (-not $DryRun) { Assert-Port9100Free }
            $args = @('test', '-T', '1C', '-DskipE2E=true', '-DskipHeavyIT=true') + $commonInfraArgs
            $exitCode = Invoke-MavenStep -Label '全仓单测 + 常规容器测试' -Arguments $args -LogPath $logFile
        }
        'full' {
            if (-not $DryRun) { Assert-Port9100Free }
            $args = @('test', '-T', '1C') + $commonInfraArgs
            $exitCode = Invoke-MavenStep -Label '完整全量回归（含 Heavy 与 E2E）' -Arguments $args -LogPath $logFile
        }
        'affected' {
            $changed = Get-ChangedFiles -Ref $BaseRef
            Write-Host ("检测到变更文件：{0} 个" -f $changed.Count)
            $plan = Resolve-AffectedPlan -Changed $changed

            if ($plan.FrontendTouched) {
                Write-Host '提示：检测到 frontend/ 变更，前端验证请单独在 frontend 目录运行 pnpm test:run / pnpm typecheck / pnpm build。'
            }
            $hasBackendStep = ($plan.Modules.Count -gt 0 -or $plan.RunAllAccessPg -or $plan.AccessPgTests.Count -gt 0 -or $plan.RunAllExamplePg -or $plan.ExamplePgTests.Count -gt 0 -or $plan.RunE2E)
            if ($plan.Unmapped.Count -gt 0) {
                $unmappedList = ($plan.Unmapped | Sort-Object) -join ', '
                Write-Warning ("有 {0} 个变更文件未映射到任何测试步骤，无法判断受影响的测试范围：{1}" -f $plan.Unmapped.Count, $unmappedList)
            }
            if ($changed.Count -eq 0 -or -not $hasBackendStep) {
                Write-Host '未检测到可映射到测试步骤的后端源码/测试变更，自动执行快速单测兜底（unit 模式）。'
                $exitCode = Invoke-MavenStep -Label '全仓非容器单测' `
                    -Arguments @('test', '-T', '1C', '-DskipTestcontainers=true', '-DskipE2E=true') `
                    -LogPath $logFile
                break
            }

            if ($plan.Modules.Count -gt 0) {
                $modList = ($plan.Modules | Sort-Object) -join ','
                $unitArgs = @('test', '-T', '1C', '-pl', $modList, '-am', '-DskipTestcontainers=true', '-DskipE2E=true')
                $exitCode = Invoke-MavenStep -Label "受影响模块单测 ($modList)" -Arguments $unitArgs -LogPath $logFile
                if ($exitCode -ne 0) { break }
            }

            if ($plan.RunAllAccessPg) {
                if (-not $DryRun) { Assert-Port9100Free }
                $pgArgs = @('test', '-pl', 'access-service', '-DskipHeavyIT=true') + $commonInfraArgs
                $exitCode = Invoke-MavenStep -Label 'access-service 全量单测 + 常规容器测试' -Arguments $pgArgs -LogPath $logFile
                if ($exitCode -ne 0) { break }
            } elseif ($plan.AccessPgTests.Count -gt 0) {
                $testCsv = ($plan.AccessPgTests | Sort-Object) -join ','
                if ($testCsv -match 'DualInstanceContainerTest' -and -not $DryRun) { Assert-Port9100Free }
                $pgArgs = @('test', '-pl', 'access-service', "-Dtest=$testCsv", '-Dsurefire.failIfNoSpecifiedTests=false') + $commonInfraArgs
                $exitCode = Invoke-MavenStep -Label "access-service 定向容器测试 ($($plan.AccessPgTests.Count) 类)" -Arguments $pgArgs -LogPath $logFile
                if ($exitCode -ne 0) { break }
            }

            if ($plan.RunAllExamplePg) {
                $exArgs = @('test', '-pl', 'example-service') + $commonInfraArgs
                $exitCode = Invoke-MavenStep -Label 'example-service 容器测试' -Arguments $exArgs -LogPath $logFile
                if ($exitCode -ne 0) { break }
            } elseif ($plan.ExamplePgTests.Count -gt 0) {
                $exCsv = ($plan.ExamplePgTests | Sort-Object) -join ','
                $exArgs = @('test', '-pl', 'example-service', "-Dtest=$exCsv", '-Dsurefire.failIfNoSpecifiedTests=false') + $commonInfraArgs
                $exitCode = Invoke-MavenStep -Label "example-service 定向容器测试 ($exCsv)" -Arguments $exArgs -LogPath $logFile
                if ($exitCode -ne 0) { break }
            }

            if ($plan.RunE2E) {
                $e2eArgs = @('test', '-pl', 'e2e', '-am', '-Dtest=*E2EIT,E2eProcessSupportTest', '-Dsurefire.failIfNoSpecifiedTests=false', '-DskipTestcontainers=true', "-De2e.forkCount=$E2eForks")
                $exitCode = Invoke-MavenStep -Label '跨服务 E2E 验收套件' -Arguments $e2eArgs -LogPath $logFile
            }
        }
    }

    $overallSw.Stop()
    Write-Host ("`n=== test-fast 完成：Mode={0} Exit={1} 总墙钟={2:N1}s 日志={3} ===" -f `
        $Mode, $exitCode, $overallSw.Elapsed.TotalSeconds, $logFile)
    exit $exitCode
} finally {
    Pop-Location
}
