# 线上排障与连接池：从接口耗时追到阻塞连接

本轮有[数据库侧锁等待的用户实测](../labs/evidence/user-observations.md)，**没有 Java 连接池的实际运行记录**。以下 Spring 代码和耗时数字仅为说明机制的示例，不应说成用户线上经历。

## 1. 一条 SQL 很快，为何接口仍然很慢

假设接口耗时 3 秒，单独执行 SQL 只需 10 ms。接口耗时还可能包括从连接池取连接等待、在数据库等记录锁、获取结果并映射、事务内第三方请求、提交、网络传输等。仅凭“SQL 日志显示 10 ms”不知道日志是否包含取连接与锁等待，也不知道事务已经持有连接多久。

```java
@Transactional
public void claim(long shopId, long taskId, long userId) {
    int changed = taskDao.claimIfAvailable(shopId, taskId, userId);
    if (changed != 1) throw new ClaimConflictException();
    partnerClient.notifyClaim(taskId); // 示例：远端调用 10 秒
}
```

假设 DAO 在同一 Spring 管理事务和同一 DataSource 上执行更新，`notifyClaim` 发生在提交前，则数据库锁要等到方法结束并完成事务才释放；连接在该事务中也通常无法归还池。别的请求可能先在 MySQL 等这把锁，或在应用连接池等待连接，最后堆积占用 Web 工作线程。把远端调用移到提交后会缩短占用，却要为“数据库提交成功、远端失败”安排持久状态和幂等重试；这不是无代价的代码移动。

Spring 连接何时真正从池中获取，要看具体事务管理器与 DataSource 代理：典型 `DataSourceTransactionManager` 启动事务时从 DataSource 获取并绑定连接到当前线程，之后使用 `DataSourceUtils` 的 JDBC 操作复用同一连接，提交/回滚并清理时归还；配置 `LazyConnectionDataSourceProxy` 时，可以先持有代理而延迟到首次实际 JDBC 使用才取物理连接。JPA/JTA、ORM 延迟获取、事务传播以及代理未生效（例如同类内部直接调用）都会改变具体时点。**不要无条件说 @Transactional 方法一进入就占用物理连接，也不要无条件说直到第一条 SQL 才取连接。**此处并未实际验证项目的 Spring/Hikari 配置。

## 2. 从症状到证据链

先按请求 ID 把接口分段：线程等待取连接、SQL 开始/结束、第三方调用、提交/响应。同步看连接池 active、idle、pending 和超时数、请求并发与线程池积压；再到数据库核对活跃事务开始时间和锁等待。若某 SQL 本身慢，检查调用量是否突增、参数与数据分布、`EXPLAIN` 与 `EXPLAIN ANALYZE` 的访问区间、实际扫描/排序节点、回表代价，并结合 CPU/IO。若大量会话在等待某条记录，优先找到**阻塞者及它的事务边界**，而不是盲目增加池上限或新增索引。

| 证据 | 能回答 | 不能单独证明 |
| --- | --- | --- |
| Java trace 与分段计时 | 慢在哪一段、是否在事务内等待外部调用 | 数据库具体锁对象 |
| 连接池 active/pending/timeout | 物理连接是否被占满、请求是否在取连接排队 | 占连接原因一定是慢 SQL |
| `information_schema.innodb_trx` | 活跃事务、线程 ID、开始与等待时间、当前 SQL | 历史每一条 SQL 的完整调用链 |
| `sys.innodb_lock_waits` | 谁等待谁、锁定表和索引、等待时长 | 阻塞事务当前没有 SQL 就必然已释放锁 |
| 执行计划和访问量 | 查询访问、过滤、排序的服务器路径 | Java 总耗时或客户端网络成本 |

可以运行[实验 04](../labs/README.md)中的两条诊断 SQL。不同环境的权限和 performance_schema/sys 配置会影响可见数据；有些信息需要相应权限，命令输出也只是采样瞬间。

## 3. 本轮真实阻塞链逐项解释

用户在 MySQL 8.0.46 的专用实验库中观察：A 的 **连接 ID 17**，`trx_state=RUNNING`，`trx_started=2026-10-18 13:30:47`，`trx_query` 为空；B 的 **连接 ID 18**，`trx_state=LOCK WAIT`，`trx_started=13:31:07`、`trx_wait_started=13:31:07`，当前 SQL 为 `UPDATE inventory_lab SET stock=stock-1 WHERE sku_id=1`。`sys.innodb_lock_waits` 显示 `waiting_pid=18`、`blocking_pid=17`、`wait_age_secs=95`、锁定 `mysql_interview_mvcc_lab.inventory_lab` 的 `PRIMARY`。这些 ID 是 MySQL 连接/线程标识，**不是 InnoDB 事务 ID**。

```mermaid
flowchart TD
  A["连接 17：RUNNING，SQL 已结束但未提交"] --> L["持有 inventory_lab.PRIMARY 上的冲突锁"]
  B["连接 18：LOCK WAIT，UPDATE 正在等待"] -- "等待连接 17" --> A
  L -- "A COMMIT 后释放" --> C["B 获得锁并继续执行"]
```

图中的“等待连接 17”是本轮 `sys.innodb_lock_waits` 的实际观察；它没有证明 A 当时正在执行第三方调用。连接池耗尽与外部调用只是本篇前半部分用于分析长事务的**业务示例**。

A 的 SQL 已执行完，但事务未提交、锁还在，因而 `trx_query` 和 `blocking_query` 可以为空；“当前没有运行 SQL”不等于“没有持锁”。A 提交后库存从 30 到 29；B 获得锁并提交后库存 28。用户后来手动重置到 30。实测只证明这条数据库侧阻塞关系，**不证明当时有第三方调用或连接池耗尽**；前一节是业务排障示例。

若接口报连接池超时，直接把池上限改成 40 未必有帮助：更多并发连接可能只是让更多线程排队等同一把锁。先找长事务的代码入口和等待原因，观察并发、数据库承载、事务时间，再评估池容量。单独执行查询 D2 用户看到约 600 ms，而 `EXPLAIN ANALYZE` 节点约 2.24 ms；没有端到端计时证据，这项差异**尚未定位**，不能简单归因网络或客户端。

## 官方依据

- [Spring 管理 JDBC 连接](https://docs.spring.io/spring-framework/reference/data-access/jdbc/connections.html)、[DataSourceTransactionManager](https://docs.spring.io/spring-framework/docs/current/javadoc-api/org/springframework/jdbc/datasource/DataSourceTransactionManager.html)
- [InnoDB 事务信息](https://dev.mysql.com/doc/refman/8.0/en/innodb-information-schema-transactions.html)、[sys 锁等待视图](https://dev.mysql.com/doc/refman/8.0/en/sys-innodb-lock-waits.html)
