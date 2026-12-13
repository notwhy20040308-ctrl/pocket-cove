import { parentPort, workerData } from "node:worker_threads";
import { HttpError } from "../shared/common.mjs";
import { performanceReports } from "../storage/performance-reports.mjs";

const reports = performanceReports(workerData.stateDir, { enableCompression: true });
parentPort.on("message", raw => {
  if (raw === null) {
    reports.close();
    parentPort.close();
    return;
  }
  try {
    parentPort.postMessage({ result: reports.accept(raw) });
  } catch (error) {
    const failure = error instanceof HttpError
      ? { status: error.status, code: error.code, message: error.message }
      : { message: error.message };
    parentPort.postMessage({ failure });
  }
});
