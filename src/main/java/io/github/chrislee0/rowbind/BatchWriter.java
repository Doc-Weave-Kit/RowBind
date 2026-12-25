package io.github.chrislee0.rowbind;

import java.util.List;

/** A synchronous batch sink. Throw to abort the scan. Transactions remain with the caller. */
@FunctionalInterface
public interface BatchWriter<T, E extends Exception> {
    void write(List<T> batch) throws E;
}
