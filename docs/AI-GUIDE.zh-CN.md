# RowBind 开发指引

先阅读[读取约定](API.zh-CN.md)和[映射示例](../README.zh-CN.md)。使用 Java 8，核心库独立构建，保持零第三方依赖。

- 使用窄 DTO 投影。映射计划编译别名、列下标、字段访问及转换器。解析器不要依赖业务对象。局部转换替代全局转换，最后解析日期。
- 数据库拉取使用同步游标。无需对象映射时用 RowBind.raw。保留 RowView 前先 snapshot，独立批次用 forEachBatch。事务和 JDBC 操作留在应用层。
- 取消只用 cancellationCheck(Runnable)。检查应在字段转换错误处理之外执行。测试异常身份、失败后重用、正常提前退出和资源关闭。
- 检查读到的所有公式，包括未绑定列。默认拒绝，禁止计算和推断缓存。
- 依据实际解压量检查资源上限。用 sh verify.sh 检查低预算和损坏输入，再做[压力测试](../benchmarks/README.md)。

## 性能与资源统计

XLSB 精确整数字面量的整数映射可以绕过字符串转换；有自定义转换器、日期格式、非整数或公式时保留原路径。不要为追求性能而改变原始文本或精度语义。`ReadReport.tempBytes` 是共享字符串临时存储的逻辑峰值，不是 JVM 堆或实际文件系统占用。性能结论必须以实际运行的基准结果为准。

## 流式导入

- 沿用 RowSource、RowScan 和 ScanSession。禁止重新实现格式解析器。RowCursor 使用 hasNext()/next()。用 try-with-resources 管理最外层游标。每个 transform 工厂只调用一次。参考 [RecordSplitIterator](../src/test/java/io/github/chrislee0/rowbind/RecordSplitIterator.java)。
- 驱动只能出现在 [rowbind-mssql](../rowbind-mssql/README.md)。验证拆行中途切换输出窗口、取消、资源释放及原始异常。提交前运行核心 mvn clean install 和适配器独立的 mvn clean test。区分离线检查与真实 SQL Server 测试。
