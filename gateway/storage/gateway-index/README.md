# Gateway index B0

The writer materializes one instance's normalized usage in `config.stateDir/gateway-index.sqlite`. Only the coordinator opens `openGatewayIndexWriter(config)`. HTTP and recap consumers open `openGatewayIndexReader(config)` independently. A separate empty SQLite lock file owns the writer's lifetime. A process exit releases that lock. Readers use WAL snapshots and do not acquire the coordinator lock.

## Input ownership

- A source owns one stable scope and its sessions. Physical file identity, parser revision and byte/row cursors describe observations of that source. A parser change or replacement file starts a newer generation. Multiple native streams that describe one logical receipt must be resolved by the adapter before writing. The helpers in `adapters/usage-identities.mjs` construct the keys; the database never uses an offset or local row number alone as a receipt identity.
- An event is a complete replacement for its key. Omitted token counts are unknown. Explicit zero is measured zero. `billableCall` selects actual usage for cumulative accounting; an anonymous provisional observation can carry visible context without entering that total. Normalized receipts with unknown pricing remain valid calls.
- Supply native window and compaction observations through `summaries: [{sessionId, fields}]` using the summary table's column names. The writer calculates actual totals from receipts. Adapters own the current native window and other facts that cannot be inferred from receipts.
- The adapter specifies `coverage` as complete, partial or stale. Source watermark metadata preserves the parser revision and source-specific auxiliary information. Source-specific identity matching, detecting arbitrary in-place mutations, reading external files, and importing already captured receipts belong to Phase 1a.

## Writes

`apply(source, {events, remove, hide, summaries, progress})` commits one incremental batch. Each immutable source batch has a monotonic `progress.sequence`; retry that sequence only with the same input. A logical correction uses a new sequence even if the physical cursor stays still. Pass primary and secondary cursors plus optional JSON metadata with the sequence. Use `hide` for a branch rollback and `remove` for an erroneous or superseded usage fact. Hidden actual charges survive subsequent snapshot replacement.

`beginRebuild(jobId, source)` starts or resumes a newer generation. `stage(jobId, {batch, events, summaries})` takes consecutive, zero-based immutable batches; retries are harmless. Submit a complete snapshot for that scope. `publish(jobId, {lastBatch, progress})` swaps the snapshot, removes obsolete visible facts and updates old and new day partitions in one transaction. Other scopes' contributions to shared days survive. A source which advanced after the rebuild started must be rebuilt from its new watermark. `abort(jobId)` discards unfinished staging. `publishTogether(jobs)` uses one transaction for a coordinated switch, such as a new time zone for every participating source. The coordinator supplies the complete membership.

## Reads

`summary(sessionId)`, `watermark(sourceKey)`, `heatmap(platform, from, to, timeZone)` and `buckets(from, to, timeZone)` read committed rows. `recap({period,key,timeZone,catalog,status,generatedAt,prevSnapshot})` uses the existing daily/weekly/monthly calculator. Buckets retain NULL measurement fields; the existing public recap owns its output formatting. Weekly and monthly views are derived directly from the selected days, so moving a receipt invalidates both sides without a second period cache. Use `reader.snapshot(r => ...)` for a synchronous read spanning more than one query. Both handles own their connections and expose `close()`.

## Phase 1 ingestion and read paths

The mobile gateway starts one ingest worker for `stateDir/gateway-index.sqlite`. Each source supplies its own cursor. A page and its cursor commit together. At the end of a scan, the writer publishes contributions, session summaries, daily projections and source readiness in one WAL transaction. A process restart resumes unfinished pages. Unchanged audit pages may be reread.

`gateway.json` selects the read path with `usageIndexMode`.

| Mode | Ingest worker | Mobile readers |
| --- | --- | --- |
| `index` (default) | Running | Use a committed result with evidence for the requested platform, time zone, date range and domain. Fall back to the previous reader where coverage is missing. |
| `shadow` | Running | Use the previous readers. |
| `legacy` | Stopped | Use the previous readers. |

Heatmap, recap and current context have independent coverage. A model call in a native transcript can belong in a session total while being absent from the platform's public usage report. Antigravity retains identified monitor receipts across evictions. Codex can have different coverage in its desktop and managed homes. In addition to source-derived rollups, a completed native query can supply the requested heatmap or recap period. A partial query cannot certify an empty day.

The session context entry stores the complete L1 response, including its observation time and revision. An incomplete native observation cannot overwrite that response. A changed session projection invalidates it. An older complete observation can be returned with `indexing` while the native reader refreshes it. L2 pagination continues to use the native reader.

For isolated measurements, set `stateDir` to a new directory and `indexSourceStateDir` to the existing gateway state directory when constructing the ingestor. The original telemetry and usage-receipt databases remain inputs during this phase. The storage behavior and reader contracts are exercised in `tests/storage/gateway-index-phase1.test.mjs`.
