# SQL 加锁分析：索引、范围与并发推演

教学范围：MySQL 8.0 InnoDB，显式事务，默认 RR。以下是**理论预期，不是实测记录**；版本、优化器、数据分布、访问方向、覆盖/回表、外键、唯一约束、扫描停止位置都可能影响实际锁。用 EXPLAIN、data_locks 和等待结果验证，尤其是范围边界和二级索引。先读[锁机制](06-innodb-locking.md)。

## 1. 固定表结构与数据

以下 SQL 仅供专用测试库使用，不覆盖现有实验数据库。未执行。两个表分别控制主键与二级索引变量，避免给主键案例引入额外锁。

```sql
CREATE DATABASE IF NOT EXISTS mysql_lock_theory_lab;
USE mysql_lock_theory_lab;
CREATE TABLE pk_lab (
  id BIGINT PRIMARY KEY,
  age INT NOT NULL DEFAULT 20,
  note VARCHAR(50)
) ENGINE=InnoDB;
INSERT INTO pk_lab(id) VALUES (5),(10),(15),(20),(25);

CREATE TABLE user_lab (
  id BIGINT PRIMARY KEY,
  username VARCHAR(50) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
  age INT NOT NULL,
  status INT NOT NULL,
  note VARCHAR(50),
  UNIQUE KEY uk_username(username),
  KEY idx_age(age),
  UNIQUE KEY uk_status_age(status,age)
) ENGINE=InnoDB;
INSERT INTO user_lab VALUES
 (5,'a10',20,1,'a'),(10,'a20',25,1,'b'),
 (15,'a30',25,2,'c'),(20,'a40',30,1,'d'),
 (25,'a50',35,1,'e');
```

每一案例独立执行，A 持锁，B 每条探测 SQL 单独开启事务，回滚后再做下一项，保持初始数据不变。C 专门监控。若 B 在等待，用 C 观察后让 A 回滚解除等待，再回滚 B；重新开启 A 才能继续下一条阻塞探测。无需故意等待很长时间。

## 2. 分析方法

1. 确认隔离级别、事务边界和 SQL 类型：普通一致性读还是锁定读/DML？
2. 通过 EXPLAIN 确认实际访问索引；测试可以 FORCE INDEX 控制变量，不代表生产应使用。
3. 唯一索引全键等值？记录存在？还是非唯一或范围扫描？
4. 按真实索引键顺序画出已有记录和间隙（非唯一二级索引要包含主键顺序）。
5. 分别判断记录锁冲突和新索引键插入间隙冲突；再考虑回表、索引维护、唯一键及外键检查。
6. 根据实际锁信息及等待边验证，不用“WHERE 命中几行就锁几行”推断。

## 3. 主键索引案例

初始键：5、10、15、20、25。

### 3.1 唯一定位命中

A: SELECT * FROM pk_lab WHERE id=15 FOR UPDATE;

预期主键 X 记录锁 {15}，表 IX。B 更新15的 age、删除15、对15做 FOR SHARE 等待；普通 SELECT 15、更新20、插入12/16 不因 A 的记录锁等待。

### 3.2 唯一定位未命中

A: SELECT * FROM pk_lab WHERE id=18 FOR UPDATE;

预期纯 Gap (15,20)，表 IX。B 插入16、19等待；插入21、更新15或20的 age 不因该 Gap 等待；B 对不存在17做 FOR UPDATE 通常可同时获得该 Gap。不是锁住18这一虚构行，也不是锁住端点20。RC 下相同未命中查询通常不保护这个间隙。

### 3.3 主键范围

A: SELECT * FROM pk_lab WHERE id>=10 AND id<20 FOR UPDATE;

符合条件的已有行10、15需要保护，同时要防其他事务插入范围中的新键（如12、18）。边界处可能采用记录锁、Gap 或 Next-key 优化，某些扫描路径会涉及第一个不匹配记录；不能只从数学谓词精确断言 id=5、20 或范围外间隙的实际锁。观察 EXPLAIN 和 data_locks 后分别探测更新5、10、15、20与插入8、12、18、21。范围上界越过最大键时，还需考虑 supremum 间隙。

## 4. 二级索引与无可用索引

### 4.1 唯一二级索引命中与未命中

A: SELECT * FROM user_lab FORCE INDEX(uk_username) WHERE username='a30' FOR UPDATE;

预期唯一二级索引记录锁及 id=15 聚簇记录 X 锁。B 按主键修改15仍会等待；不同用户名且不涉及冲突记录的插入通常不受该记录锁影响。

将条件改为 username='a25'，未命中，预期 uk_username 中 ('a20','a30') 对应间隙受保护；B 用新主键、新的 (status,age) 插入 a27 会等待；a45 不因该 Gap 等待。用独立事务验证。

### 4.2 普通二级索引等值

A: SELECT * FROM user_lab FORCE INDEX(idx_age) WHERE age=25 FOR UPDATE;

idx_age 逻辑顺序：(20,5)、(25,10)、(25,15)、(30,20)、(35,25)。RR 下需要保护匹配的两个二级索引记录、相关间隙，以及 id=10、15 聚簇记录。通常包括匹配区间前后的相邻 Gap，但具体边界锁要实测。

B 更新 id=10 的 note 等待；插入 age=25、status=3 的新行等待（新主键及唯一用户名）；插入 age=40、status=3 一般不因该范围等待。不能只用 age 的整数区间描述二级索引，因为同 age 的插入位置还由主键决定。B 更新 age=30 的行是否等待取决于实际扫描边界锁及索引修改路径，不能仅凭谓词断言。

### 4.3 普通索引范围

A: SELECT * FROM user_lab FORCE INDEX(idx_age) WHERE age>=25 AND age<30 FOR UPDATE;

与上一案例返回相同行，但访问边界和锁优化不必一致。B 插入 age=26、status=3 通常等待；更新已匹配记录也等待。分别探测 age=24、30、31 的插入及端点记录更新并检查 idx_age 和 PRIMARY 的锁，避免套用固定口诀。

### 4.4 联合唯一索引前缀

A: SELECT * FROM user_lab FORCE INDEX(uk_status_age) WHERE status=1 FOR UPDATE;

虽使用 UNIQUE 索引，但只限定 status，不能唯一定位；需要保护匹配范围（按 status,age 排序）。B 插入 status=1,age=27 的新行通常等待。对照 WHERE status=1 AND age=25 全键等值命中，通常优化为记录锁；两者不能混为一谈。

### 4.5 无可用索引

A: SELECT * FROM user_lab WHERE note='b' FOR UPDATE;

note 无索引，通常全扫描聚簇索引；RR 下可能对大量甚至全部扫描记录及间隙持锁，其他不满足 note 条件的行也可能受影响。对照 RC，非匹配锁通常释放。并没有把行锁升级为表 X；检查 EXPLAIN 和 data_locks。实际 UPDATE 还需考虑修改列涉及的索引维护。

## 5. INSERT、幻读与死锁

| 场景 | 步骤 | 理论预期 |
| --- | --- | --- |
| 两个 Gap 共存 | A 查不存在18 FOR UPDATE；B 查不存在17 FOR UPDATE | 可同时获得 Gap，不是排他占有间隙 |
| 不同键并发插入 | 无其他范围锁，A 插入16，B 插入19 | 不同位置插入通常兼容 |
| 相同唯一键 | A 插入16不提交；B 插入16 | B 等待；A 提交后 B 可能报1062，A回滚则 B 可能成功 |
| 先查后插死锁 | A、B 都查询缺失18 FOR UPDATE；A 插入18等待；B 插入18 | 可能形成等待环，1213牺牲者不固定 |
| RR 与 RC 比较 | A 查询缺失18 FOR UPDATE；B 插入18 | RR 等待，RC 常规搜索通常不阻塞 |
| 快照读与当前读混用 | A 普通读18不存在；B 插入18提交；A FOR UPDATE；再普通读；A UPDATE 后再普通读 | 当前读看见18；未修改时普通读仍看旧快照；自身更新后普通读可见18 |

对“先查后插”，生产设计优先用唯一业务键和明确冲突处理；只在需要时引入锁定读，并让整个事务在可重试错误下有限重试。库存条件更新及幂等的已有实测见[原实验03](../labs/README.md#03-锁等待死锁库存条件更新)。

## 6. 用数据库验证而不是背口诀

A/B/C 为不同物理连接。每次先记录连接 ID、版本和隔离级别；A/B 在 START TRANSACTION 前设置隔离级别。

```sql
SELECT VERSION(), CONNECTION_ID(), @@transaction_isolation;
SET SESSION TRANSACTION ISOLATION LEVEL REPEATABLE READ;
SET SESSION innodb_lock_wait_timeout=10;
START TRANSACTION;
-- A 或 B 执行当前案例，结束后 ROLLBACK;
```

另用 C 查询（需要相应权限；只读查询）：

```sql
SELECT ENGINE_TRANSACTION_ID, THREAD_ID, OBJECT_NAME, INDEX_NAME,
       LOCK_TYPE, LOCK_MODE, LOCK_STATUS, LOCK_DATA
FROM performance_schema.data_locks
WHERE OBJECT_SCHEMA='mysql_lock_theory_lab'
ORDER BY ENGINE_TRANSACTION_ID, OBJECT_NAME, INDEX_NAME;

SELECT r.OBJECT_NAME,r.INDEX_NAME,r.LOCK_MODE,r.LOCK_DATA,
       r.THREAD_ID AS waiting_thread,b.THREAD_ID AS blocking_thread,
       b.LOCK_MODE AS blocking_mode,b.LOCK_DATA AS blocking_data
FROM performance_schema.data_lock_waits w
JOIN performance_schema.data_locks r
  ON r.ENGINE=w.ENGINE AND r.ENGINE_LOCK_ID=w.REQUESTING_ENGINE_LOCK_ID
JOIN performance_schema.data_locks b
  ON b.ENGINE=w.ENGINE AND b.ENGINE_LOCK_ID=w.BLOCKING_ENGINE_LOCK_ID
WHERE r.OBJECT_SCHEMA='mysql_lock_theory_lab';

SELECT THREAD_ID,PROCESSLIST_ID FROM performance_schema.threads
WHERE PROCESSLIST_ID IS NOT NULL;
```

| 常见 LOCK_MODE | 解读 |
| --- | --- |
| IS / IX（TABLE） | 意向锁 |
| X,REC_NOT_GAP / S,REC_NOT_GAP（RECORD） | 排他 / 共享记录锁 |
| X,GAP / S,GAP | 纯间隙锁，LOCK_DATA 通常显示右侧索引记录 |
| X / S（普通 RECORD） | 通常为 Next-key，需结合特殊记录 |
| X,GAP,INSERT_INTENTION | 常见插入意向请求表示 |

supremum 代表索引尾部伪记录；LOCK_DATA 可能为 NULL。隐式锁不保证全部直接显示，观察不到某项不能单独证明没有锁。THREAD_ID 不等于 CONNECTION_ID，可通过 threads 映射。保存版本、执行计划、SQL 顺序、锁快照、等待边和实际结果；理论不符时记录差异再分析。

## 7. 面试练习与证据边界

先自行推演一个主键命中/未命中，再做普通索引等值、范围和 RC/RR 对照。能解释“为什么等待”和“为什么不等待”比背范围更重要。本篇 SQL 未执行，尚无新增实验输出；旧实验结果保持不变。新增可复现实验与本轮纠错记录待训练完成后独立归档。

官方依据：[不同 SQL 的锁](https://dev.mysql.com/doc/refman/8.0/en/innodb-locks-set.html) · [InnoDB 锁](https://dev.mysql.com/doc/refman/8.0/en/innodb-locking.html) · [data_locks](https://dev.mysql.com/doc/refman/8.0/en/performance-schema-data-locks-table.html) · [data_lock_waits](https://dev.mysql.com/doc/refman/8.0/en/performance-schema-data-lock-waits-table.html)。
