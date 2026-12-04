package io.github.zopulus.ffc.util;

import org.json.JSONObject;

/** Used only by the serial hook configuration loader. A transient read failure retains that source. */
public final class HookConfig {
    private JSONObject lastLocal;
    private ConfigSnapshot lastRemote;

    public ConfigSnapshot resolve(JSONObject local, ConfigSnapshot remote) throws Exception {
        ConfigSnapshot parsedLocal = local == null ? null : ConfigCodec.fromJson(local);
        JSONObject bestLocal = ConfigPersistence.newest(local, lastLocal);
        ConfigSnapshot bestLocalSnapshot = bestLocal == local ? parsedLocal : null;
        ConfigSnapshot bestRemote = remote != null
                && (lastRemote == null || remote.revision >= lastRemote.revision)
                ? remote : lastRemote;
        if (bestLocal == null && bestRemote == null) {
            throw new IllegalStateException("No configuration source available");
        }
        lastLocal = bestLocal;
        lastRemote = bestRemote;
        if (bestLocal == null) return bestRemote;
        if (bestRemote == null) {
            return bestLocalSnapshot != null ? bestLocalSnapshot : ConfigCodec.fromJson(bestLocal);
        }
        if (!bestLocal.has("pendingRemoteBase")) {
            return ConfigPersistence.preferRemote(bestLocal, bestRemote.revision)
                    ? bestRemote
                    : (bestLocalSnapshot != null ? bestLocalSnapshot : ConfigCodec.fromJson(bestLocal));
        }
        // A read-only merge must not advance its revision each time the same inputs are reloaded.
        JSONObject selected = ConfigPersistence.reconcile(bestLocal, ConfigCodec.toJson(bestRemote), 0);
        return ConfigCodec.fromJson(selected);
    }
}
