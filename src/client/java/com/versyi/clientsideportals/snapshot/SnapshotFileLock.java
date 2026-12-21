package com.versyi.clientsideportals.snapshot;

import java.io.IOException;
import java.nio.channels.FileChannel;
import java.nio.channels.FileLock;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.concurrent.locks.ReentrantLock;

/** Coordinates snapshot replacements across client threads and JVMs. */
final class SnapshotFileLock implements AutoCloseable {
    private static final ReentrantLock PROCESS_LOCK = new ReentrantLock();

    private final FileChannel channel;
    private final FileLock fileLock;

    private SnapshotFileLock(FileChannel channel, FileLock fileLock) {
        this.channel = channel;
        this.fileLock = fileLock;
    }

    static SnapshotFileLock acquire(Path target) throws IOException {
        PROCESS_LOCK.lock();
        FileChannel channel = null;
        try {
            Path normalized = target.toAbsolutePath().normalize();
            Path parent = normalized.getParent();
            if (parent == null) throw new IOException("Snapshot lock target has no parent directory");
            Path lockPath = parent.resolve(normalized.getFileName().toString() + ".lock");
            channel = FileChannel.open(lockPath, StandardOpenOption.CREATE, StandardOpenOption.WRITE,
                    LinkOption.NOFOLLOW_LINKS);
            return new SnapshotFileLock(channel, channel.lock());
        } catch (IOException | RuntimeException | Error failure) {
            if (channel != null) {
                try {
                    channel.close();
                } catch (IOException closeFailure) {
                    failure.addSuppressed(closeFailure);
                }
            }
            PROCESS_LOCK.unlock();
            throw failure;
        }
    }

    @Override
    public void close() throws IOException {
        try {
            fileLock.release();
        } finally {
            try {
                channel.close();
            } finally {
                PROCESS_LOCK.unlock();
            }
        }
    }
}