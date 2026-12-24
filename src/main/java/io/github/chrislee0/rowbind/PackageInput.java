package io.github.chrislee0.rowbind;

import java.io.*;
import java.nio.file.Path;
import java.util.zip.*;

/** Bound actual inflation, even when the central directory is inaccurate. */
final class PackageInput extends ZipFile {
    final RowScan<?> scan;
    private long remaining;

    PackageInput(Path file, RowScan<?> scan) throws IOException {
        super(file.toFile());
        this.scan = scan;
        remaining = scan.limits.expandedBytes;
    }

    @Override public InputStream getInputStream(ZipEntry entry) throws IOException {
        return new FilterInputStream(super.getInputStream(entry)) {
            private void account(int bytes) throws IOException {
                if (bytes > 0 && (remaining -= bytes) < 0) throw new IOException("ZIP expansion limit exceeded");
            }
            @Override public int read() throws IOException {
                scan.checkpoint();
                int b = in.read();
                if (b >= 0) account(1);
                return b;
            }
            @Override public int read(byte[] b,int off,int len) throws IOException {
                scan.checkpoint();
                int n = in.read(b,off,Math.min(len,32768));
                account(n);
                return n;
            }
        };
    }
}
