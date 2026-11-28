#!/bin/bash
# ============================================================
# 环境冲突检查 —— 启动 hmall 之前跑一下
#
# 用途：本机可能同时跑着别的 docker 项目，端口会互相顶掉。
# 最危险的是 3307 连错了不会报错，只会让你在错误的库上操作，
# 所以脚本不只查端口，还会真的连进 3307 看是不是 hmall 的库。
#
# 用法：bash docker/check-env.sh
# ============================================================

# 非终端环境（如管道、脚本调用）不输出颜色码
if [ -t 1 ]; then
  RED='\033[0;31m'; GREEN='\033[0;32m'; YELLOW='\033[1;33m'; NC='\033[0m'
else
  RED=''; GREEN=''; YELLOW=''; NC=''
fi

# hmall 自己的容器（与 docker-compose.yaml 的 container_name 保持一致）
HMALL_CONTAINERS="mysql nacos mq seata sentinel es kibana hmall-redis"

# hmall 会占用 / 依赖的宿主机端口
HMALL_PORTS="3307 8848 5672 15672 8099 8090 9200 5601 6379"

echo "════════ hmall 容器状态 ════════"
HMALL_UP=0
for c in $HMALL_CONTAINERS; do
  s=$(docker inspect -f '{{.State.Status}}' "$c" 2>/dev/null)
  if [ "$s" = "running" ]; then
    HMALL_UP=$((HMALL_UP+1))
    printf "  ${GREEN}✅ %-14s${NC} running\n" "$c"
  elif [ -n "$s" ]; then
    printf "  ${YELLOW}⏸  %-14s${NC} %s\n" "$c" "$s"
  else
    printf "  ${RED}❌ %-14s${NC} 不存在\n" "$c"
  fi
done

TOTAL=$(echo $HMALL_CONTAINERS | wc -w)
echo "  ─────────────────────────────"
echo "  hmall 容器运行中: $HMALL_UP / $TOTAL"

echo
echo "════════ hmall 端口归属 ════════"

# 判断某个端口被哪个容器占用
who_owns() {
  local port=$1
  docker ps --format '{{.Names}}\t{{.Ports}}' 2>/dev/null | \
    awk -F'\t' -v p=":$port->" '$2 ~ p {print $1}' | head -1
}

printf "  %-6s %-24s %s\n" "端口" "占用容器" "归属"
printf "  %-6s %-24s %s\n" "-----" "------------------------" "------"

CONFLICTS=0
for port in $HMALL_PORTS; do
  owner=$(who_owns "$port")
  if [ -z "$owner" ]; then
    printf "  %-6s %-24s %s\n" "$port" "空闲" ""
    continue
  fi
  # 是不是 hmall 自己 compose 里的容器？
  if echo " $HMALL_CONTAINERS " | grep -q " $owner "; then
    printf "  %-6s ${GREEN}%-24s${NC} (hmall)\n" "$port" "$owner"
  else
    printf "  %-6s ${RED}%-24s${NC} (其他项目，冲突！)\n" "$port" "$owner"
    CONFLICTS=$((CONFLICTS+1))
  fi
done

echo
echo "════════ 3307 到底连的是哪个库 ════════"

owner=$(who_owns 3307)
if [ -n "$owner" ]; then
  dbs=$(docker exec "$owner" sh -c 'mysql -uroot -p123 -N -B -e "show databases;" 2>/dev/null' | tr '\n' ' ')
  if echo "$dbs" | grep -q "hm-user"; then
    echo -e "  ${GREEN}✅ 是 hmall 的库${NC}"
    echo "     库: $dbs"
  elif [ -z "$dbs" ]; then
    echo -e "  ${YELLOW}⚠️  容器 $owner 占着 3307，但读不到库列表${NC}"
    echo "     （可能不是 mysql，或 root 密码不是 123）"
  else
    echo -e "  ${RED}❌ 不是 hmall 的库！${NC}"
    echo "     容器: $owner"
    echo "     库: $dbs"
    echo "     ⚠️  此时操作数据库会写错地方，先停掉对方容器再启动 hmall"
  fi
else
  echo "  3307 空闲"
fi

echo
echo "════════ 诊断结论 ════════"

if [ "$HMALL_UP" -eq 0 ] && [ "$CONFLICTS" -eq 0 ]; then
  echo -e "${GREEN}✅ 环境干净${NC}，端口全空闲，可以直接 docker compose up -d"
elif [ "$HMALL_UP" -eq "$TOTAL" ] && [ "$CONFLICTS" -eq 0 ]; then
  echo -e "${GREEN}✅ hmall 全套容器已在运行${NC}，端口归属正常"
elif [ "$CONFLICTS" -gt 0 ]; then
  echo -e "${RED}🔴 检测到 $CONFLICTS 个端口被其他项目占用${NC}"
  echo "   这些端口在 compose 里会启动失败，或让你连到错误的服务。"
  echo "   建议先停掉冲突容器，或改本项目的端口映射。"
else
  echo -e "${YELLOW}⚠️  hmall 只启动了部分容器${NC}（$HMALL_UP / $TOTAL）"
  echo "   如需全量启动：cd docker && docker compose up -d"
fi
