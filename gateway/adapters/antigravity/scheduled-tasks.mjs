import { emptyTaskSnapshot } from "../../contracts/scheduled-tasks.mjs";
import { clip } from "../../shared/common.mjs";

export function createScheduledTasks({ endpoints, nativeRequest }) {
  let snapshot;

  async function readRunningSchedules() {
    const hubs = await endpoints();
    if (!hubs.length) return;
    const lists = await Promise.all(hubs.map(hub => nativeRequest(hub, "ListBackgroundTasks", {}, 1500)));
    const sessions = new Map();
    for (const list of lists) {
      // ProtoJSON omits the repeated tasks field when the native list is empty.
      if (!list || typeof list !== "object" || Array.isArray(list) ||
          (Object.keys(list).length && !Array.isArray(list.tasks))) return;
      for (const { conversationId, task } of list.tasks ?? []) {
        if (typeof conversationId !== "string" || !conversationId || task?.toolName !== "schedule" ||
            typeof task.taskId !== "string" || !task.taskId.trim()) continue;
        if (!sessions.has(conversationId)) sessions.set(conversationId, new Map());
        const label = [task.description, task.toolSummary].find(value => typeof value === "string" && value.trim());
        sessions.get(conversationId).set(task.taskId, {
          id: task.taskId, name: clip(label?.trim() || "定时任务", 180), state: "active",
        });
      }
    }
    return sessions;
  }

  return async function scheduledTasks(id) {
    // The LS returns the running list across conversations. Share each read across SSE clients.
    if (!snapshot || Date.now() >= snapshot.expires) {
      const next = { expires: Infinity };
      next.value = readRunningSchedules().catch(() => undefined).finally(() => { next.expires = Date.now() + 3000; });
      snapshot = next;
    }
    const sessions = await snapshot.value;
    if (!sessions) return emptyTaskSnapshot("unavailable");
    return { availability: "available", tasks: [...(sessions.get(id)?.values() ?? [])] };
  };
}
