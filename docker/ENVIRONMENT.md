# hmall 环境启动手册

> 本机实测可用（2026-11-20）。Arch Linux + mise + Docker。
> 项目位置：`~/Projects/hmall`

---

## 一、访问地址

| 服务 | 地址 | 账号 |
|---|---|---|
| **网关（入口）** | <http://127.0.0.1:8080> | — |
| 用户服务 | <http://127.0.0.1:8084> | — |
| 商品服务 | <http://127.0.0.1:8081> | — |
| 购物车服务 | <http://127.0.0.1:8082> | — |
| 交易服务 | <http://127.0.0.1:8085> | — |
| 支付服务 | <http://127.0.0.1:8086> | — |
| **Nacos 控制台** | <http://127.0.0.1:8848/nacos/> | `nacos` / `nacos` |
| **RabbitMQ 管理台** | <http://127.0.0.1:15672> | `hmall` / `123` |
| Sentinel 控制台 | <http://127.0.0.1:8090> | `sentinel` / `sentinel` |
| Kibana | <http://127.0.0.1:5601> | — |
| Seata | <http://127.0.0.1:7099> | `admin` / `admin` |

接口文档（Knife4j）：`http://127.0.0.1:8084/doc.html`（把端口换成对应服务）

---

## 二、启动顺序（必须按这个顺序）

### 1. 启动 Docker 容器（8 个，需手动启动）

```bash
cd ~/Projects/hmall/docker
docker compose up -d

# 等约 90 秒，确认全部 healthy
docker compose ps
```

**期望**：mysql / nacos / mq / seata / sentinel / es / kibana / hmall-redis 全部 `Up (healthy)`

> **容器不会开机自启**：8 个服务都是 `restart: "no"`，开机后 `docker ps`
> 为空是正常的，需要按上面命令手动拉起。这样做的原因是本机同时跑着好几套
> 项目环境（hmall / mnd-health-hub / docker_config），全部自动拉起会抢端口、
> 吃内存，按需启动更可控。
>
> 注意 `docker.service` 本身仍是 `enabled`（随系统启动），但 daemon 起来
> 不等于容器会起来——只要没有容器标了 `restart: always/unless-stopped`，
> 开机后容器列表就是空的。

> **Redis 说明**：容器名是 `hmall-redis`（不是 `redis`），因为宿主机上
> 别的项目（如 `~/docker_config` 那套环境）可能已有一个叫 `redis` 的旧容器占用该名称。
> - 端口：`127.0.0.1:6379`（**只绑本机**；本机 PPPoE 直连公网无 NAT，绑 0.0.0.0 等于直接暴露）
> - 密码：`123`
> - 宿主机 Java 服务用 `localhost:6379` 访问；容器之间用 `hmall-redis:6379` 或 `redis:6379`（compose 服务名）访问
> - 持久化：AOF（`appendonly yes`），数据在 `redis_data` 卷
> - 当前 **hmall 代码尚未使用 Redis**（购物车存 MySQL 的 `cart` 表），这个容器是为后续改造预留的


### 2. 确认 JDK 11

⚠️ **必须用 JDK 11**。JDK 17/21 会让 Seata 1.5.2 报
`InaccessibleObjectException: module java.base does not "opens java.lang"`。

```bash
# 按你本机的 JDK 11 实际安装位置设置，例如：
#   mise  : export JAVA_HOME=$(mise where java@11)
#   sdkman: export JAVA_HOME=$HOME/.sdkman/candidates/java/11.0.x-tem
#   Arch  : export JAVA_HOME=/usr/lib/jvm/java-11-openjdk
export JAVA_HOME=/path/to/jdk-11
export PATH="$JAVA_HOME/bin:$PATH"
java -version   # 应该输出 11.x
```

### 3. 启动 6 个 Java 服务

```bash
cd ~/Projects/hmall
# 同上一节，换成你本机的 JDK 11 路径
export JAVA_HOME=/path/to/jdk-11
export PATH="$JAVA_HOME/bin:$PATH"

for s in user-service item-service cart-service pay-service trade-service hm-gateway; do
  nohup java -jar $s/target/$s.jar > /tmp/$s.log 2>&1 &
  sleep 2
done

sleep 60
# 检查
for s in user-service item-service cart-service pay-service trade-service hm-gateway; do
  grep -q 'Started ' /tmp/$s.log && echo "✅ $s" || echo "❌ $s"
done
```

> 如果 jar 不存在，先编译：
> ```bash
> mvn clean install -DskipTests
> ```

---

## 三、验证环境是否正常

```bash
# 1. Nacos 里应该有 7 个服务
curl -s "http://127.0.0.1:8848/nacos/v1/ns/catalog/services?hasIpCount=true&withInstances=false&pageNo=1&pageSize=20&namespaceId=" | python3 -m json.tool | grep '"name"'

# 2. 登录测试（走网关）
curl -s -X POST "http://127.0.0.1:8080/users/login" \
  -H 'Content-Type: application/json' \
  -d '{"username":"jack","password":"123"}'

# 3. 商品分页（应有 88476 条）
curl -s "http://127.0.0.1:8080/items/page?pageNo=1&pageSize=1" | head -c 200
```

**测试账号**：`jack` / `123`（余额 100 万）

---

## 四、环境里踩过的坑（重装时会再遇到）

### 坑 1：`mysql_data` 卷不存在

原 compose 里 `mysql_data` 标了 `external: true`，但宿主机没这个卷，`docker compose up` 直接报错
`external volume "mysql_data" not found`。

**已修**：改成 compose 自管理（删掉 `external: true`）。

### 坑 2：RabbitMQ 脚本 Permission denied

`docker/rabbitmq/*.sh` 从 Git 拉下来是 `644`，且是**只读 bind mount**，
容器内 `chmod +x` 会报 `Read-only file system`，导致 `&&` 链断裂、容器 exit 126。

**已修**：entrypoint 改成用 `bash` 显式调用，不依赖可执行位：
```yaml
entrypoint: ["/bin/bash", "-c", "bash /usr/local/bin/init-vhost.sh & exec bash /usr/local/bin/custom-entrypoint.sh"]
```

### 坑 3：vhost 不一致

`trade-service/application.yaml:29` 用 `virtual-host: /hmall`，
但 compose 里 `RABBITMQ_DEFAULT_VHOST: /`。

**已修**：改成 `/hmall`。

### 坑 4：延迟队列插件与 RabbitMQ 4.x 不兼容（重要）

`rabbitmq:latest` 现在是 **4.4.0**，加载延迟插件会直接报错：

```
Plugin doesn't support current server version.
Actual broker version: "4.4.0", supported by the plugin: ["3.7.0", "3.8.0"]
```

换成官方最新插件 v4.2.0 也一样（只支持服务端 4.2.0）。**官方没有 4.4.x 对应的插件**。

**所以必须用 `rabbitmq:3.8-management`**，项目自带的
`rabbitmq_delayed_message_exchange-3.8.17.8f537ac.ez` 才能加载。

而 `trade-service` 的 `OrderDelayMessageListener` 有 `delayed = "true"`，
**没有这个插件服务起不来**，订单超时关单功能直接失效。

### 坑 5：Seata 与 JDK 21 不兼容

Seata 1.5.2 用的 cglib 3.1 反射访问 JDK 内部 API，JDK 17+ 默认禁止：

```
java.lang.reflect.InaccessibleObjectException:
Unable to make ... ClassLoader.defineClass accessible:
module java.base does not "opens java.lang" to unnamed module
```

**已解决**：改用 JDK 11。

替代方案（如果以后必须用 JDK 21）：
```bash
java --add-opens java.base/java.lang=ALL-UNNAMED -jar xxx.jar
```

### 坑 6：Nacos 共享配置缺失

服务的 `bootstrap.yaml` 引用了 5 个共享配置，**这些不在代码仓库里**：

- `shared-jdbc.yaml`
- `shared-log.yaml`
- `shared-swagger.yaml`
- `shared-mq.yaml`
- `shared-seata.yaml`

配置文件在 `docker/nacos/configs/`，导入命令：

```bash
cd ~/Projects/hmall/docker/nacos/configs
for f in shared-jdbc shared-log shared-swagger shared-mq shared-seata gateway; do
  curl -s -X POST "http://127.0.0.1:8848/nacos/v1/cs/configs" \
    -d "dataId=${f}.yaml" -d "group=DEFAULT_GROUP" -d "type=yaml" \
    --data-urlencode "content@${f}.yaml" > /dev/null && echo "✅ ${f}.yaml"
done
```

### 坑 7：网关路由也在 Nacos 里

`hm-gateway` 本地配置**没有路由规则**，全在 Nacos 的 `gateway.yaml`。
缺了它网关对所有请求返回 404。

**已补**：见 `docker/nacos/configs/gateway.yaml`。

---

## 五、停止服务

```bash
# 停 Java 服务
pkill -f 'service.jar|gateway.jar'

# 停容器（保留数据）
cd ~/Projects/hmall/docker && docker compose stop

# 彻底删除（含数据卷，慎用）
docker compose down -v
```

---

## 六、当前完成度

| 功能 | 状态 |
|---|---|
| 6 个 Java 服务启动 | ✅ |
| Nacos 服务注册（7 个） | ✅ |
| 网关路由转发 | ✅ |
| 用户登录（JWT） | ✅ |
| 商品分页 / 详情 | ✅ 88476 条数据 |
| 购物车 | ✅ |
| RabbitMQ + 延迟队列插件 | ✅ 已启用 |
| Seata 分布式事务 | ✅ 服务已注册 |
| **ES 商品搜索** | ⚠️ 索引为空，需导入数据 |
