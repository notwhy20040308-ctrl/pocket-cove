import { createServer, request } from "node:http";

// Hold two first-byte responses at the connector's upstream to deterministically
// test the edge's thumbnail slots, tap priority, and upstream cancel propagation.
export function slowMediaGateway(port) {
  let gate, cut = false;
  const server = createServer((req, res) => {
    if (gate && req.url.endsWith("/thumb")) {
      const current = gate;
      current.count++;
      if (current.count === 2) current.started.resolve();
      res.on("close", () => { if (++current.cancelled === 2) current.closed.resolve(); });
      return;
    }
    const upstream = request({ port, host:"127.0.0.1", path:req.url, method:req.method, headers:req.headers },
      incoming => {
        res.writeHead(incoming.statusCode,incoming.headers);
        if (cut && req.url.endsWith("/full") && incoming.statusCode === 200) {
          cut = false;
          incoming.once("data", chunk => {
            incoming.pause();
            res.write(chunk.subarray(0, Math.min(chunk.length, 8192)));
            setTimeout(() => { res.destroy(); incoming.destroy(); }, 100);
          });
        } else incoming.pipe(res);
      });
    res.on("close", () => upstream.destroy());
    upstream.on("error", () => res.destroy());
    req.pipe(upstream);
  });
  return { server, hold() {
    gate = { started:Promise.withResolvers(), closed:Promise.withResolvers(), count:0, cancelled:0 };
    return gate;
  }, release() { gate = undefined; }, cutNextFull() { cut = true; } };
}
