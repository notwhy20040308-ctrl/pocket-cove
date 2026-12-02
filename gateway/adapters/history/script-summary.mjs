import { parse } from "./vendor/acorn-8.16.0.mjs";
import { fileLabel, shellTools, summary } from "./command-summary.mjs";

const generic = () => summary("script", "运行工具脚本");
const dynamicCommand = () => summary("command", "运行动态命令");
function keyOf(node) {
  if (!node.computed) return node.property?.name;
  return node.property.type === "Literal" && typeof node.property.value === "string" ? node.property.value : undefined;
}

// Resolve immutable string data only. Never evaluate the transcript, chase imports,
// read environment variables, or treat a prefix of an expression as its value.
function stringValue(node, env, depth = 0) {
  if (!node || depth > 12) return;
  if (node.type === "Literal" && typeof node.value === "string") return node.value;
  if (node.type === "Identifier" && typeof env.get(node.name) === "string") return env.get(node.name);
  if (node.type === "BinaryExpression" && node.operator === "+") {
    const a = stringValue(node.left, env, depth + 1), b = stringValue(node.right, env, depth + 1);
    if (a !== undefined && b !== undefined && a.length + b.length <= 32768) return a + b;
  }
  if (node.type === "TemplateLiteral") {
    let text = node.quasis[0].value.cooked;
    for (let i = 0; i < node.expressions.length; i++) {
      const part = stringValue(node.expressions[i], env, depth + 1);
      if (part === undefined || text.length + part.length + node.quasis[i + 1].value.cooked.length > 32768) return;
      text += part + node.quasis[i + 1].value.cooked;
    }
    return text;
  }
}

// Partial evidence is a completed search invocation prefix, never an inferred path.
function commandEvidence(node, env, depth = 0) {
  if (depth > 12) return;
  const exact = stringValue(node, env);
  if (exact !== undefined) return exact;
  if (node?.type === "Identifier") {
    const value = env.get(node.name);
    if (value?.searchPrefix) return value;
  }
  if (node?.type === "BinaryExpression" && node.operator === "+" &&
      /^@?chcp 65001\s*>\s*nul\s*&&\s*$/i.test(stringValue(node.left, env) ?? "")) {
    return commandEvidence(node.right, env, depth + 1);
  }
  if (node?.type !== "TemplateLiteral" || !node.expressions.every(e => e.type === "Identifier")) return;
  const prefix = node.quasis[0].value.cooked;
  // The query must be fully literal before the first interpolated argument.
  if (/^rg +(?:-[A-Za-z]+ +|[0-9]+ +)*[A-Za-z_][.\w-]* +(?:-e +[A-Za-z_][.\w-]* +)*$/.test(prefix) &&
      node.quasis.slice(1).every(q => /^[\w./ -]*$/.test(q.value.cooked))) return { searchPrefix: prefix.trimEnd() };
}

// Shadow outer constants even when a destructured binding cannot be resolved.
function bind(pattern, env, value, written) {
  if (!pattern) return;
  if (pattern.type === "Identifier") env.set(pattern.name, (typeof value === "string" || value?.searchPrefix) && !written?.has(pattern.name) ? value : undefined);
  else if (pattern.type === "ArrayPattern") pattern.elements.forEach((item, i) => bind(item, env, Array.isArray(value) ? value[i] : undefined, written));
  else if (pattern.type === "ObjectPattern") pattern.properties.forEach(prop => bind(prop.value ?? prop.argument, env));
  else if (pattern.type === "RestElement" || pattern.type === "AssignmentPattern") bind(pattern.argument ?? pattern.left, env);
}

function acceptsOnlyItems(fn) {
  return fn?.type === "ArrowFunctionExpression" && fn.params.length <= 2 && fn.params.every(p => p.type !== "RestElement");
}

function unpacksTuple(fn) {
  return !fn.params[0] || fn.params[0].type === "ArrayPattern";
}

// Check even unvisited functions and branches for mutations or escaped references.
function inspectArrayUses(tree) {
  const exposed = new Set(), exposedTuples = new Set();
  const written = new Map();
  let lastEval = -1;
  const stack = [[tree]];
  while (stack.length) {
    const [node, parent, outer, inherited] = stack.pop();
    let scope = inherited;
    if (node.type === "Program" || node.type === "BlockStatement") {
      scope = new Map(inherited);
      for (const stmt of node.body) {
        if (stmt.type !== "VariableDeclaration") continue;
        for (const decl of stmt.declarations) {
          if (decl.id.type === "Identifier") scope.set(decl.id.name, decl);
        }
      }
    } else if (["ArrowFunctionExpression", "FunctionExpression", "FunctionDeclaration"].includes(node.type)) {
      scope = new Map(inherited);
      for (const param of node.params) bind(param, scope);
    }
    if (["AssignmentExpression", "ForInStatement", "ForOfStatement"].includes(node.type)) bind(node.left, written);
    if (node.type === "UpdateExpression") bind(node.argument, written);
    if (node.type === "CallExpression" && node.callee.name === "eval") lastEval = Math.max(lastEval, node.start);
    if (node.type === "Identifier" && scope?.get(node.name)?.init?.type === "ArrayExpression") {
      if (parent?.type === "Property" && parent.key === node && !parent.computed) continue;
      if (parent?.type === "MemberExpression" && parent.property === node && !parent.computed) continue;
      if (parent?.type === "VariableDeclarator" && parent.id === node && parent.init?.type === "ArrayExpression") continue;
      const fn = outer?.arguments?.[0];
      if (parent?.type === "MemberExpression" && parent.object === node && outer?.type === "CallExpression" &&
          outer.callee === parent && ["map", "forEach"].includes(keyOf(parent)) && acceptsOnlyItems(fn)) {
        // Passing an entire mutable tuple into the callback can expose its contents.
        if (!unpacksTuple(fn)) exposedTuples.add(scope.get(node.name));
      } else exposed.add(scope.get(node.name));
    }
    for (const value of Object.values(node)) {
      if (Array.isArray(value)) {
        for (const child of value) if (child?.type) stack.push([child, node, parent, scope]);
      } else if (value?.type) stack.push([value, node, parent, scope]);
    }
  }
  return { exposed, exposedTuples, written, lastEval };
}

function arrayItem(node, env) {
  if (node?.type !== "ArrayExpression") return commandEvidence(node, env);
  const tuple = node.elements.map(item => stringValue(item, env));
  return tuple.every(value => value !== undefined) ? tuple : undefined;
}

function propertyNodes(node) {
  const props = Object.create(null);
  if (node?.type !== "ObjectExpression") return props;
  for (const prop of node.properties) {
    if (prop.type === "SpreadElement" || prop.computed) {
      // A later spread or computed key may replace any earlier literal.
      for (const key of Object.keys(props)) delete props[key];
    } else {
      props[prop.key.name ?? prop.key.value] = prop.kind === "init" ? prop.value : undefined;
    }
  }
  return props;
}

export function scriptSummary(source, describeTool) {
  if (typeof source !== "string" || source.length > 32768) return generic();
  let tree;
  try {
    tree = parse(source, { ecmaVersion: 2024, sourceType: "module", allowReturnOutsideFunction: true });
  } catch { return generic(); }
  const actions = new Map();
  let conditional = false, remaining = 2048, helperLabel, arrayUses;
  function record(action, guarded) {
    conditional ||= guarded;
    actions.set(action.detailSummary, action);
  }
  function visit(node, env, guarded = false, depth = 0) {
    if (depth > 40) remaining = 0;
    if (!node || --remaining < 0) return;
    const next = (child, may = guarded) => visit(child, env, may, depth + 1);
    switch (node.type) {
      case "Program": case "BlockStatement": {
        const scope = new Map(env);
        let mayStop = false;
        for (const stmt of node.body) {
          const exit = visit(stmt, scope, guarded || mayStop, depth + 1);
          if (exit === "stop") return exit;
          mayStop ||= exit === "mayStop";
        }
        return mayStop ? "mayStop" : undefined;
      }
      case "VariableDeclaration":
        for (const decl of node.declarations) {
          next(decl.init);
          if (decl.id.type !== "Identifier") { bind(decl.id, env); continue; }
          let value = node.kind === "const" ? stringValue(decl.init, env) : undefined;
          if (node.kind === "const" && decl.init?.type === "ArrayExpression") {
            arrayUses ??= inspectArrayUses(tree);
            if (!arrayUses.exposed.has(decl) && arrayUses.lastEval < decl.start) {
              const items = decl.init.elements.map(item => arrayItem(item, env));
              if (!decl.init.elements.some(item => item?.type === "SpreadElement") && !(items.some(Array.isArray) && arrayUses.exposedTuples.has(decl))) value = items;
            }
          }
          if (node.kind === "const" && decl.init?.type === "ArrowFunctionExpression" &&
              decl.init.params.every(p => p.type === "Identifier") && decl.init.body.type !== "BlockStatement") {
            env.set(decl.id.name, { arrow: decl.init, scope: env });
          } else env.set(decl.id.name, value);
        }
        break;
      case "ExpressionStatement": return next(node.expression);
      case "ReturnStatement": case "ThrowStatement": case "BreakStatement": case "ContinueStatement":
        next(node.argument); return "stop";
      case "AwaitExpression": return next(node.argument);
      case "SpreadElement": return next(node.argument);
      case "AssignmentExpression": return next(node.right);
      case "UnaryExpression": return next(node.argument);
      case "MemberExpression": return next(node.object);
      case "ChainExpression": return next(node.expression, true);
      case "ObjectExpression":
        for (const prop of node.properties) if (prop.kind === "init") next(prop.value);
        break;
      case "ArrayExpression": case "SequenceExpression":
        for (const part of node.elements ?? node.expressions) next(part);
        break;
      case "IfStatement": case "ConditionalExpression":
        next(node.test);
        if (node.test.type === "Literal") return next(node.test.value ? node.consequent : node.alternate);
        {
          const leftStops = next(node.consequent, true);
          const rightStops = next(node.alternate, true);
          return leftStops === "stop" && rightStops === "stop" ? "stop" : (leftStops || rightStops) && "mayStop";
        }
      case "LogicalExpression":
        next(node.left);
        if (node.left.type !== "Literal") next(node.right, true);
        else if (node.operator === "&&" ? node.left.value : node.operator === "||" ? !node.left.value : node.left.value == null) next(node.right);
        break;
      case "TryStatement": {
        const bodyExit = next(node.block);
        let catchExit;
        if (node.handler) {
          const local = new Map(env);
          bind(node.handler.param, local);
          catchExit = visit(node.handler.body, local, true, depth + 1);
        }
        const finalExit = next(node.finalizer);
        if (finalExit === "stop" || bodyExit === "stop" && (!node.handler || catchExit === "stop")) return "stop";
        if (bodyExit || catchExit || finalExit) return "mayStop";
        break;
      }
      case "ForStatement": case "WhileStatement": case "ForOfStatement": case "ForInStatement":
        if (node.test?.type !== "Literal" || node.test.value) {
          const local = new Map(env);
          for (const decl of (node.left ?? node.init)?.declarations ?? []) bind(decl.id, local);
          visit(node.body, local, true, depth + 1);
        }
        break;
      case "CallExpression": {
        const name = keyOf(node.callee);
        const direct = node.callee.type === "Identifier" ? node.callee.name : undefined;
        // A declaration or a string containing a call is not a dispatch. Follow
        // simple local arrow wrappers only at their call site, with those arguments.
        if (node.callee.type === "MemberExpression") next(node.callee.object);
        for (const arg of node.arguments) next(arg);
        const bound = direct && env.get(direct);
        function visitArrow(arrow, scope, values, may) {
          if (remaining <= 0) { remaining = -1; return; }
          const local = new Map(scope);
          arrayUses ??= inspectArrayUses(tree);
          arrow.params.forEach((p, i) => bind(p, local, values[i], arrayUses.written));
          visit(arrow.body, local, may, depth + 1);
        }
        if (bound?.arrow) {
          visitArrow(bound.arrow, bound.scope, node.arguments.map(a => stringValue(a, env)), guarded);
        } else if (["map", "forEach"].includes(name)) {
          const fn = node.arguments[0];
          const callback = fn?.type === "ArrowFunctionExpression" ? { arrow: fn, scope: env }
            : fn?.type === "Identifier" ? env.get(fn.name) : undefined;
          if (callback?.arrow) {
            const array = node.callee.object;
            const fixed = array.type === "Identifier" && env.get(array.name);
            if (Array.isArray(fixed)) {
              for (const value of fixed) visitArrow(callback.arrow, callback.scope, [value], guarded);
            } else if (array.type === "ArrayExpression" && acceptsOnlyItems(callback.arrow)) {
              for (const element of array.elements) {
                if (element) visitArrow(callback.arrow, callback.scope, [arrayItem(element, env)], guarded || element.type === "SpreadElement");
              }
            } else visitArrow(callback.arrow, callback.scope, [], true);
          }
        } else if (node.callee.object?.name === "tools" && !env.has("tools") && name) {
          const props = propertyNodes(node.arguments[0]);
          if (shellTools.has(name)) {
            const fields = name === "exec_command" ? ["cmd"] : ["command", "CommandLine", "cmd"];
            const field = fields.find(k => Object.hasOwn(props, k));
            const cmd = props[field];
            const choice = cmd?.type === "ConditionalExpression";
            const branches = !choice ? [cmd] : cmd.test.type === "Literal" ? [cmd.test.value ? cmd.consequent : cmd.alternate] : [cmd.consequent, cmd.alternate];
            for (const branch of branches) {
              const value = commandEvidence(branch, env);
              record(value === undefined ? dynamicCommand() : describeTool(name, { [field]: value.searchPrefix ?? value }), guarded || branches.length > 1);
            }
          } else {
            const args = Object.fromEntries(Object.entries(props).map(([k, v]) => [k, stringValue(v, env)]));
            record(describeTool(name, args, stringValue(node.arguments[0], env)), guarded);
          }
        } else if (["readFile", "readFileSync"].includes(name ?? direct)) {
          record(summary("read", "读取", fileLabel(stringValue(node.arguments[0], env))), guarded);
        } else if (direct && !env.has(direct) && !["text", "image", "audio", "notify", "store", "load", "eval", "py"].includes(direct) && /^[A-Za-z_]\w{0,30}$/.test(direct)) {
          if (!guarded) helperLabel = fileLabel(direct);
        }
        break;
      }
    }
  }
  visit(tree, new Map());
  if (remaining < 0) return generic();
  const rows = [...actions.values()];
  if (!rows.length) return helperLabel ? summary("script", "运行脚本", helperLabel) : generic();
  if (rows.length === 1 && !conditional) return rows[0];
  // A batch of searches already shares its verb. Put distinct queries first on narrow screens.
  if (!conditional && rows.every(row => row.toolKind === "search" && row.target)) {
    const labels = rows.map(row => row.target);
    const shown = [labels[0]];
    for (const label of labels.slice(1)) {
      if (shown.join("、").length + label.length > 55) break;
      shown.push(label);
    }
    return summary("search", "搜索", shown.join("、") + (shown.length < labels.length ? "…" : ""));
  }
  // Preserve different kinds of work when several similar commands precede a read or search.
  const groups = Map.groupBy(rows, row => row.toolKind);
  const firstOfEachKind = Array.from(groups.values(), group => group[0]);
  const selected = [...new Set([...firstOfEachKind, ...rows])].slice(0, 3);
  const parts = rows.filter(row => selected.includes(row)).map(x => x.detailSummary.replaceAll(" · ", " "));
  const prefix = conditional ? "脚本可能执行 · " : "脚本 · ";
  const full = prefix + parts.join("、") + (rows.length > 3 ? "…" : "");
  if (full.length <= 64) return summary("script", full);
  // The legacy title holds 64 characters. Keep whole targets ahead of pipe/chain detail.
  const compact = parts.map(part => part.split("，", 1)[0]);
  while (compact.length > 1 && prefix.length + compact.join("、").length >= 64) compact.pop();
  return summary("script", (prefix + compact.join("、")).slice(0, 63) + "…");
}
