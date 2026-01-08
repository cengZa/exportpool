#  并发分页导出池（Concurrent Export Pool）

> 一个面向 **大数据量导出场景** 的工程级解决方案，支持
> **并发分页导出 / 可暂停与恢复 / 断点续导 / 进度可观测 / 最终合并下载**

---

## What & Why

本项目通过 **“任务化 + 并发分页 + 可暂停/恢复 + 进度上报”** 的方式：

* 将导出从“请求级”升级为“任务级”
* 显著缩短导出耗时
* 支持中途暂停、断点恢复
* 提供工程级可观测性（DB + Redis）

**适用于**：考勤导出、订单导出、日志导出、报表系统等后台导出场景。

~~也是笔者练手项目之一，欢迎各位大佬交流讨论~~

---

## 技术栈（Tech Stack）

* **Java 21**
* **Spring Boot 3.5**
* **MyBatis**
* **MySQL 5.x**
* **Redis（Hash + Pub/Sub）**
* **ThreadPoolExecutor**
* **JUnit 5（端到端集成测试）**

---

## 总体架构与职责边界（Architecture）

```text
Controller
   │
   ▼
Service ────────────────┐
   │                     │
   ▼                     ▼
Manager              ProgressQuery
   │                     │
   ▼                     ▼
Context  ←────────── Redis / DB
   │
   ▼
Worker (PageWorker)
   │
   ▼
CSV Page Files → merge → final.csv
```

### 核心组件说明

| 组件                             | 职责                                                   |
| ------------------------------ | ---------------------------------------------------- |
| **ExportController**           | 对外 API（start / pause / resume / progress / download） |
| **ExportService**              | 任务生命周期编排，兜底合并                                        |
| **ExportTaskManager**          | 并发调度核心，创建 Context、提交 Worker、触发 merge                 |
| **ExportTaskContext**          | 任务上下文（队列 / latch / 状态 / 幂等集合）                        |
| **PageWorker**                 | 分页执行单元：查 DB → 写 CSV → 更新进度                           |
| **ExportProgressReporter**     | Redis Hash + Pub/Sub 进度上报                            |
| **ExportProgressQueryService** | 进度查询（Redis 优先，DB 兜底）                                 |
| **CsvWriterUtil**              | 页文件写入 + 最终合并                                         |

---

## 方案选择

### 把大数据拆成一个个任务的衡量尺度

分页：pageSize 是拆分粒度的核心参数。
    - 任务 = 第 N 页数据（pageNo + pageSize）
    - 优点：实现简单、天然支持并行、天然支持落盘分片
    - 缺点：如果用 LIMIT/OFFSET，可能有性能退化、分页漂移问题

### 如何确保最终导出的顺序性？

mergeCsvFiles(): pageNo 从 1..totalPages 依次 merge;

So:
- 不管 worker 并发完成顺序怎样

- 最终合并按 pageNo 排序读文件

- 所以最终文件“页级顺序”是可控的

---

## 端到端流程（End-to-End Flow）

### start → 并发分页 → 进度上报 → merge → complete → download

1. **start**

    * 创建 `export_task` 记录
    * 初始化 `ExportTaskContext`
    * 计算 `totalPages`
2. **并发分页**

    * `ThreadPoolExecutor` 提交多个 `PageWorker`
    * `BlockingQueue` 分发页号
3. **分页处理**

    * DB 分页查询
    * 写入 `page-xxxxx.csv`
    * 幂等更新进度
4. **进度上报**

    * Redis Hash 保存最新快照
    * Pub/Sub 推送实时事件
5. **merge**

    * `CountDownLatch.await()`
    * 合并所有页文件 → `final.csv`
6. **complete**

    * DB 状态更新为 COMPLETED
    * 输出文件可下载

---

## 并发模型设计（Concurrency Model）

| 机制                           | 作用                |
| ---------------------------- | ----------------- |
| `ThreadPoolExecutor`         | 控制并发 Worker       |
| `BlockingQueue<Integer>`     | 页号分发，保证每页只处理一次    |
| `CountDownLatch`             | 跟踪剩余页，触发最终合并      |
| `AtomicBoolean`              | pause / stop 协同控制 |
| `donePageSet`                | 页级幂等，防止重复计数       |
| `AtomicInteger lastDonePage` | 记录最大完成页号          |

---

## 断点续导设计（Resume / Recovery）

**权威数据来源**：

* DB：`export_task`
* 磁盘：已生成的页 CSV 文件

### 恢复流程

1. 从 DB 读取任务元信息
2. 扫描 `tmpDir` 下已有页文件
3. 重建：

    * `donePageSet`
    * 剩余页队列
    * `CountDownLatch`
4. 继续提交 Worker

---

## 进度上报设计（Redis）

### Redis Hash（强一致快照）

```text
Key: export:task:{taskId}:meta
Fields:
- status
- donePages
- totalPages
- lastDonePage
- updatedAt
```

### Pub/Sub（实时通知）

```text
Channel: export:task:progress
Message: ExportProgressMessage
```

> **设计取舍**：
> Pub/Sub 可能丢消息，因此前端始终以 **Hash 查询** 为最终一致来源。

---

## Bug 复盘（真实踩坑）

### ❌ Bug 1：donePages > totalPages（53 / 50）

**原因**

* 错误地使用 `AtomicInteger.incrementAndGet()` 统计完成页数
* 并发下重复累加

**解决**

* 引入 `donePageSet`（Set 去重）
* `donePages = donePageSet.size()`
* `lastDonePage = max(old, pageNo)`

✅ **经验**：

> 在并发系统中，**“自增 ≠ 正确”**，集合往往比计数器更安全。

---

### ❌ Bug 2：导出完成但 DB 状态仍为 RUNNING

**原因**

* merge 完成后只更新了内存状态
* 未落库 `COMPLETED / outputPath`

**解决**

* finalize 阶段统一：

    * 更新 DB 状态
    * 写入 outputPath
    * 更新 Redis meta

---

### ❌ Bug 3：/progress 返回全 0

**原因**

* MyBatis 未开启 `mapUnderscoreToCamelCase`
* `done_pages → donePages` 映射失败

**解决**

```yaml
mybatis:
  configuration:
    map-underscore-to-camel-case: true
```

---

## 集成测试（Integration Test）

* 完整覆盖：

    * start → pause → resume → complete
    * progress 轮询
    * final.csv 校验
* 使用 `TestRestTemplate` + `awaitUntil`
* 验证真实 DB / Redis / 磁盘行为

---

## 可扩展方向（Future Work）

* 游标分页替代 OFFSET，避免数据漂移
* 失败页重试与补偿机制
* 分布式 Worker（多实例调度）
* WebSocket / SSE 实时进度推送
* CSV 转义与校验增强

---

## 总结


