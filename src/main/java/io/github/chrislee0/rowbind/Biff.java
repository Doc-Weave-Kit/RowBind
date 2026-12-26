package io.github.chrislee0.rowbind;

import java.io.Closeable;
import java.io.EOFException;
import java.io.IOException;
import java.io.InputStream;
import java.util.zip.ZipEntry;

/** Streaming MS-XLSB record cursor. No allocation based on the size of an unknown record. */
final class Biff implements Closeable {
    private final InputStream input;
    private final byte[] buffer = new byte[32768];
    private char[] text = new char[128];
    private final ReadLimits limits;
    private int pos;
    private int end;
    private int remaining;
    private int type;

    Biff(PackageInput zip, String path) throws IOException {
        limits = zip.scan.limits;
        ZipEntry entry = zip.getEntry(path);
        if (entry == null) throw new IOException("Missing XLSB part: " + path);
        input = zip.getInputStream(entry);
    }

    /** Skip the unconsumed suffix (styles, phonetics, etc.) and read the next record header. */
    int next() throws IOException {
        skip(remaining);
        if (pos == end && !fill()) return -1;
        type = varint(2);
        remaining = varint(4);
        if (remaining > limits.recordBytes) throw new IOException("XLSB record limit exceeded");
        return type;
    }

    private int varint(int limit) throws IOException {
        int value = 0;
        for (int i = 0; i < limit; i++) {
            int b = raw();
            value |= (b & 127) << (i * 7);
            if (b < 128) return value;
        }
        throw new IOException("Invalid XLSB record header");
    }

    private boolean fill() throws IOException {
        pos = 0;
        end = input.read(buffer);
        if (end > 0) return true;
        end = 0;
        return false;
    }

    private int raw() throws IOException {
        if (pos == end && !fill()) throw new EOFException("Truncated XLSB record " + type);
        return buffer[pos++] & 255;
    }

    private void require(int size) throws IOException {
        if (size < 0 || size > remaining) throw new IOException("Invalid XLSB record length for type " + type);
        remaining -= size;
    }

    void skip(int size) throws IOException {
        require(size);
        while (size > 0) {
            if (pos == end && !fill()) throw new EOFException("Truncated XLSB record " + type);
            int n = Math.min(size, end - pos);
            pos += n;
            size -= n;
        }
    }

    int u8() throws IOException {
        require(1);
        return raw();
    }

    int i32() throws IOException {
        require(4);
        return raw() | raw() << 8 | raw() << 16 | raw() << 24;
    }

    double real() throws IOException {
        return Double.longBitsToDouble((i32() & 0xffffffffL) | ((long) i32() << 32));
    }

    String wide() throws IOException {
        return wide(i32());
    }

    private int stringBytes(int chars) throws IOException {
        if (chars < 0 || chars > 65535 || chars > limits.cellChars) throw new IOException("Invalid XLSB string length " + chars);
        return chars * 2;
    }

    boolean skipWide() throws IOException {
        int bytes = stringBytes(i32());
        skip(bytes);
        return bytes != 0;
    }

    String wide(int chars) throws IOException {
        require(stringBytes(chars));
        // Never retain a rare large field for the rest of a workbook.
        if (text.length < chars && chars <= 8192) text = new char[Math.max(chars,Math.min(8192,text.length*2))];
        char[] target = chars <= text.length ? text : new char[chars];
        int i = 0;
        while (i < chars) {
            int stop = i + Math.min(chars-i,(end-pos)/2);
            if (stop == i) target[i++] = (char)(raw() | raw() << 8);
            else while (i < stop) {
                target[i++] = (char)((buffer[pos] & 255) | buffer[pos+1] << 8);
                pos += 2;
            }
        }
        return new String(target,0,chars);
    }

    String rich() throws IOException {
        skip(1);
        return wide();
    }

    void formulaTail() throws IOException {
        skip(2); // GrbitFmla
        int tokens = i32();
        if (tokens <= 0) throw new IOException("Missing XLSB formula tokens");
        skip(tokens);
        if (i32() != remaining) throw new IOException("Invalid XLSB formula extra data");
        skip(remaining);
    }

    @Override public void close() throws IOException {
        input.close();
    }
}
