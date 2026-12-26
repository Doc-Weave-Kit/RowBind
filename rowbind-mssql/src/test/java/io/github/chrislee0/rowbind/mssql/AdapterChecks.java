package io.github.chrislee0.rowbind.mssql;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.sql.Timestamp;
import java.sql.Types;
import java.util.*;
import static io.github.chrislee0.rowbind.mssql.BulkColumn.*;

public final class AdapterChecks {
    private static int checks;

    public static void main(String[] args) throws Exception {
        List<BulkColumn> columns = new ArrayList<>(Arrays.asList(integer("id"),nvarchar("label",2),
                datetime2("stamp",7),nvarcharMax("details"),decimal("amount",5,2)));
        Object[] first = {1,"🌟",Timestamp.valueOf("2026-01-01 01:02:03.1234567"),
                new String(new char[20000]).replace('\0','字'),new BigDecimal("123.45")};
        Object[] second = {2,null,null,null,null};
        Iterator<Object[]> it = Arrays.asList(first,second).iterator();
        IteratorBulkData data = new IteratorBulkData(it,columns,1);
        IteratorBulkData rest = new IteratorBulkData(it,columns);
        columns.clear();
        check(data.getColumnOrdinals().equals(new LinkedHashSet<>(Arrays.asList(1,2,3,4,5))));
        check(data.getColumnName(1).equals("id") && data.getColumnType(1) == Types.INTEGER);
        check(data.getColumnType(2) == Types.NVARCHAR && data.getPrecision(2) == 2);
        check(data.getColumnType(3) == Types.TIMESTAMP && data.getScale(3) == 7 && data.getPrecision(3) == 27);
        check(data.getPrecision(4) > 4000 && data.getPrecision(5) == 5 && data.getScale(5) == 2);
        expect(IllegalArgumentException.class,() -> data.getColumnName(0));
        expect(IllegalArgumentException.class,() -> data.getScale(6));
        expect(UnsupportedOperationException.class,() -> data.getColumnOrdinals().clear());
        expect(IllegalStateException.class,data::getRowData);
        check(data.next() && data.getRowData() == first && data.getRowData() == first);
        check(!data.next() && !data.next() && data.rowsRead() == 1);
        expect(IllegalStateException.class,data::getRowData);
        check(rest.next() && rest.getRowData() == second && !rest.next());
        expect(IllegalStateException.class,rest::getRowData);
        expect(IllegalArgumentException.class,() -> new IteratorBulkData(it,columns));
        expect(IllegalArgumentException.class,() -> new IteratorBulkData(it,Arrays.asList(bit("b"),bit("b"))));
        expect(IllegalArgumentException.class,() -> new IteratorBulkData(it,Arrays.asList(bit("b")),0));
        expect(IllegalArgumentException.class,() -> nvarchar("n",4001));
        expect(IllegalArgumentException.class,() -> decimal("d",39,0));
        expect(IllegalArgumentException.class,() -> decimal("d",3,4));
        expect(IllegalArgumentException.class,() -> datetime2("d",8));
        reject(integer("i"),new Object[0]);
        reject(integer("i"),(Object[])null);
        reject(integer("i"),1L);
        reject(nvarchar("n",1),"🌟");
        reject(varchar("v",3,StandardCharsets.UTF_8),"你好");
        reject(varchar("v",3,StandardCharsets.US_ASCII),"你");
        reject(varbinary("b",1),new byte[2]);
        reject(decimal("d",5,2),new BigDecimal("1000"));
        reject(decimal("d",5,2),new BigDecimal("0.001"));
        reject(datetime2("d",3),first[2]);
        RuntimeException stop = new RuntimeException();
        IteratorBulkData broken = new IteratorBulkData(new Iterator<Object[]>() {
            public boolean hasNext() { return true; }
            public Object[] next() { throw stop; }
        },Arrays.asList(integer("id")));
        try { broken.next(); throw new AssertionError(); }
        catch (RuntimeException e) { check(e == stop); }
        expect(IllegalStateException.class,broken::getRowData);
        validationLevels();
        cachedMetadata();
        ColumnTypeChecks.run();
        OptionalChecks.run();
        ImportSafetyChecks.run();
        StatisticsChecks.run();
        ConnectionChecks.run();
        MappedChecks.run();
        PipelineChecks.run();
        SqlServerChecks.offlineWindows();
        WriterChecks.run();
        System.out.println(checks + " adapter checks passed");
        SqlServerChecks.run();
    }

    private static void validationLevels() {
        List<BulkColumn> columns = Collections.singletonList(integer("i"));
        List<Object[]> invalid = Arrays.asList(new Object[]{"untyped"},new Object[0],null);
        IteratorBulkData basic = new IteratorBulkData(invalid.iterator(),columns);
        check(basic.next() && basic.getRowData() == invalid.get(0));
        expect(IllegalArgumentException.class,basic::next);
        expect(IllegalStateException.class,basic::getRowData);
        expect(IllegalArgumentException.class,() -> new IteratorBulkData(
                invalid.listIterator(2),columns,BulkValidation.BASIC).next());
        IteratorBulkData unchecked = new IteratorBulkData(invalid.iterator(),columns,BulkValidation.NONE);
        for (Object[] row : invalid) check(unchecked.next() && unchecked.getRowData() == row);
        check(!unchecked.next());
        expect(IllegalStateException.class,unchecked::getRowData);
        expect(NullPointerException.class,() -> new IteratorBulkData(invalid.iterator(),columns,null));
        expect(IllegalArgumentException.class,() -> new IteratorBulkData(invalid.iterator(),
                Collections.emptyList(),BulkValidation.NONE));
    }

    private static void cachedMetadata() {
        BulkSchema schema = new BulkSchema(Arrays.asList(varchar("name",4,StandardCharsets.UTF_8)));
        List<Object[]> input = Arrays.asList(new Object[]{"🌟"},new Object[]{null},new Object[]{"字a"},
                new Object[]{"abcd"},new Object[]{""},new Object[]{"字ab"});
        IteratorBulkData a = new IteratorBulkData(input.iterator(),schema,6,BulkValidation.STRICT);
        IteratorBulkData b = new IteratorBulkData(input.iterator(),schema,1,BulkValidation.STRICT);
        check(a.getColumnOrdinals() == b.getColumnOrdinals());
        check(a.getColumnName(1) == b.getColumnName(1));
        check(a.next() && b.next() && !b.next());
        for (int i=1; i<5; i++) check(a.next() && a.getRowData() == input.get(i));
        expect(IllegalArgumentException.class,a::next);
        expect(IllegalStateException.class,a::getRowData);
        reject(varchar("bad",4,StandardCharsets.UTF_8),"\uD800");
    }

    private static void reject(BulkColumn column,Object... values) {
        IteratorBulkData data = new IteratorBulkData(Collections.singletonList(values).iterator(),
                Collections.singletonList(column),BulkValidation.STRICT);
        expect(IllegalArgumentException.class,data::next);
        expect(IllegalStateException.class,data::getRowData);
        check(!data.next() && data.rowsRead() == 0);
    }

    private static void expect(Class<?> type,Runnable action) {
        try { action.run(); }
        catch (RuntimeException e) {
            if (!type.isInstance(e)) throw e;
            checks++;
            return;
        }
        throw new AssertionError("Expected " + type);
    }

    private static void check(boolean value) {
        if (!value) throw new AssertionError();
        checks++;
    }
}
