# AI Studio userscript 源码

- `metadata.txt` 保存安装头。
- `bootstrap-and-transcript.js` 接入 Tampermonkey 配置和请求，并读取对话页面。
- `settings-and-controls.js` 读取和写回运行设置，执行原生页面控件。
- `diagnostics-and-scheduling.js` 管理同步提示、诊断和调度。
- `registration-and-exchange.js` 处理页面切换、注册、交换和启动。

拼装器按固定顺序将四段源码放入同一个闭包。扩展构建仍从生成的 [单文件](../ai-studio-browser.user.js) 中提取共享 DOM 引擎，提取边界在 `bootstrap-and-transcript.js`。

在仓库根目录执行以下命令生成并校验安装产物。

```sh
node gateway/adapters/ai-studio/userscript/assemble.mjs
node gateway/adapters/ai-studio/userscript/assemble.mjs --check
```
