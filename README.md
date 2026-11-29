# hmall · 黑马商城（微服务实践项目）

> 个人学习项目，2026-07 跟着黑马程序员微服务课程完成。
> **跟课程走的时间线：2026-07-08 → 07-27，共 20 天、14 次提交。**
> 本文档是复习用速览，环境搭建见 [docker/ENVIRONMENT.md](docker/ENVIRONMENT.md)。

**开发文档（docs/）**

| 文档 | 内容 |
|---|---|
| [docs/search-service.md](docs/search-service.md) | 搜索服务拆分 + MySQL→ES 数据同步（AOP + MQ） |

---

## 一句话定位

**把单体电商拆成 8 个微服务，练的是"服务怎么拆、拆完怎么通信、出问题怎么兜底"。**

技术栈：Spring Cloud Alibaba 2021.0.4 + Nacos + OpenFeign + Gateway + Sentinel + Seata + RabbitMQ

---

## 一、8 个模块，各管什么

```
hmall (父 POM)
├── hm-gateway       网关：统一入口 + JWT 鉴权 + 路由
├── hm-api           远程调用接口层：Feign Client + DTO + 降级
├── hm-common        公共模块：统一返回 R + 异常处理 + 用户上下文 + MQ 配置
├── user-service     用户：登录发 JWT、余额扣减、收货地址
├── item-service     商品：分页查询、库存扣减/恢复、ES 搜索
├── cart-service     购物车：增删改查（Redis）
├── trade-service    交易：下单、取消、支付状态同步  ← 最核心
└── pay-service      支付：余额支付、支付流水
```

**分层依赖方向**：`gateway / 各业务服务` → `hm-api` → `hm-common`

---

## 二、三个核心链路（面试必问，重点看这里）

### 链路 1：登录与鉴权

```
前端 POST /users/login
  ↓ 网关放行（excludePaths 里有 /users/login）
user-service 校验用户名密码
  ↓ 用 hmall.jks 私钥签发 JWT
返回 token
  ↓ 后续请求带 Authorization: <token>
网关 AuthGlobalFilter 拦截
  ↓ 用公钥解析 token，拿到 userId
把 userId 塞进请求头，透传给下游服务
  ↓
下游服务 UserInfoInterceptor 拦截器读请求头 → 存入 UserContext(ThreadLocal)
```

**关键类**
- `hm-gateway/filter/AuthGlobalFilter.java` — 网关鉴权入口
- `hm-gateway/utils/JwtTool.java` — JWT 签发/解析（RSA 非对称）
- `hm-common/interceptor/UserInfoInterceptor.java` — 下游读取用户身份
- `hm-common/utils/UserContext.java` — ThreadLocal 存当前用户

**为什么用非对称加密？** 网关用公钥验签，各服务只拿公钥；只有 user-service 有私钥能签发。就算某个服务被攻破，也伪造不出 token。

---

### 链路 2：下单（分布式事务 + 跨服务调用）

```
POST /orders
  ↓
trade-service.OrderServiceImpl#createOrder
  ↓ @GlobalTransactional（Seata AT 模式）
  1. itemClient.queryItemByIds(ids)      → 调 item-service 查商品价格
  2. 计算总价，写 order 表
  3. 写 order_detail 表（批量）
  4. itemClient.deductStock(details)     → 调 item-service 扣库存
  5. cartClient.deleteCartItemByIds(ids) → 调 cart-service 清购物车
```

**关键点：`@GlobalTransactional` 保证跨服务的一致性。**

如果第 4 步扣库存失败，第 2、3 步写进 trade 库的订单要回滚——这是本地事务做不到的，必须靠 Seata 的全局事务。

**关键类**
- `trade-service/service/impl/OrderServiceImpl.java` — 下单主逻辑
- `hm-api/client/ItemClient.java` — Feign 声明
- `hm-api/client/fallback/ItemClientFallback.java` — 降级（见下）

---

### 链路 3：订单超时自动关单（RabbitMQ 延迟队列）⚠️ 半成品

> **重要：这条链路只做完了一半。**
> 消费者写了，但**下单时没有发送延迟消息**（全项目搜不到 `convertAndSend(DELAY_EXCHANGE_NAME...)`）。
> 也就是说：**延迟队列能被触发，但实际永远不会收到消息。**

设计意图是这样：

```
用户下单 →（本该发一条延迟消息，30 分钟后投递）← 这一步没实现
  ↓
30 分钟后，消息进 trade.delay.order.queue
  ↓
OrderDelayMessageListener 收到
  ↓ 查订单状态
  ├── 状态不是"未支付"      → 不管（已付款/已取消）
  ├── 已支付但状态没更新     → 补偿：markOrderPaySuccess()
  ├── 未支付               → cancelOrder() 取消订单
  └── 查不到支付单          → 只记日志，不敢乱取消
```

**关键类**
- `trade-service/listener/OrderDelayMessageListener.java` ← **消费者（已完成）**
- `trade-service/constants/MQConstants.java` — 交换机/队列/路由键名字
- ❌ **缺失**：`OrderServiceImpl#createOrder` 里应该有一条发送延迟消息的代码

**补全它只需要 3 行**（如果以后要补）：

```java
// 在 createOrder 返回前
rabbitTemplate.convertAndSend(
    MQConstants.DELAY_EXCHANGE_NAME,
    MQConstants.DELAY_ORDER_KEY,
    order.getId(),
    message -> {
        message.getMessageProperties().setDelay(30 * 60 * 1000); // 30 分钟
        return message;
    });
```

**面试时怎么说**：老实说「消费者写了，生产端还没接上」。这比被问住强。

---

### 链路 3.5：支付成功通知交易服务（这条是通的 ✅）

```
pay-service.PayOrderServiceImpl:72
  → rabbitTemplate.convertAndSend("pay.direct", "pay.success", orderId)
  ↓
trade-service PayStatusListener 收到
  → markOrderPaySuccess(orderId)  把订单状态改成"已支付"
```

**关键类**
- `trade-service/listener/PayStatusListener.java` — 消费者
- `pay-service/service/impl/PayOrderServiceImpl.java:72` — 发送方

**这条链路是完整的**，支付成功后订单状态会自动更新。

---

## 三、"坑"与设计亮点（这才是能讲的地方）

### ① Feign 降级：同一个接口，两种处理策略

`ItemClientFallback` 里对三个方法做了**不同的降级处理**：

```java
// 查商品：失败返回空集合（让调用方自己判断，不炸）
queryItemByIds() → return CollUtils.emptyList();

// 扣库存：必须抛异常（否则事务不回滚，库存对不上）
deductStock()    → throw new BizIllegalException(cause);

// 恢复库存：同样必须抛异常
restoreStock()   → throw new BizIllegalException(cause);
```

**这说明：降级不是一律"返回兜底值"，而是按业务语义决定。** 查询类可以容忍失败，写操作类必须让事务感知到。

---

### ② 延迟队列的三种边界情况

`OrderDelayMessageListener` 里没有简单地"超时就取消"，而是分流处理：

| 情况 | 处理 | 为什么 |
|---|---|---|
| 订单已支付但状态没更新 | 补偿更新为已支付 | MQ 消息可能丢过，不能误杀 |
| 未支付 | 取消订单 | 正常路径 |
| 查不到支付单 | **只记日志，不取消** | 可能是查询服务降级了，贸然取消会误伤真实订单 |

**第 3 条是最容易想到但最容易写错的**：如果无脑取消，服务降级时会大量误杀订单。

---

### ③ 网关是双路由机制

项目里其实有**两套**路由：

| 机制 | 配置在哪 | 现状 |
|---|---|---|
| **静态路由** | Nacos `gateway.yaml` → `spring.cloud.gateway.routes` | ✅ 当前生效 |
| **动态路由** | Nacos `gateway-routes.json` + `DynamicRouteLoader` | ⚠️ 代码在，Nacos 里没配 |

`DynamicRouteLoader` 监听 Nacos 配置变更，**改完路由不用重启网关**，直接热更新。

**这是本项目的技术亮点之一**：路由配置运行时可改。

---

### ④ Nacos 配置集中管理

5 个服务各有自己的 `application-local.yaml`（只放数据库地址），
公共部分全部从 Nacos 拉：

| 配置 | 内容 | 谁用 |
|---|---|---|
| `shared-jdbc.yaml` | 数据源 + MyBatis-Plus | 5 个业务服务 |
| `shared-log.yaml` | 日志格式 | 全部 |
| `shared-swagger.yaml` | Knife4j 文档 | 5 个业务服务 |
| `shared-mq.yaml` | RabbitMQ 连接 | user / pay |
| `shared-seata.yaml` | 分布式事务 | trade |

**好处**：改数据库密码只改 Nacos 一处，重启即可，不用改 5 个仓库。

---

## 四、本地跑起来

**完整步骤见 [docker/ENVIRONMENT.md](docker/ENVIRONMENT.md)**，这里只给最短路径：

```bash
# 1. 起 7 个容器（mysql/nacos/mq/seata/sentinel/es/kibana）
cd ~/Projects/hmall/docker && docker compose up -d

# 2. 必须用 JDK 11（Seata 1.5.2 与 JDK 17+ 不兼容）
#    换成你本机的 JDK 11 路径，例如 mise: $(mise where java@11)
export JAVA_HOME=/path/to/jdk-11
export PATH="$JAVA_HOME/bin:$PATH"

# 3. 起 6 个服务
cd ~/Projects/hmall
for s in user-service item-service cart-service pay-service trade-service hm-gateway; do
  nohup java -jar $s/target/$s.jar > /tmp/$s.log 2>&1 &
  sleep 2
done
```

**访问入口**：<http://127.0.0.1:8080>
**Nacos 控制台**：<http://127.0.0.1:8848/nacos/>（`nacos`/`nacos`）
**测试账号**：`jack` / `123`

---

## 五、当前完成度（诚实版）

| 功能 | 状态 | 说明 |
|---|---|---|
| 6 个服务启动 + 注册 Nacos | ✅ | 实测通 |
| 网关鉴权 + 路由 | ✅ | JWT 签发/校验正常 |
| 用户登录 / 余额扣减 | ✅ | |
| 商品分页（88476 条） | ✅ | |
| 购物车 | ✅ | Redis 存储 |
| 下单（Seata 全局事务） | ✅ | 代码完整 |
| 支付 + MQ 通知订单 | ✅ | `pay.direct` → `trade.pay.success.queue` |
| Feign 降级（Sentinel） | ✅ | `feign.sentinel.enabled: true` 已配 |
| **订单超时延迟队列** | ⚠️ | **只有消费者，没有发送方** |
| **ES 商品搜索** | ⚠️ | **索引为空，需导入数据** |
| **网关动态路由** | ⚠️ | **代码在，`gateway-routes.json` 未配** |
| Sentinel 限流规则 | ⚠️ | 依赖和开关都有，**没写过具体规则** |

---

## 六、如果再往下做，可以做什么

按性价比排序：

1. **ES 数据同步**（半天）：写个接口把 MySQL 的 8.8 万商品灌进 ES，搜索就活了
2. **Sentinel 规则**（半天）：给下单接口加 QPS 限流，控制台能看到效果
3. **链路追踪**（一天）：Sleuth + Zipkin，能看到一个请求跨了几个服务
4. **补测试**（持续）：现在几乎没单测

---

## 七、复习顺序建议

如果你想快速回忆，按这个顺序看代码：

1. `hm-gateway/filter/AuthGlobalFilter.java` — 理解鉴权怎么串起来
2. `trade-service/service/impl/OrderServiceImpl.java#createOrder` — 理解跨服务调用
3. `trade-service/listener/OrderDelayMessageListener.java` — 理解 MQ 兜底
4. `hm-api/client/fallback/ItemClientFallback.java` — 理解降级策略
5. `hm-gateway/route/DynamicRouteLoader.java` — 理解配置热更新

**看完这 5 个文件，整个项目的骨架就在脑子里了。**
