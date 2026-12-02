# 固定输入索引

根目录为 `target/evaluation/`。SHA-256 对实际 User 消息字符串作 UTF-8 编码计算，覆盖问题、全部 Evidence、顺序和序列化。候选输入列按生产码点公式与 LF 行尾估算。

| 原始归档 | Evidence 条数 | 原始输入 / 输出 Token | 候选输入估算 | User SHA-256 |
| --- | ---: | ---: | ---: | --- | --- |
| `p3-ret-03/P3-MYSQL-04-B.json` | 3 | 2075 / 213 | 5038 | `66ae4198747ceea198acdd59133960343afbc04dc2fdeff7d63918dc9c97dd66` |
| `p3-ret-03/P3-MYSQL-05-B.json` | 3 | 1941 / 180 | 4857 | `edd3724bc27b07bce3fd904e14db5381424889b0be7110ebe7a2388df5f2f689` |
| `p3-ret-03/P3-MYSQL-06-B.json` | 2 | 1519 / 192 | 3926 | `1d61eccb96d3d034fb12e3ee1525bb46768e2dd4c58034748c4f931a0266edac` |
| `p3-ret-03/P3-MYSQL-09-B.json` | 3 | 2021 / 141 | 5039 | `c5216ea366f2171bb3f8c096a6cd5c5ed142e5d1a3817525289f31bafa44e519` |
| `p3-ret-05/SPRING-01-B.json` | 3 | 1846 / 80 | 5117 | `5c430830ca33a32821b59977b940c6e114e30e6b3876ed11ec2c420361dcd073` |
| `p3-ret-05/SPRING-02-B.json` | 3 | 1661 / 141 | 4655 | `1f00e1daa0a85d880cc063559cecdc6f247abd55538746578aaf784bea452714` |
| `p3-ret-05/JAVA-01-B.json` | 3 | 1597 / 72 | 5016 | `63e2869eab065573ba642a9910cc71ae488fbfba4a162eaae2a1cf4fdfb27fef` |
| `p3-ret-05/JAVA-02-B.json` | 3 | 1680 / 144 | 4948 | `f2df948ec826578a355de822a304d6d028ed62220865987092607a2b471ec25d` |
| 合计 | | 14340 / 1163 | 38596 | |
