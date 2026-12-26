package io.github.chrislee0.rowbind.mssql;

import java.lang.invoke.*;
import java.lang.reflect.Field;
import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.*;
import java.util.function.ObjIntConsumer;

/** Exploratory isolated loops. Re-run with JMH before changing production dispatch. */
public class Strategies {
    public int id;
    public void set(int i) { id=i; }
    private static volatile long sink;
    private static volatile Object escaped;
    private static final int N=300000;
    private static final Strategies bean = new Strategies();
    interface Op { long test(int i) throws Throwable; }

    static long measure(String label,Op op) throws Throwable {
        long[] times=new long[5];
        long sum=0;
        for (int trial=-3;trial<5;trial++) {
            long start=System.nanoTime();
            sum=0;
            for (int i=0;i<N;i++) sum+=op.test(i);
            sink=sum;
            if (trial>=0) times[trial]=System.nanoTime()-start;
        }
        Arrays.sort(times);
        System.out.printf(Locale.ROOT,"%s %.1f ns/op%n",label,times[2]/(double)N);
        return sum;
    }

    private enum Kind { OPEN, CLOSED }
    private static void equal(long a,long b) { if(a!=b) throw new AssertionError(); }

    public static void main(String[] args) throws Throwable {
        Field field=Strategies.class.getField("id");
        field.setAccessible(true);
        MethodHandle handle=MethodHandles.lookup().unreflectSetter(field);
        ObjIntConsumer<Strategies> lambda=Strategies::set;
        long expected=measure("reflection",i->{ field.setInt(bean,i); return bean.id; });
        equal(expected,measure("methodHandle",i->{ handle.invokeExact(bean,i); return bean.id; }));
        equal(expected,measure("lambda",i->{ lambda.accept(bean,i); return bean.id; }));
        Object[] row = {"owner", 42L, "details", new byte[]{42}, java.sql.Date.valueOf("2025-01-01")};
        Class<?>[] types = {String.class, Long.class, String.class};
        long snapshot=measure("snapshot",i->{ Object[] copy=BulkInput.snapshot(row); escaped=copy; return copy.length; });
        equal(snapshot,measure("guardedSnapshot",i->{
            Object[] copy = row.clone();
            for(int j=0;j<3;j++) if(copy[j].getClass()!=types[j]) throw new AssertionError();
            copy[3]=((byte[])row[3]).clone();
            copy[4]=((java.sql.Date)row[4]).clone();
            escaped=copy;
            return copy.length;
        }));
        String[] dates={"2026-01-02T01:02:03","2026-02-02T01:02:03"};
        LocalDateTime[] cache=new LocalDateTime[16];
        String[] keys=new String[16];
        long direct=measure("dateParse",i->LocalDateTime.parse(dates[i&1]).getMonthValue());
        equal(direct,measure("repeatedDate",i->{
            String value=dates[i&1];
            int k=value.hashCode()&15;
            if(!value.equals(keys[k])) { cache[k]=LocalDateTime.parse(value); keys[k]=value; }
            return cache[k].getMonthValue();
        }));
        String[] values={"OPEN","CLOSED"};
        Map<String,Kind> map=new HashMap<>();
        for(Kind k:Kind.values()) map.put(k.name(),k);
        equal(measure("enum",i->Kind.valueOf(values[i&1]).ordinal()),
              measure("enumMap",i->map.get(values[i&1]).ordinal()));
        String[] flags={"true","false"};
        equal(measure("bool",i->"true".equalsIgnoreCase(flags[i&1])?1:0),
              measure("boolExact",i->"true".equals(flags[i&1])?1:0));
        equal(measure("decimalString",i->new BigDecimal(Double.toString(i+0.25)).unscaledValue().longValue()),
              measure("decimalValue",i->BigDecimal.valueOf(i+0.25).unscaledValue().longValue()));
    }
}
