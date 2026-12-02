export const validRuntimeOperationId = value =>
  typeof value === "string" && /^[A-Za-z0-9._:-]{8,128}$/.test(value);
