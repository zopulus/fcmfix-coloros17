package io.github.zopulus.ffc.stats;

import android.net.Uri;

import io.github.zopulus.ffc.BuildConfig;

public final class PushEvent {
    public static final Uri URI = Uri.parse("content://" + BuildConfig.APPLICATION_ID + ".provider/push-statistics");
    public static final String RECORD = "recordPushStatistics";
    public static final int BROADCAST = 1;
    public static final int CONNECTION_ESTABLISHED = 5;
    public static final int CONNECTION_CLOSED = 6;
    public static final int CONNECTION_OBSERVED = 7;
    public static final int CONNECTION_BOUNDARY = 8;
    public static final int BATCH_SIZE = 32;
    public static final long HISTORY_MS = 24 * 60 * 60 * 1000L;

    private PushEvent() {}
}
