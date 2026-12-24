# RowBind 开发指引

先阅读[读取约定](API.zh-CN.md)和[映射示例](../README.zh-CN.md)。使用 Java 8，保持单模块和零第三方运行时依赖。

- 使用窄 DTO 投影。映射计划编译别名、列下标、字段访问及转换器。解析器不要依赖业务对象。局部转换替代全局转换，最后解析日期。
- 数据库拉取使用同步游标。无需对象映射时用 RowBind.raw。保留 RowView 前先 snapshot，独立批次用 forEachBatch。事务和 JDBC 操作留在应用层。
- 取消只用 cancellationCheck(Runnable)。检查应在字段转换错误处理之外执行。测试异常身份、失败后重用、正常提前退出和资源关闭。
- 检查读到的所有公式，包括未绑定列。默认拒绝，禁止计算和推断缓存。
- 依据实际解压量检查资源上限。用 sh verify.sh 检查低预算和损坏输入，再做[压力测试](../benchmarks/README.md)。
