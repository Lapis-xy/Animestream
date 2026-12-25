'use strict';

/**
 * Zips dist/win-unpacked into dist/AnimeStream-<version>-win-x64.zip using PowerShell's
 * Compress-Archive, so no extra npm dependency is needed.
 */

const { execFileSync } = require('child_process');
const fs = require('fs');
const path = require('path');

const root = path.join(__dirname, '..');
const pkg = JSON.parse(fs.readFileSync(path.join(root, 'package.json'), 'utf8'));
const source = path.join(root, 'dist', 'win-unpacked');
const target = path.join(root, 'dist', `AnimeStream-${pkg.version}-win-x64.zip`);

if (!fs.existsSync(source)) {
  console.error('Manca dist/win-unpacked: esegui prima "npm run dist:dir".');
  process.exit(1);
}
const secretFile = path.join(source, 'resources', 'google-drive-client-secret.txt');
if (!fs.existsSync(secretFile) || fs.readFileSync(secretFile, 'utf8').trim() === '') {
  console.error('Manca il Google Drive client secret in dist/win-unpacked/resources: esegui "npm run dist:dir".');
  process.exit(1);
}
if (fs.existsSync(target)) fs.rmSync(target, { force: true });

const script = `Compress-Archive -Path '${source}\\*' -DestinationPath '${target}' -CompressionLevel Optimal -Force`;
execFileSync('powershell.exe', ['-NoProfile', '-Command', script], { stdio: 'inherit' });

const sizeMb = (fs.statSync(target).size / (1024 * 1024)).toFixed(1);
console.log(`Creato ${path.relative(root, target)} (${sizeMb} MB)`);
