// Reuse the web player's filtering logic in the Android handoff bridge.
import { build } from 'esbuild';
await build({
  entryPoints: ['lib/utils/m3u8-utils.ts'],
  bundle: true,
  format: 'iife',
  globalName: 'NetFlicksPlaylist',
  target: 'es2020',
  outfile: 'android/app/src/main/assets/playlist-filter.js',
  banner: { js: '// Generated from lib/utils/m3u8-utils.ts. Run node scripts/build-android-playlist-filter.mjs to update.' },
});
