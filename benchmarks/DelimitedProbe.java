package io.github.chrislee0.rowbind;

import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;
import java.lang.management.ManagementFactory;

/** Deliberately narrow prototype for one ASCII integer column. Production always uses Csv. */
public final class DelimitedProbe {
    private static final int N=150000;
    private static final com.sun.management.ThreadMXBean MX=
            (com.sun.management.ThreadMXBean)ManagementFactory.getThreadMXBean();
    public static final class Data { public int id; }
    static long typed(Path file) throws Exception {
        long total=0;
        try(RowCursor<Data> c=RowBind.read(file,Data.class).cursor()) {
            while(c.hasNext()) total+=c.next().id;
        }
        return total;
    }
    static long bytes(Path file) throws Exception {
        long total=0;
        boolean digits=false;
        int value=0;
        try(InputStream in=Files.newInputStream(file)) {
            if (in.read()!='i' || in.read()!='d' || in.read()!='\n') return typed(file);
            int n;
            byte[] block=new byte[32768];
            while((n=in.read(block))>=0) {
                CancellationToken.checkInterrupt();
                for(int i=0;i<n;i++) {
                    int c=block[i];
                    if(c=='\n' && digits) { total+=value; value=0; digits=false; }
                    else if(c>='0' && c<='9' && value<=(Integer.MAX_VALUE-(c-'0'))/10) {
                        value=value*10+c-'0'; digits=true;
                    } else return typed(file);
                }
            }
        }
        return total+value;
    }
    public static void main(String[] args) throws Exception {
        Path path=Files.createTempFile("utf8",".csv");
        try {
            for(boolean quoted:new boolean[]{false,true}) {
                try(BufferedWriter w=Files.newBufferedWriter(path,StandardCharsets.UTF_8)) {
                    w.write("id\n");
                    for(int i=0;i<N;i++) w.write(quoted&&i==N-1 ? "\""+i+"\"\n" : i+"\n");
                }
                for(boolean fast:new boolean[]{false,true}) {
                    long[] ns=new long[5],alloc=new long[5];
                    long tid=Thread.currentThread().getId();
                    for (int i=-3;i<5;i++) {
                        long base=MX.getThreadAllocatedBytes(tid),start=System.nanoTime();
                        if ((fast ? bytes(path) : typed(path))!=(long)N*(N-1)/2) throw new AssertionError();
                        if (i>=0) {ns[i]=System.nanoTime()-start; alloc[i]=MX.getThreadAllocatedBytes(tid)-base;}
                    }
                    Arrays.sort(ns); Arrays.sort(alloc);
                    System.out.printf(Locale.ROOT,"quote=%b byteScan=%b %.2f ms %.1f B/row%n",
                            quoted,fast,ns[2]/1e6,alloc[2]/(double)N);
                    if (!fast && alloc[2]>N*128L) throw new AssertionError("CSV allocation regression");
                }
            }
        } finally { Files.deleteIfExists(path); }
    }
}
