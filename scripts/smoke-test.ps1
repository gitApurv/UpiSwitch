param(
    [switch]$UseRunning,
    [int]$SwitchPort = 8080
)

$ErrorActionPreference = 'Stop'
$repoRoot = Split-Path -Parent $PSScriptRoot
$procs = @()

function Assert-Eq($actual, $expected, $label) {
    if ($actual -ne $expected) {
        throw "FAIL [$label]: expected '$expected', got '$actual'"
    }
    Write-Host "PASS [$label]: $actual"
}

function Wait-Ready($url, $maxAttempts = 45) {
    for ($i = 0; $i -lt $maxAttempts; $i++) {
        try {
            $r = Invoke-WebRequest -Uri $url -UseBasicParsing -TimeoutSec 2
            if ($r.StatusCode -eq 200) {
                Write-Host "READY: $url"
                return
            }
        } catch {
            Start-Sleep -Milliseconds 500
        }
    }
    throw "Service did not become ready in time: $url"
}

function Invoke-PayJson($baseUrl, $payloadObj) {
    $jsonBody = $payloadObj | ConvertTo-Json -Depth 5
    try {
        $resp = Invoke-WebRequest -Uri "$baseUrl/v1/payments/pay" -Method Post `
            -ContentType 'application/json' -Body $jsonBody -UseBasicParsing
        return @{
            StatusCode = [int]$resp.StatusCode
            Headers    = $resp.Headers
            Body       = ($resp.Content | ConvertFrom-Json)
        }
    } catch {
        if (-not $_.Exception.Response) { throw }
        $sr = New-Object System.IO.StreamReader($_.Exception.Response.GetResponseStream())
        $raw = $sr.ReadToEnd()
        return @{
            StatusCode = [int]$_.Exception.Response.StatusCode
            Headers    = $_.Exception.Response.Headers
            Body       = ($raw | ConvertFrom-Json)
        }
    }
}

try {
    if (-not $UseRunning) {
        $requiredJars = @(
            "$repoRoot/switch-core/target/switch-core-0.1.0-SNAPSHOT.jar",
            "$repoRoot/mock-psp/target/mock-psp-0.1.0-SNAPSHOT.jar",
            "$repoRoot/mock-cbs/target/mock-cbs-0.1.0-SNAPSHOT.jar"
        )
        foreach ($jar in $requiredJars) {
            if (-not (Test-Path $jar)) {
                throw "Missing JAR: $jar. Build all modules with mvn clean package first."
            }
        }

        $ports = @($SwitchPort, 8081, 8082, 9081, 9082)
        $busy = $ports | Where-Object { Get-NetTCPConnection -LocalPort $_ -State Listen -ErrorAction SilentlyContinue }
        if ($busy) {
            throw "Ports already in use: $($busy -join ', '). Stop existing processes or re-run with -UseRunning."
        }

        Write-Host "Starting all 5 services..."
        $procs += Start-Process -FilePath java -ArgumentList '-jar', "$repoRoot/mock-psp/target/mock-psp-0.1.0-SNAPSHOT.jar", '--spring.profiles.active=psp-alpha' -PassThru -WindowStyle Hidden
        $procs += Start-Process -FilePath java -ArgumentList '-jar', "$repoRoot/mock-psp/target/mock-psp-0.1.0-SNAPSHOT.jar", '--spring.profiles.active=psp-beta' -PassThru -WindowStyle Hidden
        $procs += Start-Process -FilePath java -ArgumentList '-jar', "$repoRoot/mock-cbs/target/mock-cbs-0.1.0-SNAPSHOT.jar", '--spring.profiles.active=cbs-hdfc' -PassThru -WindowStyle Hidden
        $procs += Start-Process -FilePath java -ArgumentList '-jar', "$repoRoot/mock-cbs/target/mock-cbs-0.1.0-SNAPSHOT.jar", '--spring.profiles.active=cbs-icic' -PassThru -WindowStyle Hidden
        $procs += Start-Process -FilePath java -ArgumentList '-jar', "$repoRoot/switch-core/target/switch-core-0.1.0-SNAPSHOT.jar", "--server.port=$SwitchPort", '--spring.datasource.url=jdbc:h2:mem:smoketest;DB_CLOSE_DELAY=-1' -PassThru -WindowStyle Hidden
    }

    $base = "http://localhost:$SwitchPort"
    Wait-Ready "http://localhost:8081/v3/api-docs"
    Wait-Ready "http://localhost:8082/v3/api-docs"
    Wait-Ready "http://localhost:9081/v3/api-docs"
    Wait-Ready "http://localhost:9082/v3/api-docs"
    Wait-Ready "$base/v3/api-docs"

    $stamp = Get-Date -Format 'yyyyMMddHHmmssfff'

    # 1. Happy path: alice@alpha -> bob@beta (INR 100.00 = 10000 paise)
    $hdfcBefore = (Invoke-RestMethod 'http://localhost:9081/mock/accounts/1000000001').balancePaise
    $icicBefore = (Invoke-RestMethod 'http://localhost:9082/mock/accounts/2000000001').balancePaise

    $happyTxnId = "SMOKE-HAPPY-$stamp"
    $happyPayload = @{
        txnId       = $happyTxnId
        payer       = @{ vpa = 'alice@alpha'; accountNumber = '1000000001'; ifsc = 'HDFC0001234'; name = 'Alice Sharma' }
        payeeVpa    = 'bob@beta'
        amountPaise = 10000
        currency    = 'INR'
        note        = 'Smoke happy path'
        timestamp   = (Get-Date).ToUniversalTime().ToString('o')
    }
    $r1 = Invoke-PayJson $base $happyPayload
    Assert-Eq $r1.StatusCode 200 'happy HTTP status'
    Assert-Eq $r1.Body.detailedState 'COMPLETED' 'happy state'
    Assert-Eq $r1.Body.responseCode '00' 'happy responseCode'

    $hdfcAfter = (Invoke-RestMethod 'http://localhost:9081/mock/accounts/1000000001').balancePaise
    $icicAfter = (Invoke-RestMethod 'http://localhost:9082/mock/accounts/2000000001').balancePaise
    Assert-Eq ($hdfcBefore - $hdfcAfter) 10000 'HDFC debit delta'
    Assert-Eq ($icicAfter - $icicBefore) 10000 'ICIC credit delta'

    # 2. Idempotent replay (same txnId, unchanged balances)
    $r2 = Invoke-PayJson $base $happyPayload
    Assert-Eq $r2.StatusCode 200 'replay HTTP status'
    Assert-Eq $r2.Headers['X-Idempotent-Replay'] 'true' 'replay header'
    Assert-Eq (Invoke-RestMethod 'http://localhost:9081/mock/accounts/1000000001').balancePaise $hdfcAfter 'HDFC unchanged on replay'

    # 3. Insufficient funds: alice-low@alpha -> bob@beta (INR 50.00)
    $r3 = Invoke-PayJson $base @{
        txnId       = "SMOKE-LOW-$stamp"
        payer       = @{ vpa = 'alice-low@alpha'; accountNumber = '1000000002'; ifsc = 'HDFC0001234'; name = 'Alice Low Balance' }
        payeeVpa    = 'bob@beta'
        amountPaise = 5000
        currency    = 'INR'
        timestamp   = (Get-Date).ToUniversalTime().ToString('o')
    }
    Assert-Eq $r3.StatusCode 200 'insufficient funds HTTP status'
    Assert-Eq $r3.Body.detailedState 'DEBIT_FAILED' 'insufficient funds state'
    Assert-Eq $r3.Body.responseCode 'U51' 'insufficient funds code'

    # 4. Credit decline + auto-reversal: alice@alpha -> frozen@beta (INR 25.00)
    $r4 = Invoke-PayJson $base @{
        txnId       = "SMOKE-REV-$stamp"
        payer       = @{ vpa = 'alice@alpha'; accountNumber = '1000000001'; ifsc = 'HDFC0001234'; name = 'Alice Sharma' }
        payeeVpa    = 'frozen@beta'
        amountPaise = 2500
        currency    = 'INR'
        timestamp   = (Get-Date).ToUniversalTime().ToString('o')
    }
    Assert-Eq $r4.StatusCode 200 'reversal HTTP status'
    Assert-Eq $r4.Body.detailedState 'REVERSED' 'reversal state'
    Assert-Eq $r4.Body.status 'FAILED' 'reversal payment status'
    Assert-Eq $r4.Body.responseCode 'U31' 'reversal responseCode'
    Assert-Eq $r4.Body.reversalStatus 'SUCCESS' 'reversal status'
    Assert-Eq (Invoke-RestMethod 'http://localhost:9081/mock/accounts/1000000001').balancePaise $hdfcAfter 'HDFC restored after reversal'

    # 5. Payee VPA not found: alice@alpha -> nobody@beta (HTTP 422, U28)
    $r5 = Invoke-PayJson $base @{
        txnId       = "SMOKE-U28-$stamp"
        payer       = @{ vpa = 'alice@alpha'; accountNumber = '1000000001'; ifsc = 'HDFC0001234'; name = 'Alice Sharma' }
        payeeVpa    = 'nobody@beta'
        amountPaise = 1000
        currency    = 'INR'
        timestamp   = (Get-Date).ToUniversalTime().ToString('o')
    }
    Assert-Eq $r5.StatusCode 422 'U28 HTTP status'
    Assert-Eq $r5.Body.detailedState 'VPA_FAILED' 'U28 state'
    Assert-Eq $r5.Body.responseCode 'U28' 'U28 responseCode'

    # 6. GET /v1/payments/{txnId} status lookup
    $st = Invoke-RestMethod "$base/v1/payments/$happyTxnId"
    Assert-Eq $st.detailedState 'COMPLETED' 'GET status happy'

    Write-Host ''
    Write-Host 'ALL SMOKE CHECKS PASSED'
} finally {
    foreach ($p in $procs) {
        if ($p -and -not $p.HasExited) {
            Stop-Process -Id $p.Id -Force -ErrorAction SilentlyContinue
        }
    }
    if ($procs.Count -gt 0) {
        Write-Host 'Stopped spawned service processes.'
    }
}
