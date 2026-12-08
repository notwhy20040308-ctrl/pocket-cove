import { readFile } from "node:fs/promises";
import { join } from "node:path";
import { fileURLToPath } from "node:url";
import { json } from "../http/json-response.mjs";
import { architecturePath } from "../contracts/mobile-routes.mjs";
import { HttpError, sha } from "../shared/common.mjs";

const defaultArchitectureDir = fileURLToPath(new URL("../../docs/architecture", import.meta.url));

export function architectureRoutes(directory = defaultArchitectureDir) {
  return {
    async handle(req, res, url) {
      if (req.method !== "GET" || url.pathname !== architecturePath) return false;
      const project = url.searchParams.get("project");
      const audience = url.searchParams.get("audience") ?? "all";
      if (!project || !["all", "human", "agent"].includes(audience)) {
        throw new HttpError(400, "INVALID_ARCHITECTURE_QUERY", "请指定工程和有效的阅读对象");
      }
      if (project !== "agent-pocket") throw new HttpError(404, "PROJECT_NOT_FOUND", "找不到该工程");

      const manifest = JSON.parse(await readFile(join(directory, "manifest.json"), "utf8"));
      const sections = manifest.sections.filter(section =>
        audience === "all" || section.audience === "both" || section.audience === audience);
      const id = url.searchParams.get("section");
      if (id === null) {
        sections.sort((left, right) => left.order - right.order);
        json(res, 200, { ok: true, manifest: { ...manifest, sections } }, { validator: true });
      } else {
        const section = sections.find(item => item.id === id);
        if (!section) throw new HttpError(404, "SECTION_NOT_FOUND", "找不到该阅读对象可见的章节");
        if (!/^[a-z0-9-]+\.md$/.test(section.file) || section.file !== section.id + ".md") {
          throw new HttpError(503, "ARCHITECTURE_INVALID", "架构清单的章节文件无效");
        }
        const markdown = await readFile(join(directory, section.file), "utf8");
        if (sha(markdown) !== section.sha256) {
          throw new HttpError(503, "ARCHITECTURE_DRIFT", "架构章节与清单摘要不一致");
        }
        json(res, 200, { ok: true, section, markdown }, { validator: true });
      }
      return true;
    },
  };
}
