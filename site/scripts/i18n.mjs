import path from 'node:path';
import { mkdir } from 'node:fs/promises';
import { loadProject, messagesFor, readJson, writeJson, sourceHash } from './lib.mjs';

const project = await loadProject();
const command = process.argv[2] ?? 'check';
if (!['check', 'sync'].includes(command)) throw new Error('Use check or sync.');
await mkdir(path.join(project.directory, 'locales'), { recursive: true });
for (const locale of project.locales.filter(locale => locale.code !== 'en')) {
  if (command === 'check') { await messagesFor(project, locale); console.log(`${locale.code}: all ${Object.keys(project.english).length} messages match the English source`); continue; }
  const file = path.join(project.directory, `locales/${locale.code}.json`);
  let previous;
  try { previous = await readJson(file); } catch (error) { if (error.code !== 'ENOENT') throw error; previous = { locale: locale.code, messages: {} }; }
  const messages = {};
  let pending = 0;
  for (const [key, source] of Object.entries(project.english)) {
    const old = previous.messages?.[key];
    messages[key] = old ?? { sourceHash: sourceHash(source), text: '' };
    if (!old?.text?.trim() || old.sourceHash !== sourceHash(source)) pending++;
  }
  await writeJson(file, { ...previous, locale: locale.code, messages });
  console.log(`${locale.code}: ${pending} messages need translation; existing translations preserved`);
}
