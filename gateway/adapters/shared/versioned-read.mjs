// Cache the in-flight read and its result under the source version, with bounded retention.
export function versionedRead(limit = 512) {
  const entries = new Map();
  return (id, version, read) => {
    let saved = entries.get(id);
    if (!saved || saved.version !== version) {
      saved = { version, value: Promise.resolve().then(read).catch(error => {
        if (entries.get(id) === saved) entries.delete(id);
        throw error;
      }) };
    }
    entries.delete(id);
    entries.set(id, saved);
    if (entries.size > limit) entries.delete(entries.keys().next().value);
    return saved.value;
  };
}
