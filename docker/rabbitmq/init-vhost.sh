#!/bin/bash
set -e

# 轮询等待 RabbitMQ 真正启动（首次启动可能 30s+）
for i in {1..60}; do
    if rabbitmq-diagnostics -q ping 2>/dev/null; then
        break
    fi
    sleep 2
done
if ! rabbitmq-diagnostics -q ping 2>/dev/null; then
    echo "[init-vhost][FATAL] 等待 120s 仍未就绪，退出"
    exit 1
fi

# ① 补建 hmall 用户（兼容 itheima 默认用户的老 volume）
if ! rabbitmqctl list_users 2>/dev/null | grep -q "^hmall"; then
    rabbitmqctl add_user hmall 123
    echo "[init-vhost] 新建用户 hmall"
fi
rabbitmqctl set_user_tags hmall administrator

# ② 补建 /hmall vhost
if ! rabbitmqctl list_vhosts 2>/dev/null | grep -q "^/hmall$"; then
    rabbitmqctl add_vhost /hmall
    echo "[init-vhost] 新建 vhost /hmall"
fi

# ③ 双 vhost 授权
rabbitmqctl set_permissions -p /hmall hmall ".*" ".*" ".*"
rabbitmqctl set_permissions -p / hmall ".*" ".*" ".*"

echo "[init-vhost] 初始化完成：用户 hmall 在 / 和 /hmall 均有权限"
