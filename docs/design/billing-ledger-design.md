# 计费聚合 · 内存小时聚合落库方案设计（token 统计 + 费用统计）

> 状态：**已实施（2026-12-25，B1–B4 完成，B4 待 robin 批准后提交）**；设计稿 v2 经 robin 拍板（D1–D3）并采纳 Q1–Q6，落地类名以代码为准：`BillingStatsStore`（原稿 `BillingStatsStore`）、`BillingStatsFlushRunner`（原稿 `BillingStatsFlushRunner`）。
> 说明（robin 2026-12-25 指示）：**MySQL 不存请求级流水**——按「路由规则 × 供应商账户 × 模型 × 小时」在内存聚合后再入库；请求级证据仍归企业版 Kafka + 数仓。v1 的逐请求明细表 / 队列背压 / 消费者扩容方案作废。
> 定位：**轻量级部署**（无 Kafka、无数仓）时的计费落库方案；内存聚合 + 批量 upsert 的 sink 同时作为**企业级部署**（Kafka + 数仓）的参考实现。
> 关联代码：`knot-gateway/.../runtime/AbstractGatewayRequestTemplate.java#publishTraffic`、`.../async/AsyncTaskCompletion.java#publish`、`kafka/msg/GatewayTrafficMsgDto.java`、`kafka/msg/BillingViewMsgDto.java`、`kafka/KafkaPublisher.java`、`adapter/model/usage/NormalizedUsage.java`、`knot-service/.../BillingService.java`
> 关联文档：`docs/tech/modules/06-计费规则及成本统计-技术方案.md`（§5/§6 已回写）、`docs/standards/rules/60-business-rules.md §8`、`docs/standards/rules/30-database-sql.md`、`docs/数据库表命名规范与重命名方案-2026-09-21.md`（`kr_` 运行时流水域；该文档明确预留：后续建流水表直接归入 `kr_`）

## 1. 背景与目标

现状：网关在请求终态算出 `NormalizedUsage`（计费视图：规则身份 + 标准用量 + 明细行 + 总价），只经 `GatewayTrafficMsgDto.billing`（`BillingViewMsgDto`）异步发 Kafka 供数仓消费；`kafka.enabled=false` 时 `KafkaPublisher` 不装配，**计费结果在网关侧零落库**。

**为什么聚合而不逐请求落库**：

| 对比 | 逐请求明细（v1，已废） | 小时聚合（v2） |
|---|---|---|
| 行数 | QPS × 86400，随流量线性涨 | 活跃维度组合数 × 24 × 实例数，**与请求量无关** |
| MySQL 定位 | 被当请求流水库用（定位错误） | 只存统计聚合，行数有上界 |
| 写入形态 | 每次请求入队、攒批 INSERT | 请求线程 O(1) 内存累加；定时绝对值快照 upsert |
| 请求级回溯 | 支持 | **不支持**（需要走企业版 Kafka 事件 / 数仓） |
| 背压 / 消费者扩容 | 队列会满，要讨论溢出与并行度 | **问题消失**：内存占用取决于维度基数，不取决于请求数；无队列、无 IO 等待 |

| # | 目标 | 说明 |
|---|---|---|
| G1 | 轻量部署可统计 | token 总量与费用按天 / 路由 / 供应商账户 / 模型 / 明细类型聚合可查 |
| G2 | 主链路开销固定 | 请求线程只做一次「投影 + map 桶累加」；写库在独立 flusher 线程定时完成 |
| G3 | 幂等 | 按实例写绝对快照（overwrite upsert）：重试、重放、多拍覆盖都不重复计数 |
| G4 | 企业级可参考 | 聚合键、快照行定义、幂等 upsert 与 flusher 语义作为 Kafka + 数仓消费端 sink 的参考；双开时可对账 |

非目标（明确不做）：不存请求级流水 / 单请求查询；不存 trace / request_id / 应用 / 消费者 / 模型池维度（控制基数，要加维再议）；不做扣费 / 预扣 / 余额；不做报表接口与前端；不做日汇总表（§7 给聚合 SQL，汇总走离线任务，对应 06 方案 §6）；不存上游 `upstream_usage` 原文；不变更主链路计费算法。

## 2. 部署形态与通道开关

| `kafka.enabled` | `knot.billing.ledger.enabled` | 形态 | 行为 |
|---|---|---|---|
| `true` | `false` | **企业级（默认推荐）** | 流量事件 → 数仓；MySQL 聚合不开 |
| `false` | `true` | **轻量级** | 内存小时聚合 → MySQL 聚合表 |
| `true` | `true` | 双开（过渡 / 对账） | 两路都记；事件与聚合同源 |
| `false` | `false` | 不落计费聚合 | 只在响应内计费，不持久化（现状） |

要点：

- **开关相互独立**，不从 `kafka.enabled=false` 隐式推导。
- `kafka.mock=true` 只打日志（`KafkaPublisher.logOnly()`），不是持久化通道，不顶替聚合表。
- **入账判据：`billing` 视图非空（`NormalizedUsage` 存在）才入账**。FREE 规则（`totalCost=0`）入账；未命中规则、失败、无 usage 不入账——「免费」与「没配置计费」保持两件事。
- 异步任务 1+N 事件：只对带计费视图的那条事件入账，不按 task 合并；提交阶段无费用不产生聚合。

## 3. 聚合键定义（robin：路由 + 供应商 + 模型）

| 维度 | 取字段 | 来源 | 说明 |
|---|---|---|---|
| 时间桶 | `bucket_hour` | `finishedAt` 截断到小时 | **取计费完成时点**（费用确认时刻）：事件生成即落当前桶，不存在历史桶迟到回填；跨天请求按完成时刻归属，口径写死 |
| 路由 | `rule_code` | `routing.ruleCode` | 路由规则 code |
| 供应商 | `provider_account_code` | `hit.providerAccountCode` | **供应商账户**：成本归集最小单元（同一供应商多账户各自核算）。若要供应商级（provider code），需账户→供应商映射，本期不做 join、不加列 |
| 模型 | `model_code` | `hit.modelCode` | 实际承接模型（池命中已在选路阶段展开为具体模型） |
| 币种 | `currency` | `billing.currency` | 进键：不同规则币种不同，混币 SUM 无意义；空值归一为 `''` |
| 实例 | `instance_id` | 启动时生成 `<nodeId>-<bootEpoch>` | 进键：绝对快照按实例隔离，多实例 / 重启互不覆盖（§5.3） |

**维度列必须 `NOT NULL DEFAULT ''`**（转投影时空值归一为空串）：MySQL UNIQUE 对 `NULL` 不去重，任一维为 NULL 时 upsert 会插出重复行、绝对值覆盖失效。这是硬约束。

不入键（基数控制）：`consumer_code` / `app_code` / `dept_code` / `pool_code` / `billing_mode` / `pricing_plan` / `billing_version`；需要时再加维，或走企业版请求级数仓。

## 4. 数据流

```
请求终态（非流式成功 / 流式收尾 / 终态异常 / 异步查询终态）
  └─ GatewayTrafficMsgDto.of(context, exchange, usage, ttftMs, error)   ← 两通道共用同一份事件快照
        ├─ eventPublisher.publish(trafficTopic, msg)          （Kafka，企业）
        └─ billingStatsStore.record(msg)                      （内存聚合，轻量）
             └─ BillingSampleConverter：billing == null 跳过；否则 → BillingSampleDto
                （桶键 + totalTokens + totalCost + details(type, unit, quantity, cost)）
             └─ ConcurrentHashMap<BucketKey, BucketAccumulator>：请求线程只做 O(1) 桶内累加（每桶一把锁）
  独立 flusher 线程，每 flush-interval-ms（默认 30s）一拍：
        取 dirty 桶的绝对快照（header 行 + 明细聚合行）
        → BillingStatsService.upsertBatch（@Transactional：两张表多行 upsert，绝对值覆盖）
        → 成功标记 flushedVersion；失败保持 dirty，下一拍重试（内存不丢）
        停机时重试用尽 → dirty 桶快照行写 JSONL 死信；启动时分段重放
```

投影只读 `GatewayTrafficMsgDto`，**不二次计算用量或价格**——桶字段是事件快照的子集，保证「数仓看到的 = MySQL 聚合看到的（同源）」。

## 5. 数据模型

### 5.1 DTO（knot-service：`svc.dto.billing`）

**`BillingSampleDto`**（请求级投影，仅作聚合输入，**不落库、不入队**）：

| 字段 | 来源 | 说明 |
|---|---|---|
| finishedAt | `GatewayTrafficMsgDto.finishedAt`（ISO offset） | 桶时刻来源；解析为 `OffsetDateTime` 再取系统时区 `LocalDateTime`，截断到小时得 `bucketHour`；解析失败降级 `now()` 并 WARN |
| ruleCode / providerAccountCode / modelCode / currency | `routing.ruleCode` / `hit.providerAccountCode` / `hit.modelCode` / `billing.currency` | 维度，null → `''` |
| totalTokens | `billing.totalTokens` | 计费口径 token 总量 |
| totalCost | `billing.totalCost`（十进制普通串） | 累加为 `BigDecimal` |
| details | `billing.detail` | `(type, quantity, unit, cost)`；**不含 price**（单价不可加、不进聚合表；单价快照在企业版事件里） |

**`BillingStatRowDto`**（header 快照行）：`bucketHour, instanceId, ruleCode, providerAccountCode, modelCode, currency, requestCount, totalTokens, totalCost`

**`BillingStatDetailRowDto`**（明细聚合快照行）：`bucketHour, instanceId, ruleCode, providerAccountCode, modelCode, currency, type, unit, quantity, cost`

### 5.2 表设计（`kr_` 运行时流水域；追加到 `schema.sql` 末尾，同时落迁移脚本）

```sql
CREATE TABLE IF NOT EXISTS kr_billing_hourly_stats (
  id BIGINT PRIMARY KEY AUTO_INCREMENT,
  bucket_hour DATETIME NOT NULL COMMENT '小时桶起始时刻（事件 finished_at 截断到小时）',
  instance_id VARCHAR(96) NOT NULL COMMENT '实例标识 <nodeId>-<bootEpoch>；绝对快照按实例隔离',
  rule_code VARCHAR(64) NOT NULL DEFAULT '' COMMENT '路由规则 code',
  provider_account_code VARCHAR(48) NOT NULL DEFAULT '' COMMENT '供应商账户 code（成本归集单元）',
  model_code VARCHAR(128) NOT NULL DEFAULT '' COMMENT '实际承接模型 code',
  currency VARCHAR(16) NOT NULL DEFAULT '' COMMENT '币种；空值归一为空串',
  request_count BIGINT NOT NULL DEFAULT 0 COMMENT '请求数',
  total_tokens BIGINT NOT NULL DEFAULT 0 COMMENT '计费口径 token 总量',
  total_cost DECIMAL(38,18) NOT NULL DEFAULT 0 COMMENT '费用合计（本桶本实例绝对值）',
  updated_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  UNIQUE KEY uk_kr_billing_hourly_stats_bucket
    (bucket_hour, instance_id, rule_code, provider_account_code, model_code, currency),
  KEY idx_kr_billing_hourly_stats_model (bucket_hour, model_code),
  KEY idx_kr_billing_hourly_stats_rule (bucket_hour, rule_code)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci
  COMMENT='计费小时聚合：路由×供应商账户×模型×币种×小时×实例，每键一行（绝对值）';

CREATE TABLE IF NOT EXISTS kr_billing_hourly_stat_details (
  id BIGINT PRIMARY KEY AUTO_INCREMENT,
  bucket_hour DATETIME NOT NULL,
  instance_id VARCHAR(96) NOT NULL,
  rule_code VARCHAR(64) NOT NULL DEFAULT '',
  provider_account_code VARCHAR(48) NOT NULL DEFAULT '',
  model_code VARCHAR(128) NOT NULL DEFAULT '',
  currency VARCHAR(16) NOT NULL DEFAULT '',
  type VARCHAR(32) NOT NULL COMMENT '计费量类型编码（TokenUsageDetailKind 等）',
  unit VARCHAR(32) NOT NULL COMMENT '量纲（BillingUnitEnum 编码）',
  quantity BIGINT NOT NULL DEFAULT 0 COMMENT '计费量合计',
  cost DECIMAL(38,18) NOT NULL DEFAULT 0 COMMENT '金额合计',
  updated_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  UNIQUE KEY uk_kr_billing_hourly_stat_details_bucket
    (bucket_hour, instance_id, rule_code, provider_account_code, model_code, currency, type, unit),
  KEY idx_kr_billing_hourly_stat_details_type (bucket_hour, type)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci
  COMMENT='计费小时聚合明细：按计费量类型×量纲拆分（token 细分 / 媒体计量）';
```

设计要点：

- **行数有上界**：小时桶 × 活跃维度组合 × 实例数；明细表再多乘「类型 × 量纲」数。不再随请求量增长——MySQL 只做聚合存储。
- **索引克制**：UNIQUE 键即幂等与写入路径；查询索引一期只建 `(bucket_hour, model_code)`、`(bucket_hour, rule_code)` 和明细 `(bucket_hour, type)`；其余等报表 SQL 明确再加。
- **金额精度**：对外契约仍是任意精度十进制字符串（`plainMoney`）；库列 `DECIMAL(38,18)` 用于聚合（1e6 基底下常见单价 4~6 位小数、金额最多约 12 位小数，18 位有余量）；超出按库规则舍入，需告警确认；不接受可改 `DECIMAL(60,30)`。
- **不存单价**：price 不可加；同小时桶内可能混有不同单价（阶梯 / 高低峰 / 规则改版），聚合层只保「量 × 金额」合计。
- **条数估算**：假定峰值 200 个活跃组合、10 个实例 → 2,000 header 行/小时 ≈ 4.8 万行/天；常见规模更小。明细约 ×（每桶 2~5 个类型）。

### 5.3 幂等与写入语义

- **写的是绝对值快照，不是增量**：upsert 用覆盖语义：
  ```sql
  INSERT INTO kr_billing_hourly_stats (bucket_hour, instance_id, rule_code, provider_account_code,
     model_code, currency, request_count, total_tokens, total_cost)
  VALUES (?,?,?,?,?,?,?,?,?), (...)
  ON DUPLICATE KEY UPDATE
    request_count = VALUES(request_count),
    total_tokens  = VALUES(total_tokens),
    total_cost    = VALUES(total_cost)
  ```
  明细表同上（覆盖 `quantity` / `cost`）。**不用 `+=` 增量 upsert**：写成功但响应丢失后重试会双计；绝对值覆盖任一次重试、重放、下一拍更新都只会把桶改成「当前最新累计」，不可能重复累加。
- **`instance_id` 进唯一键**：多实例各写各的行，查询 `SUM()` 跨实例汇总；进程重启生成新 id，新行从 0 起累加，**不会**把旧实例已写入的绝对值覆盖回退。
- **每批一个本地事务**：`BillingStatsService.upsertBatch` 标 `@Transactional`，先多行 upsert `kr_billing_hourly_stats`，再多行 upsert `kr_billing_hourly_stat_details`；任一步失败整批回滚（回滚后内存快照仍在，下一拍重来）。
- 不用 `ExecutorType.BATCH` / JDBC batch：多行 `INSERT` 即一条 SQL，不需要 `rewriteBatchedStatements=true`；`batch-size` 默认 500 桶/语句，远低于 `max_allowed_packet`。
- `VALUES(col)` 语法兼容 MariaDB 与 MySQL 8（8.0.20+ 有弃用告警仍可用）；不用 8.0.19+ 别名语法以免 MariaDB 不认。
- ⚠ 重复行 / 更新行的 `affected rows` 为 0 或 2，**不得用 `rows == batchSize` 判成功**，只以语句无异常为准。
- ⚠ 维度列不可为 NULL（§3 已说明）——否则 UNIQUE 失效、upsert 失效。

## 6. 内存聚合与 flusher 实现

### 6.1 组件与落位（命名遵守角色后缀白名单；只有 knot-service 碰 dal Mapper）

| 模块 | 类 | 职责 |
|---|---|---|
| `knot-dal` | `dal.entity.BillingHourlyStatsEntity` / `BillingHourlyStatDetailEntity` | 两表实体 |
| `knot-dal` | `dal.mapper.BillingHourlyStatsMapper` / `BillingHourlyStatDetailMapper` + `resources/mapper/*.xml` | 两个多行 upsertBatch |
| `knot-service` | `svc.dto.billing.BillingSampleDto` / `BillingSampleDetailDto` / `BillingStatRowDto` / `BillingStatDetailRowDto` | svc 自有 record |
| `knot-service` | `svc.service.BillingStatsService` | `@Service`，`@Transactional upsertBatch(stats, details)`：DTO → Entity + 调两个 Mapper |
| `knot-gateway` | `gateway.billing.BillingSampleConverter` | 静态纯函数：`GatewayTrafficMsgDto` → `BillingSampleDto`（无 billing 返回 `null`；维度归一空串；`bucketHour` 计算） |
| `knot-gateway` | `gateway.billing.BillingStatsStore` | `ConcurrentHashMap<BucketKey, BucketAccumulator>`；`record(msg)`、快照读取、dirty 版本、超窗清理；计数 |
| `knot-gateway` | `gateway.billing.BillingStatsFlushRunner` | 单线程定时 flush、批次 upsert、失败重试、停机最终 flush、死信写入 / 启动重放；实现 `SmartLifecycle` |
| `knot-gateway` | `gateway.billing.BillingStatsDeadLetterWriter` | 快照行 JSONL 死信：追加、分段读取、确认后原子重写 |
| `knot-gateway` | `config.BillingLedgerProperties` + `config.BillingLedgerConfiguration` | `knot.billing.ledger.*`；`@ConditionalOnProperty(knot.billing.ledger.enabled=true)` 装配，关闭时不装配 bean，注入点 `@Nullable`（同 `KafkaPublisher` 先例） |
| 接线点 | `AbstractGatewayRequestTemplate#publishTraffic`、`AsyncTaskCompletion#publish` | **两处事件出口都要接**；漏一处 → 异步任务查询阶段的计费整批不入聚合 |

接线改法（示意）：两通道至少开一个才构建消息，构建一次分别送两条路：

```java
GatewayTrafficMsgDto msg = (eventPublisher == null && billingStatsStore == null) ? null
        : GatewayTrafficMsgDto.of(context, exchange, usage, ttftMs, error);
if (eventPublisher != null)    { eventPublisher.publish(trafficTopic, msg); }
if (billingStatsStore != null) { billingStatsStore.record(msg); }   // 内部转换：billing == null 直接跳过
```

### 6.2 聚合结构与并发

- `BucketKey(ruleCode, providerAccountCode, modelCode, currency, bucketHour)`。
- `BucketAccumulator`：`requestCount`、`totalTokens`（long）、`totalCost`（BigDecimal）、`details: Map<DetailKey(type, unit), DetailAccumulator{quantity, cost}>`、`version`（每次 `add` 自增，供 flusher 判 dirty 与清理并发保护）。
- **每桶一把锁**（`synchronized` 包住 `add` / `snapshot`）：请求线程只更新命中的那个桶，O(1)；粒度 = 桶，热点桶竞争在现实 QPS 下可忽略，不预先无锁化（KISS；真成瓶颈再换 `LongAdder` / CAS，语义不变）。
- `record(msg)` 路径：转换 → 桶键 → `computeIfAbsent` → `add`；**无 IO、无队列、不等待数据库**。空 billing 直接跳过。
- **为什么没有队列 / 背压 / 消费者扩容**：累加是纯内存 O(1) 更新，内存由「维度组合 × 保留桶数」封顶而不是由请求数封顶；flush 在独立线程，不阻塞请求线程；flush 失败时快照留在内存、下一拍重试，压力不会传回请求链路。v1 讨论的队列容量、`offer-timeout`、溢出死信、Disruptor、消费者数量全部不再适用。
- **桶时刻 = `finishedAt` 小时**：事件生成时即确定桶，天然是当前桶；不产生需要回填的历史桶。
- **清理**：仅清理「已成功 flush（`flushedVersion == version`）且桶结束超过 `bucket-retention-hours`（默认 24h）」的桶；**未成功落库的桶绝不清理**（DB 故障期间桶随小时增长，恢复后补写；见 §8 风险）。`record` 与清理通过 `map.compute` / version 比对避免删掉刚更新的桶。
- 异常时钟 / 极老事件（finishedAt 早于保留窗）：归入当前小时桶，`staleRecords` 计数 + WARN，不重建旧桶（避免绝对值回退覆盖）。

### 6.3 flusher 流程

- 单线程（`ScheduledExecutorService` 1 线程或自管线程，name `billing-stats-flusher-`）；每 `flush-interval-ms`（默认 30000）一拍：
  1. 遍历 map，取 `version > flushedVersion` 的桶，在桶锁内取绝对快照（含明细合计）；
  2. 组 `BillingStatRowDto` / `BillingStatDetailRowDto`，按 `batch-size`（默认 500 桶/语句）分批调 `BillingStatsService.upsertBatch`；
  3. 成功后把该桶 `flushedVersion = snapshot.version`；失败：指数退避重试 `retry-times`（默认 3）次，仍失败则本拍作罢——桶保持 dirty，**数据仍在内存**，下一拍重试（连续失败计数 + WARN/ERROR 告警）；
  4. 清理超窗且已 flush 的桶。
- **无跨拍增量**：每次写的是「该桶至今绝对累计」，因此任意次重试 / 多拍覆盖都正确，不存在补偿拼账。
- **停机**（`SmartLifecycle#stop`，晚于 Web 停止收新请求）：在 `shutdown-timeout-ms`（默认 10000）内做最终 flush 重试；仍失败 → 把 dirty 桶的 header + 明细快照行写 JSONL 死信（保留 `bucketHour` / `instanceId` 等原值）；启动后 flusher 线程重放：读文件、分批 upsert、成功后原子重写剔除已确认行（`Files.move(..., ATOMIC_MOVE, REPLACE_EXISTING)`，同一把锁内）。旧 `instance_id` 原样写回，不和新进程撞键；重复重放 = 覆盖同值，幂等。

### 6.4 失败场景矩阵

| 场景 | 处理 | 结果 |
|---|---|---|
| MySQL 短时不可用（秒~分钟级） | 本拍重试失败 → 桶保持 dirty；内存继续累加（绝对值变大）；恢复后一拍写入当前累计 | 不丢、不多（靠绝对值覆盖） |
| MySQL 长期不可用 | 桶不清理、按小时 × 组合增长；告警持续；恢复后全量补写 | 恢复后可查；期间内存增长（估算见 §8） |
| 异常数据（截断 / 约束报错） | 整批事务回滚 → 下一拍重试同样失败 → 持续失败计数 + ERROR；聚合行很少，需定位维度值而不是拆到单请求 | 不静默成功 |
| 滚动发布 / 优雅停机 | 停收新请求 → 最终 flush → 失败写快照死信 → 启动重放 | 不丢 |
| 进程崩溃 / kill -9 / OOM | 无机会最终 flush | **丢失自上次成功 flush 之后的全部内存累计**（≤ flush 间隔 + 故障期）；表现为该窗口统计低估，告警可发现 |
| 重复 flush / 重放 / 两拍重叠 | 绝对值覆盖 upsert + 版本 | 不重复计数 |
| 多实例 / 重启 | `instance_id` 进键，各写各行 | 查询 SUM 跨实例；不互覆、不回退 |
| 规则改版 / 不同单价同桶 | 只累加「量、费」；不存单价 | 聚合表无法按单价拆解（口径声明） |

### 6.5 观测

- 计数器（`AtomicLong`）：`recorded`、`buckets`（当前桶数）、`dirtyBuckets`、`flushRows`、`flushFailed`、`lastFlushAtMs`、`replayed`、`staleRecords`、`evictedBuckets`。
- 启动 INFO：形态、`instance_id`、flush 间隔、批大小、死信路径；每拍失败 WARN（带重试次数与批大小）；最终 flush 失败 / 死信 ERROR；每 60s 打一行 INFO 摘要（桶数、dirty、lastFlushed 桶时刻）。
- 告警建议：`flushFailed` 持续增长、`dirtyBuckets` 超过阈值（如 ≥ 2 小时 × 组合数）、`staleRecords > 0`、内存桶数异常增长。

## 7. 统计口径与查询

### 7.1 口径声明

- **统计口径 = 计费口径**：token 总量与费用取自 `NormalizedUsage` / `BillingViewMsgDto`，与 `knot_extend.billing` / 数仓 `billing` 同源；不存 `usage_json` 展示视图（要展示细分走企业版事件）。
- 桶时刻 = `finished_at`（费用确认时刻）；跨天请求按完成时刻归属。
- 近实时：延迟 ≤ `flush-interval-ms` + 写库耗时；报表 SQL 需按 `bucket_hour` 范围查，**不要**把实例行直接当全局值，必须 `SUM()` 过 `instance_id`。
- 精度：`DECIMAL(38,18)` 累加；`SUM` 结果如超精度以库行为为准；如需请求级精确金额对账，走企业版事件（本表不支持）。

### 7.2 查询示例（报表 / 离线任务以后按需接，本期不建查询接口）

```sql
-- 按天汇总：请求数、token、费用（跨实例求和）
SELECT DATE(bucket_hour) AS d,
       SUM(request_count) AS requests, SUM(total_tokens) AS tokens, SUM(total_cost) AS cost
FROM kr_billing_hourly_stats
WHERE bucket_hour >= ? AND bucket_hour < ?
GROUP BY DATE(bucket_hour);

-- 按天 × 路由 × 供应商账户 × 模型（先 SUM 过实例）
SELECT DATE(bucket_hour) AS d, rule_code, provider_account_code, model_code, currency,
       SUM(request_count) AS requests, SUM(total_tokens) AS tokens, SUM(total_cost) AS cost
FROM kr_billing_hourly_stats
WHERE bucket_hour >= ? AND bucket_hour < ?
GROUP BY DATE(bucket_hour), rule_code, provider_account_code, model_code, currency;

-- token 细分：按天 × 明细类型（明细表自带桶与维度，无需 join header）
SELECT DATE(bucket_hour) AS d, type, SUM(quantity) AS qty, SUM(cost) AS cost
FROM kr_billing_hourly_stat_details
WHERE bucket_hour >= ? AND bucket_hour < ? AND unit = ?
GROUP BY DATE(bucket_hour), type;
```

> `type` 编码来自现有 `TokenUsageDetailKind` 等计算器产物，不新增映射；`unit` 过滤值实施时按 `BillingUnitEnum` 枚举给出，不在文档里写裸 code。

### 7.3 与企业版的关系

- 企业版数据流不变：Kafka 事件（含请求级 `billing` + `usage`）→ 数仓；数仓可自行按任意维度做请求级分析。
- 本方案的「桶键 + 绝对值快照 + 幂等 upsert + flusher」可作为消费端 sink 参考实现；轻量与数仓的聚合口径一致（同字段、同桶时间），双开窗口内可抽样对账（小时 × 三维度 SUM 对比）。

## 8. 可靠性契约

| 级别 | 保证 | 说明 |
|---|---|---|
| L1 优雅停机 / 滚动发布 | **不丢** | 最终 flush；失败落快照死信，启动重放 |
| L2 DB 故障 / 异常 | **不丢**（恢复后可查，最终一致） | 内存保留 dirty 桶持续重试；绝对值覆盖不重复 |
| L3 进程崩溃 / kill -9 / OOM | **丢自上次成功 flush 之后的内存累计**（≤ flush 间隔 + 故障期） | 内存聚合固有边界；统计上是窗口低估，可经告警发现；要更小窗口 → 调小 `flush-interval-ms`（写放大换精度），要零丢走企业版 Kafka |

升级路径（聚合键与 SQL 不变）：

- 更细粒度 / 更小丢窗 → 调小 `flush-interval-ms`（行数不变，只增改写次数）；改分钟桶会使行数 ×60，不建议。
- 更高可靠 → 企业版 Kafka + 数仓（事件持久化即 WAL），本方案退为参考实现。

## 9. 配置项（`knot.billing.ledger`）

| 项 | 默认 | 说明 |
|---|---|---|
| `enabled` | `false` | 总开关；轻量部署设 `true` |
| `flush-interval-ms` | `30000` | flusher 拍间隔（决定统计延迟与丢窗上界） |
| `batch-size` | `500` | 单语句最多桶数（header 行数；明细行随桶明细数） |
| `retry-times` | `3` | 每拍内批次重试次数（指数退避） |
| `retry-backoff-ms` | `200` | 退避初值，翻倍增长，单次封顶 5000ms |
| `bucket-retention-hours` | `24` | 已 flush 桶的内存保留时长（仅影响已落库桶的清理） |
| `shutdown-timeout-ms` | `10000` | 停机最终 flush 重试窗口 |
| `dead-letter-path` | `logs/billing-stats-dlq.jsonl` | 快照死信 JSONL 路径 |
| `replay-enabled` | `true` | 启动 / 空闲时重放死信 |

（前缀保持 `knot.billing.ledger` 不变，避免新增命名空间；若嫌 ledger 语义偏「流水」，拍板后可改 `knot.billing.aggregate`。）

## 10. 测试与门禁

单元测试（JDK 25 禁 mock 具体类 → 子类覆写 / 内存替身）：

| 测试 | 断言 |
|---|---|
| `BillingSampleConverterTest` | `billing == null` → null（含 FREE `totalCost=0` 非空入账）；`bucketHour` 截断与 `finishedAt` 解析；维度 null → `''`；明细映射 `(type, unit, quantity, cost)` |
| `BillingStatsStoreTest` | 同桶多条记录累加（请求数 / token / 费用 / 明细）；不同维度 / 小时 / 币种分桶；并发 `add` 不丢；`version` 增长；超窗且已 flush 才清理、dirty 桶不清理 |
| `BillingStatsFlushRunnerTest` | 只取 dirty 桶、快照为绝对值；成功更新 `flushedVersion`；失败保留 dirty 并重试；下一拍以更大的绝对值覆盖同一行（非累加）；停机最终 flush；最终失败 → 快照行落死信；启动重放走 upsert；`batch-size` 分批 |
| `BillingStatsDeadLetterWriterTest` | 追加 / 读取 / 成功后原子重写剔除 / 失败文件不动 / 锁内串行 |
| `BillingStatsServiceTest` | 两个 mapper 同事务；异常回滚；DTO → Entity 转换 |
| `BillingHourlyStatsMapperSqlTest` | 多行 upsert 语句形态：`insert into` 开头、绝对覆盖 `on duplicate key update col = values(col)`、无 `+=`/`col + values(`、占位符数量与接口参数一致 |
| Mapper SQL（落库前实测） | 用 `schema.sql` + 冒烟库验证：同键重复执行 upsert 覆盖而非累加；更新绝对值可变大；`affected rows` 不作判据 |
| `BillingLedgerWiringTest` / `AsyncTaskCompletionBillingLedgerTest` | 两处事件出口（同步终态、异步查询终态）的接线路：仅聚合开、仅 Kafka 开、双开、双关；空 billing 不记录；双开同源同快照 |
| `BillingLedgerContextTest` | 开开关时 Spring 上下文装配 `billingStatsStore` / `billingStatsDeadLetterWriter` / `billingStatsFlushRunner`，两注入点拿到同一 bean；默认关闭时不装配 bean |

门禁（真跑，exit code 以日志 grep `BUILD SUCCESS|BUILD FAILURE|Tests run:.*Failures: [1-9]` 为准）：

```bash
mvn -f knot-server/pom.xml -pl knot-dal,knot-service,knot-gateway,knot-admin -am test
cd knot-front && npx vue-tsc --noEmit && npx vite build
```

前端本期无改动，仍过 frontend 门禁确认未被波及。

## 11. 实施批次与边界

| 批次 | 内容 | 边界 |
|---|---|---|
| B1 表与 dal | `schema.sql` 追加两表 + `docs/database/migration/2026-12-25-billing-hourly-stats.sql`（+ rollback）；`BillingHourlyStatsEntity` / `BillingHourlyStatDetailEntity` / 两个 Mapper + XML | 只增不改既有表；无 admin 接口 → 无需权限绑定 |
| B2 服务写入口 | `BillingStatRowDto` / `BillingStatDetailRowDto` / `BillingSampleDto` / `BillingStatsService.upsertBatch` + 测试 | 只碰 knot-service / knot-dal |
| B3 网关聚合与 flusher | `BillingSampleConverter` / `BillingStatsStore` / `BillingStatsFlushRunner` / `BillingStatsDeadLetterWriter` / `BillingLedgerProperties` / `Configuration`；两处接线；`application-local.yml` 样板（默认 off）+ 测试 | **必须同时覆盖两个事件出口**；不改 `KafkaPublisher` 契约 |
| B4 收口 | 全量门禁 + 冒烟（开开关跑真实请求，核对聚合桶值与事件累计一致）+ 回写 06 方案 §5/§6 与本设计状态 | 迁移脚本上线执行后删除（30-database-sql §2） |

实施状态（2026-12-25）：B1–B3 完成；B4 已跑后端全量门禁（`knot-dal`/`knot-service`/`knot-gateway`/`knot-admin` 含 `-am`，BUILD SUCCESS）+ 本地 MariaDB 迁移与 upsert 语义冒烟（绝对值覆盖已验证）+ Spring 上下文双形态装配冒烟 + 06 文档回写；真实网关请求级冒烟与前端门禁见当日日志。迁移脚本待上线执行后删除。

明确不做（勿再提）：请求级明细表 / `request_id` 幂等表、队列与背压 / 消费者扩容 / Disruptor、日汇总表、报表 API、前端、Kafka 消费端代码、历史回填、余额扣费、Redis 分布式队列。

## 12. 决策记录（已定）

已定并已按此实施（robin 2026-12-25 拍板，Q1–Q6 已采纳）：

| # | 决策 |
|---|---|
| D1 | MySQL 只存聚合，**不记录每一次请求**（请求级归 Kafka + 数仓）；按「路由规则 × 供应商账户 × 模型」聚合，桶粒度小时 |
| D2 | 不引入 Disruptor；取消内存队列——请求线程直接 O(1) 累加，内存由维度基数封顶，背压 / 消费者数量问题不再存在 |
| D3 | 幂等用「每实例绝对快照 + overwrite upsert」，不用 `+=` 增量（避免提交丢失重试双计） |

| # | 事项 | 落地结论 |
|---|---|---|
| Q1 | 表名 `kr_billing_hourly_stats` + `kr_billing_hourly_stat_details` | 已采纳，写入 `schema.sql` + 迁移脚本 |
| Q2 | 桶粒度 = 小时；桶时刻 = `finished_at`（计费完成时点） | 已采纳，`BillingSampleConverter#bucketHourOf` |
| Q3 | 「供应商」取 `provider_account_code`（账户级） | 已采纳，本期不做 provider code 映射 |
| Q4 | 金额列 `DECIMAL(38,18)` | 已采纳 |
| Q5 | 开关默认 `false`；保留窗口 24h | 已采纳（`BillingLedgerProperties` 默认值） |
| Q6 | 一期包含快照死信落盘 + 启动重放（§6.3、§8） | 已采纳（`BillingStatsDeadLetterWriter` + flusher 重放） |

---

> **已回写**：`docs/tech/modules/06-计费规则及成本统计-技术方案.md` §5 补「轻量部署按 路由×供应商账户×模型×小时 内存聚合落 `kr_billing_hourly_*`」、§6 补「MySQL 只存聚合、请求级明细走企业版数仓；写入侧不做增量累加」。
