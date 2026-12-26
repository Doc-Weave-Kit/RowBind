package io.github.chrislee0.rowbind;

import java.util.Arrays;
import java.time.*;
import java.util.Date;
import io.github.chrislee0.rowbind.internal.binding.Values;

/** Owned by one scan. Raw views borrow text and source kinds only until reset. */
final class RowBuffer {
    static final byte EMPTY = 0, TEXT = 1, INTEGER = 2, REAL = 3, BOOL = 4, SERIAL = 5;
    String[] text;
    RowView.Kind[] kinds;
    private final byte[] tags;
    private long[] bits;
    private java.math.BigDecimal[] decimals;
    private int[] dirty;
    private int used;
    private boolean unsorted;

    int[] sparseSlots() {
        if (dirty == null || used*4 >= tags.length) return null;
        if (unsorted) Arrays.sort(dirty,0,used);
        dirty[used] = 0;
        return dirty;
    }
    private LocalDateTime[] dates;

    void decimal(int slot, java.math.BigDecimal value) {
        if (decimals == null) decimals = new java.math.BigDecimal[tags.length];
        decimals[slot] = value;
        set(slot,DECIMAL,0);
    }

    private void mark(int slot) {
        if (dirty != null && tags[slot] == EMPTY) {
            if (used > 0 && dirty[used-1] > slot) unsorted = true;
            dirty[used++] = slot;
        }
    }

    RowBuffer(int size, boolean raw) {
        text = new String[size];
        tags = raw ? null : new byte[size];
        if (!raw && size >= 256) dirty = new int[size];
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
        mark(slot);
        tags[slot] = TEXT;
        text[slot] = value;
    }

    void set(int slot, byte tag, long payload) {
        if (bits == null) bits = new long[tags.length];
        mark(slot);
        tags[slot] = tag;
        bits[slot] = payload;
    }

    byte tag(int slot) { return tags[slot]; }
    long bits(int slot) { return bits[slot]; }

    static byte mode(Class<?> type) {
        if (type == Long.class || type == long.class || type == Integer.class || type == int.class
                || type == Byte.class || type == byte.class || type == Short.class || type == short.class)
            return INTEGER;
        if (type == java.math.BigDecimal.class) return DECIMAL;
        if (type == Double.class || type == double.class) return REAL;
        if (type == Float.class || type == float.class) return FLOAT;
        if (type == Boolean.class || type == boolean.class) return BOOL;
        if (type == LocalDate.class || type == LocalTime.class || type == LocalDateTime.class || type == Date.class)
            return SERIAL;
        return TEXT;
    }

    static final byte FLOAT = 6, DECIMAL = 7;

    Object nativeValue(int slot, Class<?> target, boolean date1904, ZoneId zone) {
        long value = bits[slot];
        switch (tags[slot]) {
            case DECIMAL: return decimals[slot];
            case BOOL: return value != 0;
            case INTEGER:
                if (target == Long.class || target == long.class) return value;
                if (target == Integer.class || target == int.class) return Math.toIntExact(value);
                if (target == Short.class || target == short.class) {
                    if ((short)value != value) throw new ArithmeticException("Short overflow");
                    return (short)value;
                }
                if ((byte)value != value) throw new ArithmeticException("Byte overflow");
                return (byte)value;
            case REAL: return Double.longBitsToDouble(value);
            case FLOAT: return (float)Double.longBitsToDouble(value);
            case SERIAL:
                LocalDateTime local = dates == null ? null : dates[slot];
                if (local == null) {
                    local = Values.excelDate(Double.longBitsToDouble(value),date1904);
                    if (dates != null) dates[slot] = local;
                }
                if (target == LocalDate.class) return local.toLocalDate();
                if (target == LocalTime.class) return local.toLocalTime();
                if (target == Date.class) return Date.from(local.atZone(zone).toInstant());
                return local;
            default: throw new IllegalStateException("Expected native value");
        }
    }

    String diagnostic(int slot) {
        if (text[slot] != null) return text[slot];
        if (tags[slot] == DECIMAL) return decimals[slot].toString();
        if (tags[slot] == INTEGER || tags[slot] == BOOL) return Long.toString(bits[slot]);
        return Xlsb.numberText(Double.longBitsToDouble(bits[slot]));
    }

    void shareDates() { dates = new LocalDateTime[tags.length]; }

    void reset() {
        if (dirty != null) {
            unsorted = false;
            while (used > 0) {
                int slot = dirty[--used];
                tags[slot] = EMPTY;
                text[slot] = null;
                if (decimals != null) decimals[slot] = null;
                if (dates != null) dates[slot] = null;
            }
            return;
        }
        if (decimals != null) Arrays.fill(decimals,null);
        if (dates != null) Arrays.fill(dates,null);
        Arrays.fill(text,null);
        if (tags != null) Arrays.fill(tags,EMPTY);
        if (kinds != null) Arrays.fill(kinds,null);
    }
}
