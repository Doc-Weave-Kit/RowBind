package io.github.chrislee0.rowbind.internal.storage;

import java.io.Closeable;
import java.io.EOFException;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;

/** Fixed-size disk index plus variable-length UTF-8 payload. */
public final class StringStore implements Closeable {
    private static final int RECORD_BYTES = 12;
    private final Spool data;
    private final Runnable check;
    private final long maxBytes;
    private final Spool index;
    private final ByteBuffer record = ByteBuffer.allocate(RECORD_BYTES+8);
    private final java.nio.charset.CharsetEncoder encoder = StandardCharsets.UTF_8.newEncoder()
            .onMalformedInput(java.nio.charset.CodingErrorAction.REPLACE);
    private final java.nio.CharBuffer chars = java.nio.CharBuffer.allocate(256);
    private final ByteBuffer encoded = ByteBuffer.allocate(768);
    private ByteBuffer scratch = ByteBuffer.allocate(256);

    public StringStore(Runnable check, long maxBytes) throws IOException {
        this.check = check;
        this.maxBytes = maxBytes;
        data = new Spool();
        try {
            index = new Spool();
        } catch (IOException | RuntimeException e) {
            try { data.close(); } catch (IOException cleanup) { e.addSuppressed(cleanup); }
            throw e;
        }
    }

    public void add(String value) throws IOException {
        check.run();
        byte[] bytes;
        int length;
        if (value.length() <= chars.capacity()) {
            chars.clear();
            chars.put(value).flip();
            encoded.clear();
            encoder.reset();
            if (!encoder.encode(chars,encoded,true).isUnderflow() || !encoder.flush(encoded).isUnderflow())
                throw new IOException("UTF-8 encoding failed");
            bytes = encoded.array();
            length = encoded.position();
        } else {
            bytes = value.getBytes(StandardCharsets.UTF_8);
            length = bytes.length;
        }
        record.clear();
        if (maxBytes - data.size - index.size < RECORD_BYTES+(long)length)
            throw new IOException("Shared string temporary storage limit exceeded");
        // Next record's offset gives encoded byte length. Store character length
        // instead, so unmapped references can enforce row limits without decoding.
        record.putLong(data.size).putInt(value.length());
        index.append(record.array(),RECORD_BYTES);
        data.append(bytes,length);
    }

    /** Logical payload and offset bytes, including buffered writes. */
    public long logicalBytes() { return data.size + index.size; }

    private void lookup(int id,boolean payload) throws IOException {
        long position = (long)id * RECORD_BYTES;
        if (id < 0 || position >= index.size) throw new IOException("Invalid shared string index " + id);
        record.clear();
        if (!payload || position+RECORD_BYTES == index.size) record.limit(RECORD_BYTES);
        index.read(position,record);
        record.flip();
    }

    public int length(int id) throws IOException {
        lookup(id,false);
        return record.getInt(8);
    }

    public String get(int id) throws IOException {
        lookup(id,true);
        long offset = record.getLong(0);
        long end = record.limit() == RECORD_BYTES ? data.size : record.getLong(RECORD_BYTES);
        int size = Math.toIntExact(end-offset);
        if (size > scratch.capacity() && size <= 8192)
            scratch = ByteBuffer.allocate(Math.max(size,scratch.capacity()*2));
        ByteBuffer bytes = size <= scratch.capacity() ? scratch : ByteBuffer.allocate(size);
        bytes.clear();
        bytes.limit(size);
        data.read(offset,bytes);
        return new String(bytes.array(),0,size,StandardCharsets.UTF_8);
    }

    @Override public void close() throws IOException {
        try (Spool values = data; Spool offsets = index) { /* discard unflushed data */ }
    }

    private static final class Spool implements Closeable {
        private final ByteBuffer buffer = ByteBuffer.allocate(65536);
        private final FileChannel channel;
        private long size;
        private ByteBuffer page;
        private long base = -1;

        Spool() throws IOException {
            Path file = Files.createTempFile("rowbind-", ".tmp");
            try {
                channel = FileChannel.open(file, StandardOpenOption.READ, StandardOpenOption.WRITE,
                        StandardOpenOption.DELETE_ON_CLOSE);
            } catch (IOException | RuntimeException e) {
                Files.deleteIfExists(file);
                throw e;
            }
        }

        void append(byte[] bytes,int length) throws IOException {
            int pos = 0;
            while (pos < length) {
                if (!buffer.hasRemaining()) flush();
                int n = Math.min(buffer.remaining(), length - pos);
                buffer.put(bytes, pos, n);
                pos += n;
            }
            size += length;
        }

        void read(long offset, ByteBuffer target) throws IOException {
            if (offset < 0 || offset > size-target.remaining()) throw new EOFException("Invalid spool range");
            long persisted = size-buffer.position();
            while (target.hasRemaining()) {
                if (offset >= persisted) {
                    target.put(buffer.array(),(int)(offset-persisted),target.remaining());
                    return;
                }
                if (page == null || offset < base || offset >= base+page.limit()) {
                    if (page == null) page = ByteBuffer.allocate(8192);
                    page.clear();
                    page.limit((int)Math.min(page.capacity(),persisted-offset));
                    base = offset;
                    while (page.hasRemaining()) {
                        int n = channel.read(page,base+page.position());
                        if (n <= 0) throw new EOFException("Truncated shared string store");
                    }
                    page.flip();
                }
                int pos = (int)(offset-base);
                int n = Math.min(target.remaining(),page.limit()-pos);
                target.put(page.array(),pos,n);
                offset += n;
            }
        }

        private void flush() throws IOException {
            buffer.flip();
            while (buffer.hasRemaining()) if (channel.write(buffer) <= 0) throw new IOException("Spool stalled");
            buffer.clear();
        }

        @Override public void close() throws IOException {
            // The files are disposable, so pending writes can be discarded.
            channel.close();
        }
    }
}
