# AgentPocket UI & Theme Glossary

- **Skin**: A concrete visual material implementation (`liquid_glass`, `paper_journal`, `brushed_metal`, or `v3:*` dynamic theme) that renders surfaces, borders, elevation, and optical effects behind `UiSurfaceProvider`.
- **Theme**: The active combination of a Skin, lighting mode (`night`), and Palette resolved into immutable `UiSkinTokens` at runtime.
- **Palette**: A named semantic color accent set (e.g., `mint`, `sky`, `cream`) that parameterizes a Skin's ink, accent, and status hues without changing surface material rules.
- **UiSurfaceProvider**: The authoritative `:core:ui-contract` interface (`LocalUiSurfaceProvider`) that owns all surface, backdrop, overlay, and input-field modifiers so features never branch on concrete skin identities.
- **UiSurfaceRole**: The four-tier semantic surface taxonomy (`CHROME`, `CARD`, `INSET`, `MODAL`) consumed by `PocketSurface` and feature widgets to request skin-native material without knowing how a skin draws it.
- **MaterialRatchet**: The automated high-water-mark and zero-ceiling gate in `android-compose/tools/check_structure.py` (wired into `:app:check` and `build_android_compose.py`) that blocks raw Material3 controls, hardcoded hex colors, skin-branching leaks, and legacy `PocketSurfaceProvider` API expansion.
