package io.github.chrislee0.rowbind;
import io.github.chrislee0.rowbind.internal.storage.StringStore;

import java.io.Closeable;
import java.io.IOException;
import java.util.ArrayList;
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
    private ArrayList<String> prefix = new ArrayList<>();
    private String[] hot;
    private int[] keys;
    private int victim;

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

    // The first encounter must still validate and spool all preceding entries.
    // Later unmapped references need only the UTF-16 length stored in the index.
    int length(int index) throws IOException, XMLStreamException {
        if (index < 0 || index >= count) return get(index).length();
        String value = cached(index);
        return value != null ? value.length() : store.length(index);
    }

    private String cached(int index) {
        if (store == null) return prefix.get(index);
        if (hot.length == 0) return null;
        int slot = index % hot.length;
        if (keys[slot] == index && hot[slot] != null) return hot[slot];
        int adjacent = slot+1 == hot.length ? 0 : slot+1;
        return keys[adjacent] == index ? hot[adjacent] : null;
    }

    String get(int index) throws IOException, XMLStreamException {
        if (index < 0 || path == null) throw new IOException("Invalid shared string index " + index);
        if (index < count) {
            String value = cached(index);
            if (value != null) return value;
            value = store.get(index);
            cache(index,value);
            return value;
        }
        String value;
        while ((value = nextString()) != null) {
            if (count == Integer.MAX_VALUE) throw new IOException("Too many shared strings");
            if ((count & 255) == 0) zip.scan.checkpoint();
            if (store == null && used + cost(value) > budget) {
                if (zip.scan.storage == RowBind.Storage.MEMORY) throw new IOException("Shared string budget exceeded");
                store = new StringStore(zip.scan::checkpoint,zip.scan.limits.tempBytes,zip.scan.limits.cellChars);
                for (String prior : prefix) append(prior);
                prefix = null;
                used = 0;
                int size = (int)Math.min(65536,budget/160);
                hot = new String[size];
                keys = new int[size];
            }
            int id = count++;
            if (store == null) {
                prefix.add(value);
                used += cost(value);
            } else {
                append(value);
                if (id == index) cache(id,value);
            }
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
        long charge = cost(value);
        if (charge > budget) return;
        int slot = index % hot.length;
        if (hot[slot] != null) {
            int adjacent = slot+1 == hot.length ? 0 : slot+1;
            if (hot[adjacent] == null) slot = adjacent;
        }
        evict(slot);
        while (used+charge > budget) {
            evict(victim);
            if (++victim == hot.length) victim = 0;
        }
        keys[slot] = index;
        hot[slot] = value;
        used += charge;
    }

    private void evict(int slot) {
        if (hot[slot] == null) return;
        used -= cost(hot[slot]);
        hot[slot] = null;
    }

    @Override public void close() throws IOException {
        try (StringStore data = store; Xml input = xml; Biff records = biff) {
            // Release all three even if one close fails.
        }
    }
}
