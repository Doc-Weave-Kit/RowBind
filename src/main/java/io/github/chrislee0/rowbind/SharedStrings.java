package io.github.chrislee0.rowbind;
import io.github.chrislee0.rowbind.internal.storage.StringStore;

import java.io.Closeable;
import java.io.IOException;
import java.util.LinkedHashMap;
import java.util.Map;
import javax.xml.stream.XMLInputFactory;
import javax.xml.stream.XMLStreamException;

/**
 * Advance the SST only up to the highest referenced index. Keep a small hot
 * set. Once it fills, spill the complete prefix and append new entries on disk.
 */
final class SharedStrings implements Closeable {
    private final long budget;
    private long used;
    private static long cost(String value) { return 160L + 2L * value.length(); }

    private final PackageInput zip;
    private final String path;
    private final XMLInputFactory factory;
    private final Map<Integer, String> hot = new LinkedHashMap<>(128, 0.75f, true);

    private int count;
    private Xml xml;
    private final boolean binary;
    private Biff biff;
    private StringStore store;

    SharedStrings(PackageInput zip, String path, XMLInputFactory factory, boolean binary) {
        this.zip = zip;
        budget = zip.scan.storage == RowBind.Storage.DISK ? 0 : zip.scan.budget;
        this.path = path;
        this.factory = factory;
        this.binary = binary;
    }

    String get(int index) throws IOException, XMLStreamException {
        if (index < 0 || path == null) throw new IOException("Invalid shared string index " + index);
        String value = hot.get(index);
        if (value != null) return value;
        if (index < count) {
            value = store.get(index);
            cache(index, value);
            return value;
        }
        while ((value = nextString()) != null) {
            if (count == Integer.MAX_VALUE) throw new IOException("Too many shared strings");
            if ((count & 255) == 0) zip.scan.checkpoint();
            if (store == null && used + cost(value) > budget) {
                if (zip.scan.storage == RowBind.Storage.MEMORY) throw new IOException("Shared string budget exceeded");
                store = new StringStore(zip.scan::checkpoint,zip.scan.limits.tempBytes);
                // Access order differs from SST order. Preserve numeric IDs on disk.
                for (int i = 0; i < count; i++) append(hot.get(i));
            }
            if (store != null) append(value);
            int id = count++;
            if (store == null || id == index) cache(id, value);
            if (id == index) return value;
        }
        throw new IOException("Missing shared string " + index);
    }

    private void append(String value) throws IOException {
        store.add(value);
        zip.scan.tempBytes = Math.max(zip.scan.tempBytes, store.logicalBytes());
    }

    private String nextString() throws IOException, XMLStreamException {
        if (binary) {
            if (biff == null) biff = new Biff(zip, path);
            int type;
            while ((type = biff.next()) >= 0) {
                if (type == 19) return biff.rich(); // BrtSSTItem
            }
        } else {
            if (xml == null) xml = new Xml(zip, path, factory);
            while (xml.next()) {
                if (xml.start("si")) return xml.richText("si");
            }
        }
        return null;
    }

    private void cache(int index, String value) {
        if (cost(value) > budget) return;
        hot.put(index, value);
        used += cost(value);
        while (used > budget) {
            Integer oldest = hot.keySet().iterator().next();
            used -= cost(hot.remove(oldest));
        }
    }

    @Override public void close() throws IOException {
        try (StringStore data = store; Xml input = xml; Biff records = biff) {
            // Release all three even if one close fails.
        }
    }
}
