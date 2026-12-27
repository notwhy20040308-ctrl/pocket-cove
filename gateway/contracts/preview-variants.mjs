// Optional formats on session richRefs. Older producers omit the field.
const formats = {
  image: { thumb: "image/webp", full: "image/webp", lossless: "image/png" },
  video: { poster: "image/webp", clip: "video/mp4" },
  audio: { audio: "audio/mpeg" },
};

export function previewContentType(kind, variant) {
  return Object.hasOwn(formats, kind) && Object.hasOwn(formats[kind], variant)
    ? formats[kind][variant] : undefined;
}
