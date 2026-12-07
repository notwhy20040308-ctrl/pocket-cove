# 互通向量

[信息流策略](stream-policy-v1.json)的每条用例把 `manifest` 的顶层字段覆盖到 starter 清单。`accept` 用例的期望等于 `native` 叠加 `resolved`，`reject` 用例的 `error` 指出 SDK 的拒绝位置或能力名，`androidProblem` 对应宿主的错误类型。宿主详情使用同一片段，另有值时用 `androidDetail`。`legacyHost` 记录早期 ABI 1 宿主的预期。

[宿主能力](host-abi-1.json)覆盖原有协商，[作者往返](author-roundtrip.json)记录旧归档的字节和对比度检查。
