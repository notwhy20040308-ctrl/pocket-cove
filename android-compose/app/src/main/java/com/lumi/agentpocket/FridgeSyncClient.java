package com.lumi.agentpocket;

import android.content.Context;
import org.json.JSONObject;

/**
 * FridgeLedger offline queue synchronization & shared /v1/capabilities contract fetcher.
 */
public final class FridgeSyncClient {
    static final Object FRIDGE_LOCK = new Object();

    public static boolean syncFridge(Context context) throws Exception {
        synchronized (FRIDGE_LOCK) {
            try (PocketStore store = new PocketStore(context)) {
                JSONObject remote = PocketHttp.request(context, store, "GET", "/api/ext/fridge/v1/snapshot", null);
                requireFridgeContract(remote);
                String previous = store.fridgeSnapshot().optString("epoch", "");
                boolean changed = !previous.isEmpty() && !previous.equals(remote.optString("epoch", ""));
                if (changed) {
                    store.put("fridge_recovery_snapshot", store.fridgeSnapshot().toString());
                    for (JSONObject op : store.fridgeQueue()) {
                        store.markFridge(op.getString("op_id"), "conflict", "电脑账本已恢复或更换，请核对后重新记录");
                    }
                    store.acceptFridgeSnapshot(remote);
                    return true;
                }
                boolean conflicts = false;
                for (JSONObject op : store.fridgeQueue()) {
                    if ("conflict".equals(op.optString("_state"))) {
                        conflicts = true;
                        continue;
                    }
                    String id = op.getString("op_id");
                    op.remove("_state");
                    op.remove("_error");
                    try {
                        PocketHttp.request(context, store, "POST", "/api/ext/fridge/v1/commands", op);
                        store.markFridge(id, "acked", "");
                    } catch (PocketHttp.ApiError e) {
                        if (e.status == 409 || e.status == 422) {
                            store.markFridge(id, "conflict", e.getMessage());
                            conflicts = true;
                        } else {
                            throw e;
                        }
                    }
                }
                JSONObject finalSnap = PocketHttp.request(context, store, "GET", "/api/ext/fridge/v1/snapshot", null);
                store.acceptFridgeSnapshot(finalSnap);
                syncFridgeCapabilitiesIfChanged(context, store, finalSnap);
                return conflicts;
            }
        }
    }

    public static void syncFridgeCapabilitiesIfChanged(Context context, PocketStore store, JSONObject snapshot) {
        int remoteRev = snapshot.optInt("contract_revision", 0);
        int cachedRev = 0;
        try {
            cachedRev = Integer.parseInt(store.get("fridge_contract_rev", "0"));
        } catch (Exception ignored) {
        }
        String existing = store.get("fridge_capabilities", "");
        if (remoteRev > 0 && (remoteRev != cachedRev || existing.isEmpty())) {
            try {
                JSONObject caps = PocketHttp.request(context, store, "GET", "/api/ext/fridge/v1/capabilities", null);
                if (caps.optInt("contract_revision", 0) > 0) {
                    store.put("fridge_capabilities", caps.toString());
                    store.put("fridge_contract_rev", String.valueOf(caps.optInt("contract_revision", remoteRev)));
                }
            } catch (Exception ignored) {
                // Gracefully retain cached or built-in defaults on older FridgeLedger versions
            }
        }
    }

    public static void requireFridgeContract(JSONObject snapshot) throws Exception {
        String[] version = snapshot.optString("version", "0.0.0").split("\\.");
        try {
            int major = Integer.parseInt(version[0]);
            int minor = Integer.parseInt(version[1]);
            if (major > 0 || minor >= 2) return;
        } catch (Exception ignored) {
        }
        throw new Exception("电脑冰箱账本版本需 >= 0.2.0");
    }
}
