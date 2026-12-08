# AgentPocket Theme & Block Kit (v3)

`theme-kit/v3/` holds reference manifests and shaders for the unified v3 dynamic extension architecture:

- **Materials & Themes (`v3/themes/<id>/`)**: single semantic token table (`UiDesignTokensV3`) + GLES 3.0 fragment shaders (`backdrop.frag` / `surface.frag`) rendered by `:core:material-engine` across Android 12 (API 31) and Android 13–16.
- **UI Building Blocks (`v3/blocks/*.div.json`)**: Yandex DivKit 33.14.0 server-driven declarative blocks hosted by `:core:block-host`.
- **Live Distribution**: served by the gateway (`gateway/http/v3-catalog-store.mjs`) at `/api/app/v3/catalog` and pushed instantly over SSE (`v3Catalog`) with zero APK rebuilds.

Legacy `.aptheme` v2 archives and `ScalarWasm` tooling were retired and removed during the v3 architecture consolidation.
