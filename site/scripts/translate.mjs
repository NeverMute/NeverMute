import path from 'node:path';
import { loadProject, readJson, writeJson, sourceHash } from './lib.mjs';

// Explicit authoring command only. Neither builds nor deployments call a translation service.
const args = process.argv.slice(2);
const dryRun = args.includes('--dry-run');
const selected = args.includes('--all') ? null : args[args.indexOf('--locale') + 1];
if (!args.includes('--all') && (!args.includes('--locale') || !selected)) throw new Error('Choose --all or --locale <code>; add --dry-run to inspect pending work offline.');
const project = await loadProject();
const locales = project.locales.filter(locale => locale.code !== 'en' && (!selected || locale.code === selected));
if (!locales.length) throw new Error('No matching target locale; add it to locales.json first.');
const key = process.env.DEEPL_API_KEY;
const api = key?.endsWith(':fx') ? 'https://api-free.deepl.com/v2/translate' : 'https://api.deepl.com/v2/translate';
for (const locale of locales) {
  const file = path.join(project.directory, `locales/${locale.code}.json`);
  let catalogue;
  try { catalogue = await readJson(file); } catch (error) { if (error.code !== 'ENOENT') throw error; catalogue = { locale: locale.code, messages: {} }; }
  const pending = Object.entries(project.english).filter(([name, text]) => !catalogue.messages?.[name]?.text?.trim() || catalogue.messages[name].sourceHash !== sourceHash(text));
  console.log(`${locale.code}: ${pending.length} pending messages, ${pending.reduce((sum, [, text]) => sum + text.length, 0)} source characters${dryRun ? ' (dry run; no requests)' : ''}`);
  if (dryRun || !pending.length) continue;
  if (!key) throw new Error('Set DEEPL_API_KEY locally to translate. No key is needed to build or serve the site.');
  if (!/^[A-Z-]+$/.test(locale.translationTarget ?? '')) throw new Error(`Set translationTarget for ${locale.code}.`);
  const translated = { ...catalogue.messages };
  for (let index = 0; index < pending.length; index += 40) {
    const batch = pending.slice(index, index + 40);
    const response = await fetch(api, { method: 'POST', headers: { 'Authorization': `DeepL-Auth-Key ${key}`, 'Content-Type': 'application/json' },
      signal: AbortSignal.timeout(60000),
      body: JSON.stringify({ text: batch.map(([, text]) => text), source_lang: 'EN', target_lang: locale.translationTarget,
        context: 'Website for NeverMute, an open-source social network. Keep NeverMute, GitHub, Samsung DeX and package format names unchanged. Explain plainly to a nontechnical reader. Respect planned versus available product status.' }) });
    if (!response.ok) throw new Error(`Translation service returned HTTP ${response.status}; no catalogue changes were written for ${locale.code}.`);
    const data = await response.json();
    if (data.translations?.length !== batch.length || data.translations.some(item => typeof item.text !== 'string' || !item.text.trim())) throw new Error('Invalid translation response; catalogue unchanged.');
    batch.forEach(([name, text], offset) => { translated[name] = { sourceHash: sourceHash(text), text: data.translations[offset].text, origin: 'machine' }; });
  }
  const current = Object.fromEntries(Object.keys(project.english).map(name => [name, translated[name]]));
  await writeJson(file, { ...catalogue, locale: locale.code, messages: current });
  console.log(`${locale.code}: saved; review translated text before publishing.`);
}
