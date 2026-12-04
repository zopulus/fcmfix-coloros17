package io.github.zopulus.ffc.stats;

import java.time.DateTimeException;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** The client log in the GcmService dump uses local timestamps and GMS delivery results. */
public final class GmsBroadcastDiagnostics {
    private static final String PREFIX = "(\\d{2})-(\\d{2}) "
            + "(\\d{2}:\\d{2}:\\d{2}(?:\\.\\d{1,3})?) net=-?\\d+: ";
    private static final Pattern DELIVERY = Pattern.compile(PREFIX
            + "(Successful broadcast to|Failed to broadcast to) (?:stopped app )?"
            + "([A-Za-z0-9_]+(?:\\.[A-Za-z0-9_]+)+)(?=[\\s:(]).*");
    private static final Pattern CONNECTION = Pattern.compile(PREFIX
            + "(Connected|Close err:[ \\t]*-?\\d+(?:[ \\t]+.*)?)[ \\t]*");
    private static final Pattern ID = Pattern.compile("\\bid=([^\\s,;)]+)");
    private static final Pattern TIME = Pattern.compile("\\btime\\s*[=:-]\\s*(\\d{1,9})\\s*ms\\b");
    private static final String CLIENT_PREFIX = "Is client connected: ";

    private GmsBroadcastDiagnostics() {}

    public record Delivery(String app, String messageId, long time, boolean successful, long broadcastMillis) {}
    public record Connection(long time, boolean connected) {}
    public record Snapshot(List<Delivery> deliveries, List<Connection> transitions, Boolean connectedAtObservation) {}
    private record Key(String app, String messageId) {}

    /** Single-pass, zero-copy scan up to {@code limit} that skips unrelated dump sections before regex matching. */
    public static Snapshot parse(String dump, int limit, long since, long now, ZoneId zone) {
        LocalDate today = Instant.ofEpochMilli(now).atZone(zone).toLocalDate();
        LinkedHashMap<Key, Delivery> deliveries = new LinkedHashMap<>();
        List<Connection> transitions = new ArrayList<>();
        Boolean connectedAtObservation = null;

        Matcher deliveryMatcher = null;
        Matcher idMatcher = null;
        Matcher timeMatcher = null;
        Matcher connectionMatcher = null;

        int end = Math.min(limit, dump.length());
        int pos = 0;
        while (pos < end) {
            int nl = dump.indexOf('\n', pos);
            int lineEnd = (nl < 0 || nl > end) ? end : nl;
            int nextPos = lineEnd + 1;
            if (lineEnd > pos && dump.charAt(lineEnd - 1) == '\r') lineEnd--;

            int p = pos;
            while (p < lineEnd && (dump.charAt(p) == ' ' || dump.charAt(p) == '\t')) p++;
            int len = lineEnd - p;
            if (len < 20) {
                pos = nextPos;
                continue;
            }

            char c0 = dump.charAt(p);
            if (c0 == 'I' && connectedAtObservation == null && len >= 25
                    && dump.startsWith(CLIENT_PREFIX, p)) {
                int vStart = p + CLIENT_PREFIX.length();
                int vEnd = lineEnd;
                while (vEnd > vStart && (dump.charAt(vEnd - 1) == ' ' || dump.charAt(vEnd - 1) == '\t')) vEnd--;
                int vLen = vEnd - vStart;
                if (vLen == 4 && dump.startsWith("true", vStart)) {
                    connectedAtObservation = Boolean.TRUE;
                } else if (vLen == 5 && dump.startsWith("false", vStart)) {
                    connectedAtObservation = Boolean.FALSE;
                }
                pos = nextPos;
                continue;
            }

            if (len < 28 || c0 < '0' || c0 > '9'
                    || dump.charAt(p + 2) != '-' || dump.charAt(p + 5) != ' '
                    || dump.charAt(p + 8) != ':' || dump.charAt(p + 11) != ':') {
                pos = nextPos;
                continue;
            }

            int colon = dump.indexOf(": ", p + 18);
            if (colon < 0 || colon + 2 >= lineEnd) {
                pos = nextPos;
                continue;
            }
            int msg = colon + 2;
            char first = dump.charAt(msg);

            if ((first == 'S' || first == 'F')
                    && (dump.startsWith("Successful broadcast to ", msg)
                    || dump.startsWith("Failed to broadcast to ", msg))) {
                if (deliveryMatcher == null) {
                    deliveryMatcher = DELIVERY.matcher(dump);
                    idMatcher = ID.matcher(dump);
                    timeMatcher = TIME.matcher(dump);
                }
                deliveryMatcher.region(p, lineEnd);
                if (deliveryMatcher.matches()) {
                    idMatcher.region(msg, lineEnd);
                    if (idMatcher.find() && idMatcher.group(1).length() <= 256) {
                        long time = eventTime(deliveryMatcher, today, zone);
                        if (time >= since && time <= now) {
                            String app = deliveryMatcher.group(5);
                            String messageId = idMatcher.group(1);
                            boolean successful = first == 'S';
                            long millis = -1;
                            if (successful) {
                                timeMatcher.region(msg, lineEnd);
                                if (timeMatcher.find()) millis = Long.parseLong(timeMatcher.group(1));
                            }
                            Key key = new Key(app, messageId);
                            Delivery previous = deliveries.get(key);
                            if (previous == null || time >= previous.time()) {
                                deliveries.put(key, new Delivery(app, messageId, time, successful, millis));
                            }
                        }
                    }
                }
            } else if (first == 'C'
                    && (dump.startsWith("Connected", msg) || dump.startsWith("Close err:", msg))) {
                if (connectionMatcher == null) connectionMatcher = CONNECTION.matcher(dump);
                connectionMatcher.region(p, lineEnd);
                if (connectionMatcher.matches()) {
                    long time = eventTime(connectionMatcher, today, zone);
                    if (time >= since && time <= now) {
                        transitions.add(new Connection(time, connectionMatcher.group(4).equals("Connected")));
                    }
                }
            }
            pos = nextPos;
        }
        return new Snapshot(new ArrayList<>(deliveries.values()), transitions, connectedAtObservation);
    }

    private static long eventTime(Matcher entry, LocalDate today, ZoneId zone) {
        try {
            int month = Integer.parseInt(entry.group(1));
            int day = Integer.parseInt(entry.group(2));
            int year = today.getYear() - (month > today.getMonthValue() ? 1 : 0);
            LocalDate date = LocalDate.of(year, month, day);
            return LocalDateTime.of(date, LocalTime.parse(entry.group(3))).atZone(zone).toInstant().toEpochMilli();
        } catch (DateTimeException | NumberFormatException ignored) {
            return Long.MIN_VALUE;
        }
    }
}
