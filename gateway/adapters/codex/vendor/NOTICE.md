# Codex 本地分词

词表与分词实现取自 npm 的 `gpt-tokenizer@4.1.2`。使用 o200k_base 对可见文本做参考计数。具体模型的私有词表、消息封装与图片成本由模型商决定。

`gpt-tokenizer.mjs` 是 esbuild 0.25.12 对上游 ESM 中 `BytePairEncodingCore` 和 `O200K_TOKEN_SPLIT_REGEX` 两个导出的独立打包。`o200k-ranks.json.br` 是对上游 `esm/bpeRanks/o200k_base.js` 默认导出执行 `JSON.stringify` 和 Node 默认 Brotli 压缩生成的词表。许可保存在本目录。
