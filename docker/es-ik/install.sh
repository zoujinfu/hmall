#!/bin/bash
# ============================================================
# 安装 IK 中文分词器到 hmall 的 Elasticsearch 容器
#
# 为什么需要这个脚本：
#   es-plugins 卷里只存了插件 jar，IK 的词典解压到了容器的
#   config/analysis-ik/ 目录，那是容器可写层 —— 容器一旦被
#   docker compose rm 删掉就永久丢失。之后调用 ik_max_word
#   会抛 FileNotFoundException: .../config/analysis-ik/main.dic。
#   所以词典必须落在宿主机上并通过 bind mount 挂进容器。
#
# 前置：docker-compose.yaml 里 es 服务已挂载
#   ./es-ik-config:/usr/share/elasticsearch/config/analysis-ik:ro
#
# 用法：bash docker/es-ik/install.sh
# ============================================================
set -eo pipefail
cd "$(dirname "$0")"

# 必须与 docker-compose.yaml 里的镜像版本严格一致，
# 否则 elasticsearch-plugin 安装时会报版本不匹配。
ES_VERSION="7.12.1"
IK_VERSION="7.12.1"
IK_URL="https://release.infinilabs.com/analysis-ik/stable/elasticsearch-analysis-ik-${IK_VERSION}.zip"

CONTAINER="es"
DICT_DIR="../es-ik-config"          # 宿主机词典目录（相对本脚本）
ZIP="/tmp/elasticsearch-analysis-ik-${IK_VERSION}.zip"

echo "════════ [1/5] 环境检查 ════════"
if ! docker ps --format '{{.Names}}' | grep -qx "$CONTAINER"; then
    echo "❌ 容器 $CONTAINER 没在运行，先执行：cd docker && docker compose up -d es" >&2
    exit 1
fi

RUNNING_VER=$(curl -sf --max-time 5 'http://localhost:9200/' 2>/dev/null \
    | grep -oE '"number"[[:space:]]*:[[:space:]]*"[0-9.]+"' | grep -oE '[0-9]+\.[0-9]+\.[0-9]+' | head -1 || true)
echo "容器 $CONTAINER 版本: ${RUNNING_VER:-未知}"
if [ -n "$RUNNING_VER" ] && [ "$RUNNING_VER" != "$ES_VERSION" ]; then
    echo "❌ 版本不匹配：容器是 $RUNNING_VER，脚本针对 $ES_VERSION" >&2
    echo "   请修改脚本里的 ES_VERSION / IK_VERSION 后重试" >&2
    exit 1
fi

echo
echo "════════ [2/5] 下载 IK ${IK_VERSION} ════════"
if [ -f "$ZIP" ]; then
    echo "已存在 $ZIP，跳过下载（想重下就先删除它）"
else
    curl -fsSL --max-time 180 -o "$ZIP" "$IK_URL"
    echo "已下载: $(du -h "$ZIP" | cut -f1)"
fi

# 校验包内声明的 ES 版本，防止拿到不匹配的包
PKG_VER=$(unzip -p "$ZIP" plugin-descriptor.properties 2>/dev/null \
    | grep '^elasticsearch.version=' | cut -d= -f2 || true)
if [ "$PKG_VER" != "$ES_VERSION" ]; then
    echo "❌ 包内 elasticsearch.version=${PKG_VER:-空}，与期望的 $ES_VERSION 不符" >&2
    echo "   压缩包可能损坏或是错的版本，删除 $ZIP 后重试" >&2
    exit 1
fi
echo "✅ 包版本核对通过: elasticsearch.version=$PKG_VER"

echo
echo "════════ [3/5] 安装插件到容器 ════════"
if docker exec "$CONTAINER" bin/elasticsearch-plugin list 2>/dev/null | grep -qx 'analysis-ik' 2>/dev/null; then
    echo "插件 analysis-ik 已安装，跳过"
else
    docker cp "$ZIP" "$CONTAINER:/tmp/ik.zip"
    docker exec "$CONTAINER" bin/elasticsearch-plugin install --batch "file:///tmp/ik.zip"
fi

echo
echo "════════ [4/5] 确认词典已落到宿主机 ════════"
# es 服务把宿主机 ./es-ik-config 以可写方式挂到容器的 config/analysis-ik，
# 所以插件安装时解压的词典会直接写进宿主机目录，天然持久化。
mkdir -p "$DICT_DIR"
COUNT=$(ls -1 "$DICT_DIR" 2>/dev/null | wc -l | tr -d ' ')
if [ "$COUNT" -eq 0 ]; then
    echo "⚠️  $DICT_DIR 是空的，说明挂载没生效，手动导出一份兜底" >&2
    docker cp "$CONTAINER:/usr/share/elasticsearch/config/analysis-ik/." "$DICT_DIR/" 2>/dev/null || true
    COUNT=$(ls -1 "$DICT_DIR" 2>/dev/null | wc -l | tr -d ' ')
fi
echo "词典文件数: $COUNT"
echo "词典清单:"
ls -1 "$DICT_DIR" 2>/dev/null | sed 's/^/  /'

echo
echo "════════ [5/5] 重启并验证 ════════"
docker restart "$CONTAINER" >/dev/null
echo -n "等待 Elasticsearch 就绪"
for i in $(seq 1 90); do
    if curl -sf --max-time 2 http://localhost:9200/_cluster/health >/dev/null 2>&1; then
        echo " (${i}s)"
        break
    fi
    echo -n "."
    sleep 1
    if [ "$i" -eq 90 ]; then
        echo
        echo "❌ 90 秒内没起来，看日志: docker logs $CONTAINER" >&2
        exit 1
    fi
done

echo "插件列表:"
curl -s 'http://localhost:9200/_cat/plugins?v' | sed 's/^/  /'

echo
echo -n "分词测试 (ik_max_word → 华为手机): "
# 注意：_analyze 返回的是紧凑 JSON（"token":"华为"），冒号两侧没有空格，
# 不能用 pretty 格式的正则去匹配。
RESULT=$(curl -s -X POST 'http://localhost:9200/_analyze' \
    -H 'Content-Type: application/json' \
    -d '{"analyzer":"ik_max_word","text":"华为手机"}')
if echo "$RESULT" | grep -q '"token"'; then
    echo "$RESULT" | grep -oE '"token":"[^"]*"' | sed 's/"token":"//; s/"$//' | tr '\n' ' '
    echo
    echo
    echo "✅ IK 分词器安装完成"
else
    echo "❌ 失败"
    echo "$RESULT"
    echo "检查词典是否缺失: docker logs $CONTAINER 2>&1 | grep -i FileNotFound" >&2
    exit 1
fi
