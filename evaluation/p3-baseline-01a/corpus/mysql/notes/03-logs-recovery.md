# 日志与崩溃恢复：余额从 100 改到 90 的全过程

本篇讲本轮学过的工程模型，**没有实际断电恢复实验**。示例假设 MySQL 8.0、InnoDB、binlog 已启用、修改只涉及事务表；刷盘承诺还要求 `innodb_flush_log_at_trx_commit=1`、`sync_binlog=1`、存储设备正确履行持久化写入。其他配置或操作系统/断电故障类型下，不能直接套用结果。

## 1. 为什么改完数据页不立即写数据文件

假设 `account(id=1,balance=100)` 的页在磁盘上。执行 `START TRANSACTION; UPDATE account SET balance=90 WHERE id=1;` 时，InnoDB 把所需页读入 Buffer Pool（若尚不在内存），在内存中修改；这页与磁盘上的旧副本不同，叫脏页。按页随机地同步写回每次修改会使提交付出高昂 IO；写入较顺序的 redo 记录并在提交时满足刷盘要求，可以稍后再刷脏页。这是 WAL（先写日志、后写相应数据页）的直观理由。不要误读为“数据页提交前绝不落盘”：未提交事务修改过的页也可能先写出，恢复时仍须依据事务状态撤销其效果。

| 位置 | 示例中的内容/作用 | 能否独自承担事务语义 |
| --- | --- | --- |
| Buffer Pool | 当前内存页余额 90，脏页待写回 | 掉电后内存消失 |
| Undo | 可撤销修改，也支持一致性读找到旧值 100 | 不能单独保证已提交修改重做 |
| Redo buffer / redo log | 记录可重做的页修改与事务相关状态，满足刷盘条件后供崩溃恢复 | 不替代 binlog 的复制、时间点恢复用途 |
| Binlog | 服务器层的事务变更记录，可供复制与配合备份做时间点恢复 | 不替代 InnoDB 页级崩溃恢复 |
| 数据文件 | 某一时刻的页内容，可能暂时仍是 100，也可能写过未提交效果 | 需要日志判断恢复后应是什么 |

简化流程是“内存修改 → 写必要的 redo/undo 信息 → 提交协同与日志持久化 → 给客户端成功 → 日后刷脏页”。实际缓存、组提交和 IO 调度比此图复杂，面试不必把这条逻辑顺序当成逐条同步物理写顺序。若提交所需日志已可靠保存，崩溃后即使数据文件仍是 100，也可通过 redo 使已提交的 90 恢复；未提交修改则用 Undo 撤销或使其不可见。持久性承诺来自**可恢复的持久日志及提交状态**，不是要求每次提交立即刷整页。

本轮会话里上传过一张同时画 Undo、Buffer Pool、Redo 和 Binlog 的草图。下面以“余额 100 改为 90”重画**提交阶段的逻辑时序**：Undo 的版本/撤销信息归 InnoDB 管理，redo 在 InnoDB 一侧；binlog 由服务器层协调写入。图中的“持久化”以本篇开头的刷盘配置和可靠存储为前提。

```mermaid
sequenceDiagram
  participant C as 客户端
  participant S as MySQL 服务器层
  participant I as InnoDB
  participant D as 稳定存储
  C->>S: UPDATE balance=90
  S->>I: 定位并修改 Buffer Pool 中的页
  Note over I: 保留 Undo 信息，生成 Redo 信息
  C->>S: COMMIT
  S->>I: prepare
  I->>D: redo 的准备状态可靠保存
  S->>D: 完整 binlog 可靠保存
  S->>I: commit
  S-->>C: 返回提交成功
```

图中没有把脏页刷入数据文件画成 COMMIT 后的必经同步步骤：它可以延后，也可能在事务未提交时已经写出，恢复仍须判断事务最终状态。Undo 本身的持久化也不能理解为“先独立写一个旧值文件，然后才允许修改内存页”；图仅区分各结构的职责。Redo log buffer、操作系统页缓存与可靠落盘是不同状态，不能把“写入日志缓冲”直接标成“持久化”。

## 2. 为什么要协调 redo 与 binlog

如果 InnoDB 已认为余额 90 提交，但 binlog 中缺失这笔交易，从库或基于 binlog 的恢复会漏；反过来，binlog 已有完整事务而 InnoDB 把它回滚，也会不一致。因此在启用 binlog 的事务提交路径上，用内部两阶段提交协调存储引擎与 binlog。便于推演的抽象顺序：

1. InnoDB 准备提交，redo 中有该事务的 **prepare** 状态。
2. 服务器把完整事务写入 binlog，并按配置确保所需的持久化。
3. InnoDB 标记 **commit**，提交对客户端成功；脏页可继续留在 Buffer Pool。

不要把“写到 OS 缓存”与“已持久化”混为一谈；也不要把 binlog 事件写入过程中的部分字节当作完整可用事务。恢复时可以利用事务标识、redo 的准备/提交状态以及完整 binlog 对齐结果（这里是原理模型，省略源码细节）。

| 故障点及前提 | 恢复方向 | 余额例子 |
| --- | --- | --- |
| redo prepare 已可靠保存，完整 binlog 尚未持久存在；崩溃 | 对未能证实提交的 prepare 事务回滚 | 100 |
| redo prepare 已可靠保存，**完整 binlog 已持久存在**，InnoDB commit 标记尚未完成；崩溃 | 恢复时据完整 binlog 将该准备事务完成提交 | 90 |
| 两边所需日志均可靠持久化，客户端收到成功；脏页未刷 | redo 恢复页，再确认已提交状态 | 90 |

只对表中明确的持久化前提做如下恢复分支推演；其中“完整 binlog”指有可用的**完整事务**，不是文件中出现了部分事件字节：

```mermaid
flowchart TD
  F{"故障时事务状态？"} -- "只有可恢复的 prepare" --> B{"完整 binlog 已持久？"}
  B -- "否" --> R["回滚事务，余额 100"]
  B -- "是" --> C["完成提交，余额 90"]
  F -- "已成功提交且必要日志持久" --> D["恢复提交状态，余额 90"]
```

上表讨论的“崩溃”是满足上述持久化前提的恢复推演，并不是对任意配置的断电承诺。若 binlog 只进入 OS 页缓存而没刷到稳定存储，或者 redo prepare 没有可靠保存，断电后可用证据可能不同。`innodb_flush_log_at_trx_commit` 不为 1 时，redo 写入/同步节奏不同；`sync_binlog=0` 依赖操作系统决定何时同步 binlog。不能无条件声称“最多丢一秒”：后台调度或 OS 故障下时限并非固定的一秒。即使采用强持久性配置，也要确认硬件和虚拟化存储对 flush 的实际保障。二阶段提交解决协调问题，不是备份、异地容灾或业务幂等的替代。

## 3. 回滚、崩溃恢复与时间点恢复并不相同

主动 `ROLLBACK` 要撤销事务未提交的逻辑修改，主要依靠 Undo；已提交但脏页未刷的意外宕机靠 redo 重放并判定提交状态；误删数据后要回到历史业务时点，通常从可用备份恢复再应用需要范围的 binlog。binlog 单独不能从零凭空还原没有备份的所有历史状态。也不要把“Undo 让普通读看到旧版本”描述为每次查询先把数据库真实数据回滚。

这一主题在本轮只有理论问答。可参见[真实纠错](../review/dialogue-corrections.md)中关于 WAL 过于抽象和“最多丢一秒”的讨论，及[考前速查](../review/quick-reference.md)。

## 官方依据

- [Redo Log](https://dev.mysql.com/doc/refman/8.0/en/innodb-redo-log.html)、[Undo Log](https://dev.mysql.com/doc/refman/8.0/en/innodb-undo-logs.html)、[InnoDB 恢复](https://dev.mysql.com/doc/refman/8.0/en/innodb-recovery.html)
- [二进制日志](https://dev.mysql.com/doc/refman/8.0/en/binary-log.html)、[binlog 刷盘变量](https://dev.mysql.com/doc/refman/8.0/en/replication-options-binary-log.html)、[InnoDB 持久化参数](https://dev.mysql.com/doc/refman/8.0/en/innodb-parameters.html)
- [MySQL 8.0.46 binlog 恢复对 prepared 事务的提交/回滚判定](https://dev.mysql.com/doc/dev/mysql-server/8.0.46/classbinlog_1_1Binlog__recovery.html)
