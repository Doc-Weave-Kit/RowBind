# 文件导入指南

[English](IMPORT-GUIDE.md) · [完整读取 API](API.zh-CN.md) · [SQL Server 适配器](../rowbind-mssql/README.md)

| 业务目标 | 应用只需声明 | 主要调用 | 谁决定提交 |
| --- | --- | --- | --- |
| 普通读取，交给 MyBatis、JPA、JDBC 或自有服务保存 | `rowbind` | `reader.saveBatches(5000, mapper::insertBatch)` | 业务代码 |
| 流式写 SQL Server，使用独立本地事务 | `rowbind-mssql` | `copy.write(pool, file)` | RowBind 默认整文件提交一次 |
| 流式写 SQL Server，加入现有事务 | `rowbind-mssql` | `copy.write(conn, file)` | 连接持有者或事务管理器 |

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

RowBind 支持 Microsoft 原生连接，并通过 JDBC `unwrap` 解析兼容的池包装。Spring/JTA 事务应传入已绑定事务的 Connection。解包结果只交给 Bulk Copy，不另取连接。请在实际连接池和驱动上验证回滚，详见[容器诊断](CONTAINERS.md)。

### 2.1 直接导入文件

如果每条源记录写入一行，只需要列名匹配和类型转换，使用 `DirectImport.java` 即可。它不依赖前面的 DTO 或 Mapper。运行 `DirectImport.run(file, dataSource)`。若需指定工作表、表头行、字符集、取消检查或全局文本转换，传入配置过的 `RowBind.raw(file)`。也可将 DataSource 换成调用方持有的 Connection。

```java
import io.github.chrislee0.rowbind.RowBind;
import io.github.chrislee0.rowbind.mssql.BulkValidation;
import io.github.chrislee0.rowbind.mssql.RowBindBulkCopy;
import static io.github.chrislee0.rowbind.mssql.BulkColumn.*;
import java.io.IOException;
import java.nio.file.Path;
import java.sql.SQLException;
import javax.sql.DataSource;

public final class DirectImport {
    static final RowBindBulkCopy COPY = RowBindBulkCopy.into("dbo.ImportTemp")
            .columns(
                    bigint("recordId").from("Record ID"),
                    nvarchar("owner", 100).from("Owner"),
                    datetime2("dueDate", 3).from("Due Date"))
            .validation(BulkValidation.BASIC);

    public static long run(Path file, DataSource pool) throws IOException, SQLException {
        return COPY.write(pool, file);
    }

    public static long workbook(Path file, DataSource pool, Runnable cancel)
            throws IOException, SQLException {
        return COPY.validation(BulkValidation.STRICT).write(pool,
                RowBind.raw(file).sheet("Import").headerRow(3).cancellationCheck(cancel));
    }
}
```

- `from` 按顺序匹配别名，省略时使用目标列名，默认忽略大小写。源表头默认必需。请保留不可变配置的返回值。
- `varchar("dataType", 255).optional()` 允许缺列，缺列时直接提供 null，跳过文本转换器。`varchar("dataType", 255).optional().defaultValue("Unknown")` 会先填默认值，再执行 `required()` 的非空检查。它不改变数据库约束。匹配到的列仍按原规则处理重名和非法值。
- 只要声明了源列，就必须至少匹配一列。纯常量或计算列仍可独立使用。原始 map/transform 自行读取源列。
- 表头解析一次，数据行只转换命中的列。每个游标复用一个输出数组，无需创建 DTO、反射赋值或累积列表。空单元格写入 null。字符串默认保留空白，`varbinary` 和 `varbinaryMax` 按标准 Base64 解码。
- `date` 输出 JDBC Date，`datetime` 和 `datetime2` 输出 Timestamp。常用 ISO 日期及带秒、可选小数秒的时间戳走快速转换，仍检查日期、时间范围。Excel 序列号使用工作簿日期系统。驱动可接受的精度还取决于目标列。
- 三种级别都检查列声明，直接导入始终解析必需的表头并执行类型转换。`NONE` 也无法把非法数字变成有效的 bigint。默认转换失败即终止。业务侧若主动配置跳过错误行，发布前应核对 `reader.report()`。

| 输出校验 | 在 `next()` 处理的内容 |
| --- | --- |
| `NONE` | 信任输出数组，不校验其结构和值。只适用于已验证的生产者。 |
| **`BASIC`（默认）** | 检查数组非空且长度等于列数。允许单元格为 null，不遍历检查值。 |
| `STRICT` | 额外检查非空值的 Java 类型、字符串或二进制长度、编码、数值及时间精度。 |

**迁移提醒**　旧版本逐列检查的行为需显式选择 `.validation(BulkValidation.STRICT)`。低层接口可使用 `new IteratorBulkData(rows, columns, BulkValidation.STRICT)`。即使严格校验也不会查询数据库的实际约束。较宽松的级别下，驱动或数据库可能转换或舍入某些值，不保证抛出异常。

#### VARCHAR 字符集与 SQL Server 字段类型

沿用上面 `DirectImport` 的 import。此例假设目标表的 `legacyCode` 使用 GBK，其余 VARCHAR 列使用 UTF-8。请按实际列排序规则对应的代码页配置。

```java
RowBindBulkCopy copy = RowBindBulkCopy.into("dbo.ImportTemp")
    .columns(
        varchar("owner", 100).from("Owner"),
        varcharMax("details"),
        varchar("legacyCode", 50, java.nio.charset.Charset.forName("GBK")),
        tinyint("severity"), smallint("score"), bit("active"),
        datetime("created"), datetime2("updated", 3),
        varbinary("hash", 32), varbinaryMax("payload"))
    .varcharCharset(java.nio.charset.StandardCharsets.UTF_8)
    .validation(BulkValidation.STRICT);

long written = copy.write(pool, file);
```

**字符集优先级**为列级显式设置 → 当前写入器的 `varcharCharset` → UTF-8。`varchar(name, bytes)` 和 `varcharMax(name)` 都会继承默认值，也都可在最后传入非空的 `Charset` 单独覆盖。可以复用返回的写入器导入多个文件，修改默认值会返回新配置，原配置保持不变。

只有 `STRICT` 会检查字符能否编码并统计字节数。例如，“中”在 UTF-8 下占 3 字节，在 GBK 下占 2 字节。这个设置不会改变 CSV 解码方式（`RowBind.raw(file).charset(...)`）、NVARCHAR、JDBC 传输编码或 SQL Server 排序规则。上线前请用实际驱动和数据库验证中文往返。

| 工厂方法 | 自定义 `Object[]` 中的值 | 规则 |
| --- | --- | --- |
| `tinyint(name)` | `Short`，如 `(short) 255` | 0 至 255。Java 的 byte 无法表示 128 至 255。 |
| `smallint(name)` | `Short` | −32768 至 32767 |
| `bit(name)` | `Boolean` | 直接读取支持 1、0、true、false，忽略大小写。 |
| `varchar(name, bytes)`、`varcharMax(name)` | `String` | 1 至 8000 字节或 MAX |
| `varbinary(name, bytes)`、`varbinaryMax(name)` | `byte[]` | 1 至 8000 字节或 MAX。直接读取时按标准 Base64 解码。 |
| `datetime(name)`、`datetime2(name, scale)` | `java.sql.Timestamp` | 直接读取均支持 Excel 序列号和 `.format(...)`。STRICT 仅对 datetime2 检查小数秒是否符合指定精度（0 至 7）。 |

SQL NULL 传 null。直接读取整数时，所有级别都会拒绝溢出和非整数值。默认值和计算列也请使用表中类型。自定义数组仅在 `STRICT` 下逐值校验，请在强制转换前检查范围，防止转换时已经丢失信息。

旧版 `datetime` 从 1753-01-01 开始，最后可存储的时间为 9999-12-31 23:59:59.997。STRICT 会拒绝舍入后跨入 10000 年的值。RowBind 原样传递时间戳，驱动或服务器按 1/300 秒舍入。请用生产环境对应的驱动版本和时间传输模式验证小数秒精度。

MAX 声明上限为 2,147,483,647 字节。编码校验使用有界缓冲区，每个字符串或字节数组仍需完整驻留内存。规划内存时要考虑 Base64 解码、异步快照和文件读取限制。上线前请在真实数据库验证大字段写入和回读。

低层接口支持 `new IteratorBulkData(rows, columns, BulkValidation.STRICT, charset)` 和 `new IteratorBulkData(rows, columns, limit, BulkValidation.STRICT, charset)`，字符集优先级相同。

`constant(value)` 与 `defaultValue(value)` 在配置时复制 byte[]、java.sql.Date 和 Timestamp。后续修改原对象不会改变写入配置。计算列对输入数组及其中的值只读。

`constant(value)` 与 `defaultValue(value)` 在配置时一次性转换兼容数值，关闭逐行校验也会检查。例如 `tinyint("dataType").constant(0)`、`smallint("score").defaultValue(1)`、`bigint("batch").constant(100)` 和 `bit("active").constant(1)`。仅 0 和 1 能转为布尔值。整数含小数、溢出、tinyint 超出 0–255、非有限数都会提前报错。浮点数转换保留二进制实际值，十进制小数建议写成 `new BigDecimal("0.1")`。STRICT 仍检查精度、小数位数和长度。自定义数组及计算列需自行返回目标 Java 类型。默认值只填补空值，来源列仍须匹配表头。

### 2.2 一对一业务映射

当需要检查必填值、按业务规则计算字段或使用自定义日期格式时，保留 DTO 映射。此处由业务代码构造输出数组，`from` 对它不生效。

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
        return COPY.write(conn, BatchImport.read(file).cursor().map(BulkImport::values));
    }
}
```

**映射。** `columns` 顺序对应 `Object[]` 下标，驱动按从 1 开始的序号映射到目标列名，目标表物理顺序可以不同。每条输出创建独立数组。`bigint` 需要 Long，`nvarchar(100)` 按 UTF-16 单元检查，`datetime2(3)` 需要毫秒精度的 Timestamp。示例显式转换 LocalDateTime，STRICT 会拒绝更细的时间精度。空值传 null。适配器只按声明检查，实际列定义、排序规则、非空约束仍需在目标库验证。

**事务。** `COPY` 配置不可变，修改选项会返回新对象。可复用同一配置，每次写入独立持有游标和驱动对象。

| 调用 | 行为 |
| --- | --- |
| `COPY.write(pool, reader, mapper)` | 仅适用于独立本地连接。空输入返回 0 且不取连接。禁用自动提交，成功后提交，写入失败尝试回滚，最终关闭连接。 |
| `COPY.commitEvery(524288).write(pool, reader, mapper)` | 每 524,288 条输出提交一次，末尾不足也提交。失败时之前的提交保留。 |
| `COPY.write(conn, reader, mapper)` | 不改变自动提交，不提交、回滚或关闭连接。拒绝 `commitEvery`。若要求原子性，调用前确保外层事务生效。 |

`write` 接管并关闭游标。正常返回值为输出行数。传入 Connection 时仍需等待外层事务完成。收到提交异常时结果可能不确定，先核对暂存表和检查点，禁止直接重放。Liberty 或 JTA 环境先验证驱动能接受连接包装，不要在容器事务中自行提交或盲目解包连接。

**批次和内存。** 示例显式列出了默认选项。`batchSize(262144)` 只设置驱动批次，RowBind 不会攒出 262,144 条 Java 对象。`commitEvery` 控制事务，`reader.limit(n)` 约束拆分前接收的源行。CCI 可先用默认值测试，再结合实际分区、尾批、行组状态和日志容量调整。不要用 Java 端吞吐推断数据库写入速度。

### 2.3 一行转多行

一对一使用上面的映射函数，也可使用 `reader.cursor().map(BulkImport::values)`。过滤、拆行或跨行计算用 `transform`。以下片段使用[示例迭代器](../src/test/java/io/github/chrislee0/rowbind/RecordSplitIterator.java)，需将它加入应用或替换为自己的实现。示例类位于测试源码，目标表另设为 `dbo.ImportItems`。

```java
RowBindBulkCopy items = RowBindBulkCopy.into("dbo.ImportItems")
        .columns(integer("recordId"), nvarchar("itemId", 64), nvarchar("calculated", 100));
long written = items.write(pool, RowBind.read(file, RecordSplitIterator.SourceRecord.class)
        .cursor().transform(RecordSplitIterator::new));
```

工厂每次扫描只创建一个迭代器。示例对每条源记录计算一次公共值，按 ID 逐个输出，无需逐行构建子列表。提交窗口可切在同一条记录的两个 ID 之间。源行计数不能直接用于恢复已提交的输出位置。

### 2.4 映射后修改与拆行

文件导入默认先按 `columns(...)` 的声明顺序处理别名、类型、常量、默认值和计算列。下面的例子先用 `mapMapped` 清理 Details，再用 `transformMapped` 拆行，最后用第二个 `mapMapped` 统一 Path 的分隔符。每个阶段只处理上一步的输出。计算列不会随编辑自动重算，最终输出按配置校验。

下例的前 38 列为 id、c1 至 c37，最后两列是 Details 和 Path。来源只需提供前 39 列。将测试源码中的 [DetailsSplitIterator](../rowbind-mssql/src/test/java/io/github/chrislee0/rowbind/mssql/DetailsSplitIterator.java) 复制到应用并调整包名。示例把 Details 中用换行分隔的 `a|/1` 和 `b|/2` 拆成两行，分别写入 Details 和 Path。Details 为空时跳过该行，格式错误时抛异常。

```java
BulkColumn[] columns = new BulkColumn[40];
columns[0] = integer("id").from("Record ID", "ID");
for (int i = 1; i < 38; i++) columns[i] = nvarchar("c" + i, 100);
columns[38] = nvarcharMax("Details");
columns[39] = nvarcharMax("Path").constant(null);

RowBindBulkCopy base = RowBindBulkCopy.into("dbo.ImportItems")
        .columns(columns)
        .mapMapped(row -> {
            if (row[38] != null) row[38] = ((String) row[38]).trim();
            return row;
        });

RowBindBulkCopy split = base.transformMapped(DetailsSplitIterator::new)
        .batchSize(262144)
        .mapMapped(row -> {
            row[39] = ((String) row[39]).replace('\\', '/');
            return row;
        })
        .validation(BulkValidation.STRICT);
long count = split.write(pool, file);
```

同一个工厂每次扫描只调用一次。可把 `pool` 换成已有事务的 Connection，把 `file` 换成已配置的 `RowBind.raw(file)`。异步模式在生产线程完成转换，入队时另做快照。返回值和提交窗口按输出行计算，提前读取的行计入源行数。

每条映射输入有独立数组，二进制、日期和时间戳与后续输入隔离。每个输出必须拥有独立数组。示例逐条产生结果，前几条用 `row.clone()`，最后一条直接交出原数组。浅拷贝会共享数组内的可变对象，若要分别修改它们，请先复制相应值。交出后不要再修改输出。普通直接导入仍复用单个数组。

### 2.5 复用配置与升级

`into`、`map`、`transform`、`mapMapped`、`transformMapped` 都返回不可变的 `RowBindBulkCopy`。升级时把保存中间配置的变量类型改为 `RowBindBulkCopy`，重新编译所有调用模块。请接住每次调用的返回值。上例中的 `base` 只清理 Details，`split` 另外做拆行和路径处理。

- 允许在转换前后调用 `columns`、`validation`、`async` 等配置方法。写入前必须声明列，多次声明时以最后一整组为准。变更列顺序后请检查回调中的下标。
- 原始 `map` 或 `transform` 最多使用一次，且必须是第一个转换阶段。它直接处理 RowView 并替代文件列映射。此时 `columns` 仍定义目标列和最终校验。例如 `RowBindBulkCopy.into("dbo.Ids").map(v -> new Object[]{v.longValue(0)}).columns(bigint("id"))`。
- 四个并发任务可以共享 `base`，在各自任务中执行 `base.transformMapped(splitterFactory).write(pool, file)`。各任务使用独立文件或读取器、游标和连接。按次创建有状态的迭代器。共享的回调和工厂必须支持并发调用。需要独立取消时为各任务设置独立令牌。
- 原始转换或外部数组进入首个映射后阶段时会先做快照。后续阶段可以原地修改接管的数组，支持的可变值会在进入下一映射阶段前隔离。不要重复交出同一数组或在回调中缓存全量数据。

### 驱动调用和缓存

| 方法 | 处理 |
| --- | --- |
| `next()` | 每次推进一条输出，执行所选级别的校验，保存当前数组。 |
| `getRowData()` | O(1) 返回当前数组引用，重复调用不复制、不转换、不重新校验。推进前、失败后或 EOF 时调用报错。 |
| `getColumnOrdinals()` 和列元数据方法 | 同一写入配置共享只读序号集合和列定义。按序号直接查数组，列映射按每个 Bulk Copy 实例注册。 |
| `varchar` 校验 | 仅 STRICT 在每个输出窗口按列复用编码器和字符、字节缓冲区。可变状态不跨线程共享。`nvarchar` 直接检查长度。 |

[离线基准](../benchmarks/README.md)记录了 UTF-8 varchar 每行分配量从 276.8 B 降至 40 B，nvarchar 仍为 40 B。实际调用次数随驱动版本而异。需要定制驱动选项时可直接用 [IteratorBulkData](../rowbind-mssql/README.md)，此时由应用关闭游标。

### 失败、取消和验收

一对一 map 复用源行取消检查，transform 每次输出前另行检查。长时间运行的自定义计算需要自行检查取消。在 reader 上用 `cancellationCheck(Runnable)` 抛出取消异常。游标迭代期的文件错误会包装为 UncheckedIOException。阻塞的 JDBC 操作需依赖驱动超时或支持的取消机制。`reader.report()` 统计源行，不能证明提交成功。并发导入时每个工作线程使用独立连接，全部任务结束并核对结果后再发布。

已做 Java 8 离线检查。**真实 SQL Server、CCI 行组、数据库回滚及 Liberty 连接池尚未验证。** 请按[集成测试说明](../rowbind-mssql/README.md#verification)在隔离测试库设置 `ROWBIND_SQLSERVER_TEST_URL`，再执行适配器测试。

## 可选双线程导入

默认同步。只有文件解析或业务计算能与实际 JDBC 写入重叠时才值得测试异步。离线基准中同步吞吐量更高。以下调用分别演示直接导入和拆行，二选一。

```java
long count = DirectImport.COPY.async(256).write(pool, file);
```

```java
long count = items.async(256).write(pool, () ->
        RowBind.read(file, RecordSplitIterator.SourceRecord.class)
                .cursor().transform(RecordSplitIterator::new));
```

- 每次写入新增一个生产线程，负责打开、读取、map、transform 和关闭。传入游标工厂可保证初始化也在生产线程。传入已经打开的游标时，调用方必须立即转交独占使用权。需要自定义线程可用 `async(capacity, threadFactory)` 返回一个尚未启动的线程。调用线程独占连接和 JDBC 对象。
- 单生产者、单消费者通过 ArrayBlockingQueue 保序传递输出。容量按输出行数计，队列满时生产者等待。另有正在生产、发送和预读的行。每行复制数组，对 byte[]、Date、Timestamp、RowView 做快照。未知对象直接拒绝。禁止并发操作同一 reader、游标或同一个可变值。业务回调不能假设能访问调用线程的 ThreadLocal 或事务。
- 任一侧失败均终止本次操作。首先发布的异常作为主原因，其他异常尽量保留为 suppressed。生产者的打开 I/O 错误以 UncheckedIOException 传播。调用线程中断会请求取消。生产者在退出前关闭游标，正常结束无需排队等待结束标记。库拥有的活动事务尝试回滚，借来的 Connection 由外部处理。已完成的窗口不会撤销。已进入 commit 或连接断开时要核实实际结果。
- 队列使用最长 50 ms 的轮询等待。取消时打断生产线程，关闭时默认最多等 5 秒（shutdownTimeout 可配置）确认线程退出。超时会报告尚未确认退出，不能立即清理或发布暂存表。无法强行终止忽略中断的回调或驱动 I/O，仍需 JDBC 超时和部署环境支持的取消方案。四个并行导入任务开启异步会额外产生四个生产线程。

## 受管执行

参见[免 Profile 的 Spring 配置、文件并发与停机](CONTAINERS.md)。

### 顺序分组、文件进度与历史耗时

每个文件对应一个 Job。按声明顺序执行各组，组内按列表顺序领取文件，并行完成。上一组所有文件成功返回、工作线程退出该组后，才会调度下一组。线程之间无需阻塞等待。要让两组 recordId 不交替，在**拆行之后**为每条输出记录使用同一个计数器，且每个 Job 应等待自己的写入全部结束再返回。

```java
// 应用启动时放在 @PostConstruct 中
imports.restoreAverageMinutes(history.loadAverageMinutes());

// 提交整批导入
ImportTask task = imports.plan()
        .group("GroupA", jobsA)
        .group("GroupB", jobsB)
        .onSuccess(status -> {
            publishStaging();
            history.saveAverageMinutes(status.completedAverages());
        })
        .submit();

// Controller 在首次导入前也可以获取快照
ImportStatus page = imports.current().snapshot();
for (ImportStatus.Group group : page.groups) {
    Double last = group.lastAverageMinutesPerFile;
}
```

- 使用 `group(jobs)` 或 `submit(jobs, onSuccess)` 时默认标签为 `default`。标签去除首尾空格、区分大小写，计划内不可重复。空分组会被拒绝。并发上限取最大分组文件数和管理器剩余名额的较小值，保留至整个计划结束。线程池由调用方管理。
- 每条独立导入流程使用自己的管理器，写入同一暂存表时须禁止批次重叠。`current()` 始终指向最近一次提交，关注指定批次请保留返回的任务句柄。`task.cancel()` 取消整个计划，一组取消或失败会跳过后续组。此前的提交不会自动撤销，重用暂存资源前应检查 `isTerminated()`。
- 在首次提交前调用 `restoreAverageMinutes(Map<String,Double>)`，每组传入以分钟为单位的有限正数。数据库没有历史时传空 Map，首次导入前的 IDLE 快照只显示已恢复的标签。页面遍历 `groups`，只对已知标签调用 `getGroup(tag)`，未知标签会抛出异常。成功回调正常返回后自动更新内存历史。持久化交给应用处理。如果切表和保存历史分开提交，失败重试前请核对实际结果。
- 不可变快照包含状态、当前组、文件总数、已完成数、活跃数、完成百分比、平均耗时、预计剩余分钟和按顺序排列的分组列表。各组的 `averageMinutesPerFile` 只统计本次成功文件，`lastAverageMinutesPerFile` 表示最近成功批次的均值。失败或取消保留上一次成功历史。未知值在 JSON 中为 null，原有任务数值方法返回 -1。
- 在声明 B 组后，可用 `initialAverageMinutes("GroupB", 20)` 单次覆盖起始估算。每组在首轮文件完成时逐步用实测值替代历史值。例如并发数为 4，完成 1 个文件时按 25% 实测、75% 历史计算预计时间，完成 4 个后只用实测。没有历史时，从首个文件成功后开始估算。当前平均值始终只取实测耗时。
- 各组单独考虑并发、已运行时长和最后不足一轮的文件，剩余分钟向上取整。总预计时间为顺序执行的各组估算之和，任一未完成组缺少估算时总值未知。4 个线程、两组各 10 个文件、上次均值分别为 12 和 20 分钟时，初始预计 36 + 60 = 96 分钟。无需预扫文件或逐行采样。
- `FINALIZING` 时文件进度可以是 100%，预计剩余时间为 0。成功回调只在锁外执行一次，进入此阶段后不能取消。回调异常时即使各组文件都成功，整个计划仍会标记为 `FAILED`。最终结果以 `state` 为准。

### 等待完成与失败回调

```java
ImportStatus result = imports.plan()
        .group("A", jobsA)
        .group("B", jobsB)
        .onError((status, cause) -> logFailure(status, cause))
        .submit()
        .await();
publishStaging(); // 在原调用线程执行
```

- `await()` 等待成功并返回最终快照；`await(Duration)` 超时抛出 `TimeoutException`。失败抛出带有原始原因的 `ExecutionException`，取消抛出 `CancellationException`，等待线程被中断抛出 `InterruptedException`。超时和中断均不会自动取消导入。`awaitTermination()` 仅等待结束，不判断结果；已有的限时版本返回布尔值。对 IDLE 占位任务调用 `await` 会抛出 `IllegalStateException`。
- `onError(Consumer<Throwable>)` 与 `onError(BiConsumer<ImportStatus,Throwable>)` 在文件任务均停止后对 FAILED 任务执行一次，包括成功回调抛异常。主动取消不触发。回调由完成收尾的线程在锁外执行，不保证是提交线程；回调异常作为 suppressed exception 保留在原始异常上。回调结束且管理器释放名额后才通知等待线程。复用暂存表前检查 `isTerminated()`，不要只看终态。不要在任务自身的 job、回调或已饱和的同一线程池内等待。任务尚未创建的提交拒绝直接抛出异常，不触发回调；接纳后线程池拒绝按任务失败处理，首组调度也可能直接从 `submit()` 抛异常。


## 直接投影规则

```java
RowBindBulkCopy.into("dbo.ImportTemp").columns(
    bigint("id").from("Record ID","ID").required(),
    nvarchar("owner",100).trim().emptyAsNull().defaultValue("未知").truncate(),
    datetime2("due",3).from("Deadline","Due").convert(String::trim).format("dd/MM/yyyy"),
    bigint("batchId").constant(42L),
    nvarchar("label",150).computed(row -> row[0]+" / "+row[1])
).write(pool,file);
```

按顺序取首个匹配别名，同名列按读取器策略处理。局部文本转换覆盖全局转换，再依次执行类型转换、
字符串 trim、emptyAsNull、默认值、required 和可选的 nvarchar 截断（保留完整代理对）。
空单元格本身已解码成 null。计算列在最后按声明顺序执行，
只读访问借用数组。自行输出数组时跳过投影规则，用
`copy.map(row -> new Object[]{row.longValue(0)}).write(pool,file)` 或
`copy.transform(MyIterator::new).write(pool,file)` 控制全部目标列。

### 可选分块传递

`writer.threadFactory(factory).asyncBlocks(8,64,262144)` 的队列容纳 8 块，
每块最多 64 行，估算负载上限 256 KiB。另有正在填充、消费的块和当前行。
单行超限会报错。估算值并非堆内存上限。块容器可复用，行数据独立快照。
如果生成下一行需要等待前一行被消费，请勿使用分块。参见[实测](../benchmarks/README.md)。

STRICT、进度和最终报告所需的定位对象在估算负载之外，每条排队的输出最多增加一个小对象。开启报告不会改变单行限制。
使用 `commitEvery(n)` 时，到达提交边界会交付尚未填满的块。消费者完成取消和失败检查后即可提交满窗口，无需等待下一条输出。
生产者仍可预读，同一块内的行要保持独立。

### 计数与所有权

使用 `writer.progress(10000, listener).onReport(finalListener)`。JDBC 调用线程在校验后按间隔
发布进度，并在确认提交后发布。读取和转换可能领先于驱动计数，外部事务不计入已提交行数。
STRICT 或启用报告时，异步行携带输出时最后读取的文件、工作表、物理行号和拆分序号。
任意迭代器允许预读和重排，此时精确归因要保留业务键。数据库异常未必能定位单行。

跨线程前复制 byte[]、支持的日期和 RowView。拒绝嵌套数组和未知可变对象，应预先转换为标量。
复制期间不得从另一线程修改对象。

### 导入统计与瓶颈诊断

```java
// 选择一种配置。重复配置统计时以最后一次为准。
RowBindBulkCopy regular = writer.printSimpleStatistics(50_000, log::info);
RowBindBulkCopy investigate = writer.printDetailedStatistics(log::info);
investigate.write(pool, file);
```

两种方法都支持只传打印函数（仅打印最终报告），也可以传正整数间隔和打印函数。
统计默认关闭。每次导入在初始化时选择普通、简单统计或详细统计路径。每个驱动窗口
只选择一次最终校验逻辑。NONE 信任数组，BASIC 检查列数，STRICT 额外校验非空字段值。
文件读取阶段的表头匹配和类型转换始终生效。

- 按**通过校验并交给驱动的输出行数**定期打印。一行拆成十行计十次，提交不触发重复统计。
  成功、失败或取消均在已知的清理步骤结束后打印最终报告。空文件导入失败、只有表头或刚好整除间隔
  也会打印。最后一段无新增行时区间速度为 `na`。平均和区间速度使用驱动行数与实际经过时间。
- JDBC 调用线程逐行同步调用打印函数。每次导入有独立的进程内任务编号。并发复用时打印函数须线程安全。
  如需关联业务文件，可自行加安全标识 `line -> log.info("[{}] {}", importId, line)`。
  默认省略文件路径、单元格内容、异常消息和凭据。打印函数抛错后仍尝试后续行，不改变事务结果，
  不覆盖导入异常。慢日志可能降低吞吐或影响超时。原有 `progress` 和 `onReport` 行为保持不变。
- 源行数在过滤前统计，输出行数在转换后统计，驱动行数在最终校验后统计。异步生产者可能领先，
  周期快照存在时间差。`committedRows` 只累计已确认的本地提交。LOCAL 失败时可能已有部分窗口提交。
  CALLER_MANAGED 由调用方决定事务结果。UNKNOWN 要先核对数据库再考虑重试。
  NOT_STARTED 表示执行前构建输入失败。清理超时时应检查 `producerTerminated` 和 `resourceStage`。

以下为最终报告节选，数字仅用于说明。简单模式只输出首行。

```text
rowbind task=7 report=final status=success outcome=LOCAL sourceRows=800000 outputRows=800000 driverRows=800000 committedRows=800000 elapsedMs=40000.000 avgRowsPerSec=20000.000 intervalRowsPerSec=20000.000
rowbind task=7 batchRows=262144 timeoutSeconds=600 commitEveryRows=0 validation=BASIC async=rows capacity=256 queueUnit=rows blockRows=1 blockBytes=0 intervalRows=0
rowbind task=7 jdbcInclusiveMs=37500.000 writes=1 commitMs=1400.000 commitAttempts=1 rollbackMs=0.000 jdbcCleanupInclusiveMs=32.000 inputCleanupInclusiveMs=0.100
rowbind task=7 fullWaitMs=18500.000 fullEvents=7200 emptyWaitMs=15.000 emptyEvents=8 offerAttempts=800000 pollAttempts=800001 depthSamples=50000 meanDepth=239.200 sampledPeak=256
rowbind task=7 assessment=consumer_jdbc_side confidence=medium evidence=full_wait_high_depth_high_jdbc_high action=check_sys.dm_exec_requests_and_sys.dm_os_waiting_tasks
```

**如何解读详细报告**

- 总耗时从准备打开输入开始，到最终打印前结束。setup 包含打开游标、创建转换阶段及其中的提前读取。
  自定义工厂的 open 覆盖整个工厂调用。已打开的游标不包含此前工作。header 包含表头前的行和映射编译。
  JDBC 计时包含迭代取行、驱动处理和网络等待。清理可能包含回滚或等待生产线程退出。源关闭也可能发生在迭代结束时。
  这些阶段有嵌套，异步阶段还会重叠，不能直接求和，也不能把 JDBC 耗时当作数据库执行时间。
- `EstMs` 按每 64 次采样一次外推，分别统计物理数据行、输出取行、校验、快照和入队尝试的样本数。
  `na` 表示没有可用样本。读取解码对应解析器，绑定包含类型投影、DTO 或原始行构造以及读取回调。
  转换耗时从外层迭代中扣除嵌套的解析和绑定。周期性数据可能导致采样偏差。
  队列深度每 16 次入队尝试抽样一次，单位为行或块，峰值也是采样值。入队耗时估算不含队满后的等待。
  满队、空队等待从立即操作失败后开始，包含线程调度耗时。同一次等待的超时重试只算一个事件。
- 诊断仅供排查。少于 1,024 条驱动行、耗时不足 100 毫秒、出现错误或样本不足时不下结论。
  提交占总耗时一半以上时检查提交窗口和事务日志刷盘等待。反复等空队且队列较浅时检查读取和转换。
  反复等满队、队列较深且 JDBC 耗时较长时检查消费端，结合 SQL Server 请求和等待 DMV 验证。
  出现背压时对比不同容量和行队列、块队列。混合信号可与只计数的消费端对照。
  单靠本地日志无法确定服务器 CPU、锁、内存授予或网络问题。
