// Map stored APM project references to the project keys the mobile catalogue exposes.
export function ideaProjects(registrations = {}) {
  if (!registrations || typeof registrations !== "object" || Array.isArray(registrations))
    throw new Error("Configure apmIdeaProjectRefs as a project-to-references object");
  const groups = new Map();
  for (const [project, aliases] of Object.entries(registrations)) {
    if (!Array.isArray(aliases)) throw new Error("Each idea project needs an array of APM references");
    const group = { project, refs: [] };
    for (const ref of [project, ...aliases]) {
      if (typeof ref !== "string" || !ref || ref.trim() !== ref || /[\x00-\x1f]/.test(ref))
        throw new Error("Invalid idea project reference");
      const key = ref.toLowerCase();
      if (groups.get(key) === group) continue;
      if (groups.has(key)) throw new Error("An APM idea reference belongs to multiple projects");
      groups.set(key, group);
      group.refs.push(ref);
    }
  }

  function groupFor(ref) {
    return typeof ref === "string" ? groups.get(ref.toLowerCase()) : undefined;
  }

  function projectIdea(idea) {
    const group = groupFor(idea?.project);
    return group ? { ...idea, project: group.project, apmProjectRef: idea.project } : idea;
  }

  function merge(group, pages) {
    const byId = new Map();
    for (const page of pages) {
      for (const idea of page.items) {
        if (groupFor(idea.project) === group) byId.set(idea.id, projectIdea(idea));
      }
    }
    // APM lists ideas in ledger ID order, including when other filters are applied.
    const items = [...byId.keys()].sort().map(id => byId.get(id));
    return { ...pages[0], items, total: items.length };
  }

  return { groupFor, projectIdea, merge };
}
