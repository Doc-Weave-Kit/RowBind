package io.github.chrislee0.rowbind;

import java.io.*;
import javax.xml.stream.XMLStreamException;

/** A parser advances exactly one physical record and never instantiates a DTO. */
interface RowSource extends Closeable {
    default boolean bind(RowScan<?> scan, long row) { return scan.end(row); }
    long next(RowScan<?> sink) throws IOException, XMLStreamException;
}
