'use strict';

const fs = require('fs');
const path = require('path');
const { spawnSync } = require('child_process');

const projectDir = path.resolve(__dirname, '..');
const repositoryDir = path.resolve(projectDir, '..');
const secretName = 'ANIMESTREAM_GOOGLE_DRIVE_CLIENT_SECRET';
const localPropertiesName = 'animestream.googleDriveClientSecret';
const secretFile = path.join(projectDir, 'build', 'google-drive-client-secret.txt');

function localClientSecret() {
  const propertiesPath = path.join(repositoryDir, 'local.properties');
  if (!fs.existsSync(propertiesPath)) return '';
  const lines = fs.readFileSync(propertiesPath, 'utf8').split(/\r?\n/);
  for (const line of lines) {
    const separator = line.indexOf('=');
    if (separator < 0 || line.trim().startsWith('#')) continue;
    if (line.slice(0, separator).trim() === localPropertiesName) {
      return line.slice(separator + 1).trim();
    }
  }
  return '';
}

function main() {
  const target = process.argv[2];
  if (target !== 'dir' && target !== 'nsis') {
    throw new Error('Target non valido: usa "dir" oppure "nsis".');
  }
  const secret = (process.env[secretName] || localClientSecret()).trim();
  if (!secret) {
    throw new Error(
      `Google Drive non configurato: imposta ${secretName} oppure ${localPropertiesName} in local.properties.`
    );
  }
  if (fs.existsSync(secretFile)) {
    throw new Error('File temporaneo del client secret già presente; non verrà sovrascritto.');
  }

  fs.writeFileSync(secretFile, secret, { encoding: 'utf8', mode: 0o600 });
  let exitCode = 1;
  try {
    const command = path.join(projectDir, 'node_modules', 'electron-builder', 'cli.js');
    const result = spawnSync(process.execPath, [command, '--win', target], {
      cwd: projectDir,
      stdio: 'inherit',
    });
    if (result.error) throw result.error;
    exitCode = result.status === null ? 1 : result.status;
    if (exitCode === 0) {
      const packagedSecretFile = path.join(
        projectDir,
        'dist',
        'win-unpacked',
        'resources',
        'google-drive-client-secret.txt'
      );
      const packagedSecret = fs.existsSync(packagedSecretFile)
        ? fs.readFileSync(packagedSecretFile, 'utf8').trim()
        : '';
      if (packagedSecret !== secret) {
        throw new Error(
          'Verifica build fallita: google-drive-client-secret.txt mancante in dist/win-unpacked/resources.'
        );
      }
      console.log('Google Drive client secret incluso nella build.');
    }
  } finally {
    fs.unlinkSync(secretFile);
  }
  if (exitCode !== 0) process.exitCode = exitCode;
}

try {
  main();
} catch (error) {
  console.error(error.message);
  process.exitCode = 1;
}
