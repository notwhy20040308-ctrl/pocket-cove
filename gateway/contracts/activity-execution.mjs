import { HttpError } from "../shared/common.mjs";

export const executionStreams = Object.freeze(["combined", "stdout", "stderr", "result"]);

export function activityExecutionQuery(query) {
  const values = query.getAll("includeOutput");
  const streams = query.getAll("outputStream");
  const offsets = query.getAll("outputOffset");
  if (!values.length && !streams.length && !offsets.length) return;
  const stream = streams[0];
  const offsetText = offsets[0];
  if (values.length !== 1 || values[0] !== "1" || streams.length > 1 || offsets.length > 1 ||
      stream !== undefined && !executionStreams.includes(stream) ||
      offsetText !== undefined && (!/^(?:0|[1-9]\d{0,8})$/.test(offsetText))) {
    throw new HttpError(400, "INVALID_ACTIVITY_OUTPUT", "工具输出参数有误");
  }
  return { stream, offset: offsetText === undefined ? undefined : Number(offsetText) };
}
