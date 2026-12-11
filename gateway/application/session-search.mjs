import { cleanMessageText } from "../shared/message-text.mjs";
import { safeCopies, safeDisplay } from "./rich-text.mjs";

export const sessionSearchWorkspace = Symbol("sessionSearchWorkspace");

const additionalMetadataBlock = /<ADDITIONAL_METADATA>[\s\S]*?<\/ADDITIONAL_METADATA>/g;

export function matchSessionHeader(session, query, { maxSnippetLength = 100 } = {}) {
  if (!query) return { matchedIn: "title" };
  const needle = query.toLowerCase();
  const titleCandidates = [
    session?.title,
    session?.displayTitle,
    session?.platformTitle,
    session?.customAlias,
    session?.id,
    session?.cwd,
    session?.[sessionSearchWorkspace],
    session?.projectName,
    session?.project?.name,
  ];
  for (const value of titleCandidates) {
    if (typeof value === "string" && value.toLowerCase().includes(needle)) {
      return { matchedIn: "title" };
    }
  }
  const previewCandidates = [
    session?.preview,
    session?.lastPreview,
    session?.lastMessagePreview,
    session?.runHeadline,
    session?.headline,
  ];
  for (const value of previewCandidates) {
    if (typeof value === "string" && value.toLowerCase().includes(needle)) {
      const hit = buildSearchSnippet(value, query, maxSnippetLength);
      return {
        matchedIn: "preview",
        ...(hit?.snippet ? { snippet: hit.snippet } : {}),
      };
    }
  }
  return null;
}

export function matchesSessionQuery(session, query) {
  if (!query) return true;
  return Boolean(matchSessionHeader(session, query));
}

function scrubSearchText(text) {
  if (typeof text !== "string" || !text) return "";
  const cleaned = cleanMessageText(text).replace(additionalMetadataBlock, "").trim();
  return safeDisplay(cleaned);
}

export function sanitizeMessageForSearch(message) {
  if (!message || typeof message !== "object") return message;
  const scrubbed = safeCopies(message);
  if (typeof scrubbed.text === "string") {
    scrubbed.text = scrubSearchText(scrubbed.text);
  }
  if (typeof scrubbed.title === "string") {
    scrubbed.title = scrubSearchText(scrubbed.title);
  }
  if (Array.isArray(scrubbed.attachments)) {
    scrubbed.attachments = scrubbed.attachments.map((item) => {
      if (!item || typeof item !== "object") return item;
      return {
        ...item,
        ...(typeof item.name === "string" ? { name: scrubSearchText(item.name) } : {}),
        ...(typeof item.title === "string" ? { title: scrubSearchText(item.title) } : {}),
      };
    });
  }
  return scrubbed;
}

function findMatchInNormalized(rawText, query) {
  if (typeof rawText !== "string" || !rawText || !query) return null;
  const lowerQuery = query.toLowerCase();
  const collapsed = rawText.replace(/\s+/g, " ").trim();
  if (!collapsed) return null;
  let idx = collapsed.toLowerCase().indexOf(lowerQuery);
  if (idx >= 0) {
    const slice = collapsed.slice(idx, idx + query.length);
    if (slice.toLowerCase() === lowerQuery) {
      return { text: collapsed, index: idx, length: query.length };
    }
  }
  // Fallback if query itself contains multiple consecutive spaces.
  if (/\s{2,}/.test(query)) {
    const singleLine = rawText.replace(/[\r\n\t]+/g, " ").trim();
    idx = singleLine.toLowerCase().indexOf(lowerQuery);
    if (idx >= 0) {
      const slice = singleLine.slice(idx, idx + query.length);
      if (slice.toLowerCase() === lowerQuery) {
        return { text: singleLine, index: idx, length: query.length };
      }
    }
  }
  return null;
}

export function buildSearchSnippet(rawText, query, maxLength = 220) {
  const hit = findMatchInNormalized(rawText, query);
  if (!hit) return null;
  const { text, index, length } = hit;
  if (text.length <= maxLength) {
    return { snippet: text, matchStart: index, matchLength: length };
  }
  const budget = Math.max(length, maxLength - 2);
  const lead = Math.max(0, Math.floor((budget - length) / 3));
  let start = Math.max(0, index - lead);
  let end = Math.min(text.length, start + budget);
  if (end < index + length) {
    end = Math.min(text.length, index + length);
    start = Math.max(0, end - budget);
  }
  if (end === text.length) {
    start = Math.max(0, end - budget);
  }
  // Avoid splitting UTF-16 surrogate pairs at window boundaries.
  if (start > 0 && /[\uDC00-\uDFFF]/.test(text[start])) {
    if (start + 1 <= index) start += 1;
    else start -= 1;
  }
  if (end < text.length && /[\uD800-\uDBFF]/.test(text[end - 1])) {
    if (end - 1 >= index + length) end -= 1;
  }
  // Snap softly to nearby whitespace without cutting into the matched span.
  if (start > 0) {
    const space = text.indexOf(" ", start);
    if (space > start && space + 1 <= index && space - start <= 12) {
      start = space + 1;
    }
  }
  if (end < text.length) {
    const space = text.lastIndexOf(" ", end);
    if (space < end && space >= index + length && end - space <= 12) {
      end = space;
    }
  }
  const prefix = start > 0 ? "…" : "";
  const suffix = end < text.length ? "…" : "";
  const snippet = prefix + text.slice(start, end) + suffix;
  return {
    snippet,
    matchStart: prefix.length + (index - start),
    matchLength: length,
  };
}

export function matchMessageForSearch(rawMessage, query, { sanitize = true, maxSnippetLength = 220 } = {}) {
  if (!rawMessage || typeof rawMessage !== "object" || typeof rawMessage.id !== "string") return null;
  const message = sanitize ? sanitizeMessageForSearch(rawMessage) : rawMessage;
  let found = typeof message.text === "string" ? buildSearchSnippet(message.text, query, maxSnippetLength) : null;
  if (!found && typeof message.title === "string") {
    found = buildSearchSnippet(message.title, query, maxSnippetLength);
  }
  if (!found && Array.isArray(message.attachments)) {
    for (const attachment of message.attachments) {
      const label = attachment?.name ?? attachment?.title;
      if (typeof label === "string") {
        found = buildSearchSnippet(label, query, maxSnippetLength);
        if (found) break;
      }
    }
  }
  if (!found) return null;
  return {
    messageId: message.id,
    role: message.role ?? "assistant",
    createdAt: message.createdAt ?? null,
    snippet: found.snippet,
    matchStart: found.matchStart,
    matchLength: found.matchLength,
  };
}

export async function searchSessionMessages(
  peer,
  query,
  {
    limit = 30,
    pageSize = 100,
    maxPages = 50,
    timeBudgetMs = 8000,
    maxBytes,
    maxSnippetLength = 220,
    stopAtFirstMatch = false,
    sanitize = true,
    signal,
  } = {},
) {
  signal?.throwIfAborted();
  if (typeof peer?.searchMessages === "function") {
    const direct = await peer.searchMessages(query, {
      limit,
      sanitize,
      maxSnippetLength,
      stopAtFirstMatch,
      timeBudgetMs,
      ...(maxBytes !== undefined ? { maxBytes } : {}),
      signal,
    });
    if (direct) return direct;
  }

  const startedAt = performance.now();
  const matches = [];
  let totalMatched = 0;
  let hitCap = false;
  let stoppedEarly = false;
  let cursor = null;
  let pagesRead = 0;
  const seenCursors = new Set();
  const seenMessages = new Set();

  while (pagesRead < maxPages) {
    signal?.throwIfAborted();
    const elapsed = performance.now() - startedAt;
    const remainingMs = timeBudgetMs - elapsed;
    if (pagesRead > 0 && remainingMs <= 0) {
      hitCap = true;
      break;
    }
    const budget = new AbortController();
    const timer = setTimeout(() => budget.abort(new Error("SEARCH_TIME_BUDGET")), Math.max(50, Math.ceil(remainingMs)));
    timer.unref?.();
    const pageSignal = signal ? AbortSignal.any([signal, budget.signal]) : budget.signal;
    let page;
    try {
      page = await peer.page(cursor, pageSize, { includeProject: false, signal: pageSignal });
    } catch (error) {
      if (budget.signal.aborted && !signal?.aborted && pagesRead > 0) {
        hitCap = true;
        break;
      }
      throw error;
    } finally {
      clearTimeout(timer);
    }

    pagesRead += 1;
    const messages = Array.isArray(page?.messages) ? page.messages : [];
    // Each page is chronological (oldest -> newest); walk newest -> oldest.
    for (let i = messages.length - 1; i >= 0; i -= 1) {
      const item = messages[i];
      if (!item || typeof item.id !== "string" || seenMessages.has(item.id)) continue;
      seenMessages.add(item.id);
      const hit = matchMessageForSearch(item, query, { sanitize, maxSnippetLength });
      if (!hit) continue;
      totalMatched += 1;
      if (matches.length < limit) matches.push(hit);
      if (stopAtFirstMatch && matches.length >= limit) {
        stoppedEarly = true;
        break;
      }
    }
    if (stoppedEarly) break;

    const next = page?.nextBefore ?? null;
    if (!next) {
      cursor = null;
      break;
    }
    if (seenCursors.has(next)) {
      hitCap = true;
      break;
    }
    seenCursors.add(next);
    cursor = next;
    if (pagesRead >= maxPages || performance.now() - startedAt >= timeBudgetMs) {
      hitCap = true;
      break;
    }
  }

  return {
    totalMatched,
    truncated: !stoppedEarly && (hitCap || totalMatched > limit),
    matches,
  };
}

export async function searchDirectorySessions(
  sessions,
  query,
  {
    peerFor,
    sanitize = true,
    maxBodySessions = 80,
    concurrency = 6,
    totalBudgetMs = 4500,
    perSessionBudgetMs = 600,
    maxBytes = 32 * 1024 * 1024,
    snippetMaxLength = 100,
    signal,
  } = {},
) {
  if (!query) return sessions;
  const titleMatches = [];
  const previewMatches = [];
  const unmatched = [];

  for (const row of sessions) {
    const header = matchSessionHeader(row, query, { maxSnippetLength: snippetMaxLength });
    if (header?.matchedIn === "title") {
      titleMatches.push({ ...row, searchMatchedIn: "title" });
    } else if (header?.matchedIn === "preview") {
      previewMatches.push({
        ...row,
        searchMatchedIn: "preview",
        ...(header.snippet ? { searchSnippet: header.snippet } : {}),
      });
    } else {
      unmatched.push(row);
    }
  }

  if (!peerFor || !unmatched.length || maxBodySessions <= 0) {
    return [...titleMatches, ...previewMatches];
  }

  const scanTargets = unmatched.slice(0, maxBodySessions);
  const bodyHits = new Array(scanTargets.length);
  const startedAt = performance.now();
  let nextIndex = 0;

  async function worker() {
    while (true) {
      if (signal?.aborted) return;
      const elapsed = performance.now() - startedAt;
      const remainingTotal = totalBudgetMs - elapsed;
      if (remainingTotal <= 0) return;
      const idx = nextIndex++;
      if (idx >= scanTargets.length) return;
      const row = scanTargets[idx];
      let peer;
      try {
        peer = peerFor(row.id);
      } catch {
        continue;
      }
      if (!peer) continue;
      const sessionBudget = Math.max(50, Math.min(perSessionBudgetMs, Math.floor(remainingTotal)));
      try {
        const result = await searchSessionMessages(peer, query, {
          limit: 1,
          stopAtFirstMatch: true,
          sanitize,
          maxSnippetLength: snippetMaxLength,
          pageSize: 100,
          maxPages: 15,
          maxBytes,
          timeBudgetMs: sessionBudget,
          signal,
        });
        const hit = result?.matches?.[0];
        if (hit) {
          bodyHits[idx] = {
            ...row,
            searchMatchedIn: "body",
            searchSnippet: hit.snippet,
          };
        }
      } catch {
        if (signal?.aborted) return;
      }
    }
  }

  const workerCount = Math.min(concurrency, scanTargets.length);
  await Promise.all(Array.from({ length: workerCount }, () => worker()));

  const bodyMatches = bodyHits.filter(Boolean);
  return [...titleMatches, ...previewMatches, ...bodyMatches];
}
