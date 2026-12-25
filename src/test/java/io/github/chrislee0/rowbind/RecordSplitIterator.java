package io.github.chrislee0.rowbind;

import java.util.Iterator;
import java.util.NoSuchElementException;

/** Synthetic application code. Empty fields emit null, empty tokens remain empty. */
public final class RecordSplitIterator implements Iterator<Object[]> {
    public static final class SourceRecord {
        public int id;
        public String ids;
        public String details;
    }

    private final Iterator<SourceRecord> input;
    private SourceRecord row;
    private String calculated;
    private int offset;
    long calculations;

    public RecordSplitIterator(Iterator<SourceRecord> input) { this.input = input; }

    @Override public boolean hasNext() {
        if (row != null) return true;
        if (!input.hasNext()) return false;
        row = input.next();
        offset = 0;
        calculations++;
        calculated = row.details != null && row.details.contains("/java/") ? "Java" : "Other";
        return true;
    }

    @Override public Object[] next() {
        if (!hasNext()) throw new NoSuchElementException();
        int id = row.id;
        String ids = row.ids;
        int end = ids == null ? -1 : ids.indexOf(',',offset);
        String token = null;
        if (end < 0) {
            if (ids != null && !ids.isEmpty()) token = ids.substring(offset).trim();
            row = null;
        } else {
            token = ids.substring(offset,end).trim();
            offset = end + 1;
        }
        return new Object[] { id, token, calculated };
    }
}
