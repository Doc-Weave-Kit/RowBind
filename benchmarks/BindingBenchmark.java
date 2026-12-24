package io.github.chrislee0.rowbind.benchmarks;

import java.lang.invoke.*;
import java.lang.reflect.Field;
import java.util.concurrent.TimeUnit;
import java.util.function.ObjIntConsumer;
import org.openjdk.jmh.annotations.*;

@State(Scope.Thread)
@BenchmarkMode(Mode.AverageTime)
@OutputTimeUnit(TimeUnit.NANOSECONDS)
@Fork(1)
@Warmup(iterations=3,time=1)
@Measurement(iterations=5,time=1)
public class BindingBenchmark {
    public static class Bean {
        public int id;
        public void set(int value) { id = value; }
    }

    private final Bean bean = new Bean();
    private final ObjIntConsumer<Bean> direct = Bean::set;
    private Field field;
    private MethodHandle handle;
    private int value;

    @Setup public void setup() throws Exception {
        field = Bean.class.getField("id");
        field.setAccessible(true);
        handle = MethodHandles.lookup().unreflectSetter(field);
    }

    @Benchmark public int reflection() throws Exception {
        field.set(bean,++value);
        return bean.id;
    }
    @Benchmark public int primitiveReflection() throws Exception {
        field.setInt(bean,++value);
        return bean.id;
    }
    @Benchmark public int methodHandle() throws Throwable {
        handle.invokeExact(bean,++value);
        return bean.id;
    }
    @Benchmark public int methodReference() {
        direct.accept(bean,++value);
        return bean.id;
    }
}
