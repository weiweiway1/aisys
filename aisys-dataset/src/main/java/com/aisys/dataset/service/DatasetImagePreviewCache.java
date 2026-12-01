package com.aisys.dataset.service;

import java.io.EOFException;
import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;

/** 单个版本的本地图片缓存。写入完成后，预览请求按偏移量并发读取。 */
final class DatasetImagePreviewCache implements AutoCloseable {
    private static final long MAX_BYTES = 128L * 1024 * 1024;
    private static final int MAX_IMAGE_BYTES = 32 * 1024 * 1024;

    private volatile FileChannel file;
    private long bytesWritten;
    private boolean closed;

    record Image(long offset, int length, String contentType) {}

    boolean canStore(long length) {
        return length > 0 && length <= MAX_IMAGE_BYTES && length <= MAX_BYTES - bytesWritten;
    }

    Image store(InputStream input, int length, String contentType) throws IOException {
        FileChannel channel = open();
        channel.position(bytesWritten);
        byte[] buffer = new byte[8192];
        int remaining = length;
        while (remaining > 0) {
            int count = input.readNBytes(buffer, 0, Math.min(remaining, buffer.length));
            if (count == 0) throw new EOFException("Incomplete image entry");
            ByteBuffer data = ByteBuffer.wrap(buffer, 0, count);
            while (data.hasRemaining()) channel.write(data);
            remaining -= count;
        }
        if (input.read() != -1) throw new IOException("Image entry exceeds declared size");
        Image image = new Image(bytesWritten, length, contentType);
        bytesWritten += length;
        return image;
    }

    byte[] read(Image image) throws IOException {
        ByteBuffer data = ByteBuffer.allocate(image.length());
        while (data.hasRemaining()) {
            if (file.read(data, image.offset() + data.position()) < 0) {
                throw new EOFException("Incomplete cached image");
            }
        }
        return data.array();
    }

    private synchronized FileChannel open() throws IOException {
        if (closed) throw new IOException("Image cache is closed");
        if (file == null) {
            Path path = Files.createTempFile("ds-preview-images-", ".bin");
            try {
                file = FileChannel.open(path, StandardOpenOption.READ, StandardOpenOption.WRITE,
                        StandardOpenOption.DELETE_ON_CLOSE);
            } catch (IOException e) {
                Files.deleteIfExists(path);
                throw e;
            }
        }
        return file;
    }

    @Override
    public synchronized void close() throws IOException {
        closed = true;
        if (file != null) file.close();
    }
}
