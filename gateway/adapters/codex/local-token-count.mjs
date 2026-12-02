import { readFileSync } from "node:fs";
import { brotliDecompressSync } from "node:zlib";
import { BytePairEncodingCore, O200K_TOKEN_SPLIT_REGEX } from "./vendor/gpt-tokenizer.mjs";

let encoder;
export function countVisibleText(text) {
  if (!encoder) {
    const ranks = readFileSync(new URL("./vendor/o200k-ranks.json.br", import.meta.url));
    encoder = new BytePairEncodingCore({ bytePairRankDecoder: JSON.parse(brotliDecompressSync(ranks)),
      tokenSplitRegex: O200K_TOKEN_SPLIT_REGEX, mergeCacheSize: 0 });
  }
  return encoder.countNative(text);
}
