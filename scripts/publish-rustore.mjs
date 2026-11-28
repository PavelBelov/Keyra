import { createPrivateKey, sign } from 'node:crypto';
import { readFile } from 'node:fs/promises';

const releaseDir = 'dist/release';
const release = JSON.parse(await readFile(`${releaseDir}/release.json`, 'utf8'));
const notes = await readFile(`fastlane/metadata/android/ru-RU/changelogs/${release.code}.txt`, 'utf8');
const apk = new Blob([await readFile(`${releaseDir}/${release.apk}`)], {
  type: 'application/vnd.android.package-archive',
});

let token;
async function request(path, options) {
  const headers = {};
  if (token) headers['Public-Token'] = token;
  if (typeof options.body === 'string') headers['Content-Type'] = 'application/json';
  const response = await fetch(`https://public-api-m.rustore.ru/public/${path}`, {
    ...options, headers, redirect: 'error',
  });
  const data = await response.json();
  if (!response.ok || data.code !== 'OK') {
    throw new Error(`RuStore ${path} (HTTP ${response.status}): ${data.message ?? data.code}`);
  }
  return data.body;
}

const { RUSTORE_KEY_ID: keyId, RUSTORE_PRIVATE_KEY: encoded } = process.env;
if (!keyId || !encoded) throw new Error('Configure RUSTORE_KEY_ID and RUSTORE_PRIVATE_KEY');
const key = createPrivateKey({ key: Buffer.from(encoded, 'base64'), format: 'der', type: 'pkcs8' });
const timestamp = new Date().toISOString();
const signature = sign('RSA-SHA512', Buffer.from(keyId + timestamp), key).toString('base64');
const auth = await request('auth', {
  method: 'POST', body: JSON.stringify({ keyId, timestamp, signature }),
});
if (!auth?.jwe) throw new Error('RuStore returned no access token');
token = auth.jwe;

const versions = `v1/application/${release.applicationId}/version`;
// Creating a draft can replace a draft started in the console. Inspect before writing.
for (let page = 0; ; page++) {
  const result = await request(`${versions}?page=${page}&size=100`, { method: 'GET' });
  for (const version of result.content) {
    if (version.versionStatus === 'DRAFT') {
      throw new Error(`Review existing RuStore draft ${version.versionId} in the console before retrying`);
    }
    if (Number(version.versionCode) === release.code && version.versionStatus !== 'DELETED_DRAFT') {
      if (['ACTIVE', 'PREVIOUS_ACTIVE', 'AUTO_CHECK', 'TAKEN_FOR_MODERATION', 'MODERATION'].includes(version.versionStatus)) {
        console.log(`Version ${release.code} already submitted (${version.versionStatus}).`);
        process.exit(0);
      }
      throw new Error(`Review version ${release.code} in RuStore: ${version.versionStatus}`);
    }
  }
  if (page + 1 >= result.totalPages) break;
}

const draft = await request(versions, {
  method: 'POST', body: JSON.stringify({ whatsNew: notes.trim(), publishType: 'INSTANTLY', partialValue: 100 }),
});
if (!Number.isSafeInteger(draft) || draft <= 0) throw new Error('Unexpected draft ID; inspect RuStore Console');
console.log(`Created RuStore draft ${draft} for ${release.tag}`);
const form = new FormData();
form.append('file', apk, release.apk);
await request(`${versions}/${draft}/apk?isMainApk=true`, { method: 'POST', body: form });
await request(`${versions}/${draft}/commit`, { method: 'POST' });
console.log(`Submitted ${release.tag} for moderation. RuStore will publish after approval.`);
