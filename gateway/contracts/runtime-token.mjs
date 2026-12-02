const token = /^[\x21-\x2b\x2d-\x7e]+$/;
export const validRuntimeToken = value => typeof value === "string" && value.length >= 16 && token.test(value);

export function bearerToken(value) {
  const match = typeof value === "string" && /^Bearer ([^\s,]+)$/i.exec(value);
  return match && token.test(match[1]) ? match[1] : undefined;
}
