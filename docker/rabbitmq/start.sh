#!/bin/bash
rabbitmq-plugins enable rabbitmq_delayed_message_exchange
exec docker-entrypoint.sh rabbitmq-server
