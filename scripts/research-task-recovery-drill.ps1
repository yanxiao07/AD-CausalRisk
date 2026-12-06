param(
    [Parameter(Mandatory = $true)][int]$JavaPid,
    [Parameter(Mandatory = $true)][long]$TaskId,
    [string]$JarPath = 'target\backend-0.1.0-SNAPSHOT.jar',
    [int]$ServerPort = 8081,
    [string]$DbUrl = 'jdbc:h2:file:./../runtime/desktop/adcr_care_sandbox;MODE=MySQL;DATABASE_TO_LOWER=TRUE;CASE_INSENSITIVE_IDENTIFIERS=TRUE;AUTO_SERVER=TRUE',
    [string]$DbUser = 'sa',
    [string]$DbPassword = 'drillpass',
    [string]$ResearchHostUrl = 'http://127.0.0.1:16302',
    [string]$ResearchHostToken = 'adcr-local-demo-token-2026',
    [string]$ExecutorId = 'kill-drill-b',
    [int]$RecoveryTimeoutSeconds = 90
)

$ErrorActionPreference = 'Stop'
$root = Split-Path -Parent (Split-Path -Parent $MyInvocation.MyCommand.Path)
$h2 = Join-Path $env:USERPROFILE '.m2\repository\com\h2database\h2\2.3.232\h2-2.3.232.jar'
$absoluteDbUrl = $DbUrl -replace '^jdbc:h2:file:\./\.\./', "jdbc:h2:file:$($root -replace '\\','/')/"
$evidence = Join-Path $root '.tmp\kill-drill-script-evidence'
New-Item -ItemType Directory -Force -Path $evidence | Out-Null

function Invoke-H2([string]$Sql) {
    return (& java -cp $h2 org.h2.tools.Shell '-url' $absoluteDbUrl '-user' $DbUser '-password' $DbPassword '-sql' $Sql 2>&1 | Out-String)
}

function Read-Task {
    return Invoke-H2 "SELECT id,status,error_code,executor_id,lease_expires_at,(result_json IS NULL) AS has_no_result FROM research_table_task WHERE id=$TaskId;"
}

$before = Read-Task
if ($before -notmatch 'RUNNING') {
    throw "Task $TaskId is not RUNNING before the drill: $before"
}
$countsBefore = Invoke-H2 "SELECT (SELECT COUNT(*) FROM research_table_task) AS tasks, (SELECT COUNT(DISTINCT run_id) FROM research_table_task) AS distinct_runs, (SELECT COUNT(DISTINCT snapshot_id) FROM research_table_task) AS distinct_snapshots, (SELECT COUNT(*) FROM research_table_snapshot) AS snapshots;"

Write-Host "Killing Java PID $JavaPid while task $TaskId is RUNNING"
Stop-Process -Id $JavaPid -Force
Start-Sleep -Seconds 2

# The recovery predicate is lease-based. Expire the killed process's lease to
# model the production deadline instead of waiting 15 minutes for it.
$expired = Invoke-H2 "UPDATE research_table_task SET lease_expires_at=DATEADD('SECOND', -1, CURRENT_TIMESTAMP) WHERE id=$TaskId AND status='RUNNING';"
if ($expired -notmatch 'Update count: 1') {
    throw "Could not expire task lease: $expired"
}
$observed = Read-Task
$observed | Set-Content -Encoding UTF8 (Join-Path $evidence 'before-restart.txt')

$env:RESEARCH_TABLE_BASE_URL = $ResearchHostUrl
$env:RESEARCH_TABLE_BEARER_TOKEN = $ResearchHostToken
$env:RESEARCH_TASK_EXECUTOR_ID = $ExecutorId
$env:SPRING_PROFILES_ACTIVE = 'local,synthetic-care'
$arguments = @(
    '-jar', $JarPath,
    "--server.port=$ServerPort",
    '--server.address=127.0.0.1',
    "--spring.datasource.url=$DbUrl",
    "--spring.datasource.username=$DbUser",
    "--spring.datasource.password=$DbPassword",
    '--spring.datasource.driver-class-name=org.h2.Driver'
)
$stdout = Join-Path $evidence 'restart-java.log'
$stderr = Join-Path $evidence 'restart-java.err.log'
$process = Start-Process -FilePath 'java' -ArgumentList $arguments -WorkingDirectory (Join-Path $root 'backend') -PassThru -RedirectStandardOutput $stdout -RedirectStandardError $stderr

$deadline = (Get-Date).AddSeconds($RecoveryTimeoutSeconds)
$after = $null
do {
    Start-Sleep -Seconds 2
    $after = Read-Task
} while ((Get-Date) -lt $deadline -and $after -notmatch 'OUTCOME_UNKNOWN')

$countsAfter = Invoke-H2 "SELECT (SELECT COUNT(*) FROM research_table_task) AS tasks, (SELECT COUNT(DISTINCT run_id) FROM research_table_task) AS distinct_runs, (SELECT COUNT(DISTINCT snapshot_id) FROM research_table_task) AS distinct_snapshots, (SELECT COUNT(*) FROM research_table_snapshot) AS snapshots;"
$after | Set-Content -Encoding UTF8 (Join-Path $evidence 'after-restart.txt')
$countsBefore | Set-Content -Encoding UTF8 (Join-Path $evidence 'counts-before.txt')
$countsAfter | Set-Content -Encoding UTF8 (Join-Path $evidence 'counts-after.txt')

if ($after -notmatch 'RESEARCH_EXECUTION_INTERRUPTED') {
    throw "Recovery did not produce RESEARCH_EXECUTION_INTERRUPTED: $after"
}
if ($after -notmatch 'OUTCOME_UNKNOWN') {
    throw "Recovery did not produce OUTCOME_UNKNOWN: $after"
}
$normalize = { param($text) (($text -replace '\(\d+ row[^)]*\)', '' -replace '\s+', ' ').Trim()) }
if ((& $normalize $countsBefore) -ne (& $normalize $countsAfter)) {
    throw "Row counts changed during recovery; inspect $evidence"
}

Write-Host 'PASS: RUNNING task recovered to OUTCOME_UNKNOWN with RESEARCH_EXECUTION_INTERRUPTED.'
Write-Host $after
Write-Host $countsAfter
Write-Host "Evidence written to $evidence"
