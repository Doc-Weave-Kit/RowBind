package io.github.chrislee0.rowbind;

import java.lang.ref.*;
import java.net.*;
import java.nio.file.*;
import java.time.Duration;
import java.util.*;
import java.util.concurrent.*;

/** Optional GC-sensitive simulation. No application server required. */
public final class RedeployProbe {
    public static class Bean { public int id; }
    private static ImportTask retained;
    private static WeakReference<ClassLoader> run(ImportManager manager, Path file) throws Exception {
        URL classes=RedeployProbe.class.getProtectionDomain().getCodeSource().getLocation();
        try(URLClassLoader child=new URLClassLoader(new URL[]{classes},null)) {
            Class<?> type=child.loadClass(Bean.class.getName());
            if(type.getClassLoader()!=child) throw new AssertionError();
            retained=manager.submit(token -> {
                token.onCancel(() -> type.getName());
                if (!RowBind.read(file,type).first().isPresent()) throw new AssertionError();
            });
            if(!retained.awaitTermination(Duration.ofSeconds(3)) || retained.failure()!=null)
                throw new AssertionError(retained.failure());
            return new WeakReference<>(child);
        }
    }
    public static void main(String[] args) throws Exception {
        ExecutorService worker=Executors.newSingleThreadExecutor();
        Path file=Files.createTempFile("loader",".csv");
        try {
            Files.write(file,Arrays.asList("id","123"));
            ImportManager manager=new ImportManager(worker,1);
            WeakReference<ClassLoader> loader=run(manager,file);
            worker.submit(() -> {}).get();
            for(int i=0;i<30 && loader.get()!=null;i++) {
                System.gc();
                Thread.sleep(40);
            }
            if(loader.get()!=null) throw new AssertionError("Collection not observed");
            System.out.println("Child DTO class loader collected with completed handle retained");
        } finally {
            worker.shutdownNow();
            Files.delete(file);
        }
    }
}
