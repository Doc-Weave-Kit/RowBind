package io.github.chrislee0.rowbind;

import java.nio.file.*;
import java.io.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.function.Function;

public final class WorkflowChecks {
    static class Item { int id; }
    static void check(boolean ok) { if (!ok) throw new AssertionError(); }
    public static void main(String[] args) throws Exception {
        ByteArrayInputStream input = new ByteArrayInputStream("ID\n1\n2\n3".getBytes("UTF-8"));
        Path temp = RowBind.withInput(input,".csv",100,path -> {
            RowBind<Item> reader = RowBind.read(path.toFile(),Item.class);
            check(reader.headers().equals(Collections.singletonList("ID")));
            Function<Path,RowBind<Item>> template = reader.template();
            reader.limit(1);
            ExecutorService pool = Executors.newFixedThreadPool(4);
            try {
                List<Callable<Integer>> work = Collections.nCopies(20, () -> template.apply(path).readAll().size());
                for (Future<Integer> f : pool.invokeAll(work)) check(f.get()==3);
            } finally { pool.shutdownNow(); }
            try (RowCursor<Integer> cursor = template.apply(path).cursor().filter(i -> i.id!=2)
                    .flatMap(i -> Arrays.asList(i.id,i.id+1).iterator())
                    .<Integer>mapMulti((v,out) -> { if (v%2==1) { out.accept(v); out.accept(v*10); } })) {
                for (int v : new int[]{1,10,3,30}) check(cursor.next()==v);
                check(!cursor.hasNext());
            }
            return path;
        });
        check(!Files.exists(temp));
        input.reset();
        try { RowBind.withInput(input,".csv",1,path -> true); throw new AssertionError(); }
        catch (IOException expected) { }
        for (String ext : new String[]{".xlsx",".xlsb"}) {
            Path path = Files.createTempFile("metadata",ext);
            try {
                if (ext.equals(".xlsx")) Fixtures.workbook(path,3,false);
                else BinaryFixtures.workbook(path,3,false,0);
                RowBind<RowView> reader = RowBind.raw(path);
                check(reader.sheetNames().size()==2 && reader.headers().get(0).equals(ext.equals(".xlsx") ? "id" : "ID"));
                check(reader.first().get().longValue(0)==1);
            } finally { Files.delete(path); }
        }
        System.out.println("Workflow checks passed");
    }
}
