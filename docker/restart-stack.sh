#!/bin/bash
# 优雅重启整套容器：stop → rm → up -d → 等 healthy（保留所有 volume）
set -eo pipefail
cd "$(dirname "$0")"

echo "=== [1/4] 优雅停止旧容器（最长等 stop_grace_period 秒） ==="
docker compose stop -t 90 || true

echo "=== [2/4] 清理旧容器定义（不动 named volume！） ==="
docker compose rm -f || true

echo "=== [3/4] 用新 compose 后台启动 ==="
docker compose up -d --remove-orphans

echo "=== [4/4] 等待所有服务 healthy（最多 300s） ==="
SECONDS=0
until [ "$(docker compose ps --format json | jq -s '[.[] | select(.State != "running" or (.Health != null and .Health != "healthy"))] | length == 0')" = "true" ]; do
    if [ $SECONDS -ge 300 ]; then
        echo -e "\n⏳ 超时！当前状态："
        docker compose ps
        exit 2
    fi
    echo -n "."
    sleep 3
done
echo ""
echo "=== 最终状态（全部 healthy） ==="
docker compose ps
echo ""
echo "✅ 全套容器重启并健康就绪。"
