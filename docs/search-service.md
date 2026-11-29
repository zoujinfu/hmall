# 搜索服务拆分与索引同步

> 本文记录 `search-service` 的拆分过程与 MySQL → ES 的数据同步方案。
> 属于 2026-11 的二次开发，跟课程时间线（2026-07）不是一批内容。
>
> 相关提交：`bbf7dda feat(search): 搜索功能拆分为独立微服务 search-service`

---

## 一、为什么要拆

课程原版里，搜索代码是塞在 `item-service` 里的：`SearchController` + `ItemDoc` + ES 客户端全在商品服务。

问题在于两者的**压力特征完全不同**：

| | 商品服务（item-service） | 搜索服务（search-service） |
|---|---|---|
| 数据来源 | MySQL | Elasticsearch |
| 请求量 | 低（用户点进详情才查） | **高**（列表页、搜索框、热门词） |
| 延迟敏感度 | 中 | **高**（搜索慢 200ms 用户就走） |
| 扩容方式 | 加机器，但受数据库连接数限制 | 无状态，可以随便加实例 |

混在一起的结果是：**搜索流量一高，商品详情和库存扣减跟着遭殃**。所以按「数据从哪来服务就归谁」的原则拆开。

---

## 二、拆分边界

```
┌─────────────────┐         ┌──────────────────┐
│  item-service   │         │  search-service  │
│   端口 8081     │         │    端口 8087     │
├─────────────────┤         ├──────────────────┤
│ MySQL: hm-item  │         │ ES: items 索引   │
│ /items/**       │         │ /search/**       │
│ - 商品详情      │         │ - 关键词搜索     │
│ - 库存扣减      │         │ - 类目/品牌过滤  │
│ - 增删改        │         │ - 价格区间筛选   │
└────────┬────────┘         └────────┬─────────┘
         │                           │
         │   ┌─── MQ 通知变更 ───►   │
         │   │   (item.topic)        │
         └───┼───────────────────────┘
             │
     增删改后发消息，消费方回查后更新索引
```

**一条硬规矩：search-service 不能在搜索请求链路上调 item-service。**

理由：搜索是高频接口，如果每次搜索都要 Feign 回查商品服务，那 item-service 一慢，搜索立刻跟着慢，等于没拆。只有**异步消费消息**时才允许 Feign 回查（不在用户请求链路上，慢一点无所谓）。

---

## 三、search-service 结构

```
search-service/
└── src/main/java/com/hmall/search/
    ├── SearchApplication.java          启动类（@EnableFeignClients）
    ├── config/EsConfig.java            ES 客户端，支持单/多节点
    ├── controller/SearchController.java 对外接口 /search/list
    ├── domain/
    │   ├── dto/SearchItemDTO.java      返回给前端
    │   ├── po/ItemDocument.java        写入 ES 的文档
    │   └── query/SearchPageQuery.java  查询参数
    ├── listener/ItemSyncListener.java  MQ 消费
    └── service/
        ├── ISearchService.java
        └── impl/SearchServiceImpl.java
```

### 命名上刻意避开 `Item` 前缀

原版叫 `ItemDTO` / `ItemPageQuery` / `ItemDoc`，跟 `item-service` 里的类**同名**。两个服务来回切的时候，IDE 补全一选就错，改完还得回滚。

所以统一改成能自解释的名字：

| 原 | 现 | 理由 |
|---|---|---|
| `ItemDTO`（搜索用） | `SearchItemDTO` | 一看就知道是搜索的返回对象 |
| `ItemPageQuery` | `SearchPageQuery` | 同上 |
| `ItemDoc` | `ItemDocument` | 文档语义更明确 |

### EsConfig：单节点与多节点统一写法

```java
@Value("${spring.elasticsearch.rest.uris:http://127.0.0.1:9200}")
private String uris;

@Bean(destroyMethod = "close")
public RestHighLevelClient restHighLevelClient() {
    // 1. 按逗号切分配置里的地址
    List<String> addressList = new ArrayList<>();
    for (String uri : uris.split(",")) {
        String address = uri.trim();
        if (!address.isEmpty()) addressList.add(address);
    }
    if (addressList.isEmpty()) {
        throw new IllegalStateException("未配置 ES 地址：spring.elasticsearch.rest.uris");
    }
    // 2. 逐个解析成 HttpHost
    List<HttpHost> hostList = new ArrayList<>();
    for (String address : addressList) hostList.add(parseHttpHost(address));
    // 3. 可变参数，1 个和 N 个都能传
    HttpHost[] hosts = hostList.toArray(new HttpHost[0]);
    return new RestHighLevelClient(RestClient.builder(hosts));
}
```

`RestClient.builder()` 本身是可变参数，所以**单节点和多节点不需要写两套分支**，配置里一个地址就是单节点，逗号分隔就是集群。

配置示例：

```yaml
spring:
  elasticsearch:
    rest:
      uris: http://127.0.0.1:9200
      # 多节点：http://es1:9200,http://es2:9200,http://es3:9200
```

### SearchServiceImpl 三个要点

**1. 关键词走 `must`，过滤条件走 `filter`**

```java
// 参与打分 → must
if (StrUtil.isNotBlank(query.getKey())) {
    bool.must(QueryBuilders.matchQuery("name", query.getKey()));
}
// 不参与打分 → filter（能走查询缓存，比 must 快）
if (StrUtil.isNotBlank(query.getCategory())) {
    bool.filter(QueryBuilders.termQuery("category", query.getCategory()));
}
```

`must` 和 `filter` 查出来的结果一样，区别是 `must` 会算相关性得分（`_score`），`filter` 不算。类目、品牌、价格这种「要么符合要么不符合」的条件，不需要算分，用 `filter` 能走缓存，性能更好。

**2. 深分页保护**

```java
if (from + size > MAX_RESULT_WINDOW) {   // MAX_RESULT_WINDOW = 10000
    log.warn("分页过深，from+size={} 超过 {}，返回空结果", from + size, MAX_RESULT_WINDOW);
    return new PageDTO<>(0L, 0L, new ArrayList<>());
}
```

ES 默认 `index.max_result_window = 10000`，`from + size` 超了会直接抛异常。这里提前拦住，返回空结果而不是让异常穿透到前端。

生产环境真正的解是 `search_after` 或 `scroll`，但那是另一个话题。

**3. `pages` 自己算**

`PageDTO` 的构造器是 `(total, pages, list)`，`pages` 得自己求：

```java
long pages = total > 0 ? (total + size - 1) / size : 0;
```

用整数除法去掉小数部分，效果等同于向上取整，但不会有浮点误差。

### 索引 Mapping

```json
{
  "properties": {
    "id":           { "type": "keyword" },
    "name":         { "type": "text", "analyzer": "ik_max_word", "search_analyzer": "ik_smart" },
    "price":        { "type": "integer" },
    "image":        { "type": "keyword", "index": false },
    "category":     { "type": "keyword" },
    "brand":        { "type": "keyword" },
    "sold":         { "type": "integer" },
    "stock":        { "type": "integer" },
    "commentCount": { "type": "integer" },
    "isAD":         { "type": "boolean" },
    "updateTime":   { "type": "date", "format": "yyyy-MM-dd HH:mm:ss||strict_date_optional_time||epoch_millis" }
  }
}
```

**`text` vs `keyword` 怎么选：**

- `text` —— 要分词检索的（商品名）。`ik_max_word` 建索引时拆得细（"华为手机" → 华为、手机、华为手机），`ik_smart` 搜索时拆得粗，能提高召回
- `keyword` —— 要精确匹配/聚合/排序的（类目、品牌、id）。不分词，整体存一个词
- `index: false` —— 图片 URL 只取不搜，不建索引省空间

**Mapping 只有一个坑，但很疼：**

`request.mapping(...)` 只接受 `{"properties": {...}}`，**不能**带外层的 `"mappings"`：

```json
// ❌ 错：多包了一层
{ "mappings": { "properties": { ... } } }

// ✅ 对
{ "properties": { ... } }
```

写错了会报 `mapper_parsing_exception: Root mapping definition has unsupported parameters`。

---

## 四、MySQL → ES 数据同步

这是整个方案里最难的部分。核心问题是：**商品改了，ES 怎么知道？**

两条路：

| 方案 | 做法 | 优缺点 |
|---|---|---|
| 全量 | 定时任务把整张表刷进 ES | 简单，但数据量大时跑不动，中间态不可用 |
| **增量（本方案）** | 改一条发一条消息 | 实时，但要做好消息可靠性 |

实际工程里两个都要：**增量保证实时，全量做兜底重建**。

### 4.1 为什么用 MQ 而不是直接调接口

商品服务改完数据，直接 Feign 调 search-service 说"我改了"行不行？

不行，三个原因：

1. **耦合**：item-service 得知道 search-service 的地址，search 挂了商品也改不了
2. **延迟**：同步调用，search 慢一点商品接口就慢
3. **丢数据**：调用失败就没了，没有重试机制

MQ 把这三点都解决了：解耦、异步、自带重试。

### 4.2 交换机与队列设计

```
item.topic  (topic 类型)
   ├── item.save    → search.item.sync.queue          商品新增/修改/上下架/库存变
   └── item.delete  → search.item.sync.queue.delete   商品删除
```

**为什么要两个队列？** 因为失败语义不同：

- **save**：消费端要能查到数据才能写索引，查不到就是异常，应该重试
- **delete**：删除是幂等的，索引里本来没有也算成功

混在一个队列里，处理逻辑要写一堆 if，还容易互相干扰。

**常量定义在 `hm-common`，两边共用：**

```java
public interface MqConstants {
    String ITEM_EXCHANGE_NAME = "item.topic";
    String ITEM_SYNC_QUEUE_NAME = "search.item.sync.queue";
    String ITEM_SAVE_KEY = "item.save";
    String ITEM_DELETE_KEY = "item.delete";
}
```

放 common 的原因很简单：**生产方和消费方必须用同一个字符串**。两边各写一遍，改名字的时候漏一处就是线上事故。

### 4.3 消息只带 id，不带数据

```java
rabbitTemplate.convertAndSend(MqConstants.ITEM_EXCHANGE_NAME, routingKey, itemId);
//                                                             ↑ 就一个 Long
```

为什么不把整个商品对象发过去？

因为**消息里的数据可能已经过期了**：

```
T1  item-service 改商品 A 价格 → 发消息（价格 100）
T2  用户又改了一次       → 发消息（价格 200）
T3  消息 1 到达，写索引 → 价格 100（错！）
T4  消息 2 到达，写索引 → 价格 200（对了）
```

顺序错乱时中间态是错的。如果 T3 到 T4 之间有用户搜索，他看到的是旧价格。

**只发 id，消费端自己去查最新数据**，就永远拿到当前值，天然规避这个问题。

### 4.4 生产端：AOP + 注解，不侵入业务代码

最早的做法是在 Controller 每个方法末尾手写 `rabbitTemplate.convertAndSend(...)`：

```java
// ❌ 侵入式：发消息的逻辑和业务逻辑混在一起
@PostMapping
public void saveItem(@RequestBody ItemDTO item) {
    itemService.save(BeanUtils.copyBean(item, Item.class));
    rabbitTemplate.convertAndSend(MqConstants.ITEM_EXCHANGE_NAME, MqConstants.ITEM_SAVE_KEY, item.getId());
}
```

问题：4 个方法要改 4 处，以后加方法还得记得加。发了什么、什么条件下发，全靠人背。

**改成注解驱动**，业务代码只多一行：

```java
@PostMapping
@ItemChange(value = ItemChange.Kind.SAVE, id = "#item.id")
public void saveItem(@RequestBody ItemDTO item) {
    itemService.save(BeanUtils.copyBean(item, Item.class));
}
```

思路跟 `@Transactional` 一样：**声明「这个方法改动了商品」，怎么发消息不归你管。**

#### 注解定义

```java
@Target(ElementType.METHOD)
@Retention(RetentionPolicy.RUNTIME)
public @interface ItemChange {

    Kind value();          // SAVE / DELETE

    String id();           // SpEL 表达式，从入参取 id

    enum Kind {
        SAVE,      // 新增 / 修改 / 上下架 / 库存变化
        DELETE     // 删除
    }
}
```

#### 切面

```java
@Around("@annotation(itemChange)")
public Object around(ProceedingJoinPoint pjp, ItemChange itemChange) throws Throwable {
    // 1. 先执行原方法。抛异常时后面不执行，消息不会发 —— 这是对的
    Object result = pjp.proceed();

    // 2. 按注解里的表达式取 id
    Long itemId = evaluateId(pjp, itemChange.id());
    if (itemId == null) {
        log.warn("商品变更注解中商品id为空, 商品变更消息发送失败");
        return result;
    }

    // 3. 按类型选 routingKey
    String routingKey = itemChange.value() == ItemChange.Kind.DELETE
            ? MqConstants.ITEM_DELETE_KEY : MqConstants.ITEM_SAVE_KEY;

    // 4. 发送。失败只记日志，不影响主业务
    try {
        rabbitTemplate.convertAndSend(MqConstants.ITEM_EXCHANGE_NAME, routingKey, itemId);
        log.info("商品变更消息已发送, 商品id: {},key: {}", itemId, routingKey);
    } catch (Exception e) {
        log.error("商品变更消息发送失败,key = {}, 商品id: {}", routingKey, itemId, e);
    }
    return result;
}
```

#### 用 SpEL 取 id 的原因

注解要覆盖的场景差异很大：

| 方法 | 参数 | id 在哪 |
|---|---|---|
| `saveItem(ItemDTO item)` | 对象 | `item.getId()` |
| `updateItem(ItemDTO item)` | 对象 | `item.getId()` |
| `updateItemStatus(Long id, Integer status)` | 基本类型 | 就是 `id` |
| `deleteItemById(Long id)` | 基本类型 | 就是 `id` |

写死在切面里判断类型不可靠。用 SpEL 让使用方声明最直接：

```java
@ItemChange(value = ItemChange.Kind.SAVE, id = "#item.id")   // #变量名 = 方法形参名
@ItemChange(value = ItemChange.Kind.DELETE, id = "#id")
```

`MethodBasedEvaluationContext` 会按**方法形参名**建变量，所以 `#item` 对上的就是 `ItemDTO item` 这个参数。

```java
private Long evaluateId(ProceedingJoinPoint pjp, String expression) {
    MethodSignature methodSignature = (MethodSignature) pjp.getSignature();
    Method method = methodSignature.getMethod();
    MethodBasedEvaluationContext ctx = new MethodBasedEvaluationContext(
            pjp.getTarget(), method, pjp.getArgs(), nameDiscoverer);
    return parser.parseExpression(expression).getValue(ctx, Long.class);
}
```

> **依赖编译期参数名。** Spring Boot 的 `spring-boot-starter-parent` 默认给 maven-compiler-plugin 加了 `-parameters`，所以能拿到。如果报「找不到变量 id」，检查 pom 里 `<parameters>true</parameters>`。

#### 自动装配（这里的坑最多）

切面依赖 `RabbitTemplate`，但 `hm-common` 里 spring-rabbit 是 `provided`，**没引 MQ 的服务（cart/user/pay/gateway）如果被强行注入，会 `NoClassDefFoundError` 启动失败**。

```java
@Configuration
@ConditionalOnClass(RabbitTemplate.class)   // 只有引了 amqp 的服务才装配
public class ItemChangeAspectConfig {

    @Bean
    @ConditionalOnMissingBean
    public ItemChangeAspect itemChangeAspect(RabbitTemplate rabbitTemplate) {
        return new ItemChangeAspect(rabbitTemplate);
    }
}
```

然后在 `hm-common/src/main/resources/META-INF/spring.factories` 里注册：

```properties
org.springframework.boot.autoconfigure.EnableAutoConfiguration=\
  com.hmall.common.config.MyBatisConfig,\
  com.hmall.common.config.JsonConfig,\
  com.hmall.common.config.MvcConfig,\
  com.hmall.common.config.MqConfig,\
  com.hmall.common.itemsync.ItemChangeAspectConfig
```

**为什么不用 `@ConditionalOnBean`？** 自动配置类由 `spring.factories` 加载，处理时机早，那时 `RabbitTemplate` 可能还没注册，条件判为 false，**切面静默不创建、注解全部失效、且不报错**。这种 bug 极难排查。`@ConditionalOnClass` 判的是「类在不在 classpath」，没有时序问题。

### 4.5 消费端

```java
@RabbitListener(bindings = @QueueBinding(
        value = @Queue(name = MqConstants.ITEM_SYNC_QUEUE_NAME, durable = "true"),
        exchange = @Exchange(name = MqConstants.ITEM_EXCHANGE_NAME, type = ExchangeTypes.TOPIC),
        key = MqConstants.ITEM_SAVE_KEY
))
public void handleSave(Long itemId) {
    try {
        iSearchService.syncItem(itemId);
    } catch (Exception e) {
        log.error("新增商品失败，商品id：{}", itemId, e);
        throw e;    // ← 必须抛，否则消息被 ack，数据永久丢失
    }
}
```

**`throw e` 这一行是关键。** 如果只 `log.error` 不抛，Spring AMQP 认为处理成功，消息确认掉，`max-attempts: 3` 的重试机制形同虚设。

核心逻辑在 `SearchServiceImpl.syncItem`：

```java
public void syncItem(Long itemId) {
    ItemDTO item = itemClient.queryItemById(itemId);

    // 商品不存在 / 已下架 → 从索引移除
    // 不能只 return：上架时写进索引的旧文档还在，用户会搜到点不开的商品
    if (item == null || item.getStatus() == null || item.getStatus() != 1) {
        log.info("商品 {} 不存在或已下架，从索引移除", itemId);
        deleteStrict(itemId);
        return;
    }

    ItemDocument doc = BeanUtil.copyProperties(item, ItemDocument.class);
    IndexRequest request = new IndexRequest(INDEX)
            .id(String.valueOf(itemId))
            .source(JSONUtil.toJsonStr(doc), XContentType.JSON);
    client.index(request, RequestOptions.DEFAULT);
}
```

**`deleteStrict` 与普通 `deleteItem` 的区别：**

```java
private void deleteStrict(Long itemId) {
    try {
        client.delete(new DeleteRequest(INDEX, String.valueOf(itemId)), RequestOptions.DEFAULT);
    } catch (ElasticsearchException e) {
        if (e.status() != null && e.status().getStatus() == 404) {
            return;                     // 本来就没有，等于已删除，算成功
        }
        throw e;                        // 集群挂了之类，必须抛出去重试
    }
}
```

普通 `deleteItem` 会吞异常（只打日志），那是给非 MQ 场景用的。**MQ 消费场景不能吞**，吞了消息就被 ack，索引永久脏。

---

## 五、完整数据流

```
用户点「新增商品」
  ↓
POST /items  →  ItemController.saveItem
  ↓
itemService.save(entity)           写 MySQL
  ↓
AOP 切面拦截（@ItemChange）
  ↓  取 id = #item.id
rabbitTemplate.convertAndSend("item.topic", "item.save", 100002672307)
  ↓
RabbitMQ 路由
  ↓
search.item.sync.queue
  ↓
ItemSyncListener.handleSave(100002672307)
  ↓
iSearchService.syncItem(itemId)
  ↓
itemClient.queryItemById(itemId)   ← Feign 回查最新数据
  ↓  status == 1 ?
  ├── 是 → client.index(...)       写入 ES
  └── 否 → deleteStrict(itemId)    从 ES 移除
  ↓
用户搜索时能查到（或查不到）
```

---

## 六、几个设计取舍

### ① 为什么用「最终一致」而不是强一致

ES 和 MySQL 是两个独立存储，做不到强一致（除非上分布式事务，那性能受不了）。

电商业务能接受：商品刚改完，搜索里慢 1 秒才更新。用户不会因为 1 秒的延迟而不买。

**这不是妥协，是需求本身决定的。** 如果做的是金融账务，那必须强一致；商品搜索不需要。

### ② 为什么 search-service 不参与 Seata

Seata 的全局事务是为了保证「跨库写入要么全成功要么全回滚」。而 search-service 写的是 ES，本来就不在事务范围内，硬塞进去只会拖慢整个链路。

**正确的做法是承认它不一致，然后用补偿机制兜住**（消息重试、定时全量重建）。

### ③ 消息丢了怎么办

现在这套是「发出去就不管了」，有几个漏洞：

1. 发消息时 MQ 挂了 → 消息丢了（只打了 error 日志）
2. 消费重试 3 次仍失败 → 消息被丢弃（没有死信队列）

生产环境要补：

- **发送端**：`RabbitTemplate.setConfirmCallback` 确认投递成功，失败落「本地消息表」
- **消费端**：配 DLQ（死信队列），把处理不掉的消息收集起来人工排查
- **兜底**：定时任务全量重建索引，每天凌晨来一遍

作业阶段做不到这么全，但**要知道漏在哪**。

---

## 七、踩过的坑（按排查难度排序）

| # | 现象 | 根因 | 修法 |
|---|---|---|---|
| 1 | `CompletionFailure: 找不到 Page`，错误信息伪装成 `compiler message file broken` | `hm-common` 把 mybatis-plus 设成 `provided`，不传递 | search-service 补 `mybatis-plus-extension` 的 `provided` 依赖 |
| 2 | `Root mapping definition has unsupported parameters: [mappings : {...}]` | `request.mapping()` 只接受 `{"properties":{}}`，模板多包了一层 | 去掉外层 `"mappings"` |
| 3 | `NoSuchBeanDefinitionException: ISearchService` | `SearchServiceImpl` 忘加 `@Service` | 加 `@Service` |
| 4 | `ACCESS_REFUSED - Login was refused` | item-service 的 `bootstrap.yaml` 没加 `shared-mq.yaml`，用 guest 连 | shared-configs 补一行 |
| 5 | `FeignException$NotFound [404] ... "path":"/"` | `ItemClient` 写的是 `@GetMapping("{id}")`，少了 `/items` | 改 `@GetMapping("/items/{id}")` |
| 6 | 下架后搜索还能搜到，点进去 404 | `syncItem` 里 status != 1 只 `return`，索引旧文档没删 | 改成 `deleteStrict(itemId)` |
| 7 | `InaccessibleObjectException ... java.base does not "opens java.lang"` | JDK 17+ 跑 Seata 的 cglib 3.1 | 必须用 JDK 11 |

---

## 八、已知不足

诚实列一下，免得以后忘了：

- [ ] **Gateway 路由未拆** —— `docker/nacos/configs/gateway.yaml` 里 `/search/**` 还挂在 item-service 上，要走网关必须改成 `lb://search-service`
- [ ] **全量导入脚本** —— 索引数据靠手动灌，没有自动重建
- [ ] **无死信队列** —— 消费重试 3 次后消息直接丢
- [ ] **发送端无确认** —— MQ 挂掉时消息静默丢失
- [ ] **`ItemDocument` 缺 `stock`** —— mapping 里有这个字段，但文档类没带，前端拿不到库存没法显示「缺货」
- [ ] **新增商品默认 `status=2`** —— 落库即下架，`syncItem` 会跳过写索引。演示时要手动上架

---

## 九、复习/交接重点

想快速理解这部分，按这个顺序看代码：

1. `hm-common/itemsync/ItemChange.java` —— 注解定义，看清 SAVE / DELETE 的语义
2. `hm-common/itemsync/ItemChangeAspect.java` —— 切面，理解 AOP 怎么取 id、怎么发消息
3. `item-service/controller/ItemController.java` —— 看注解怎么用，`id = "#item.id"` 和 `#id` 的区别
4. `search-service/listener/ItemSyncListener.java` —— 消费端，注意 `throw e`
5. `search-service/service/impl/SearchServiceImpl.java#syncItem` —— 核心逻辑，status 判断决定写还是删
6. `search-service/config/EsConfig.java` —— ES 客户端构建

**看懂这 6 个文件，整条链路的骨架就有了。**
