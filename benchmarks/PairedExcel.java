package io.github.chrislee0.rowbind;

import java.lang.management.ManagementFactory;
import java.lang.reflect.Method;
import java.net.*;
import java.nio.file.*;
import java.util.*;

/** Compile this fixture against both versions and pass their class directories, baseline first. */
public final class PairedExcel {
    private static final int N=3000;

    public static long scan(Path file,int width) throws Exception {
        ProjectedColumn[] fields=new ProjectedColumn[width];
        if(width==1) fields[0]=new ProjectedColumn("id",Integer.class);
        else for(int i=0;i<width;i++)
            fields[i]=new ProjectedColumn("c"+(i+1),i%2==0 ? String.class : Integer.class);
        long start=ManagementFactory.getThreadMXBean().getCurrentThreadCpuTime();
        try(RowCursor<Object[]> input=RowBind.raw(file).reusingCursor(fields)) {
            int n=0;
            while(input.hasNext()) {
                Object[] row=input.next();
                if(!row[width-1].equals(++n+(width==1?0:width))) throw new AssertionError();
            }
            if(n!=N) throw new AssertionError();
        }
        return ManagementFactory.getThreadMXBean().getCurrentThreadCpuTime()-start;
    }

    static URLClassLoader loader(String directory) throws Exception {
        return new URLClassLoader(new URL[]{Paths.get(directory).toUri().toURL()},null);
    }

    public static void main(String[] args) throws Exception {
        if(!ManagementFactory.getThreadMXBean().isThreadCpuTimeEnabled()) throw new IllegalStateException("CPU timer disabled");
        Path path=Files.createTempFile("paired",".xlsx");
        try(URLClassLoader old=loader(args[0]); URLClassLoader current=loader(args[1])) {
            Fixtures.workbook(path,N,false,"",80);
            String name=PairedExcel.class.getName();
            Method[] scans={old.loadClass(name).getMethod("scan",Path.class,int.class),
                            current.loadClass(name).getMethod("scan",Path.class,int.class)};
            for(int width : new int[]{1,80}) {
                long[][] cpu=new long[2][7];
                for(int i=-4;i<7;i++) for(int pass=0;pass<2;pass++) {
                    int v=(i+pass)&1;
                    long elapsed=(Long)scans[v].invoke(null,path,width);
                    if(i>=0) cpu[v][i]=elapsed;
                }
                for(long[] samples:cpu) Arrays.sort(samples);
                System.out.printf(Locale.ROOT,"%d cols baseline %.2f current %.2f ms of thread CPU%n",
                        width,cpu[0][3]/1e6,cpu[1][3]/1e6);
            }
        } finally { Files.deleteIfExists(path); }
    }
}
