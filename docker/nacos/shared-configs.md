# hmall · Nacos 共享配置（必须手动导入，否则服务起不来）

> **这份是改过后的最终版**，按实际代码核对过，不是照抄课程。
> 导入方式：<http://127.0.0.1:8848/nacos/>（账号/密码都是 `nacos`）
> → 配置管理 → 配置列表 → 右侧 `+`
> → Data ID 填下表名字，Group 填 `DEFAULT_GROUP`，格式选 `YAML`

---

## 需要建几个？

| 服务 | 依赖的共享配置 |
|---|---|
| hm-gateway | shared-log |
| user-service | shared-jdbc、shared-log、shared-swagger、shared-mq |
| cart-service | shared-jdbc、shared-log、shared-swagger |
| item-service | shared-jdbc、shared-log、shared-swagger |
| trade-service | shared-jdbc、shared-log、shared-swagger、shared-seata |
| pay-service | shared-jdbc、shared-log、shared-swagger、shared-mq |
| （暂未接入） | shared-redis ← 已建好，未引用 |

**共 6 个**，全在 `DEFAULT_GROUP`。

> 注：`shared-redis.yaml` 已建好，但**目前没有任何服务在 `bootstrap.yaml` 里引用它**，
> 所以它暂时不会生效。等要把购物车改存 Redis 时，按下面第 6 节的说明加引用即可。

---

## 1. `shared-jdbc.yaml`

数据库连接。地址由各服务自己的 `application-local.yaml` 里的 `hm.db.*` 提供（端口 3307，密码 123）。

```yaml
spring:
  datasource:
    url: jdbc:mysql://${hm.db.host:127.0.0.1}:${hm.db.port:3307}/${hm.db.database}?useUnicode=true&characterEncoding=utf8&serverTimezone=Asia/Shanghai&allowPublicKeyRetrieval=true&useSSL=false
    driver-class-name: com.mysql.cj.jdbc.Driver
    username: root
    password: ${hm.db.pw:123}
mybatis-plus:
  configuration:
    map-underscore-to-camel-case: true
  global-config:
    db-config:
      id-type: auto
      update-strategy: not_null
```

---

## 2. `shared-log.yaml`

```yaml
logging:
  level:
    com.hmall: debug
  pattern:
    dateformat: HH:mm:ss:SSS
  file:
    path: "logs/${spring.application.name}"
```

---

## 3. `shared-swagger.yaml`

```yaml
knife4j:
  enable: true
  openapi:
    title: ${spring.application.name}
    description: "hmall 微服务接口文档"
    email: hmall@example.com
    concat: hmall
```

---

## 4. `shared-mq.yaml`

只有 user-service 和 pay-service 用。vhost 必须是 `/hmall`，和 `trade-service/application.yaml:29` 保持一致。

```yaml
spring:
  rabbitmq:
    host: 127.0.0.1
    port: 5672
    virtual-host: /hmall
    username: hmall
    password: "123"
    listener:
      simple:
        prefetch: 1
        acknowledge-mode: auto
        retry:
          enabled: true
          initial-interval: 1000ms
          multiplier: 1
          max-attempts: 3
```

---

## 5. `shared-seata.yaml`

⚠️ **注意**：`cart-service` / `trade-service` / `item-service` 的 `application.yaml` 里
seata 用的是 `registry.type: file` + `grouplist: 127.0.0.1:8099`，
**不经过 Nacos 注册**。所以这份配置实际上用不到 Nacos 注册中心，
但 `trade-service` 的 `bootstrap.yaml` 引用了它（缺了会报错），建一个最小版即可：

```yaml
seata:
  enabled: true
  tx-service-group: hmall
  service:
    vgroup-mapping:
      hmall: default
    grouplist:
      default: 127.0.0.1:8099
  registry:
    type: file
  data-source-proxy-mode: AT
```

---

## 验证

5 个配置都建好后，检查：

```bash
curl -s "http://127.0.0.1:8848/nacos/v1/cs/configs?dataId=shared-jdbc.yaml&group=DEFAULT_GROUP&tenant=" | head -5
```

能返回 YAML 内容即为成功。

---

## 6. `shared-redis.yaml`

Redis 容器（`hmall-redis`）的连接配置。

⚠️ **Spring Boot 2.7 的前缀是 `spring.redis`**，不是 Boot 3.x 的 `spring.data.redis`。
本项目是 Boot 2.7.12，写错前缀会静默不生效（连不上 Redis 也不报配置错误）。
已用 `javap` 从 `spring-boot-autoconfigure-2.7.12.jar` 的 `RedisProperties` 字节码核实：
`@ConfigurationProperties(prefix="spring.redis")`。

```yaml
spring:
  redis:
    host: ${hm.redis.host:127.0.0.1}
    port: ${hm.redis.port:6379}
    password: ${hm.redis.pw:123}
    database: 0
    timeout: 3000ms
    lettuce:
      pool:
        max-active: 8
        max-idle: 8
        min-idle: 0
        max-wait: -1ms
```

地址/密码用 `${hm.redis.*}` 占位符，风格与 `shared-jdbc.yaml` 的 `${hm.db.*}` 一致，
需要覆盖时在各服务的 `application-local.yaml` 里写 `hm.redis.host` 等即可。

### 怎么让它生效

**目前没有任何服务引用它**（`bootstrap.yaml` 里都没有 `shared-redis.yaml`），
所以这份配置现在只是"存着"，不会加载。要让某个服务用上 Redis，需要两步：

**步骤 1**：该服务 `pom.xml` 加依赖（当前项目**完全没有** redis 依赖）

```xml
<!-- cart-service/pom.xml -->
<dependency>
    <groupId>org.springframework.boot</groupId>
    <artifactId>spring-boot-starter-data-redis</artifactId>
</dependency>
```

> 版本不用写，根 pom 的 `spring-boot-starter-parent 2.7.12` 已管理。

**步骤 2**：该服务 `bootstrap.yaml` 的 `shared-configs` 里追加

```yaml
          - dataId: shared-redis.yaml # 共享redis配置
```

改完重启服务，日志里应能看到 Nacos 加载了 `shared-redis.yaml`。

### 验证配置已生效（改完代码后）

```bash
# 1. Nacos 能读到
curl -s "http://127.0.0.1:8848/nacos/v1/cs/configs?dataId=shared-redis.yaml&group=DEFAULT_GROUP"

# 2. 服务启动日志里有这条
grep "shared-redis" logs/cart-service/spring.log

# 3. 代码里能注入成功（写个临时测试或看 RedisTemplate 是否可用）
```

---

## 另一种导入方式（命令行，可选）

如果不想点页面，可以直接 POST：

```bash
for f in shared-jdbc shared-log shared-swagger shared-mq shared-seata shared-redis; do
  curl -X POST "http://127.0.0.1:8848/nacos/v1/cs/configs" \
    -d "dataId=${f}.yaml" \
    -d "group=DEFAULT_GROUP" \
    -d "type=yaml" \
    --data-urlencode "content@/tmp/${f}.yaml"
done
```

（前提是你先把上面每段内容分别存成 `/tmp/shared-*.yaml`）

