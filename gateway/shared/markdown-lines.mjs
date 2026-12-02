export function* proseLines(text) {
  let fence, quote = false, inline = "", comment = false, htmlBlock;
  const lines = text.split("\n");
  let start = 0;
  for (const [index, line] of lines.entries()) {
    const mark = /^ {0,3}(`{3,}|~{3,})/.exec(line)?.[1];
    if (!line.trim()) quote = false;
    if (/^\s*>/.test(line)) quote = true;
    if (!fence && !inline && !comment) htmlBlock ??= /^ {0,3}<(pre|code|blockquote|script|style|textarea)(?:\s|>)/i.exec(line)?.[1].toLowerCase();
    const markup = htmlBlock || comment || line.includes("<!--") || /^\s*(?:<\w+[\s>]|!?\[[^\]]+\]:)/.test(line);
    if (line.includes("<!--")) comment = true;
    if (line.includes("-->")) comment = false;
    const continuedCode = inline;
    if (!fence && !mark && !quote) {
      for (const match of line.matchAll(/`+/g)) {
        if (!inline) inline = match[0];
        else if (inline === match[0]) inline = "";
      }
      if (!line.trim()) inline = "";
    }
    const code = fence || mark || quote || continuedCode || markup ||
      /^(?: {4}|\t)|^\s*(?:[$>]|(?:cmd|powershell|pwsh|python|node|copy|move|type|start|dir|curl|echo|cat|open|git)\s)/i.test(line);
    if (mark && !fence) fence = mark;
    else if (mark && fence && mark[0] === fence[0] && mark.length >= fence.length && line.trim() === mark) fence = undefined;
    if (htmlBlock && line.toLowerCase().includes("</" + htmlBlock + ">")) htmlBlock = undefined;
    yield { line, start, protectedLine: Boolean(code), last: index === lines.length - 1 };
    start += line.length + 1;
  }
}
