# 代码-文档同步配置模板（Doc-Code Sync Templates）

## 1. 仓库级绑定清单：`docs/doc-code-links.json`

```json
{
  "schemaVersion": 1,
  "project": "my-project",
  "defaults": {
    "commitsAheadThreshold": 1,
    "maxChangedFiles": 25
  },
  "validators": [
    {
      "id": "ui-docs-check",
      "script": "scripts/check_ui_docs.py",
      "args": [],
      "docPath": "docs/interaction-inventory.md",
      "description": "校验文档链接、交互编号与代码符号映射"
    }
  ],
  "links": [
    {
      "id": "api-contracts",
      "docPaths": ["docs/api.md"],
      "codePatterns": ["src/http/**", "src/contracts/**"],
      "commitsAheadThreshold": 1,
      "suggestedAction": "Review HTTP/contract changes and update docs/api.md."
    },
    {
      "id": "interaction-inventory",
      "docPaths": ["docs/interaction-inventory.md"],
      "codePatterns": ["src/ui/**", "src/intents/AppIntent.kt"],
      "itemMapPath": "docs/interaction-code-map.json",
      "commitsAheadThreshold": 1,
      "suggestedAction": "Review flagged interaction-item marks and update docs/interaction-inventory.md."
    }
  ]
}
```

## 2. 条目级符号绑定清单：`docs/interaction-code-map.json`

支持的语言符号区间自动解析：Kotlin（`.kt`）、JavaScript / TypeScript（`.mjs` / `.js` / `.ts` / `.tsx`）、Python（`.py`）。

```json
{
  "schemaVersion": 1,
  "docPath": "docs/interaction-inventory.md",
  "intentCoverage": {
    "file": "src/intents/AppIntent.kt",
    "interfaceName": "AppIntent",
    "ignoredIntents": ["Dismiss", "Toast"]
  },
  "items": [
    {
      "id": "H01",
      "title": "切换首页视角",
      "intents": ["SwitchHomeTab"],
      "anchors": [
        {
          "file": "src/ui/HomeScreen.kt",
          "symbols": ["HomeScreen", "HomeBottomBar"]
        }
      ]
    }
  ]
}
```

## 3. 常见漂移原因速查

| `reason` | 含义 | 处理动作 |
| --- | --- | --- |
| `code_ahead` | 绑定的文件或符号区间在文档上次提交后有代码改动 | 查看 `matchedSymbols` / `changedCodeFiles` 的 diff，同步更新文档后提交 |
| `unmapped_intent` | 意图接口新增了未绑定到任何交互条目的成员 | 在文档与 `interaction-code-map.json` 新增绑定，或确认纯内部后加入 `ignoredIntents` |
| `symbol_missing` | 映射表绑定的文件或符号已被重命名或删除 | 更新 `interaction-code-map.json` 中的文件路径/符号名并核对文档 |
| `renamed_or_deleted` | 规则匹配的代码文件发生重命名或删除 | 检查受影响文档并更新引用路径 |
| `validator_failed` | 仓库内置校验脚本返回非零退出码 | 按 `validatorOutput` 逐条修复错误 |
