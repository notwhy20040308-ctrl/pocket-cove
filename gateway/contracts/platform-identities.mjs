const desktop = { archive: true, modelWrite: true, slashExecute: true, permissionSettings: true, media: true };

export const codexIdentity = {
  id: "codex", label: "Codex", iconKey: "codex", accentColor: "#70A6FF", mobile: desktop,
};
export const antigravityIdentity = {
  id: "antigravity", label: "Antigravity", iconKey: "antigravity", accentColor: "#A58AFA",
  mobile: { ...desktop, platformPermissions: true },
};
export const aiStudioIdentity = {
  id: "aistudio", label: "AI Studio", iconKey: "aistudio", accentColor: "#EEA556",
  mobile: { studioControls: true, dottedIds: true },
};

export const platformIdentities = [codexIdentity, antigravityIdentity, aiStudioIdentity];
const identitiesById = new Map(platformIdentities.map(identity => [identity.id, identity]));
export const mobilePlatform = id => identitiesById.get(id)?.mobile;
