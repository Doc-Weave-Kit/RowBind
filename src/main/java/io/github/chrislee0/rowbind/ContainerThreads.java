package io.github.chrislee0.rowbind;

import java.util.Locale;
import java.util.Objects;
import java.util.concurrent.Executor;
import java.util.concurrent.ThreadFactory;
import javax.naming.*;

/** Resolve once during application initialization. No Servlet, Spring or EE API dependency. */
public final class ContainerThreads {
    public enum Server { LIBERTY, TOMCAT, OTHER }
    public final Server server;
    private final Lookup lookup;

    @FunctionalInterface
    public interface Lookup { Object find(String name) throws NamingException; }

    public static ContainerThreads detect(String serverInfo) {
        return new ContainerThreads(serverInfo, name -> {
            Context context = new InitialContext();
            try { return context.lookup(name); }
            finally { context.close(); }
        });
    }

    public ContainerThreads(String serverInfo, Lookup lookup) {
        String info = Objects.requireNonNull(serverInfo).toLowerCase(Locale.ROOT);
        server = info.contains("liberty") || info.contains("websphere") ? Server.LIBERTY
                : info.contains("tomcat") ? Server.TOMCAT : Server.OTHER;
        this.lookup = Objects.requireNonNull(lookup);
    }

    public Executor executor(Executor tomcatFallback) {
        return resolve("java:comp/DefaultManagedExecutorService",Executor.class,tomcatFallback);
    }

    public ThreadFactory threadFactory(ThreadFactory tomcatFallback) {
        return resolve("java:comp/DefaultManagedThreadFactory",ThreadFactory.class,tomcatFallback);
    }

    public <T> T required(String name, Class<T> type) {
        return resolve(name,type,null);
    }

    private <T> T resolve(String name, Class<T> type, T fallback) {
        try {
            return type.cast(Objects.requireNonNull(lookup.find(name),name));
        } catch (NamingException e) {
            if (server == Server.TOMCAT && fallback != null &&
                    (e instanceof NameNotFoundException || e instanceof NoInitialContextException)) return fallback;
            throw new IllegalStateException(server+" cannot resolve "+name,e);
        }
    }
}
