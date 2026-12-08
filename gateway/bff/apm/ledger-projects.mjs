// Map stored APM project references to the project keys the mobile catalogue exposes.
export function ledgerProjects(registrations = {}) {
  if (!registrations || typeof registrations !== "object" || Array.isArray(registrations))
    throw new Error("Configure apmProjectRefs as a project-to-references object");
  const groups = new Map();
  for (const [project, aliases] of Object.entries(registrations)) {
    if (!Array.isArray(aliases)) throw new Error("Each ledger project needs an array of APM references");
    const group = { project, refs: [] };
    for (const ref of [project, ...aliases]) {
      if (typeof ref !== "string" || !ref || ref.trim() !== ref || /[\x00-\x1f]/.test(ref))
        throw new Error("Invalid ledger project reference");
      const key = ref.toLowerCase();
      if (groups.get(key) === group) continue;
      if (groups.has(key)) throw new Error("An APM project reference belongs to multiple projects");
      groups.set(key, group);
      group.refs.push(ref);
    }
  }

  function groupFor(ref) {
    return typeof ref === "string" ? groups.get(ref.toLowerCase()) : undefined;
  }

  function projectRecord(record) {
    const group = groupFor(record?.project);
    return group ? { ...record, project: group.project, apmProjectRef: record.project } : record;
  }

  function merge(group, pages) {
    const byId = new Map();
    for (const page of pages) {
      for (const record of page.items) {
        if (groupFor(record.project) === group) byId.set(record.id, projectRecord(record));
      }
    }
    // APM lists ledger entries in ledger ID order, including when other filters are applied.
    const items = [...byId.keys()].sort().map(id => byId.get(id));
    return { ...pages[0], items, total: items.length };
  }

  return { groupFor, projectRecord, merge };
}
