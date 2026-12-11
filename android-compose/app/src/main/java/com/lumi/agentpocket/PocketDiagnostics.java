package com.lumi.agentpocket;

import android.content.Context;

import java.io.BufferedReader;
import java.io.File;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/** Opt-in, size-bounded diagnostics for network and UI events. Call on a worker thread. */
public final class PocketDiagnostics {
    private static final int SEGMENT_BYTES = 32 * 1024;
    private static final long MAX_DURATION_MS = 24 * 60 * 60 * 1000L;
    private static final String HEADER = "timestamp_ms\tcategory\taction\troute\tphase\tduration_ms\thttp_status\tcode\n";

    private static final Set<String> CATEGORIES = values("network", "http", "relay", "sse", "stream", "upload",
            "transfer", "ui", "connection", "app", "other");
    private static final Set<String> ACTIONS = values("request", "health", "pair", "connect", "disconnect", "reconnect",
            "sessions", "session_list", "history", "session_history", "messages", "send", "receipt", "stream", "sse", "upload", "download",
            "sync", "update", "timeline", "attachment", "upload_init", "upload_status", "upload_chunk", "upload_finish",
            "settings", "connection_settings", "diagnostics", "export", "recording", "chat", "session_open", "composer", "other");
    private static final Set<String> ROUTES = values("none", "auto", "relay", "direct_mtls", "lan", "local", "other");
    private static final Set<String> PHASES = values("start", "success", "failure", "failed", "error", "timeout", "retry", "cancel",
            "open", "opened", "close", "closed", "enabled", "disabled", "resolve", "connect", "tls", "write", "read", "response", "end",
            "fallback", "headers", "connected", "disconnected", "resume", "reset", "other");
    private static final Set<String> CODES = values("NONE", "OTHER", "OK", "DNS", "DNS_FAILURE", "UNKNOWN_HOST",
            "CONNECT", "CONNECT_ERROR", "CONNECT_TIMEOUT", "READ_TIMEOUT", "WRITE_TIMEOUT", "TIMEOUT", "TLS", "TLS_ERROR",
            "TLS_HANDSHAKE", "TLS_FAILURE", "NETWORK_IO", "IO", "IO_ERROR", "NETWORK_ERROR", "CANCELLED", "CANCELED", "EOF",
            "BAD_RESPONSE", "HTTP_ERROR", "NO_ENDPOINT", "AUTH_REQUIRED", "FORBIDDEN", "UNAUTHORIZED", "INVALID_SIGNATURE",
            "RELAY_AUTH", "RELAY_SIGNATURE", "RELAY_PAIR", "RELAY_ROUTE", "RELAY_LIMIT", "RELAY_REQUEST", "RELAY_BODY",
            "RELAY_JSON", "RELAY_BUSY", "RELAY_TIMEOUT", "RELAY_DISCONNECTED", "RELAY_DOWNLOAD_HEADERS",
            "NODE_OFFLINE", "GATEWAY_UNAVAILABLE",
            "SESSION_WRITES_HELD", "CURSOR_EXPIRED", "OP_NOT_FOUND", "OP_PENDING", "UPLOAD_EXPIRED", "UPLOAD_OFFSET",
            "UPLOAD_OFFSET_MISMATCH", "UPLOAD_INCOMPLETE", "UPLOAD_NOT_FOUND", "UPLOAD_CONFLICT", "UPLOAD_DIGEST",
            "UPLOAD_BUSY", "UPLOAD_STAGING_LOST", "UPLOAD_CHECKSUM", "ATTACHMENT_TOO_LARGE", "ATTACHMENT_NOT_FOUND",
            "ATTACHMENT_NAME_REQUIRED", "INVALID_ATTACHMENT_NAME", "ATTACHMENT_QUOTA_FULL", "EXPORT_FAILED");

    private PocketDiagnostics() {}

    public static synchronized boolean isEnabled(Context context) {
        return Files.isRegularFile(new Store(context).enabled);
    }

    public static synchronized void setEnabled(Context context, boolean enabled) throws IOException {
        Store store = new Store(context);
        if (enabled) {
            Files.createDirectories(store.directory);
            try (OutputStream ignored = Files.newOutputStream(store.enabled, StandardOpenOption.CREATE, StandardOpenOption.APPEND)) {
                // The file's presence stores the opt-in choice.
            }
        } else {
            Files.deleteIfExists(store.enabled);
        }
    }

    public static synchronized void record(Context context, String category, String action, String route,
                                           String phase, long durationMs, int status, String code) {
        try {
            Store store = new Store(context);
            if (!Files.isRegularFile(store.enabled)) return;

            Event event = new Event(System.currentTimeMillis(), allowed(CATEGORIES, category, "other"),
                    allowedAction(action),
                    route == null || route.isEmpty() ? "none" : allowed(ROUTES, route, "other"), allowed(PHASES, phase, "other"),
                    durationMs < 0 ? -1 : Math.min(durationMs, MAX_DURATION_MS),
                    status >= 100 && status <= 599 ? status : 0,
                    code == null || code.isEmpty() ? "NONE" : allowedCode(code));
            store.append(event);
        } catch (IOException | SecurityException ignored) {
            // User requests can complete independently of diagnostics storage.
        }
    }

    public static synchronized List<Event> recent(Context context) throws IOException {
        Store store = new Store(context);
        List<Event> events = new ArrayList<>();
        store.read(store.previous, events);
        store.read(store.active, events);
        Collections.reverse(events);
        return events;
    }

    public static synchronized void clear(Context context) throws IOException {
        Store store = new Store(context);
        Files.deleteIfExists(store.previous);
        Files.deleteIfExists(store.active);
    }

    public static byte[] exportTsv(Context context) throws IOException {
        List<Event> events = recent(context);
        StringBuilder out = new StringBuilder(HEADER);
        for (int i = events.size() - 1; i >= 0; i--) {
            out.append(events.get(i).toRow()).append('\n');
        }
        return out.toString().getBytes(StandardCharsets.UTF_8);
    }

    private static Set<String> values(String... names) {
        return new HashSet<>(Arrays.asList(names));
    }

    private static String allowed(Set<String> values, String value, String fallback) {
        return value != null && value.length() <= 32 && values.contains(value) ? value : fallback;
    }

    private static boolean isAllowedAction(String value) {
        return value != null && value.length() <= 32
                && (ACTIONS.contains(value) || PocketExtensionRegistry.isRegisteredDiagnosticAction(value));
    }

    private static String allowedAction(String value) {
        return isAllowedAction(value) ? value : "other";
    }

    private static boolean isAllowedCode(String value) {
        return value != null && value.length() <= 32
                && (CODES.contains(value) || PocketExtensionRegistry.isRegisteredDiagnosticCode(value));
    }

    private static String allowedCode(String value) {
        return isAllowedCode(value) ? value : "OTHER";
    }

    public static final class Event {
        public final long timestampMs;
        public final String category;
        public final String action;
        public final String route;
        public final String phase;
        public final long durationMs;
        public final int status;
        public final String code;

        private Event(long timestampMs, String category, String action, String route, String phase,
                      long durationMs, int status, String code) {
            this.timestampMs = timestampMs;
            this.category = category;
            this.action = action;
            this.route = route;
            this.phase = phase;
            this.durationMs = durationMs;
            this.status = status;
            this.code = code;
        }

        private String toRow() {
            return timestampMs + "\t" + category + "\t" + action + "\t" + route + "\t" + phase + "\t"
                    + durationMs + "\t" + status + "\t" + code;
        }

        private static Event parse(String line) {
            String[] fields = line.split("\t", -1);
            if (fields.length != 8 || !CATEGORIES.contains(fields[1]) || !isAllowedAction(fields[2])
                    || !ROUTES.contains(fields[3]) || !PHASES.contains(fields[4]) || !isAllowedCode(fields[7])) return null;
            try {
                long time = Long.parseLong(fields[0]);
                long duration = Long.parseLong(fields[5]);
                int status = Integer.parseInt(fields[6]);
                if (time <= 0 || duration < -1 || duration > MAX_DURATION_MS
                        || (status != 0 && (status < 100 || status > 599))) return null;
                return new Event(time, fields[1], fields[2], fields[3], fields[4], duration, status, fields[7]);
            } catch (NumberFormatException ignored) {
                return null;
            }
        }
    }

    private static final class Store {
        final Path directory;
        final Path enabled;
        final Path previous;
        final Path active;

        Store(Context context) {
            directory = new File(context.getNoBackupFilesDir(), "pocket-diagnostics").toPath();
            enabled = directory.resolve("enabled");
            previous = directory.resolve("previous.tsv");
            active = directory.resolve("recent.tsv");
        }

        void append(Event event) throws IOException {
            byte[] row = ("\n" + event.toRow()).getBytes(StandardCharsets.UTF_8);
            if (Files.exists(active) && Files.size(active) + row.length > SEGMENT_BYTES) {
                Files.move(active, previous, StandardCopyOption.REPLACE_EXISTING);
            }
            Files.write(active, row, StandardOpenOption.CREATE, StandardOpenOption.APPEND);
        }

        void read(Path segment, List<Event> out) throws IOException {
            if (!Files.isRegularFile(segment) || Files.size(segment) > SEGMENT_BYTES) return;
            try (BufferedReader reader = Files.newBufferedReader(segment, StandardCharsets.UTF_8)) {
                for (String line; (line = reader.readLine()) != null;) {
                    Event event = Event.parse(line);
                    if (event != null) out.add(event);
                }
            }
        }
    }
}
