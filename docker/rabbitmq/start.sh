#!/bin/bash
# 启用延迟队列插件（订单超时关单依赖它）
rabbitmq-plugins enable rabbitmq_delayed_message_exchange

# 交接给官方入口脚本启动 broker
exec docker-entrypoint.sh rabbitmq-server
