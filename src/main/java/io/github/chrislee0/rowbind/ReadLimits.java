package io.github.chrislee0.rowbind;

/** Hard caps for one scan. Counts actual decompressed bytes across opened parts. */
public final class ReadLimits {
    public final int columns, cellChars, recordBytes, entries;
    public final long expandedBytes, tempBytes;
    public ReadLimits(int columns, int cellChars, int recordBytes, int entries, long expandedBytes, long tempBytes) {
        if (columns<1 || columns>1048576 || cellChars<1 || recordBytes<1 || entries<1
                || expandedBytes<1 || tempBytes<0) throw new IllegalArgumentException("Invalid read limits");
        this.columns=columns;
        this.cellChars=cellChars;
        this.recordBytes=recordBytes;
        this.entries=entries;
        this.expandedBytes=expandedBytes;
        this.tempBytes=tempBytes;
    }
    public static ReadLimits defaults() {
        return new ReadLimits(16384,1048576,16<<20,65536,64L<<30,16L<<30);
    }
}
