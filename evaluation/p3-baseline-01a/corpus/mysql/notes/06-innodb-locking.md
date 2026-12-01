# InnoDB 锁机制：先理解对象、模式、范围

默认 MySQL 8.0、InnoDB、显式事务、RR；RC 差异单独注明。本篇为理论补强，示例尚未新增数据库实测。旧实测仍见[实验记录](../labs/evidence/user-observations.md)。配合[事务与 MVCC](02-transactions-mvcc-locks.md)和[SQL 加锁分析](07-sql-locking-analysis.md)阅读。

## 1. 整体分类：三个维度不是三套互斥的锁

```mermaid
flowchart TD
  A["InnoDB 锁"] --> B["粒度：表 / 索引记录及范围"]
  A --> C["模式：S / X；表级 IS / IX"]
  A --> D["范围：Record / Gap / Next-key"]
  A --> E["特殊：插入意向锁 / AUTO-INC"]
```

例如主键 id=15 存在时，SELECT ... WHERE id=15 FOR UPDATE 通常获得表 IX 和主键索引上的 X 记录锁。行级、排他、记录三个术语从不同维度描述该记录锁，而不是三把不同锁。MDL 是 Server 层机制，不属于 InnoDB 行锁分类。内部页 latch 用于保护内存结构，不等于事务锁。

## 2. S 与 X：已有记录能否同时被访问

| 已持有 / 新申请（不同事务、同一记录） | S | X |
| --- | --- | --- |
| S | 兼容 | 冲突 |
| X | 冲突 | 冲突 |

S 用于读取当前值并保护其不被其他事务修改，例如 FOR SHARE；X 用于独占记录的锁定访问，如 FOR UPDATE、UPDATE、DELETE。普通一致性读在 RC/RR 下不申请这些记录锁，借助 MVCC 可以读取可见版本，所以 X 不等于所有 SELECT 都被阻塞。若事务 A 尚未提交 id=15 的 UPDATE，B 的普通 SELECT 可读旧版本，B 的 FOR SHARE/FOR UPDATE 通常等待；NOWAIT、SKIP LOCKED 会改变等待策略（后者可能跳过记录，不适合要求完整一致结果的普通查询）。

## 3. 表级与行级、意向锁

表级锁粒度大；记录级锁让不同记录上的冲突修改可以独立并发，但锁管理更复杂。InnoDB 行锁依附索引记录；没有显式索引也有聚簇索引。全扫描锁住大量记录并不意味着行锁自动升级为表锁。

为什么要有 IS/IX？如果事务 A 已对某行加 X，B 要申请整张表的 S 或 X，就需要判断表中是否有冲突行锁。先在表上登记意向，再申请行锁，让表级冲突检测不必遍历全部行锁。

```mermaid
sequenceDiagram
  participant A as 事务 A
  participant T as 表级锁管理
  participant R as 主键记录 15
  A->>T: 申请 IX
  A->>R: 申请 X
  Note over T,R: B 可以申请 IX 并修改其他行；表 X 请求需等待
```

| 已持有 / 新申请（表级模式） | IS | IX | S | X |
| --- | --- | --- | --- | --- |
| IS | 兼容 | 兼容 | 兼容 | 冲突 |
| IX | 兼容 | 兼容 | 冲突 | 冲突 |
| S | 兼容 | 冲突 | 兼容 | 冲突 |
| X | 冲突 | 冲突 | 冲突 | 冲突 |

IS/IX 由引擎自动获取，彼此兼容；IX 不是整表排他锁。此矩阵描述 InnoDB 表级锁，不是 Server 层 MDL 或 LOCK TABLES 的完整行为矩阵。

## 4. 三种索引加锁范围

假设主键键值依次为 5、10、15、20、25。

```text
5       10        15       20       25
        (---------)                    Gap: (10,15)
                  [15]                 Record: {15}
        (---------]                    Next-key: (10,15]
```

| 类型 | 锁定对象 | 目的与案例 |
| --- | --- | --- |
| Record | 已存在的索引记录 | S/X 协调现有记录访问；主键等值命中15的 FOR UPDATE |
| Gap | 相邻索引键之间的开区间 | 禁止其他事务把新索引键插入间隙；主键等值查询不存在的12，保护 (10,15) |
| Next-key | 记录及其左侧间隙 | 同时控制现有记录及插入；排他临键锁 (10,15] 保护15和间隙 |

最小键之前及最大键之后也有间隙；supremum 是伪记录，不是业务行，保护最后一个键之后的间隙。普通 S/X 记录锁兼容规则不能直接套给纯 Gap：不同事务可同时持有同一间隙的 Gap 锁，即使模式显示 X；它只抑制插入，不独占已有端点。更新端点的非索引列通常不被这个纯 Gap 阻塞，但若更新索引键需要插入受保护间隙，仍可能等待。

例：A 持有 (10,15) Gap，B 插入12等待；B 更新已有15的非索引列通常不等；B 查询不存在的13并申请同一 Gap 可成功。A 持有 (10,15] X Next-key 时，B 插入12和修改15都冲突。上述判断只考虑列出的锁，没有额外外键或其他事务。

## 5. 插入意向锁与 INSERT

插入意向锁是插入前在索引间隙上申请的一种特殊锁，不同于表 IX。两个事务在空闲的 (10,15) 间隙分别插入11和13，通常可以并发（没有唯一键等额外冲突）；若 A 已用 Gap/Next-key 保护间隙，B 的插入意向请求则会等待。实际 INSERT 成功后还会持有新索引记录的 X 锁，维护所有相关索引并检查唯一键和外键，某些锁可隐式存在。

典型陷阱：A、B 均对不存在的12做 FOR UPDATE，双方的 Gap 可以共存；随后双方插入12或该间隙的不同键时，可能各自等待对方 Gap 而发生死锁。业务不能把“先查不存在并锁定”当作天然安全的幂等设计；仍应使用唯一约束，处理冲突和重试。

## 6. 为什么锁依赖索引

二级非唯一索引项可按 (索引键, 主键) 理解。若 age=25 对应 id=5、15，它们是不同索引记录。FOR UPDATE 若通过该二级索引查找，除了扫描涉及的二级索引记录及范围，还会对对应聚簇记录加 X 锁。UPDATE 改索引键时还需维护旧、新索引项，可能获得额外锁。唯一二级索引全列非空等值命中可以优化为记录锁，但并非只有一把锁：排他访问还涉及聚簇记录。联合唯一索引只匹配前缀不构成唯一定位。

## 7. RR 与 RC 的差异与生命周期

| 对比 | RR | RC |
| --- | --- | --- |
| 普通一致性读 | 通常复用首个 Read View | 每次一致性读新视图 |
| 锁定搜索 | 通常用 Next-key，唯一全键命中可优化 | 常规搜索/扫描用记录锁 |
| 不存在的主键等值锁定查询 | 通常保护对应间隙 | 通常不保护该间隙 |
| 不满足 WHERE 的扫描记录 | 可能保留扫描锁 | 判断不匹配后通常释放 |
| 例外 | 需结合执行路径 | 外键/重复键检查仍可能使用 Gap |

事务中保护写入和 RR 锁定读的锁通常持有到提交/回滚；不是 SQL 返回就释放。自动提交的单条语句不能给后续事务提供持锁保护。RC 下存在提前释放非匹配锁等例外。锁等待不等于死锁：等待环才是死锁，检测开启时通常选一个事务整体回滚（1213）；锁等待超时1205 默认回滚当前语句而非整个事务（受 innodb_rollback_on_timeout 影响），应用通常应显式回滚事务后评估重试。保持一致加锁顺序、合理索引、缩短事务、有限重试及幂等是常用措施。

## 8. MDL 与 AUTO-INC

MDL 防止数据访问与不兼容的 DDL 同时进行；普通 SELECT 也可能持有事务级 MDL，导致 ALTER TABLE 等等待。待执行 DDL 还可能影响后续请求。AUTO-INC 协调自增值分配，受 innodb_autoinc_lock_mode 和 INSERT 类型影响；8.0 默认模式2，不要把它描述成所有 INSERT 持有同一整表锁直到事务结束。自增 ID 也不保证连续。具体排障应区分事务记录锁、表意向锁、MDL、页 latch 等。

## 9. 如何观察真实锁

第三连接 C 用 performance_schema.data_locks / data_lock_waits 查看索引、模式、状态、数据和阻塞关系；用 sys.innodb_lock_waits、information_schema.innodb_trx 查看事务与连接；SHOW ENGINE INNODB STATUS 查看最近一次死锁和历史列表长度；MDL 使用 performance_schema.metadata_locks。完整查询及双连接例子见[SQL 加锁分析](07-sql-locking-analysis.md#6-用数据库验证而不是背口诀)。生产排障先确认影响和事务归属，不随意杀连接。

## 10. 面试口述

“InnoDB 的行锁是加在索引记录上的。可以从锁的模式和锁住的范围理解：S/X 决定现有记录的访问冲突，记录锁只保护已有索引键，间隙锁防止往两个键之间插入，临键锁是两者组合。表上还会自动获取意向锁，用来协调表锁和行锁。具体加什么锁，得看隔离级别、索引访问路径、是否唯一定位、记录是否存在，不能只看 SQL 的 WHERE。”

## 官方资料

- [InnoDB Locking](https://dev.mysql.com/doc/refman/8.0/en/innodb-locking.html)
- [Locks Set by Different SQL Statements](https://dev.mysql.com/doc/refman/8.0/en/innodb-locks-set.html)
- [Transaction Isolation Levels](https://dev.mysql.com/doc/refman/8.0/en/innodb-transaction-isolation-levels.html)
- [Metadata Locking](https://dev.mysql.com/doc/refman/8.0/en/metadata-locking.html)
- [AUTO_INCREMENT Handling](https://dev.mysql.com/doc/refman/8.0/en/innodb-auto-increment-handling.html)
- [Error Handling](https://dev.mysql.com/doc/refman/8.0/en/innodb-error-handling.html)
