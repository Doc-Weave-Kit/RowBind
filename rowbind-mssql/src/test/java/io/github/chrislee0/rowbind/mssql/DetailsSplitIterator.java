package io.github.chrislee0.rowbind.mssql;

import java.util.Iterator;
import java.util.NoSuchElementException;

/** Example for 40 columns. Details contains LF-separated detail|path entries. */
public final class DetailsSplitIterator implements Iterator<Object[]> {
    private static final int DETAILS = 38, PATH = 39;
    private final Iterator<Object[]> input;
    private Object[] row;
    private String entries;
    private int start;

    public DetailsSplitIterator(Iterator<Object[]> input) { this.input = input; }

    @Override public boolean hasNext() {
        while (row == null) {
            if (!input.hasNext()) return false;
            Object[] source = input.next();
            entries = (String)source[DETAILS];
            if (entries == null || entries.isEmpty()) continue;
            row = source;
            start = 0;
        }
        return true;
    }

    @Override public Object[] next() {
        if (!hasNext()) throw new NoSuchElementException();
        int end = entries.indexOf('\n',start);
        boolean last = end < 0 || end == entries.length()-1;
        String entry = entries.substring(start,end < 0 ? entries.length() : end);
        int bar = entry.indexOf('|');
        if (bar <= 0 || bar == entry.length()-1) throw new IllegalArgumentException("Expected detail|path");
        // Other columns are immutable or treated as read-only.
        Object[] output = last ? row : row.clone();
        output[DETAILS] = entry.substring(0,bar).trim();
        output[PATH] = entry.substring(bar+1).trim();
        if (last) row = null;
        else start = end+1;
        return output;
    }
}
