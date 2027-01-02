package com.irummate.global.logging;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.UnsynchronizedAppenderBase;
import tools.jackson.databind.json.JsonMapper;

import java.io.IOException;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import java.util.regex.Pattern;

/** 요청 스레드는 작은 스냅샷만 전달한다. 메시지, 인자, 예외 객체는 큐에 넣지 않는다. */
public final class OperationalAppender extends UnsynchronizedAppenderBase<ILoggingEvent> {
    private static final Pattern CLASS = Pattern.compile("[\\w.$]{1,160}");
    private static final long LIMIT = 16L * 1024 * 1024;
    private final ArrayBlockingQueue<Row> important = new ArrayBlockingQueue<>(512);
    private final ArrayBlockingQueue<Row> summaries = new ArrayBlockingQueue<>(256);
    private final Semaphore available = new Semaphore(0);
    private final Losses losses = new Losses();
    private final JsonMapper json = JsonMapper.builder().build();

    private Path file;
    private String environment;
    private String build;
    private Thread worker;
    private volatile boolean closing;

    public void setDirectory(String directory) { file = Path.of(directory, "events.jsonl"); }
    public void setEnvironment(String environment) { this.environment = environment; }
    public void setBuild(String build) { this.build = build; }

    private record Row(long time, String id, Operations.Entry entry) {}

    @Override
    public void start() {
        if (isStarted()) return;
        closing = false;
        worker = Thread.ofPlatform().daemon().name("operations-log").start(this::drain);
        super.start();
        offer(new Row(System.currentTimeMillis(), null, new Operations.Entry("start", Map.of(), true)));
    }

    @Override
    protected void append(ILoggingEvent event) {
        Operations.Entry entry;
        Object[] args = event.getArgumentArray();
        if (args != null && args.length == 1 && args[0] instanceof Operations.Entry structured) {
            entry = structured;
        } else {
            if (!event.getLevel().isGreaterOrEqual(Level.WARN)) return;
            Map<String, Object> fields = new LinkedHashMap<>();
            fields.put("level", event.getLevel().toString());
            String logger = event.getLoggerName();
            if (logger != null && CLASS.matcher(logger).matches()) fields.put("logger", logger);
            var cause = event.getThrowableProxy();
            if (cause != null && CLASS.matcher(cause.getClassName()).matches())
                fields.put("exception", cause.getClassName());
            entry = new Operations.Entry("diagnostic", fields, true);
        }
        String id = event.getMDCPropertyMap().get("requestId");
        offer(new Row(event.getTimeStamp(), RequestLog.validId(id) ? id : null, entry));
    }

    private void offer(Row row) {
        boolean priority = row.entry.important();
        if (!priority && (important.size() >= 384 || diskPressure)) {
            losses.add("reduced");
        } else if ((priority ? important : summaries).offer(row)) {
            available.release();
        } else {
            losses.add(priority ? "importantFull" : "summaryFull");
        }
    }

    @Override
    public void stop() {
        if (!isStarted()) return;
        super.stop();
        closing = true;
        available.release();
        try {
            worker.join(2000);
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
        }
    }

    // 다음 상태는 기록 스레드만 변경한다.
    private OutputStream stream;
    private LocalDate day;
    private long bytes;
    private long lastWarning;
    private long lastWrite;
    private int peak;
    private volatile boolean diskPressure;

    private void drain() {
        long checkAt = 0;
        long nextReport = 0;
        try {
            while (!closing || !important.isEmpty() || !summaries.isEmpty()) {
                long now = System.currentTimeMillis();
                if (now >= checkAt) {
                    diskPressure = Files.exists(file.resolveSibling(".reduce"));
                    checkAt = now + 30_000;
                }
                boolean hasRow = available.tryAcquire(1, TimeUnit.SECONDS);
                Row row = null;
                if (hasRow) {
                    peak = Math.max(peak, important.size() + summaries.size());
                    row = important.poll();
                    if (row == null) row = summaries.poll();
                }
                try {
                    if (row != null) {
                        write(row);
                        row = null;
                    }
                    if (losses.pending() && (closing || now >= nextReport)) {
                        reportLoss();
                        nextReport = now + 60_000;
                    }
                } catch (IOException | RuntimeException failed) {
                    closeFile();
                    if (row != null) losses.add("writeFailed");
                    warn();
                    if (!closing) Thread.sleep(1000);
                }
            }
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
        } finally {
            closeFile();
        }
    }

    private void reportLoss() throws IOException {
        warn();
        var snapshot = losses.snapshot();
        write(new Row(System.currentTimeMillis(), null, new Operations.Entry("log_loss", snapshot, true)));
        losses.acknowledge(snapshot);
    }

    private void warn() {
        long now = System.currentTimeMillis();
        if (now - lastWarning >= 60_000) {
            System.err.println("Operational logging degraded. Check disk, permissions and log_loss.");
            lastWarning = now;
        }
    }

    private void write(Row row) throws IOException {
        Instant time = Instant.ofEpochMilli(row.time);
        var data = new LinkedHashMap<String, Object>();
        data.put("ts", time.toString());
        data.put("env", environment);
        data.put("build", build);
        if (row.id != null) data.put("requestId", row.id);
        data.put("event", row.entry.name());
        if ("minute".equals(row.entry.name())) {
            data.put("peakQueued", peak);
            data.put("lastWriteMs", lastWrite);
            peak = 0;
        }
        data.putAll(row.entry.fields());
        byte[] line = json.writeValueAsBytes(data);
        if (line.length + 1 > (row.entry.important() ? 2048 : 1024)) {
            losses.add("oversize");
            return;
        }
        LocalDate today = LocalDate.now(ZoneOffset.UTC);
        if (stream == null) {
            bytes = Files.exists(file) ? Files.size(file) : 0;
            day = bytes > 0 ? Files.getLastModifiedTime(file).toInstant().atZone(ZoneOffset.UTC).toLocalDate() : today;
        }
        if (bytes > 0 && (!day.equals(today) || bytes + line.length + 1 > LIMIT)) {
            closeFile();
            Files.move(file, file.resolveSibling("events-" + day + "-" + UUID.randomUUID() + ".jsonl"));
            day = today;
            bytes = 0;
        }
        if (stream == null) {
            stream = Files.newOutputStream(file, StandardOpenOption.CREATE, StandardOpenOption.APPEND,
                    java.nio.file.LinkOption.NOFOLLOW_LINKS);
        }
        byte[] record = java.util.Arrays.copyOf(line, line.length + 1);
        record[line.length] = '\n';
        stream.write(record);
        bytes += line.length + 1;
        lastWrite = System.currentTimeMillis();
    }

    private void closeFile() {
        if (stream == null) return;
        try { stream.close(); } catch (IOException failed) { warn(); }
        stream = null;
    }

    static final class Losses {
        private final Map<String, Long> counts = new LinkedHashMap<>();
        private long first;
        private long last;

        synchronized void add(String reason) {
            last = System.currentTimeMillis();
            if (counts.isEmpty()) first = last;
            counts.merge(reason, 1L, Long::sum);
        }

        synchronized boolean pending() { return !counts.isEmpty(); }

        synchronized Map<String, Object> snapshot() {
            Map<String, Object> snapshot = new LinkedHashMap<>(counts);
            snapshot.put("firstMs", first);
            snapshot.put("lastMs", last);
            return snapshot;
        }

        synchronized void acknowledge(Map<String, Object> snapshot) {
            counts.replaceAll((key, value) -> value - (long) snapshot.getOrDefault(key, 0L));
            counts.values().removeIf(count -> count == 0);
            if (!counts.isEmpty()) first = (long) snapshot.get("lastMs");
        }
    }
}
