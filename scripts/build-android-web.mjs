#!/usr/bin/env node

/** Build the NetFlicks frontend as bundled Android WebView assets. */
import { promises as fs } from 'node:fs';
import path from 'node:path';
import { spawnSync } from 'node:child_process';

const root = process.cwd();
const outputDir = path.join(root, 'out');
const assetDir = path.join(root, 'android', 'app', 'src', 'main', 'assets', 'netflicks-web');

const nextBin = path.join(root, 'node_modules', 'next', 'dist', 'bin', 'next');
const result = spawnSync(process.execPath, [nextBin, 'build', '--webpack'], {
  cwd: root,
  env: { ...process.env, ANDROID_STATIC: '1', NEXT_PUBLIC_ANDROID_BUNDLE: '1' },
  stdio: 'inherit',
});
if (result.status !== 0) process.exit(result.status ?? 1);

await fs.rm(assetDir, { recursive: true, force: true });
await fs.cp(outputDir, assetDir, { recursive: true });

// Android's asset merger drops the `_next` directory.  Keep the same paths in
// the generated files but use a legal, equivalent `next` directory instead.
const nextDir = path.join(assetDir, '_next');
const renamedNextDir = path.join(assetDir, 'next');
await fs.rename(nextDir, renamedNextDir);

async function rewrite(dir) {
  for (const entry of await fs.readdir(dir, { withFileTypes: true })) {
    const file = path.join(dir, entry.name);
    if (entry.isDirectory()) {
      await rewrite(file);
      continue;
    }
    if (!/\.(html|txt|js|css|json|svg)$/.test(entry.name)) continue;
    const source = await fs.readFile(file, 'utf8');
    const rewritten = source.replaceAll('/_next', '/next').replaceAll('"_next', '"next');
    if (rewritten !== source) await fs.writeFile(file, rewritten);
  }
}

await rewrite(assetDir);
const transpile = spawnSync(process.execPath, [path.join(root, 'scripts', 'transpile-client-assets.mjs'), renamedNextDir], {
  cwd: root,
  stdio: 'inherit',
});
if (transpile.status !== 0) process.exit(transpile.status ?? 1);
console.log(`Android web bundle written to ${path.relative(root, assetDir)}`);
