package com.versyi.clientsideportals.snapshot;

/** A short, single-threaded scheduling window for one new login. No world I/O. */
final class JoinPreviewWindow {
    private static final long DURATION = 20;
    private static final long SCAN_INTERVAL = 4;
    private static final int MAX_SCANS = 4;

    private Object connection;
    private Object level;
    private long opened, nextScan;
    private int scans;
    private boolean positioned;

    void open(Object connection, Object level, long tick) {
        clear();
        if (connection == null || level == null) return;
        this.connection = connection;
        this.level = level;
        opened = tick;
        nextScan = tick;
    }

    boolean acceptInitialPosition(Object connection, Object level, long tick) {
        if (!current(connection, level, tick) || positioned) return false;
        positioned = true;
        return true;
    }

    boolean scansExhausted() {
        return scans >= MAX_SCANS;
    }

    boolean claimScan(Object connection, Object level, long tick) {
        if (!current(connection, level, tick) || !positioned || scans >= MAX_SCANS || tick < nextScan)
            return false;
        scans++;
        nextScan = tick + SCAN_INTERVAL;
        return true;
    }

    boolean current(Object connection, Object level, long tick) {
        return this.connection != null && this.connection == connection && this.level == level
                && tick >= opened && tick - opened < DURATION;
    }

    void clear() {
        connection = null;
        level = null;
        opened = nextScan = 0;
        scans = 0;
        positioned = false;
    }
}
