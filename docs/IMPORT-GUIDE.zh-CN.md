# 文件导入指南

[English](IMPORT-GUIDE.md) · [完整读取 API](API.zh-CN.md) · [SQL Server 适配器](../rowbind-mssql/README.md)

| 业务目标 | 应用只需声明 | 主要调用 | 谁决定提交 |
| --- | --- | --- | --- |
| 普通读取，交给 MyBatis、JPA、JDBC 或自有服务保存 | `rowbind` | `reader.saveBatches(5000, mapper::insertBatch)` | 业务代码 |
| 流式写 SQL Server，使用独立本地事务 | `rowbind-mssql` | `copy.write(pool, reader, mapper)` | RowBind 默认整文件提交一次 |
| 流式写 SQL Server，加入现有事务 | `rowbind-mssql` | `copy.write(conn, reader, mapper)` | 连接持有者或事务管理器 |

两条路径共用 CSV、XLSX、XLSB 解析器、字段转换及取消检查。下面使用同一个 UTF-8 文件和 Java 8 DTO。换成 Excel 文件时，可在 `read(file)` 之后选择 `.sheet("Import")`。每个线程使用独立 reader。

```csv
Record ID,Owner,Due Date
101,Chris,2026-12-25T09:30:00
102,李明,
```

## 1. 普通读取和批量保存

从源码安装时只需在根目录执行 `mvn clean install`。应用添加以下依赖。

```xml
<dependency>
    <groupId>io.github.doc-weave-kit</groupId>
    <artifactId>rowbind</artifactId>
    <version>0.1.0-SNAPSHOT</version>
</dependency>
```

核心库不声明、解析或加载 SQL Server 驱动。没有该驱动时仍可运行普通导入。根项目不会构建适配器。若应用中的其他库引入了驱动，请用 `mvn dependency:tree -Dincludes=com.microsoft.sqlserver:mssql-jdbc` 查来源。仓库的 `sh verify-core.sh` 使用空 Maven 缓存构建，检查没有下载该驱动，再仅用核心 JAR 编译并运行批量保存示例。

将下列代码保存为 `BatchImport.java`。传入实现了 `Mapper` 的业务对象，或换成项目已有的 Mapper 类型。

```java
import io.github.chrislee0.rowbind.RowBind;
import java.io.IOException;
import java.nio.file.Path;
import java.sql.SQLException;
import java.time.LocalDateTime;
import java.util.List;

public final class BatchImport {
    public static final class Record {
        public Long recordId;
        public String owner;
        public LocalDateTime dueDate;
    }

    public interface Mapper {
        int insertBatch(List<Record> rows) throws SQLException;
    }

    public static RowBind<Record> read(Path file) {
        return RowBind.read(file, Record.class)
                .map("recordId", "Record ID", "ID")
                .map("owner", "Owner")
                .map("dueDate", "Due Date");
    }

    public static long run(Path file, Mapper mapper) throws IOException, SQLException {
        return read(file).saveBatches(5000, mapper::insertBatch);
    }
}
```

- 预览用 `read(file).read(10)`，再次调用保存方法会从头读取。大文件避免 `readAll()`。显式映射要求表头存在，空单元格仍可能得到 null。只声明需要的字段即可投影。
- `saveBatches` 同步交付独立的非空 List。12,001 条合格记录会交付 5,000、5,000、2,001 条。也可用 `reader.batchSize(5000).saveBatches(mapper::insertBatch)`，默认 1,000 条。只要保存方法持续持有这些列表，内存仍会增长。
- 保存回调支持受检异常，异常会终止扫描并原样抛出。方法引用的返回值会被忽略，包括 int 或 boolean。若需核对影响行数，请在回调中自行判断并抛异常。正常结束时返回交付行数。需要主动提前停止时保留 `forEachBatch`，返回 false 表示本批完成后停止。
- 应用负责执行 SQL、刷新 ORM 缓存、提交、回滚和重试。后续批次失败不会撤销已提交的批次。需要全量替换时可先写暂存表，核对数量和错误记录后再发布。

## 2. SQL Server Bulk Copy 导入

在根目录执行 `mvn clean install` 后，再执行 `mvn -f rowbind-mssql/pom.xml clean install`。使用 Bulk Copy 的应用只需声明以下依赖。

```xml
<dependency>
    <groupId>io.github.doc-weave-kit</groupId>
    <artifactId>rowbind-mssql</artifactId>
    <version>0.1.0-SNAPSHOT</version>
</dependency>
```

适配器传递引入核心库和 `mssql-jdbc:13.6.2.jre8`。已有驱动的应用可通过直接依赖或 `dependencyManagement` 统一版本。容器提供驱动时先验证类加载器、连接包装和事务登记。显式 Bulk Copy 无需打开 `useBulkCopyForBatchInsert`。

示例假设目标表已经存在。以下 DDL 仅用于说明测试库中的聚集列存储索引（CCI）结构。导入方法只追加数据，不会建表、清表或切换分区。

```sql
CREATE TABLE dbo.ImportTemp (
    recordId bigint NOT NULL,
    owner nvarchar(100) NULL,
    dueDate datetime2(3) NULL,
    INDEX CCI_ImportTemp CLUSTERED COLUMNSTORE
);
```

将下列代码保存为 `BulkImport.java`，与前面的 `BatchImport.java` 一起编译。调用 `BulkImport.run(file, pool)` 可直接导入。表名和列名由可信配置提供。

```java
import io.github.chrislee0.rowbind.mssql.RowBindBulkCopy;
import static io.github.chrislee0.rowbind.mssql.BulkColumn.*;
import java.io.IOException;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.SQLException;
import java.sql.Timestamp;
import javax.sql.DataSource;

public final class BulkImport {
    private static final RowBindBulkCopy COPY = RowBindBulkCopy.into("dbo.ImportTemp")
            .columns(bigint("recordId"), nvarchar("owner", 100), datetime2("dueDate", 3))
            .batchSize(262144)
            .timeoutSeconds(600)
            .keepNulls(true)
            .tableLock(false);

    private static Object[] values(BatchImport.Record row) {
        if (row.recordId == null) throw new IllegalArgumentException("Missing Record ID");
        return new Object[] { row.recordId, row.owner,
                row.dueDate == null ? null : Timestamp.valueOf(row.dueDate) };
    }

    public static long run(Path file, DataSource pool) throws IOException, SQLException {
        return COPY.write(pool, BatchImport.read(file), BulkImport::values);
    }

    public static long inTransaction(Path file, Connection conn) throws IOException, SQLException {
        return COPY.write(conn, BatchImport.read(file), BulkImport::values);
    }
}
```

**映射。** `columns` 顺序对应 `Object[]` 下标，驱动按从 1 开始的序号映射到目标列名，目标表物理顺序可以不同。每条输出创建独立数组。`bigint` 需要 Long，`nvarchar(100)` 按 UTF-16 单元检查，`datetime2(3)` 需要毫秒精度的 Timestamp。示例显式转换 LocalDateTime，更细精度会被拒绝。空值传 null。适配器只按声明检查，实际列定义、排序规则、非空约束仍需在目标库验证。

**事务。** `COPY` 配置不可变，修改选项会返回新对象。可复用同一配置，每次写入独立持有游标和驱动对象。

| 调用 | 行为 |
| --- | --- |
| `COPY.write(pool, reader, mapper)` | 仅适用于独立本地连接。空输入返回 0 且不取连接。禁用自动提交，成功后提交，写入失败尝试回滚，最终关闭连接。 |
| `COPY.commitEvery(524288).write(pool, reader, mapper)` | 每 524,288 条输出提交一次，末尾不足也提交。失败时之前的提交保留。 |
| `COPY.write(conn, reader, mapper)` | 不改变自动提交，不提交、回滚或关闭连接。拒绝 `commitEvery`。若要求原子性，调用前确保外层事务生效。 |

`write` 接管并关闭游标。正常返回值为输出行数。传入 Connection 时仍需等待外层事务完成。收到提交异常时结果可能不确定，先核对暂存表和检查点，禁止直接重放。Liberty 或 JTA 环境先验证驱动能接受连接包装，不要在容器事务中自行提交或盲目解包连接。

**批次和内存。** 示例显式列出了默认选项。`batchSize(262144)` 只设置驱动批次，RowBind 不会攒出 262,144 条 Java 对象。`commitEvery` 控制事务，`reader.limit(n)` 约束拆分前接收的源行。CCI 可先用默认值测试，再结合实际分区、尾批、行组状态和日志容量调整。不要用 Java 端吞吐推断数据库写入速度。

### 一行转多行

一对一使用上面的映射函数，也可使用 `reader.cursor().map(BulkImport::values)`。过滤、拆行或跨行计算用 `transform`。以下片段使用[示例迭代器](../src/test/java/io/github/chrislee0/rowbind/RecordSplitIterator.java)，需将它加入应用或替换为自己的实现。示例类位于测试源码，目标表另设为 `dbo.ImportItems`。

```java
RowBindBulkCopy items = RowBindBulkCopy.into("dbo.ImportItems")
        .columns(integer("recordId"), nvarchar("itemId", 64), nvarchar("calculated", 100));
long written = items.write(pool, RowBind.read(file, RecordSplitIterator.SourceRecord.class)
        .cursor().transform(RecordSplitIterator::new));
```

工厂每次扫描只创建一个迭代器。示例对每条源记录计算一次公共值，按 ID 逐个输出，无需逐行构建子列表。提交窗口可切在同一条记录的两个 ID 之间。源行计数不能直接用于恢复已提交的输出位置。

### 驱动调用和缓存

| 方法 | 处理 |
| --- | --- |
| `next()` | 每次成功推进读取一条输出，检查列数、类型、长度和精度一次，保存当前数组。 |
| `getRowData()` | O(1) 返回当前数组引用，重复调用不复制、不转换、不重新校验。推进前、失败后或 EOF 时调用报错。 |
| `getColumnOrdinals()` 和列元数据方法 | 同一写入配置共享只读序号集合和列定义。按序号直接查数组，列映射按每个 Bulk Copy 实例注册。 |
| `varchar` 校验 | 每个输出窗口按列复用编码器和字符、字节缓冲区。可变状态不跨线程共享。`nvarchar` 直接检查长度。 |

[离线基准](../benchmarks/README.md)记录了 UTF-8 varchar 每行分配量从 276.8 B 降至 40 B，nvarchar 仍为 40 B。实际调用次数随驱动版本而异。需要定制驱动选项时可直接用 [IteratorBulkData](../rowbind-mssql/README.md)，此时由应用关闭游标。

### 失败、取消和验收

在 reader 上用 `cancellationCheck(Runnable)` 抛出取消异常。游标迭代期的文件错误会包装为 UncheckedIOException。阻塞的 JDBC 操作需依赖驱动超时或支持的取消机制。`reader.report()` 统计源行，不能证明提交成功。并发导入时每个工作线程使用独立连接，全部任务结束并核对结果后再发布。

已做 Java 8 离线检查。**真实 SQL Server、CCI 行组、数据库回滚及 Liberty 连接池尚未验证。** 请按[集成测试说明](../rowbind-mssql/README.md#verification)在隔离测试库设置 `ROWBIND_SQLSERVER_TEST_URL`，再执行适配器测试。
