package vn.flinters.aggregator.service;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.util.Arrays;

/**
 * Reads line-aligned slices from a shared {@link FileChannel} using thread-safe positional
 * {@code pread} calls ({@link FileChannel#read(ByteBuffer, long)}) into a small reusable
 * heap {@code byte[]} buffer, avoiding {@code mmap} so process RSS remains minimal.
 * <p>
 * Ownership invariant for slice {@code [rawStart, rawEnd)}: a line belongs to this slice
 * if and only if its first byte offset {@code p} satisfies {@code rawStart <= p < rawEnd}.
 */
final class ChannelSliceReader {

    static final int DEFAULT_BUFFER_SIZE = 128 * 1024;

    private final FileChannel channel;
    private final long fileSize;
    private final int maxReadChunkBytes;
    private byte[] buf;
    private long bufFileOffset;
    private long stopFileOffset;
    private int pos;
    private int limit;
    private boolean eof;
    private int lineStart;
    private int lineEnd;

    ChannelSliceReader(FileChannel channel, long fileSize, int initialBufferSize) {
        if (initialBufferSize <= 0) {
            throw new IllegalArgumentException("initialBufferSize must be positive");
        }
        this.channel = channel;
        this.fileSize = fileSize;
        this.maxReadChunkBytes = Math.min(initialBufferSize, DEFAULT_BUFFER_SIZE);
        this.buf = new byte[initialBufferSize];
    }

    void reset(long rawStart, long rawEnd, boolean alignedStart) throws IOException {
        this.stopFileOffset = rawEnd;
        if (alignedStart) {
            this.bufFileOffset = rawStart;
            this.pos = 0;
            this.limit = 0;
            this.eof = (rawStart >= fileSize);
        } else {
            this.bufFileOffset = rawStart - 1;
            this.pos = 0;
            this.limit = 0;
            this.eof = (rawStart - 1 >= fileSize);
            seekAfterFirstNewline();
        }
    }

    byte[] buffer() {
        return buf;
    }

    int lineStart() {
        return lineStart;
    }

    int lineEnd() {
        return lineEnd;
    }

    long nextLineFileOffset() {
        return bufFileOffset + pos;
    }

    boolean nextLine() throws IOException {
        if (bufFileOffset + pos >= stopFileOffset) {
            return false;
        }

        int scanFrom = pos;
        while (true) {
            byte[] currentBuf = this.buf;
            int currentLimit = this.limit;
            for (int i = scanFrom; i < currentLimit; i++) {
                if (currentBuf[i] == '\n') {
                    lineStart = pos;
                    lineEnd = (i > pos && currentBuf[i - 1] == '\r') ? (i - 1) : i;
                    pos = i + 1;
                    return true;
                }
            }

            if (eof) {
                if (pos < currentLimit) {
                    lineStart = pos;
                    lineEnd = (currentLimit > pos && currentBuf[currentLimit - 1] == '\r')
                            ? (currentLimit - 1)
                            : currentLimit;
                    pos = currentLimit;
                    return true;
                }
                return false;
            }

            int unread = currentLimit - pos;
            refill(unread);
            scanFrom = unread;
        }
    }

    private void seekAfterFirstNewline() throws IOException {
        while (true) {
            byte[] currentBuf = this.buf;
            int currentLimit = this.limit;
            for (int i = 0; i < currentLimit; i++) {
                if (currentBuf[i] == '\n') {
                    pos = i + 1;
                    return;
                }
            }

            if (eof) {
                pos = currentLimit;
                return;
            }

            bufFileOffset += currentLimit;
            pos = 0;
            limit = 0;
            refill(0);
        }
    }

    private void refill(int unread) throws IOException {
        if (pos > 0) {
            if (unread > 0) {
                System.arraycopy(buf, pos, buf, 0, unread);
            }
            bufFileOffset += pos;
        } else if (unread == buf.length) {
            buf = Arrays.copyOf(buf, Math.max(16, buf.length << 1));
        }

        pos = 0;
        limit = unread;

        long readOffset = bufFileOffset + limit;
        if (readOffset >= fileSize) {
            eof = true;
            return;
        }

        int maxToRead = (int) Math.min(
                maxReadChunkBytes,
                Math.min((long) buf.length - limit, fileSize - readOffset)
        );
        ByteBuffer dst = ByteBuffer.wrap(buf, limit, maxToRead);
        int bytesRead = channel.read(dst, readOffset);
        if (bytesRead <= 0) {
            eof = true;
        } else {
            limit += bytesRead;
            if (bufFileOffset + limit >= fileSize) {
                eof = true;
            }
        }
    }
}
