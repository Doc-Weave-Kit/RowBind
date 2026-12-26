# RowBind

[English](README.md)

[离线打包与 GitHub Actions 构建](docs/BUILD.zh-CN.md)

用一套接口把大型 CSV、XLSX 和 XLSB 文件逐行映射到 Java 对象。支持 Java 8 及以上版本，无第三方依赖。CSV 解析器自行处理带引号的跨行记录，Excel 解析器用 JDK 自带的 ZIP 打开各个部件，XLSX 通过 StAX 读取 XML，XLSB 逐条解析二进制记录。

[流式 API、取消与错误处理](docs/API.zh-CN.md) · [AI 指引](docs/AI-GUIDE.zh-CN.md)

[普通批量保存与 Bulk Copy 导入指南](docs/IMPORT-GUIDE.zh-CN.md)

## 普通读取和批量保存

在仓库根目录执行 `mvn clean install`，然后在业务项目的 `pom.xml` 中添加以下依赖。

```xml
<dependency>
    <groupId>io.github.doc-weave-kit</groupId>
    <artifactId>rowbind</artifactId>
    <version>0.1.0-SNAPSHOT</version>
</dependency>
```

## 快速开始

执行 `mvn package` 构建，或将 `src/main/java` 下的源码直接放到项目中。目标类需要无参构造器和可写字段。

```java
import io.github.chrislee0.rowbind.RowBind;
import io.github.chrislee0.rowbind.RowBind.Duplicate;
import java.io.IOException;
import java.nio.file.Path;
import java.util.List;
import java.util.function.Consumer;

class ImportUsers {
    static class User {
        private long id;
        private String name;
        private String department;
    }

    static long run(Path path, Consumer<List<User>> save) throws IOException {
        RowBind<User> reader = RowBind.read(path, User.class)
                .ignoreWhitespace(true)
                .map("id", "员工编号", "User ID", "ID")
                .map(RowBind.field("name").duplicates(Duplicate.FIRST).from("姓名", "Full Name"))
                .map(RowBind.field("department").prefix().duplicates(Duplicate.LAST).from("部门", "Dept"));

        List<User> preview = reader.read(10);
        return reader.saveBatches(5000, save::accept);
    }
}
```

按文件扩展名选择解析器。CSV 默认 UTF-8，可用 `.charset(Charset.forName("GB18030"))` 指定编码。支持文件开头的 BOM、逗号、CR/LF/CRLF、引号内换行和双引号转义。未加引号的字段中出现双引号会报错。

## 全量、采样与停止

每次读取都会重新打开文件，从所选 sheet 或 CSV 的开头开始。预览后再导入仍从第一条数据开始。正常结束、回调返回 false 或抛出异常时会关闭流并清理内部临时文件。每个线程使用独立的 reader，在两次读取之间修改配置。

| 调用 | 行为 |
| --- | --- |
| `reader.read(20)` | 只取前 20 条数据，返回 List，本次生效 |
| `reader.readAll()` | 收集配置范围内的所有数据，内存随结果量增长 |
| `reader.forEach(row -> process(row))` | 逐条读取，回调返回 false 后立即停止 |
| `reader.saveBatches(5000, mapper::insertBatch)` | 同步保存独立批次，支持受检异常。返回交付行数，忽略回调返回值。 |
| `reader.forEachBatch(5000, batch -> save(batch))` | 每批最多 5,000 行，最后不足一批也回调，每批使用独立 List |
| `reader.batchSize(5000).forEachBatch(batch -> save(batch))` | 设置持续生效的批次大小，默认每批 1,000 行 |
| `reader.limit(12000).forEachBatch(5000, batch -> save(batch))` | 记录充足且不中途停止时，依次交付 5,000、5,000、2,000 行 |
| `reader.limit(Long.MAX_VALUE)` | 解除持续生效的行数限制 |
| `reader.headerRow(3)` | 用 Excel 第 3 行或 CSV 第 3 条逻辑记录作表头，默认第 1 行 |

表中的 `process` 和 `save` 是业务侧返回 boolean 的方法。forEach 和 forEachBatch 均返回已交付的行数，包含触发停止的行或批次。停止后不再解析下一条记录，底层缓冲区可能已预读后续字节。如果需要在某条记录处停止，请用逐行回调。

## 流式拆行与 SQL Server Bulk Copy

普通读取只需 `rowbind`，不会下载 SQL Server 驱动。Bulk Copy 应用改用 `rowbind-mssql`，自动引入核心和驱动。下例将文件直接写入已存在的表，无需 DTO。

```java
long written = RowBindBulkCopy.into("dbo.ImportTemp")
        .columns(BulkColumn.bigint("recordId").from("Record ID"),
                 BulkColumn.nvarchar("owner", 100).from("Owner"),
                 BulkColumn.datetime2("dueDate", 3).from("Due Date"))
        .write(dataSource, file);
```

默认 `BulkValidation.BASIC` 只检查输出数组非空和长度。若沿用以前的逐列校验，在 `write` 前添加 `.validation(BulkValidation.STRICT)`。`NONE` 仅适用于可信数组。文件解码和表头检查始终执行。需要业务计算时可使用 `cursor().map(...)` 或 `cursor().transform(...)`。

使用 `BulkColumn.varchar("owner", 100)` 和 `BulkColumn.varcharMax("details")` 时可省略字符集。在 `.columns(...)` 后调用一次 `.varcharCharset(charset)`，即可统一设置当前写入器的 VARCHAR 严格校验编码。默认 UTF-8，列级显式设置优先。详见 [SQL Server 字段类型](docs/IMPORT-GUIDE.zh-CN.md#varchar-字符集与-sql-server-字段类型)，包含 tinyint、smallint、bit、datetime 和 varbinaryMax。

传入独立 DataSource 默认整文件一次提交。传入 Connection 时由调用方控制事务。完整代码和拆行见[普通批量保存与 Bulk Copy 导入指南](docs/IMPORT-GUIDE.zh-CN.md)。

[拆行示例](src/test/java/io/github/chrislee0/rowbind/RecordSplitIterator.java)逐行计算公共字段，再按 ID 输出独立数组。一个源文件只创建一个拆行迭代器。

```java
try (RowCursor<Object[]> rows = RowBind.read(path, RecordSplitIterator.SourceRecord.class)
        .limit(800000).cursor().transform(RecordSplitIterator::new)) {
    while (rows.hasNext()) {
        Object[] output = rows.next();
        // Consume output here.
    }
}
```

迁移旧游标时，把布尔 next() 和 get() 换成 hasNext() 和 next()。只消费和关闭最外层游标。limit 约束转换前接收的源行。接入数据库时可把 rows 直接交给独立的 [rowbind-mssql](rowbind-mssql/README.md)，核心库无需驱动。

默认同步写入。`copy.async(256).write(dataSource, file)` 会额外启动一个生产线程，按输出行数限制队列长度。JDBC 和事务仍由调用线程管理。离线测量中异步模式更慢，使用前请在实际数据库环境比较。参阅[双线程示例和失败处理](docs/IMPORT-GUIDE.zh-CN.md#可选双线程导入)。

`into` 和四种转换均返回新的 `RowBindBulkCopy`，升级后请重新编译。用 `base.mapMapped(clean).transformMapped(split).mapMapped(finish).batchSize(262144)` 依次清理、拆行并处理输出。基础配置可复用。参见[40 列拆行示例](docs/IMPORT-GUIDE.zh-CN.md#24-映射后修改与拆行)。

## 切换 Excel 工作表

```java
RowBind<User> book = RowBind.read(path, User.class);
book.sheet(0).saveBatches(5000, mapper::insertBatch);
book.sheet("归档").forEach(row -> process(row));
List<User> sample = book.sheet(2).read(10);
```

下标从 0 开始，按工作簿顺序排列，包含隐藏工作表，跳过图表页。默认读取第一张工作表。名称精确匹配，选择结果持续生效。对 CSV 调用 `sheet` 会报错。

## 表头匹配

- `autoMapping(false).map("id","ID")` 只绑定显式选择的字段。默认开启自动映射。关闭后，使用字段配置时要写 `.from(...)`。
- `ignore("name","department")` 优先于自动和显式映射，与调用顺序无关。排除的字段保留初始值。这两个接口均只适用于 DTO。
- 默认按 Java 字段名匹配，可写入私有字段和继承字段，跳过 static、final 和合成字段。需要允许反射访问，直接赋值，不调用 setter。
- `map("id", "员工编号", "ID")` 优先找“员工编号”，找不到再找“ID”。即使“ID”在更靠左的位置，也以别名声明顺序为准。确定列后不会因某行的单元格为空改读另一列。显式映射必须命中，默认映射未命中时保留字段初始值。整张表没有任何字段命中会报错。
- 默认忽略大小写，`caseSensitive(true)` 开启区分。用 `ignoreWhitespace(true)` 去掉表头和候选名中的空格、制表符和换行。数据中的文本不受影响。
- `map(RowBind.field("name").prefix().from("姓名"))` 匹配以“姓名”开头的表头。全局 `prefix(true)` 对默认字段名也生效。
- 多列命中同一个候选名时默认报错。使用全局或字段级 `duplicates(Duplicate.FIRST)` 或 `duplicates(Duplicate.LAST)`。
- 类元数据按 Java 类缓存。每个 reader 缓存最近一次表头对应的列下标、字段和类型转换器。换表时核对列顺序，表头或规则变化时重新建立映射。
- 跳过所有单元格均为空的数据行。缺失或空单元格保留字段初始值，空格按内容处理。类型转换错误会报告从 1 开始的行号、列号和字段名。

## 文本转换器和日期格式

表头默认在第 1 行。用 `headerRow(3)` 可跳过前两行说明。CSV 引号内的换行仍属于同一条逻辑记录。表头和之前的记录都不会传入转换器。

```java
static class Task {
    String name;
    long id;
    java.time.LocalDate due;
    java.time.LocalDateTime updated;
}

static RowBind<Task> tasks(Path path) {
    return RowBind.read(path, Task.class)
            .headerRow(3)
            .globalConverter((text, header) ->
                    "ID".equals(header) ? text.replace("#", "").trim() : text.trim())
            .map(RowBind.field("name").convert(String::trim).from("负责人", "姓名"))
            .map(RowBind.field("due").format(RowBind.dateFormat("dd/MM/yyyy")).convert(text -> text.replace("到期=", "").trim()).from("截止日期", "到期日"))
            .map(RowBind.field("updated").prefix().duplicates(Duplicate.LAST).format(RowBind.dateFormat("yyyy-MM-dd HH:mm")).from("更新时间"));
}
```

- 字段级 `Function<String, String>` 直接接收单元格原始文本。设置了局部转换器的字段只调用局部转换器。例如 `到期=25/12/2026` 先变为 `25/12/2026`，再解析成 LocalDate。
- 其他字段调用当前 reader 的全局 `BiFunction<String, String, String>`。第一个参数为原始文本，第二个是实际选中列的原始表头，保留大小写、空格和换行。按字段名自动匹配的 `id` 和只指定日期格式的 `updated` 都会使用全局转换器。
- 空单元格和缺失单元格跳过转换。转换器返回 null 或空字符串时保留字段初始值。转换或解析失败时，异常会带行号、列号、字段名，并保留原始异常。
- 使用 `RowBind.field("due").format("dd/MM/yyyy").from("Due")` 设置字段规则。
- `RowBind.dateFormat(pattern)` 在配置时创建严格校验的格式器，支持 `yyyy` 和 `uuuu`。也可直接传入自己的 DateTimeFormatter。支持 LocalDate、LocalTime 和 LocalDateTime，仅含日期的格式映射到 LocalDateTime 时，时间取零点。显式格式对 CSV、XLSX 和 XLSB 的转换结果均按文本解析。若 Excel 存的是日期序列号，省略格式即可按工作簿日期系统自动转换。

`java.util.Date` 支持 DTO 和类型投影。无时区输入默认使用创建 reader 时的 JVM 系统时区，`.timeZone(ZoneId.of("Asia/Shanghai"))` 可覆盖，保留毫秒。Excel 日期使用工作簿的 1900 或 1904 日期系统。详见[转换规则](docs/API.zh-CN.md)。

## Excel 公式

XLSX、XLSB 默认遇到公式就报错。若接受文件中已保存的公式结果，可在读取前显式开启。

```java
RowBind<User> reader = RowBind.read(path, User.class)
        .sheet("Users")
        .allowFormulas(true);

reader.forEachBatch(5000, batch -> save(batch));
```

| 遇到的单元格 | 默认行为 | 开启 `allowFormulas(true)` |
| --- | --- | --- |
| 普通值 | 正常读取 | 正常读取 |
| 公式有有效的已保存结果 | 抛出 IOException | 对结果执行正常的文本转换和类型转换 |
| 公式结果缺失、损坏或为 `#DIV/0!` 等 Excel 错误 | 抛出 IOException | 抛出 IOException |

异常会指出工作表和单元格，例如 `Formula at Users!AA4`。读取时会检查实际经过的行，包含表头前的说明行、表头和未映射列。未选择的工作表和提前停止后的记录不会扫描。报错前的批次可能已交付，如果要求整批导入成功或全部回滚，请使用事务或暂存表。

RowBind 不执行公式，也不刷新外部链接。无法判断缓存是否过期，也无法识别某些生成工具写入的占位零值。如果需要最新计算结果，请先重新计算并保存工作簿。公式明确返回的空字符串按空单元格处理。以 `=` 开头的普通文本（包括 CSV）保持原样。调用 `allowFormulas(false)` 可恢复默认行为。

## 支持类型和限制

支持 String、Object（原始字符串）、byte、short、int、long、float、double、boolean 及其包装类、BigInteger、BigDecimal、枚举、LocalDate、LocalTime、LocalDateTime 和 java.util.Date。日期时间使用 ISO 本地格式，枚举使用常量名，布尔值支持 true/false 或 1/0。Excel 日期字段还接受日期序列号，支持 1900 和 1904 两种日期系统，四舍五入到毫秒，拒绝不存在的 1900-02-29。

XLSX 和 XLSB 均支持内联字符串、共享字符串、富文本内容、数值、布尔值和日期序列号。不会渲染显示格式或向下填充合并单元格。需要保留前导零的编号请存为文本。不支持旧版 XLS 或加密文件。

大文件请用回调。堆内存主要受最大单行、当前批次、工作簿元数据及字符串缓存影响。共享字符串表会按需向前解析，超过默认 1 MiB 估算缓存预算后，将字符串和索引写到 `java.io.tmpdir` 下的临时文件。即使只读取前几行，若引用靠后的字符串，也可能需要解析共享字符串表的大部分内容。请为 UTF-8 文本和每项默认 8 字节的索引（更高限制下为 12 字节）留出磁盘空间。这些估算适用于正常可信的输入文件。

## 大文件如何只读需要的列

建议让 DTO 只声明需要的字段。例如源文件有几百列，只需要编号和姓名时，使用仅含 `id` 和 `name` 的 DTO 即可。未显式配置的其他可写字段仍会按字段名自动匹配。

读取器会根据表头建立列下标到缓冲区位置的映射，每次读取独立复用一个行缓冲区。同一列可以映射到多个字段，原始值只存一份，各字段独立转换。未映射的普通单元格可省去文本分配，共享字符串引用和公式照常校验。如果一行只有未映射列有值，仍会生成保留初始值的对象。每批回调收到的 List 互相独立。

## 运行验证

在 JDK 环境执行 `sh verify.sh`。执行 `sh verify.sh 12000000` 可额外生成临时样本，限制堆为 32 MB，每批 5,000 行，逐条核对 1,200 万条 CSV 数据以及 XLSX、XLSB 各 1,048,575 条数据。两个 Excel 文件均另有一行表头。Maven 在 test 阶段运行基础检查，无需测试框架。

执行 `sh verify.sh wide` 运行宽表基准测试。堆为 96 MiB，每种格式各 50,000 行、100 列，分别映射 10 列和全部 100 列。每组预热两次，取之后五次读取的中位数。耗时包含逐行检查，不包含生成文件和数据库写入。CPU 时间和分配量只统计读取线程，无法取得时显示 -1。每行分配量反映新建对象的开销，不能视为峰值内存。对比版本时请使用同一 JVM、机器和测试代码。
