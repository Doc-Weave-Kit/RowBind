package io.github.chrislee0.rowbind;

import java.io.*;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.locks.LockSupport;
import java.time.Duration;

/** Offline relative experiments. Production uses ArrayBlockingQueue and explicit limits. */
public final class PipelineProbe {
    static final int ROWS=60000, MASK=255;
    static final Duration LIMIT=Duration.ofSeconds(10);
    interface Channel {
        boolean offer(int[] row);
        int[] poll();
        int size();
    }
    static final class Bounded implements Channel {
        final ArrayBlockingQueue<int[]> q=new ArrayBlockingQueue<>(MASK+1);
        public boolean offer(int[] row) {return q.offer(row);}
        public int[] poll() {return q.poll();}
        public int size() {return q.size();}
    }
    static final class Ring implements Channel {
        final int[][] cells=new int[MASK+1][];
        volatile long head,tail;
        public boolean offer(int[] row) {
            long w=tail;
            if (w-head==cells.length) return false;
            cells[(int)w&MASK]=row;
            tail=w+1;
            return true;
        }
        public int[] poll() {
            long r=head;
            if (tail==r) return null;
            int index=(int)r&MASK;
            int[] row=cells[index];
            cells[index]=null;
            head=r+1;
            return row;
        }
        public int size() {return (int)(tail-head);}
    }
    enum Mode { BOUNDED, BLOCK, POOL, ADAPT, RATE, SPSC }
    static final class Run {
        final Channel pipe;
        final Mode mode;
        final int width;
        final Bounded free=new Bounded();
        final CancellationToken token=new CancellationToken();
        volatile int target=64;
        long parse,transform,wait,write;
        Run(Mode mode) {
            this.mode=mode;
            width=mode==Mode.BLOCK || mode==Mode.POOL ? 32 : 1;
            pipe=mode==Mode.SPSC?new Ring():new Bounded();
        }
        void pause() { token.run(); LockSupport.parkNanos(1000); }
        Void produce(Path file) throws Exception {
            try (RowCursor<Object[]> rows=RowBind.raw(file).reusingCursor(new ProjectedColumn("id",Integer.class))) {
                int[] data=null;
                int pos=0;
                while(true) {
                    token.run();
                    long t=System.nanoTime();
                    if (!rows.hasNext()) break;
                    int id=(Integer)rows.next()[0];
                    long p=System.nanoTime();
                    parse+=p-t;
                    if (pos==0) {
                        data=mode==Mode.POOL?free.poll():null;
                        if (data==null) data=new int[width];
                    }
                    data[pos++]=id*2;
                    long x=System.nanoTime();
                    transform+=x-p;
                    if (pos<width) continue;
                    pos=0;
                    while (((mode==Mode.ADAPT || mode==Mode.RATE) && pipe.size()>=target)
                            || !pipe.offer(data)) pause();
                    wait+=System.nanoTime()-x;
                }
            } catch(Exception | Error error) {token.cancel(); throw error;}
            return null;
        }
        void consume() {
            long since=System.nanoTime();
            for(int i=0;i<ROWS;) {
                int[] item;
                while ((item=pipe.poll())==null) pause();
                long start=System.nanoTime();
                for (int value:item) if (value!=i++*2) throw new AssertionError();
                if (mode==Mode.POOL) free.offer(item);
                if ((i&255)==0) {
                    if (i>=ROWS/3 && i<2*ROWS/3) LockSupport.parkNanos(100000);
                    long time=System.nanoTime();
                    if (mode==Mode.ADAPT) target=Math.min(256,Math.max(16,target+(pipe.size()<16?16:-8)));
                    if (mode==Mode.RATE) target=(int)Math.max(16,Math.min(256,25600000L/Math.max(1,time-since)));
                    since=time;
                }
                write+=System.nanoTime()-start;
            }
        }
    }

    static void trial(Path file,Mode mode,ExecutorService workers) throws Exception {
        long[][] values=new long[5][5];
        for(int i=-2;i<5;i++) {
            Run run=new Run(mode);
            long start=System.nanoTime();
            Future<Void> producer=workers.submit(() -> run.produce(file));
            Future<?> consumer=workers.submit(run::consume);
            try {
                consumer.get(10,TimeUnit.SECONDS);
                producer.get(10,TimeUnit.SECONDS);
                if (run.pipe.size()!=0) throw new AssertionError();
                if (i>=0) {
                    values[0][i]=System.nanoTime()-start;
                    values[1][i]=run.parse; values[2][i]=run.transform;
                    values[3][i]=run.wait; values[4][i]=run.write;
                }
            } finally { run.token.cancel(); }
        }
        System.out.print(mode);
        for (long[] series:values) {
            Arrays.sort(series);
            System.out.printf(Locale.ROOT," %.2f",series[2]/1e6);
        }
        System.out.println();
        // Check both empty and full waits without relying on a background thread being killed.
        for(boolean full:new boolean[]{false,true}) {
            Run blocked=new Run(mode);
            CountDownLatch entered=new CountDownLatch(1);
            Future<?> worker=workers.submit(() -> {
                try {
                    if (full) while(blocked.pipe.offer(new int[1])) {}
                    entered.countDown();
                    while(full? !blocked.pipe.offer(new int[1]) : blocked.pipe.poll()==null) blocked.pause();
                    throw new AssertionError();
                } catch(CancellationException expected) { }
            });
            if(!entered.await(3,TimeUnit.SECONDS)) throw new AssertionError();
            blocked.token.cancel();
            worker.get(3,TimeUnit.SECONDS);
        }
    }

    static long files(Path file, int count, int lanes, ExecutorService workers) throws Exception {
        ImportManager manager=new ImportManager(workers,lanes);
        long start=System.nanoTime();
        ImportTask group=manager.submit(Collections.nCopies(count,t -> {
            if(RowBind.raw(file).cancellationCheck(t).forEach(row -> true)!=ROWS) throw new AssertionError();
        }),() -> {});
        if(!group.awaitTermination(LIMIT) || group.getProgress()!=count) throw new AssertionError(group.failure());
        return System.nanoTime()-start;
    }

    public static void main(String[] args) throws Exception {
        Path file=Files.createTempFile("pipeline",".csv");
        ExecutorService pool=Executors.newFixedThreadPool(4);
        try {
            try(BufferedWriter out=Files.newBufferedWriter(file)) {
                out.write("id\n");
                for(int i=0;i<ROWS;i++) out.write(i+"\n");
            }
            long start=System.nanoTime();
            try(InputStream stream=Files.newInputStream(file)) {
                byte[] bytes=new byte[32768];
                while(stream.read(bytes)>=0) {}
            }
            System.out.printf(Locale.ROOT,"read only %.2f ms%n",(System.nanoTime()-start)/1e6);
            for(Mode mode:Mode.values()) trial(file,mode,pool);
            files(file,4,4,pool);
            for(int lanes:new int[]{1,2,4,0}) {
                long[] times=new long[5];
                for(int i=0;i<times.length;i++) {
                    int n=lanes==0?1:lanes;
                    long previous=Long.MAX_VALUE;
                    for(int wave=0;wave<4;wave++) {
                        long time=files(file,4,n,pool);
                        times[i]+=time;
                        if(lanes==0) n=time<=previous ? Math.min(4,n*2) : Math.max(1,n/2);
                        previous=time;
                    }
                }
                Arrays.sort(times);
                System.out.printf(Locale.ROOT,"lanes %d %.2f ms%n",lanes,times[2]/1e6);
            }
        } finally {pool.shutdownNow(); Files.deleteIfExists(file);}
    }
}
