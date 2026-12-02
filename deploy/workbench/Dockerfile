FROM node:24-bookworm-slim
WORKDIR /app
COPY gateway/shared/common.mjs gateway/shared/
COPY gateway/bff/apm/local-ledger*.mjs gateway/bff/apm/
COPY deploy/workbench/server.mjs deploy/workbench/
RUN mkdir -p /var/lib/pocket-cove && chown node:node /var/lib/pocket-cove
USER node
CMD ["node", "deploy/workbench/server.mjs"]
