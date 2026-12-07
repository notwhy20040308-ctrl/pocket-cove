import { HttpError } from "../../shared/common.mjs";
import { nativeImages } from "../native-images.mjs";

export const hasCodexImages = items => items?.some(item => item.kind === "image");
export const imagesNeedDesktop = () => new HttpError(503, "WAITING_FOR_NATIVE_OWNER", "图片待原 Codex 桌面连接恢复后发送");

export async function codexImages(items) {
  // The path and text go into one native input. The uploaded bytes stay on disk.
  const pictures = items.filter(item => item.kind === "image");
  const parts = await nativeImages(pictures, item => ({ type: "localImage", path: item.localPath }), Infinity);
  if (parts.length !== pictures.length) throw new HttpError(422, "CODEX_IMAGE_UNAVAILABLE", "图片格式不受支持或文件已不可读");
  return parts;
}

export function codexInput(text, images = []) {
  return [{ type: "text", text, text_elements: [] }, ...images];
}
