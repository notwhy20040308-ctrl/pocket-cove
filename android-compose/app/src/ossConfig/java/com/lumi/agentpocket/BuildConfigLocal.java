package com.lumi.agentpocket;

/**
 * Default zero-secret build-time connection settings for open-source and fresh-machine builds.
 *
 * Defaults to local loopback ({@code http://127.0.0.1:8899}, suitable for USB
 * {@code adb reverse tcp:8899 tcp:8899} development) with empty credentials.
 * Endpoints and relay pairing can be configured at runtime in Connection Settings.
 */
public final class BuildConfigLocal {
    private BuildConfigLocal() {}

    public static final String PUBLIC_BASE_URL = "";
    public static final String LAN_BASE_URL = "http://127.0.0.1:8899";
    public static final String APP_KEY = "";
    public static final String P12_PASSWORD = "";
}
