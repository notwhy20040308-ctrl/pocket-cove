import { buildProgress } from "../../application/run-progress.mjs";
import { logRecentRecords } from "./log-feed.mjs";
import { foldTurn } from "./run-trace.mjs";

const statusBudget = 128 * 1024;

export async function boundedStatusProgress(reader, scope, parser, session) {
  if (session.status !== "running") return;
  const events = await logRecentRecords(reader, scope, parser, event => Boolean(event.boundary), { budget: statusBudget });
  const [start, ...rest] = events.records;
  if (start?.boundary !== "start" || (start.nativeTurn && session.currentTurnId && start.nativeTurn !== session.currentTurnId)) return;
  const turn = foldTurn(start);
  for (const signal of rest) turn.apply(signal);
  const progress = buildProgress(session, turn.snapshot());
  if (progress && session.lastEventAt && (!progress.lastEventAt || session.lastEventAt > progress.lastEventAt)) {
    progress.lastEventAt = session.lastEventAt;
  }
  return progress;
}
