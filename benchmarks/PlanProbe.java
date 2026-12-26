package io.github.chrislee0.rowbind;

import java.lang.management.ManagementFactory;
import java.nio.file.*;
import java.util.*;
import java.util.function.Function;

/** Compare session-local header plans and bounded post-decode dictionary retention. */
public final class PlanProbe {
    public static class Item { public int id; public String name; }
    static final com.sun.management.ThreadMXBean MX=
            (com.sun.management.ThreadMXBean)ManagementFactory.getThreadMXBean();
    static volatile Object keep;

    public static void main(String[] args) throws Exception {
        Path a=Files.createTempFile("layout",".csv"),b=Files.createTempFile("layout",".csv");
        try {
            Files.write(a,Arrays.asList("id,name","1,a"));
            Files.write(b,Arrays.asList("name,id","b,2"));
            RowBind<Item> base=RowBind.read(a,Item.class);
            Function<Path,RowBind<Item>> template=base.template();
            for(boolean reuse:new boolean[]{false,true}) {
                long[] ns=new long[5], alloc=new long[5];
                long tid=Thread.currentThread().getId();
                for(int trial=-2;trial<5;trial++) {
                    long initial=MX.getThreadAllocatedBytes(tid),start=System.nanoTime();
                    for(int i=0;i<400;i++) {
                        RowBind<Item> input=reuse ? base : template.apply(a);
                        if(input.first().get().id!=1) throw new AssertionError();
                    }
                    if(trial>=0) {ns[trial]=System.nanoTime()-start;alloc[trial]=MX.getThreadAllocatedBytes(tid)-initial;}
                }
                Arrays.sort(ns); Arrays.sort(alloc);
                System.out.printf(Locale.ROOT,"sameReader=%b %.2f ms %.0f B/open%n",reuse,ns[2]/1e6,alloc[2]/400d);
            }
            if(template.apply(b).first().get().id!=2) throw new AssertionError();
            for(boolean repeats:new boolean[]{true,false}) for(boolean use:new boolean[]{false,true}) {
                // At most 256 dictionary slots. Retain a fixed 1,024-row user batch.
                String[] dict=new String[256],batch=new String[1024];
                long[] times=new long[5];
                for(int trial=-2;trial<5;trial++) {
                    long start=System.nanoTime();
                    for(int i=0;i<100000;i++) {
                        String text="owner-"+(repeats?i%16:i);
                        if(use) {
                            int slot=text.hashCode()&255;
                            if(text.equals(dict[slot])) text=dict[slot];
                            else dict[slot]=text;
                        }
                        batch[i&1023]=text;
                    }
                    keep=batch;
                    if(trial>=0) times[trial]=System.nanoTime()-start;
                }
                Arrays.sort(times);
                Set<String> refs=Collections.newSetFromMap(new IdentityHashMap<String,Boolean>());
                refs.addAll(Arrays.asList(batch));
                System.out.printf(Locale.ROOT,"repeat=%b dict=%b %.2f ms %d retained identities%n",
                        repeats,use,times[2]/1e6,refs.size());
            }
        } finally {Files.deleteIfExists(a); Files.deleteIfExists(b);}
    }
}
