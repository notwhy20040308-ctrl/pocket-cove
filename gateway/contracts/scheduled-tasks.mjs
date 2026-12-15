// Session-scoped read model. Scheduling and delivery remain the native platform's responsibility.
export const emptyTaskSnapshot = availability => ({ availability, tasks: [] });

// Providers return {availability: 'available'|'unavailable'|'unsupported', tasks: [...]}
// A task has {id, name, state: 'active'|'paused'|'recorded'|'unknown'} and may include
// cadence: {unit: 'minute'|'hour'|'day'|'week'|'month', interval: positive integer},
// and nextRunAt: an ISO instant supplied by the scheduler. 'recorded' describes a native
// scheduling receipt when the platform cannot confirm the task's current state.
// Optional lastRun.triggeredAt is the scheduler's ISO time, never proof of
// success. finishedAt, summary and silent are present only for a matched
// terminal receipt. Reading a silent receipt must not dispatch a notification.
export async function sessionScheduledTasks(session, id) {
  if (typeof session.scheduledTasks !== "function") return emptyTaskSnapshot("unsupported");
  try {
    return await session.scheduledTasks(id);
  } catch {
    return emptyTaskSnapshot("unavailable");
  }
}
