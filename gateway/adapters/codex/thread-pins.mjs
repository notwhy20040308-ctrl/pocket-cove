export const pinnedThreadSection = "01984de2-8f74-7c91-a3b2-5c5e937cf318";

export async function setDesktopThreadPin(call, { threadId, pinned }) {
  async function read() {
    const reply = await call("thread/read", { threadId, includeTurns: false });
    const thread = reply?.result?.thread;
    if (thread?.id === threadId && Object.hasOwn(thread, "section")) {
      return { pinned: thread.section?.id === pinnedThreadSection };
    }
  }

  const before = await read();
  if (!before || before.pinned === pinned) return before;
  const changed = await call("thread/section/move", {
    threadId, sectionId: pinned ? pinnedThreadSection : null,
  });
  if (!changed?.result) return;
  const after = await read();
  if (after?.pinned === pinned) return after;
}
