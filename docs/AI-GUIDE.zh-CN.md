# RowBind 开发指引

先阅读[读取约定](API.zh-CN.md)和[映射示例](../README.zh-CN.md)。使用 Java 8，核心库独立构建，保持零第三方依赖。

- 使用窄 DTO 投影。映射计划编译别名、列下标、字段访问及转换器。解析器不要依赖业务对象。局部转换替代全局转换，最后解析日期。
- 数据库拉取使用同步游标。无需对象映射时用 RowBind.raw。保留 RowView 前先 snapshot，普通保存用 saveBatches，提前停止用 forEachBatch。核心库禁止依赖驱动。
- 取消只用 cancellationCheck(Runnable)。检查应在字段转换错误处理之外执行。测试异常身份、失败后重用、正常提前退出和资源关闭。
- 检查读到的所有公式，包括未绑定列。默认拒绝，禁止计算和推断缓存。
- 依据实际解压量检查资源上限。用 sh verify.sh 检查低预算和损坏输入，再做[压力测试](../benchmarks/README.md)。

## 性能与资源统计

沿用每个游标独占的 RowBuffer 和按表头编译的转换计划。数值、日期、布尔及公式缓存仅在保持精度和错误行为时走原生路径。原始视图、混合文本目标和自定义转换保留原文。java.util.Date 默认捕获 reader 创建时的系统时区。用 ExcelMatrix 和 StoreMatrix 对比吞吐量、分配、GC 及磁盘占用。

## 流式导入

- 沿用 RowSource、RowScan 和 ScanSession。禁止重新实现格式解析器。RowCursor 使用 hasNext()/next()。用 try-with-resources 管理最外层游标。每个 transform 工厂只调用一次。参考 [RecordSplitIterator](../src/test/java/io/github/chrislee0/rowbind/RecordSplitIterator.java)。
- 驱动只能出现在 [rowbind-mssql](../rowbind-mssql/README.md)。验证拆行中途切换输出窗口、取消、资源释放及原始异常。提交前运行核心 mvn clean install 和适配器独立的 mvn clean test。区分离线检查与真实 SQL Server 测试。
- 遵循[导入指南](IMPORT-GUIDE.zh-CN.md)。优先用 RowBindBulkCopy.write，传入游标即转交关闭责任。只向独立本地 DataSource 提交，借来的 Connection 保留原有事务和生命周期。next 按配置校验，getRowData 直接返回当前数组。仅共享不可变列信息。用 sh verify-core.sh 检查驱动隔离。
- DTO 可用 `autoMapping(false)` 显式选择字段，`ignore` 始终优先。区分原始 RowView 与 `mapMapped`、`transformMapped` 的独立数组。仅在配置期转换常量和默认值，保持 JDBC 解包与事务所有权分离。
- 用不可变的 RowBindBulkCopy 串联转换。原始转换只允许在首位出现一次。文件与外部数组入口各自只应用一次映射后阶段。保留每次扫描独立的迭代器、直接导入的缓冲复用及所有入口的回归测试。
- 直接文件导入使用 `BulkColumn.from` 和 `write(pool, file)`。只在当前游标复用投影数组。保留一对一 map 和一对多 transform，不在 map 重复检查取消。默认 BASIC 仅检查数组结构，NONE 不遍历，STRICT 才校验单元格和创建编码缓冲区。任何级别都必须保持文件错误处理、输入限制和表头规则。
- 异步只在适配器显式开启。上游由生产线程独占，JDBC 由调用线程独占。跨线程传递必须复制，测试两端失败、中断、背压、事务边界和终止确认。

## 性能验证

分词器、字典和队列实验仅用于[基准测试](../benchmarks/README.md)，不进入正式库。模拟等待与真实驱动耗时分开报告。受管线程和任务上下文清理参见[部署指南](CONTAINERS.md)。
