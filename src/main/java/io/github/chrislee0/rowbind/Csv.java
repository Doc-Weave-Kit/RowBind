package io.github.chrislee0.rowbind;

import java.io.IOException;
import java.io.InputStreamReader;
import java.io.Reader;
import java.nio.charset.Charset;
import java.nio.file.Files;
import java.nio.file.Path;

final class Csv implements RowSource {
    private enum State { START, TEXT, QUOTED, AFTER_QUOTE }

    private final RowScan<?> sink;
    private StringBuilder field = new StringBuilder();
    private final char[] scalar = new char[64];
    private State state = State.START;
    private long record = 1;
    private int column;
    private boolean afterCR;

    private final Reader in;
    private final char[] buffer = new char[32768];
    private int i, n, length;
    private long recordLength;
    private boolean first = true, eof;
    Csv(Path file, Charset charset, RowScan<?> sink) throws IOException {
        this.sink = sink;
        this.in = new InputStreamReader(Files.newInputStream(file), charset.newDecoder());
    }
    @Override public void close() throws IOException { in.close(); }

    @Override public long next(RowScan<?> scan) throws IOException {
        if (eof) return -1;
        while (true) {
            if (i == n) {
                sink.checkpoint();
                n = in.read(buffer);
                if (n < 0) break;
                if (n == 0) throw error("Reader made no progress");
                i = first && buffer[0] == '\ufeff' ? 1 : 0;
                first = false;
            }
            while (i < n) {
                if (afterCR) {
                    afterCR = false;
                    if (buffer[i] == '\n') {
                        i++;
                        continue;
                    }
                }
                if (state == State.START || state == State.TEXT) {
                    int start = i;
                    while (i < n && buffer[i] != ',' && buffer[i] != '\r'
                            && buffer[i] != '\n' && buffer[i] != '"') i++;
                    if (i > start) {
                        if (i < n && buffer[i] != '"' && state == State.START) {
                            // Common case: a complete unquoted field, no intermediate copy.
                            count(i-start);
                            if (!sink.wants(column)) sink.markNonempty();
                            else if (!sink.slice(column,buffer,start,i-start))
                                sink.put(column,new String(buffer,start,i-start));
                            if (delimiter(buffer[i++])) return record++;
                            continue;
                        }
                        append(buffer, start, i);
                        state = State.TEXT;
                    }
                    if (i == n) break;
                }
                if (state == State.QUOTED) {
                    int start = i;
                    while (i < n && buffer[i] != '"') i++;
                    append(buffer, start, i);
                    if (i == n) break;
                    i++;
                    state = State.AFTER_QUOTE;
                    continue;
                }
                char c = buffer[i++];
                if (c == '"') {
                    if (state == State.TEXT) throw error("Quote in unquoted field");
                    if (state == State.AFTER_QUOTE) {
                        count(1);
                        if (sink.wants(column)) field.append('"');
                        else sink.markNonempty();
                    }
                    state = State.QUOTED;
                } else {
                    if (c != ',' && c != '\r' && c != '\n') throw error("Text after closing quote");
                    finishField();
                    if (delimiter(c)) return record++;
                }
            }
        }
        eof = true;
        if (state == State.QUOTED) throw error("Unclosed quote");
        if (state != State.START || column != 0) {
            finishField();
            return record++;
        }
        return -1;
    }

    private void count(int chars) throws IOException {
        if (chars > sink.limits.cellChars - length) throw error("Cell limit exceeded");
        length += chars;
        if ((recordLength += chars) > sink.limits.recordBytes) throw error("Record limit exceeded");
    }

    private void append(char[] buffer, int start, int end) throws IOException {
        count(end-start);
        if (start == end) return;
        if (sink.wants(column)) field.append(buffer, start, end - start);
        else sink.markNonempty();
    }

    private void finishField() throws IOException {
        if (sink.wants(column)) {
            boolean candidate = field.length() > 0 && field.length() <= scalar.length && sink.mode(column) > RowBuffer.TEXT;
            if (candidate) field.getChars(0,field.length(),scalar,0);
            if (!candidate || !sink.slice(column,scalar,0,field.length())) sink.put(column,field.toString());
        }
        if (field.capacity() > 65536) field = new StringBuilder();
        else field.setLength(0);
    }

    private boolean delimiter(char c) throws IOException {
        length = 0;
        state = State.START;
        if (c == ',') {
            if (++column >= sink.limits.columns) throw error("Column limit exceeded");
            if ((column & 63) == 0) sink.checkpoint();
            return false;
        }
        column = 0;
        afterCR = c == '\r';
        recordLength = 0;
        return true;
    }

    private IOException error(String message) {
        return new IOException("CSV record " + record + ", field " + (column + 1) + ": " + message);
    }
}
