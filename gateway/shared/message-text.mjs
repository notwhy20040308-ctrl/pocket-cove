// Match complete framework envelopes at the message boundary. Inside the payload
// XML, Markdown fences, thinking blocks and whitespace belong to the author.
export function cleanMessageText(text) {
  if (typeof text !== "string") return "";
  const open = "<USER_REQUEST>", close = "</USER_REQUEST>";
  const metadata = "<ADDITIONAL_METADATA>";
  const endMetadata = "</ADDITIONAL_METADATA>";
  const envelope = text.trimEnd();
  const metadataEndsAtBoundary = start => envelope.endsWith(endMetadata) &&
    envelope.indexOf(endMetadata, start) === envelope.length - endMetadata.length;
  if (envelope.startsWith(metadata) && metadataEndsAtBoundary(0)) return "";
  if (!envelope.startsWith(open)) return text;

  let request = envelope;
  if (envelope.endsWith(endMetadata)) {
    const start = envelope.lastIndexOf(metadata);
    if (start < 0 || !metadataEndsAtBoundary(start)) return text;
    request = envelope.slice(0, start).trimEnd();
  }
  if (!request.endsWith(close)) return text;
  return request.slice(open.length, -close.length).replace(/^\r?\n|\r?\n$/g, "");
}
