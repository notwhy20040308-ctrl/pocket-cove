import { nativeImages } from "../native-images.mjs";

export function codexImages(items) {
  return nativeImages(items, item => ({ type: "localImage", path: item.localPath }));
}

export function codexInput(text, images = []) {
  return [{ type: "text", text, text_elements: [] }, ...images];
}
