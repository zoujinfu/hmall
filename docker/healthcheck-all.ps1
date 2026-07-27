# hmall 容器全组件健康自检
# 返回 0 = 全绿；1 = 有失败
$ErrorActionPreference = 'Continue'
$allOk = $true

function Check-Health($name, $url, $useTcp=$false, $port=0) {
    if ($useTcp) {
        $tcp = New-Object System.Net.Sockets.TcpClient
        try {
            $tcp.Connect("127.0.0.1", $port)
            Write-Host "✅ [$name] TCP $port 可达" -ForegroundColor Green
            return $true
        } catch {
            Write-Host "❌ [$name] TCP $port 不可达: $($_.Exception.Message)" -ForegroundColor Red
            return $false
        } finally {
            $tcp.Close()
        }
    } else {
        try {
            $r = Invoke-WebRequest -Uri $url -UseBasicParsing -TimeoutSec 5 -ErrorAction Stop
            Write-Host "✅ [$name] HTTP OK ($($r.StatusCode))" -ForegroundColor Green
            return $true
        } catch {
            Write-Host "❌ [$name] HTTP 失败: $($_.Exception.Message)" -ForegroundColor Red
            return $false
        }
    }
}

if (-not (Check-Health "MySQL"    $null $true 3307)) { $allOk = $false }
if (-not (Check-Health "Nacos"    "http://127.0.0.1:8848/nacos/v1/console/health/liveness")) { $allOk = $false }
if (-not (Check-Health "RabbitMQ-API" $null $true 15672)) { $allOk = $false }
if (-not (Check-Health "RabbitMQ-TCP" $null $true 5672)) { $allOk = $false }
if (-not (Check-Health "Seata-Health" $null $true 7099)) { $allOk = $false }
if (-not (Check-Health "Sentinel" $null $true 8090)) { $allOk = $false }
if (-not (Check-Health "ES-9200"  $null $true 9200)) { $allOk = $false }
if (-not (Check-Health "ES-9300"  $null $true 9300)) { $allOk = $false }
if (-not (Check-Health "Kibana"   "http://127.0.0.1:5601/api/status")) { $allOk = $false }

# Nacos Seata 注册 IP 校验（关键！）
try {
    $s = (Invoke-WebRequest -UseBasicParsing -TimeoutSec 5 "http://127.0.0.1:8848/nacos/v1/ns/instance/list?serviceName=seata-server").Content | ConvertFrom-Json
    if ($s.hosts.Count -gt 0) {
        $ip = $s.hosts[0].ip
        $healthy = $s.hosts[0].healthy
        if ($ip -eq "127.0.0.1" -or $ip -eq "0.0.0.0") {
            Write-Host "❌ [Seata-Nacos注册] 注册到了 $ip，宿主机Java连不上！healthy=$healthy" -ForegroundColor Red
            $allOk = $false
        } else {
            Write-Host "✅ [Seata-Nacos注册] IP=$ip, Healthy=$healthy" -ForegroundColor Green
        }
    } else {
        Write-Host "⚠️ [Seata-Nacos注册] seata-server 服务尚未注册" -ForegroundColor Yellow
        $allOk = $false
    }
} catch {
    Write-Host "⚠️ [Seata-Nacos注册] 查询异常: $($_.Exception.Message)" -ForegroundColor Yellow
}

# RabbitMQ vhost /hmall 是否存在（用 hmall:123 调 Management API）
try {
    $pair = "hmall:123"
    $bytes = [System.Text.Encoding]::ASCII.GetBytes($pair)
    $b64 = [Convert]::ToBase64String($bytes)
    $headers = @{ Authorization = "Basic $b64" }
    $vhosts = (Invoke-WebRequest -UseBasicParsing -Headers $headers -Uri "http://127.0.0.1:15672/api/vhosts" -TimeoutSec 5).Content | ConvertFrom-Json
    $hasHmall = ($vhosts | Where-Object { $_.name -eq "/hmall" }) -ne $null
    if ($hasHmall) {
        Write-Host "✅ [RabbitMQ-vhost] /hmall 存在" -ForegroundColor Green
    } else {
        Write-Host "❌ [RabbitMQ-vhost] /hmall 缺失！Java消费者无法连接" -ForegroundColor Red
        $allOk = $false
    }
    $perm = (Invoke-WebRequest -UseBasicParsing -Headers $headers -Uri "http://127.0.0.1:15672/api/permissions/%2Fhmall/hmall" -TimeoutSec 5).Content | ConvertFrom-Json
    if ($perm.configure -eq ".*" -and $perm.write -eq ".*" -and $perm.read -eq ".*") {
        Write-Host "✅ [RabbitMQ-权限] hmall 在 /hmall 拥有完全权限" -ForegroundColor Green
    } else {
        Write-Host "❌ [RabbitMQ-权限] hmall 权限不足, configure=$($perm.configure),write=$($perm.write),read=$($perm.read)" -ForegroundColor Red
        $allOk = $false
    }
} catch {
    Write-Host "⚠️ [RabbitMQ-vhost] 检查异常: $($_.Exception.Message)" -ForegroundColor Yellow
}

# ES cluster 状态校验（关键！red 表示集群不可用）
try {
    $es = (Invoke-WebRequest -UseBasicParsing -TimeoutSec 5 "http://127.0.0.1:9200/_cluster/health").Content | ConvertFrom-Json
    if ($es.status -eq "green" -or $es.status -eq "yellow") {
        Write-Host "✅ [ES-Cluster] status=$($es.status) nodes=$($es.number_of_nodes) cluster=$($es.cluster_name)" -ForegroundColor Green
    } else {
        Write-Host "❌ [ES-Cluster] status=$($es.status)（red 不可用！）" -ForegroundColor Red
        $allOk = $false
    }
} catch {
    Write-Host "⚠️ [ES-Cluster] 查询异常: $($_.Exception.Message)" -ForegroundColor Yellow
}

Write-Host ""
if ($allOk) {
    Write-Host "🎉 全部检查通过，容器健康，可放心启动 Java 业务服务。" -ForegroundColor Cyan
    exit 0
} else {
    Write-Host "💥 有检查项失败，查看上方 ❌ ⚠️ 标记。" -ForegroundColor Red
    exit 1
}
