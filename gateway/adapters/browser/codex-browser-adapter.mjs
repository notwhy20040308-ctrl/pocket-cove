// The native extension owns the tab. Only an explicitly paired document may publish.
export const codexBrowserAdapter = {
  platform: "codex",
  modes: ["extension_frame", "artifact_snapshot"],
};
