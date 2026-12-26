package io.github.chrislee0.rowbind;

import java.util.Arrays;

/** Owned by one scan. Raw views borrow text and source kinds only until reset. */
final class RowBuffer {
    static final byte EMPTY = 0, TEXT = 1, INTEGER = 2, REAL = 3, BOOL = 4, SERIAL = 5;
    String[] text;
    RowView.Kind[] kinds;
    private final byte[] tags;
    private long[] bits;

    RowBuffer(int size, boolean raw) {
        text = new String[size];
        tags = raw ? null : new byte[size];
        if (raw) kinds = new RowView.Kind[size];
    }

    void raw(int index, String value, RowView.Kind kind, int limit) {
        if (index >= text.length) {
            int size = Math.min(limit,Math.max(index+1,text.length*2));
            text = Arrays.copyOf(text,size);
            kinds = Arrays.copyOf(kinds,size);
        }
        text[index] = kind == RowView.Kind.BLANK ? null : value;
        kinds[index] = kind;
    }

    void set(int slot, String value) {
        tags[slot] = TEXT;
        text[slot] = value;
    }

    void set(int slot, byte tag, long payload) {
        if (bits == null) bits = new long[tags.length];
        tags[slot] = tag;
        bits[slot] = payload;
    }

    byte tag(int slot) { return tags[slot]; }
    long bits(int slot) { return bits[slot]; }

    void reset() {
        Arrays.fill(text,null);
        if (tags != null) Arrays.fill(tags,EMPTY);
        if (kinds != null) Arrays.fill(kinds,null);
    }
}
