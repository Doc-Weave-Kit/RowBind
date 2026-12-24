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
    private final ByteBuffer record = ByteBuffer.allocate(RECORD_BYTES);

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
        byte[] bytes = value.getBytes(StandardCharsets.UTF_8);
        record.clear();
        if (maxBytes - data.size - index.size < RECORD_BYTES+(long)bytes.length)
            throw new IOException("Shared string temporary storage limit exceeded");
        record.putLong(data.size).putInt(bytes.length);
        index.append(record.array());
        data.append(bytes);
    }

    /** Logical payload and offset bytes, including buffered writes. */
    public long logicalBytes() { return data.size + index.size; }

    public String get(int id) throws IOException {
        record.clear();
        index.read((long) id * RECORD_BYTES, record);
        record.flip();
        long offset = record.getLong();
        ByteBuffer bytes = ByteBuffer.allocate(record.getInt());
        data.read(offset, bytes);
        return new String(bytes.array(), StandardCharsets.UTF_8);
    }

    @Override public void close() throws IOException {
        try (Spool values = data; Spool offsets = index) { /* discard unflushed data */ }
    }

    private static final class Spool implements Closeable {
        private final ByteBuffer buffer = ByteBuffer.allocate(65536);
        private final FileChannel channel;
        private long size;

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

        void append(byte[] bytes) throws IOException {
            int pos = 0;
            while (pos < bytes.length) {
                if (!buffer.hasRemaining()) flush();
                int n = Math.min(buffer.remaining(), bytes.length - pos);
                buffer.put(bytes, pos, n);
                pos += n;
            }
            size += bytes.length;
        }

        void read(long offset, ByteBuffer target) throws IOException {
            if (offset + target.remaining() > size - buffer.position()) flush();
            while (target.hasRemaining()) {
                int n = channel.read(target, offset);
                if (n <= 0) throw new EOFException("Truncated shared string store");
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
