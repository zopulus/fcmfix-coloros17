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
    private static final String PREFIX = "^[ \\t]*(\\d{2})-(\\d{2}) "
            + "(\\d{2}:\\d{2}:\\d{2}(?:\\.\\d{1,3})?) net=-?\\d+: ";
    private static final Pattern DELIVERY = Pattern.compile(PREFIX
            + "(Successful broadcast to|Failed to broadcast to) (?:stopped app )?"
            + "([A-Za-z0-9_]+(?:\\.[A-Za-z0-9_]+)+)(?=\\s|:|\\().*$", Pattern.MULTILINE);
    private static final Pattern CONNECTION = Pattern.compile(PREFIX
            + "(Connected|Close err:[ \\t]*-?\\d+(?:[ \\t]+[^\\r\\n]*)?)[ \\t]*$", Pattern.MULTILINE);
    private static final Pattern CLIENT_STATE = Pattern.compile(
            "^[ \\t]*Is client connected: (true|false)[ \\t]*$", Pattern.MULTILINE);
    private static final Pattern ID = Pattern.compile("\\bid=([^\\s,;)]+)");
    private static final Pattern TIME = Pattern.compile("\\btime\\s*[=:-]\\s*(\\d{1,9})\\s*ms\\b");

    private GmsBroadcastDiagnostics() {}

    public record Delivery(String app, String messageId, long time, boolean successful, long broadcastMillis) {}
    public record Connection(long time, boolean connected) {}
    public record Connections(List<Connection> transitions, Boolean connectedAtObservation) {}
    private record Key(String app, String messageId) {}

    public static List<Delivery> read(String dump, long since, long now, ZoneId zone) {
        LocalDate today = Instant.ofEpochMilli(now).atZone(zone).toLocalDate();
        LinkedHashMap<Key, Delivery> deliveries = new LinkedHashMap<>();
        Matcher entry = DELIVERY.matcher(dump);
        while (entry.find()) {
            String line = entry.group();
            Matcher id = ID.matcher(line);
            if (!id.find() || id.group(1).length() > 256) continue;
            long time = eventTime(entry, today, zone);
            if (time < since || time > now) continue;
            String app = entry.group(5);
            String messageId = id.group(1);
            Matcher duration = TIME.matcher(line);
            boolean successful = entry.group(4).equals("Successful broadcast to");
            long millis = successful && duration.find() ? Long.parseLong(duration.group(1)) : -1;
            Key key = new Key(app, messageId);
            Delivery previous = deliveries.get(key);
            if (previous == null || time >= previous.time()) {
                deliveries.put(key, new Delivery(app, messageId, time, successful, millis));
            }
        }
        return new ArrayList<>(deliveries.values());
    }

    public static Connections connections(String dump, long since, long now, ZoneId zone) {
        LocalDate today = Instant.ofEpochMilli(now).atZone(zone).toLocalDate();
        List<Connection> events = new ArrayList<>();
        Matcher entry = CONNECTION.matcher(dump);
        while (entry.find()) {
            long time = eventTime(entry, today, zone);
            if (time >= since && time <= now) events.add(new Connection(time, entry.group(4).equals("Connected")));
        }
        Matcher client = CLIENT_STATE.matcher(dump);
        return new Connections(events, client.find() ? Boolean.valueOf(client.group(1)) : null);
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
