  const settingsSelector = 'ms-prompt-run-settings, ms-run-settings, ms-run-settings-panel, ms-settings-panel, .run-settings, .run-settings-panel, [aria-label="Run settings" i]:not(button), [data-testid="run-settings"]';
  const systemSelector = 'ms-system-instructions-panel, ms-system-instructions, ms-system-instruction, ms-system-instructions-editor, [data-testid="system-instructions"], .system-instructions';
  const modelSelector = 'ms-model-selector-v3, ms-model-selector, .model-selector-card, [data-test-id="model-selector"], [aria-label="Model selection" i]';
  const fields = {
    thinkingLevel: /^thinking\s*(?:level|budget)$|^思考级别$/i,
    temperature: /^temperature$|^温度$/i,
    topP: /^top[\s_-]*p$/i,
    maxOutputLength: /^(?:max(?:imum)?\s*output\s*(?:length|tokens)|output length|最大输出长度)$/i,
  };
  const toolLabels = {
    structuredOutputs: /^structured\s*outputs?$/i, codeExecution: /^code\s*execution$/i,
    functionCalling: /^function\s*calling$/i, googleSearch: /^(?:grounding with )?google\s*search$/i,
    googleMaps: /^(?:grounding with )?google\s*maps$/i, urlContext: /^(?:browse the )?url\s*context$/i,
  };
  const validToolKey = (key) => typeof key === "string" && /^[A-Za-z][A-Za-z0-9_-]{0,63}$/.test(key) &&
    !["__proto__", "constructor", "prototype"].includes(key);
  function toolPattern(name) {
    if (Object.hasOwn(toolLabels, name)) return toolLabels[name];
    const parts = name.replace(/([a-z0-9])([A-Z])/g, "$1 $2").split(/[\s_-]+/).filter(Boolean)
      .map((part) => part.replace(/[.*+?^${}()|[\]\\]/g, "\\$&"));
    return new RegExp("^" + parts.join("[\\s_-]*") + "$", "i");
  }
  const numbers = 'input[type="number"], input[type="range"], input[type="text"], input[inputmode="numeric"], input[inputmode="decimal"], input.mat-mdc-input-element, mat-slider input';
  const switches = 'input[type="checkbox"], button[role="switch"], [role="switch"], [role="checkbox"]';
  const selects = 'select, mat-select, [role="combobox"], button[aria-haspopup="listbox"]';
  const compact = (v) => norm(v).replace(/[:：]$/, "");
  const outsideChat = (el) => !el.closest(turnSelector + ', ms-prompt-box, nav, #agentpocket-studio-bridge-pill');
  const labelChrome = 'mat-icon, .material-symbols-outlined, .material-icons, button, [role="button"], svg, .tooltip, [aria-hidden="true"], input, textarea, select, mat-select, mat-slider';
  const isNumericInput = (el) => el.tagName === "INPUT" &&
    (["number", "text"].includes(el.type) || ["numeric", "decimal"].includes(el.getAttribute("inputmode")));
  const isRangeInput = (el) => el.tagName === "INPUT" && el.type === "range";

  function labelText(el) {
    const walker = document.createTreeWalker(el, NodeFilter.SHOW_ELEMENT | NodeFilter.SHOW_TEXT, {
      acceptNode(node) {
        if (node.nodeType === Node.TEXT_NODE) return NodeFilter.FILTER_ACCEPT;
        return node.matches(labelChrome) ? NodeFilter.FILTER_REJECT : NodeFilter.FILTER_SKIP;
      },
    });
    let text = "";
    for (let node = walker.nextNode(); node; node = walker.nextNode()) text += node.data;
    return compact(text);
  }

  function settingsRoots() {
    const roots = all(document, settingsSelector).filter(outsideChat);
    return roots.length ? roots : all(document, 'aside, [role="complementary"], mat-drawer, mat-sidenav').filter(outsideChat);
  }

  function fieldControlGroup(pattern, selector) {
    const roots = settingsRoots();
    const inputs = all(document, selector).filter(outsideChat);
    const direct = inputs.filter((el) => labels(el).some((s) => pattern.test(compact(s))));
    if (direct.length) {
      const primary = direct.find((el) => visible(el) && !isRangeInput(el)) || direct.find(visible) || direct[0];
      const wrap = primary.closest('.setting-item, .setting-row, .control-row, .settings-item, .ms-run-settings-row, .field-group')
        || primary.closest('ms-slider, .slider-container') || primary.parentElement;
      const siblings = wrap ? all(wrap, selector).filter((el) => outsideChat(el) && (isNumericInput(el) || isRangeInput(el))) : [];
      const hasPair = siblings.length >= 2 && siblings.filter(isNumericInput).length === 1 && siblings.some(isRangeInput) &&
        siblings.every((el) => isNumericInput(el) || isRangeInput(el));
      if (hasPair) return [siblings.find(isNumericInput), ...siblings.filter(isRangeInput)];
      return [primary];
    }
    for (const root of roots) {
      const matchedLabels = all(root, 'label, mat-label, span, h2, h3, h4, p, div, legend, [role="heading"]')
        .filter((el) => pattern.test(labelText(el)));
      const innermost = matchedLabels.filter((el) => !matchedLabels.some((other) => other !== el && el.contains(other)));
      for (const label of innermost) {
        for (let group = label; group && group !== root; group = group.parentElement) {
          const groupControls = all(group, selector);
          if (groupControls.length === 1) return groupControls;
          if (groupControls.length > 1) {
            const numeric = groupControls.filter(isNumericInput);
            const ranges = groupControls.filter(isRangeInput);
            if (numeric.length === 1 && ranges.length >= 1 && numeric.length + ranges.length === groupControls.length) {
              return [numeric[0], ...ranges];
            }
            break;
          }
        }
      }
    }
    return [];
  }

  function fieldControl(pattern, selector) {
    const group = fieldControlGroup(pattern, selector);
    if (!group.length) return undefined;
    return group.find((el) => visible(el) && !isRangeInput(el)) || group.find(visible) || group[0];
  }
  function systemEditor() {
    return all(document, editors).filter(outsideChat).find((el) =>
      el.closest(systemSelector) || labels(el).some((s) => /system instructions?|系统指令/i.test(s)) ||
      /system instructions?|系统指令/i.test(el.closest('[role="dialog"]')?.querySelector("h1,h2,h3,[mat-dialog-title]")?.textContent || ""));
  }

  function optionNodes(control) {
    if (!control) return [];
    if (control.tagName === "SELECT") return [...control.options];
    const selector = 'mat-option, [role="option"], option';
    const ids = [control.getAttribute("aria-controls"), control.getAttribute("aria-owns")].filter(Boolean).join(" ");
    const owners = ids.split(/\s+/).filter(Boolean).map(id => document.getElementById(id)).filter(Boolean);
    if (owners.length) return owners.flatMap(root => root.matches(selector) ? [root] : all(root, selector));
    return all(control, selector).filter(visible);
  }
  const optionText = (el) => norm((el.querySelector('[data-test-id="model-name"], .model-name') || el).textContent);
  const selection = (el) => el?.tagName === "SELECT" ? optionText(el.selectedOptions[0] || el) :
    norm(el?.getAttribute("aria-valuetext") || el?.querySelector(".mat-mdc-select-value-text")?.innerText || el?.innerText);
  function toggleValue(el) {
    if (!el) return undefined;
    if (typeof el.checked === "boolean") return el.checked;
    const value = el.getAttribute("aria-checked");
    if (value === "true" || value === "false") return value === "true";
  }

  const settingName = (value) => typeof value === "string" && value.length > 0 && value.length <= 160 &&
    !/[\u0000-\u001f\u007f]/.test(value);
  function optionsWithSelection(previous, options, selected) {
    const found = options.filter(settingName);
    return [...new Set([selected, ...(found.length ? found : previous || [])].filter(settingName))].slice(0, 256);
  }

  const sysPlaceholderRe = /^(?:optional tone and style instructions(?:\s+for the model)?|add system instructions?|enter system instructions?|click to add system instructions?|none|无|添加系统指令)\.?$/i;
  let configCache = {};
  function studioConfig() {
    const config = { ...configCache, tools: { ...configCache.tools } };
    // Angular can replace one settings widget mid-read. Keep the rest of the snapshot.
    function observe(read) {
      try { return read(); } catch { return undefined; }
    }
    const instructions = observe(() => {
      const editor = systemEditor();
      if (editor) return readValue(editor);
      const card = all(document, systemSelector + ', button[aria-label*="System instructions" i], [data-test-id*="system-instructions" i], [data-testid*="system-instructions" i]')
        .find(outsideChat)
        || all(document, 'button, [role="button"], mat-expansion-panel, section').filter(outsideChat)
          .find((el) => (el.textContent?.length || 0) <= 400 && /^(?:system instructions?|系统指令)\b/i.test(labelText(el)));
      if (!card) return undefined;
      const innerEditor = card.querySelector(editors);
      if (innerEditor) return readValue(innerEditor);
      const preview = card.querySelector('.preview, .instructions-preview, .system-instructions-preview, [data-testid="preview"], .subtitle, .description, .content, p');
      let raw = preview ? norm(preview.textContent) : norm(cleanText(card, 'mat-icon, .material-symbols-outlined, .material-icons, svg, [aria-hidden="true"]'));
      raw = raw.replace(/^(?:system instructions?|系统指令)\s*[:：]?\s*/i, "").trim();
      if (!raw || sysPlaceholderRe.test(raw)) return "";
      if (typeof config.systemInstructions === "string" && /[…\.]{1,3}$/.test(raw)) {
        const prefixText = raw.replace(/[…\.]+$/, "").trim();
        if (prefixText && config.systemInstructions.startsWith(prefixText)) return config.systemInstructions;
      }
      return raw;
    });
    if (typeof instructions === "string") {
      if (instructions.length <= 120000) config.systemInstructions = instructions;
      else delete config.systemInstructions;
    }
    const model = observe(() => all(document, modelSelector).find(outsideChat));
    const trigger = observe(() => model?.querySelector('button, [role="combobox"]') || model);
    const modelId = observe(() => {
      const name = model?.querySelector('[data-test-id="model-name"]') || model?.querySelector(".model-name, .title");
      return (name?.textContent || trigger?.innerText?.trim().split("\n")[0] || "").trim();
    });
    if (settingName(modelId)) config.modelId = modelId;
    else if (model) delete config.modelId;
    const models = observe(() => [...optionNodes(trigger), ...all(document, "ms-model-selector mat-option, ms-model-selector-v3 mat-option, ms-model-picker [role='option'], ms-model-selector-dialog .model-name")].map(optionText));
    config.availableModels = optionsWithSelection(config.availableModels, models || [], config.modelId);
    const thinking = observe(() => fieldControl(fields.thinkingLevel, selects));
    const level = observe(() => selection(thinking));
    if (settingName(level)) config.thinkingLevel = level;
    else if (thinking) delete config.thinkingLevel;
    const levels = observe(() => optionNodes(thinking).map(optionText));
    config.thinkingLevels = optionsWithSelection(config.thinkingLevels, levels || [], config.thinkingLevel);
    for (const [key, pattern] of Object.entries(fields)) {
      if (key === "thinkingLevel") continue;
      const value = observe(() => {
        const el = fieldControl(pattern, numbers);
        if (!el) return;
        return typeof el.value === "string" && el.value.trim() && el.validity?.valid !== false ? Number(el.value) : NaN;
      });
      if (value === undefined) continue;
      if (Number.isFinite(value) && (key !== "maxOutputLength" || (Number.isSafeInteger(value) && value > 0))) config[key] = value;
      else delete config[key];
    }
    for (const [key, pattern] of Object.entries(toolLabels)) {
      const value = observe(() => toggleValue(fieldControl(pattern, switches)));
      if (typeof value === "boolean") config.tools[key] = value;
    }
    if (!Object.keys(config.tools).length) delete config.tools;
    configCache = config;
    return config;
  }

  function snapshot() {
    turnCache = new WeakMap();
    const config = studioConfig();
    const rawTurns = chatTurns(document);
    const rows = transcript();
    const liveEntries = rows.map((item) => item.entry);
    const curId = currentPrompt()?.id;
    const virtualized = detectDomVirtualization(rawTurns, rows);
    let history = liveEntries;
    let coveredFull = !virtualized;
    if (curId) {
      const netBase = networkMirror.get(curId);
      const domBase = domMirror.get(curId);
      const seed = netBase && (!domBase || netBase.length >= domBase.length) ? netBase : domBase;
      if (seed && seed.length > 0 && (virtualized || liveEntries.length < seed.length)) {
        const merged = mergeMirrorHistory(seed, liveEntries, virtualized);
        if (merged.length > history.length || (virtualized && merged.length >= seed.length)) {
          history = merged;
          if (netBase && merged.length >= netBase.length) coveredFull = true;
        }
      }
      if (history.length > 0) domMirror.set(curId, history);
    }
    idleModels = new WeakMap(rawTurns.map((turn) => [turn, readTurn(turn)]));
    return {
      title: pageTitle(),
      transcriptVersion: 2,
      ...(virtualized && !coveredFull ? { historyScope: "viewport" } : {}),
      history,
      studioConfig: config,
      ...(config.modelId ? { modelSettings: { modelId: config.modelId } } : {}),
    };
  }

  function assertRoute(cur) {
    if (!sameRoute(cur)) throw new Error("会话已切换");
  }
  async function until(cur, read, timeout = 1500) {
    const deadline = performance.now() + timeout;
    do {
      assertRoute(cur);
      const value = read();
      if (value) return value;
      await wait(30);
    } while (performance.now() < deadline);
    throw new Error("页面未确认操作");
  }

  const actionNames = {
    rerun: /^(?:rerun|re-run|regenerate|refresh|重新生成|重新运行)(?: (?:this )?(?:turn|response|prompt))?$/i,
    delete: /^(?:delete(?:_outline)?|删除)(?: (?:this )?(?:turn|message|prompt))?$/i,
    edit: /^(?:edit|编辑)(?: (?:turn|message|prompt))?$/i,
  };
  const moreName = /^(?:more_vert|more_horiz|open options|(?:view )?more(?: actions| options)?|更多(?:操作)?)$/i;
  const overlays = '[role="menu"], [role="dialog"], [role="alertdialog"], .mat-mdc-menu-panel, .mat-mdc-dialog-container, [role="listbox"]';
  function openedOverlay(button, before, selector) {
    const id = button.getAttribute("aria-controls") || button.getAttribute("aria-owns");
    const related = id && document.getElementById(id);
    if (related?.matches(selector) && visible(related)) return related;
    const opened = topNodes(all(document, selector).filter((el) => visible(el) && !before.has(el)));
    return opened.length === 1 ? opened[0] : undefined;
  }
  let rerunTarget;
  async function turnAction(cur, cmd, baseline, globalTotal) {
    const { action, turnIndex, text } = cmd;
    if (!Object.hasOwn(actionNames, action) || !Number.isInteger(turnIndex) || (action === "edit" && typeof text !== "string"))
      throw new Error("单轮指令参数有误");
    const rows = transcript();
    const domOffset = Number.isInteger(globalTotal) && globalTotal > rows.length ? globalTotal - rows.length : 0;
    const localIndex = turnIndex - domOffset;
    const target = localIndex >= 0 ? rows[localIndex] : undefined;
    if (!target || JSON.stringify(rows.map((r) => r.entry)) !== baseline || busyNow()) throw new Error("对话轮已变化");
    const { turn } = target;
    const guard = () => {
      assertRoute(cur);
      if (!turn.isConnected || transcript()[localIndex]?.turn !== turn || readTurn(turn).text !== target.entry.text) throw new Error("目标对话轮已变化");
    };
    turn.dispatchEvent(new MouseEvent("mouseover", { bubbles: true }));
    turn.dispatchEvent(new MouseEvent("mouseenter"));
    const before = new Set(all(document, overlays).filter(visible));
    let button = await until(cur, () => matchButton(turn, actionNames[action]) || matchButton(turn, moreName));
    guard();
    if (!matchButton(turn, actionNames[action])) {
      button.click();
      button = await until(cur, () => {
        const menu = openedOverlay(button, before, '[role="menu"], .mat-mdc-menu-panel') || turn;
        return matchButton(menu, actionNames[action]);
      });
    }
    guard();
    button.click();
    if (action === "rerun") {
      rerunTarget = turn;
      await until(cur, () => busyNow() || !turn.isConnected || readTurn(turn).text !== target.entry.text);
    } else if (action === "delete") {
      let confirmed = false;
      await until(cur, () => {
        if (transcript().length < rows.length) return true;
        const dialog = openedOverlay(button, before, '[role="dialog"], [role="alertdialog"], .mat-mdc-dialog-container');
        const confirm = dialog && matchButton(dialog, /^(delete|确认删除|删除)$/i);
        if (!confirmed && confirm) { guard(); confirmed = true; confirm.click(); }
      });
    } else {
      const editor = await until(cur, () => all(turn, editors).find(visible) ||
        openedOverlay(button, before, '[role="dialog"], .mat-mdc-dialog-container')?.querySelector(editors));
      writeValue(editor, text);
      const scope = closestTurn(editor) || editor.closest('[role="dialog"], .mat-mdc-dialog-container');
      const save = await until(cur, () => scope && matchButton(scope, /^(?:save(?: changes)?|submit|done|check|保存|提交|完成)$/i));
      save.click();
      await until(cur, () => !visible(editor) && transcript()[turnIndex]?.entry.text.trim() === text.trim());
    }
  }

  async function editConfig(cur, patch) {
    if (!patch || typeof patch !== "object" || Array.isArray(patch)) throw new Error("设置参数有误");
    const keys = Object.keys(patch);
    if (!keys.length || keys.some((k) => !Object.hasOwn(fields, k) && !["systemInstructions", "modelId", "tools"].includes(k))) throw new Error("设置字段不支持");
    if (patch.tools !== undefined && (!patch.tools || typeof patch.tools !== "object" || Array.isArray(patch.tools) ||
      Object.entries(patch.tools).some(([k, v]) => !validToolKey(k) || typeof v !== "boolean"))) throw new Error("工具开关参数有误");
    for (const key of keys) {
      if (key === "tools") continue;
      const valid = ["systemInstructions", "thinkingLevel", "modelId"].includes(key) ? typeof patch[key] === "string" : Number.isFinite(patch[key]);
      if (!valid) throw new Error("设置值类型有误");
    }
    for (const [key, value] of Object.entries(patch)) {
      assertRoute(cur);
      if (key === "modelId") {
        if (studioConfig().modelId === value) continue;
        const model = all(document, modelSelector).find(outsideChat);
        const trigger = model?.querySelector('button, [role="combobox"]') || model;
        if (!usable(trigger)) throw new Error("找不到模型选择器");
        const before = new Set(all(document, overlays).filter(visible));
        trigger.click();
        const option = await until(cur, () => {
          const root = openedOverlay(trigger, before, overlays) || model;
          return all(root, '[role="option"], mat-option, button, .model-selector-card').find((item) =>
            usable(item) && [item.querySelector(".model-name, .title")?.textContent, item.innerText, ...labels(item)].some((s) => norm(s) === value));
        });
        option.click();
        await until(cur, () => studioConfig().modelId === value);
        continue;
      }
      if (key === "systemInstructions") {
        let editor = systemEditor();
        if (!visible(editor)) {
          const open = all(document, buttons).filter(outsideChat).find((b) => usable(b) &&
            [...labels(b), b.innerText].some((s) => /^(?:edit )?system instructions?\b|^系统指令/i.test(norm(s))));
          if (!open) throw new Error("找不到 System Instructions 编辑器");
          open.click();
          editor = await until(cur, () => visible(systemEditor()) && systemEditor());
        }
        writeValue(editor, value);
        const panel = editor.closest('[role="dialog"], ' + systemSelector);
        const save = panel && matchButton(panel, /^(?:save(?: changes)?|apply|done|保存|应用|完成)$/i);
        if (save) save.click();
        await until(cur, () => readValue(systemEditor() || editor) === value);
        configCache.systemInstructions = value;
        continue;
      }
      const find = (name, selector) => fieldControl(fields[name] || toolPattern(name), selector);
      async function getControl(name, selector) {
        let el = find(name, selector);
        if (!el || !visible(el)) {
          const open = all(document, buttons).filter(outsideChat).find((b) => usable(b) &&
            [...labels(b), b.innerText].some((s) => /^(?:open |show )?run settings(?: panel)?$|^运行设置$/i.test(norm(s))));
          if (open && !settingsRoots().some(visible)) open.click();
          el = await until(cur, () => {
            const item = find(name, selector);
            return usable(item) && item;
          });
        }
        if (!usable(el)) throw new Error("设置控件不可用");
        return el;
      }
      if (key === "tools") {
        for (const [name, desired] of Object.entries(value)) {
          const el = await getControl(name, switches);
          if (toggleValue(el) === undefined) throw new Error("工具状态未知");
          if (toggleValue(el) !== desired) el.click();
          await until(cur, () => toggleValue(find(name, switches)) === desired);
        }
      } else if (key === "thinkingLevel") {
        const el = await getControl(key, selects);
        if (selection(el) === value) continue;
        if (el.tagName === "SELECT") {
          const option = [...el.options].find((o) => optionText(o) === value);
          if (!option || option.disabled) throw new Error("思考级别不可用");
          writeValue(el, option.value);
        } else {
          const before = new Set(all(document, overlays).filter(visible));
          el.click();
          const option = await until(cur, () => {
            const menu = openedOverlay(el, before, '[role="listbox"]');
            return (menu ? all(menu, '[role="option"], mat-option') : optionNodes(el)).find((o) => usable(o) && optionText(o) === value);
          });
          option.click();
        }
        await until(cur, () => selection(find(key, selects)) === value);
      } else {
        const el = await getControl(key, numbers);
        const group = fieldControlGroup(fields[key], numbers);
        const targets = group.length ? group : [el];
        for (const target of targets) {
          if (target.disabled || target.getAttribute("aria-disabled") === "true") continue;
          let sawFocus = false;
          const onFocus = () => { sawFocus = true; };
          target.addEventListener("focus", onFocus, { once: true });
          target.focus?.();
          target.removeEventListener("focus", onFocus);
          if (!sawFocus) target.dispatchEvent(new Event("focus", { bubbles: true }));
          const setter = Object.getOwnPropertyDescriptor(Object.getPrototypeOf(target), "value")?.set;
          if (setter) setter.call(target, String(value));
          else target.value = String(value);
          target.dispatchEvent(new Event("input", { bubbles: true }));
          target.dispatchEvent(new Event("change", { bubbles: true }));
          let sawBlur = false;
          const onBlur = () => { sawBlur = true; };
          target.addEventListener("blur", onBlur, { once: true });
          target.blur?.();
          target.removeEventListener("blur", onBlur);
          if (!sawBlur) target.dispatchEvent(new Event("blur", { bubbles: true }));
        }
        await until(cur, () => {
          const field = find(key, numbers);
          return field && field.value !== "" && Math.abs(Number(field.value) - value) < 1e-6 && field.validity?.valid !== false;
        });
      }
    }
  }

  const pageTitle = () => document.title.replace(/\s*\|\s*Google AI Studio$/i, "").trim();
  const browserText = (s) => s.replace(/\r\n?/g, "\n");

  async function runPrompt(cur, text, baseline) {
    const composer = findComposer();
    const ready = () => sameRoute(cur) && composer && composer === findComposer() && !busyNow() &&
      JSON.stringify(transcript().map((r) => r.entry)) === baseline;
    if (!ready() || readValue(composer).trim()) return;
    writeValue(composer, text);
    await wait(60);
    if (!sameRoute(cur) || composer !== findComposer() || readValue(composer) !== text) return;
    if (!ready()) { writeValue(composer, ""); return; }
    const run = findRunButtons().find((b) => isRunButton(b) && usable(b));
    if (run) run.click();
    else {
      composer.focus();
      composer.dispatchEvent(new KeyboardEvent("keydown", { key: "Enter", code: "Enter", ctrlKey: true, bubbles: true, cancelable: true }));
      await wait(180);
      if (ready() && readValue(composer) === text) writeValue(composer, "");
    }
  }
