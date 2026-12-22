#!/usr/bin/env node
/**
 * Build script for the static web app.
 *
 *   node scripts/build.mjs            one-off production build -> dist/
 *   node scripts/build.mjs --watch    rebuild on changes (no server)
 *   node scripts/build.mjs --serve    watch + local static server (default :5173)
 *
 * Output: web/dist/index.html, web/dist/assets/app.js, web/dist/assets/app.css,
 * plus everything copied from web/public/.
 */

import { context } from "esbuild";
import { cp, mkdir, readFile, rm, stat } from "node:fs/promises";
import { createServer } from "node:http";
import { dirname, extname, join, normalize, resolve, sep } from "node:path";
import { fileURLToPath } from "node:url";

const root = resolve(dirname(fileURLToPath(import.meta.url)), "..");
const dist = join(root, "dist");
const publicDir = join(root, "public");
const args = new Set(process.argv.slice(2));
const watch = args.has("--watch") || args.has("--serve");
const serve = args.has("--serve");
const port = Number(process.env.PORT || 5173);
const host = process.env.HOST || "127.0.0.1";

const MIME = {
  ".html": "text/html; charset=utf-8",
  ".js": "text/javascript; charset=utf-8",
  ".mjs": "text/javascript; charset=utf-8",
  ".css": "text/css; charset=utf-8",
  ".json": "application/json; charset=utf-8",
  ".webmanifest": "application/manifest+json; charset=utf-8",
  ".svg": "image/svg+xml",
  ".png": "image/png",
  ".jpg": "image/jpeg",
  ".jpeg": "image/jpeg",
  ".ico": "image/x-icon",
  ".txt": "text/plain; charset=utf-8",
  ".map": "application/json; charset=utf-8",
  ".woff2": "font/woff2",
  ".woff": "font/woff",
};

/** Copies web/public/* and web/index.html into dist/. */
async function copyStatic() {
  await mkdir(dist, { recursive: true });
  await cp(publicDir, dist, { recursive: true });
  await cp(join(root, "index.html"), join(dist, "index.html"));
}

/** @type {import("esbuild").Plugin} */
const staticPlugin = {
  name: "player-static-files",
  setup(build) {
    build.onEnd(async (result) => {
      if (result.errors.length > 0) return;
      await copyStatic();
    });
  },
};

await rm(dist, { recursive: true, force: true });
await copyStatic();

const options = {
  absWorkingDir: root,
  entryPoints: { app: join(root, "src/main.ts") },
  outdir: join(dist, "assets"),
  entryNames: "[name]",
  assetNames: "assets/[name]-[hash]",
  bundle: true,
  format: "esm",
  target: ["es2020", "chrome94", "firefox93", "safari15.4"],
  platform: "browser",
  mainFields: ["browser", "module", "main"],
  conditions: ["browser", "import", "default"],
  jsx: "automatic",
  minify: !watch,
  sourcemap: watch ? "inline" : false,
  legalComments: "none",
  logLevel: "info",
  plugins: [staticPlugin],
  define: {
    "process.env.NODE_ENV": JSON.stringify(watch ? "development" : "production"),
    global: "globalThis",
  },
};

const ctx = await context(options);

if (!watch) {
  await ctx.rebuild();
  await ctx.dispose();
  console.log("Built static site -> web/dist");
} else {
  await ctx.watch();
  console.log("Watching web/src and web/public for changes…");
  if (serve) {
    startServer();
  }
}

function startServer() {
  const server = createServer(async (req, res) => {
    try {
      const url = new URL(req.url ?? "/", `http://${req.headers.host ?? "localhost"}`);
      let pathname = decodeURIComponent(url.pathname);
      if (pathname.endsWith("/")) pathname += "index.html";
      const filePath = normalize(join(dist, pathname));
      if (!filePath.startsWith(dist + sep) && filePath !== dist) {
        res.writeHead(403).end("Forbidden");
        return;
      }
      let candidate = filePath;
      try {
        const info = await stat(candidate);
        if (info.isDirectory()) candidate = join(candidate, "index.html");
      } catch {
        candidate = join(dist, "index.html"); // SPA fallback
      }
      const body = await readFile(candidate);
      const type = MIME[extname(candidate).toLowerCase()] ?? "application/octet-stream";
      res.writeHead(200, {
        "Content-Type": type,
        "Cache-Control": "no-cache",
      });
      res.end(body);
    } catch (error) {
      if (error && typeof error === "object" && "code" in error && error.code === "ENOENT") {
        res.writeHead(404, { "Content-Type": "text/plain; charset=utf-8" }).end("Not found");
      } else {
        console.error(error);
        res.writeHead(500, { "Content-Type": "text/plain; charset=utf-8" }).end("Internal error");
      }
    }
  });
  server.listen(port, host, () => {
    console.log(`Dev server running at http://${host}:${port}/ (Ctrl+C to stop)`);
  });
  const shutdown = () => {
    server.close();
    void ctx.dispose().finally(() => process.exit(0));
  };
  process.on("SIGINT", shutdown);
  process.on("SIGTERM", shutdown);
}
