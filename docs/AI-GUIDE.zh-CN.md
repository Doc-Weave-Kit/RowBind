# RowBind 开发指引

先阅读[读取约定](API.zh-CN.md)和[映射示例](../README.zh-CN.md)。使用 Java 8，核心库独立构建，保持零第三方依赖。

- 使用窄 DTO 投影。映射计划编译别名、列下标、字段访问及转换器。解析器不要依赖业务对象。局部转换替代全局转换，最后解析日期。
- 数据库拉取使用同步游标。无需对象映射时用 RowBind.raw。保留 RowView 前先 snapshot，普通保存用 saveBatches，提前停止用 forEachBatch。核心库禁止依赖驱动。
- 取消只用 cancellationCheck(Runnable)。检查应在字段转换错误处理之外执行。测试异常身份、失败后重用、正常提前退出和资源关闭。
- 检查读到的所有公式，包括未绑定列。默认拒绝，禁止计算和推断缓存。
- 依据实际解压量检查资源上限。用 sh verify.sh 检查低预算和损坏输入，再做[压力测试](../benchmarks/README.md)。

## 性能与资源统计

XLSB 精确整数字面量的整数映射可以绕过字符串转换；有自定义转换器、日期格式、非整数或公式时保留原路径。不要为追求性能而改变原始文本或精度语义。`ReadReport.tempBytes` 是共享字符串临时存储的逻辑峰值，不是 JVM 堆或实际文件系统占用。性能结论必须以实际运行的基准结果为准。

## 流式导入

- 沿用 RowSource、RowScan 和 ScanSession。禁止重新实现格式解析器。RowCursor 使用 hasNext()/next()。用 try-with-resources 管理最外层游标。每个 transform 工厂只调用一次。参考 [RecordSplitIterator](../src/test/java/io/github/chrislee0/rowbind/RecordSplitIterator.java)。
- 驱动只能出现在 [rowbind-mssql](../rowbind-mssql/README.md)。验证拆行中途切换输出窗口、取消、资源释放及原始异常。提交前运行核心 mvn clean install 和适配器独立的 mvn clean test。区分离线检查与真实 SQL Server 测试。
- 遵循[导入指南](IMPORT-GUIDE.zh-CN.md)。优先用 RowBindBulkCopy.write，传入游标即转交关闭责任。只向独立本地 DataSource 提交，借来的 Connection 保留原有事务和生命周期。next 按配置校验，getRowData 直接返回当前数组。仅共享不可变列信息。用 sh verify-core.sh 检查驱动隔离。
- 直接文件导入使用 `BulkColumn.from` 和 `write(pool, file)`。只在当前游标复用投影数组。保留一对一 map 和一对多 transform，不在 map 重复检查取消。默认 BASIC 仅检查数组结构，NONE 不遍历，STRICT 才校验单元格和创建编码缓冲区。任何级别都必须保持文件错误处理、输入限制和表头规则。
