import { createHash } from 'node:crypto';
import { readFile, writeFile, rename } from 'node:fs/promises';
import { fileURLToPath } from 'node:url';
import path from 'node:path';

export const root = fileURLToPath(new URL('../', import.meta.url));
export const sourceHash = text => createHash('sha256').update(text, 'utf8').digest('hex');
export const readJson = async file => JSON.parse(await readFile(file, 'utf8'));
export const escapeHtml = text => String(text).replace(/[&<>"']/g, char => ({'&':'&amp;','<':'&lt;','>':'&gt;','"':'&quot;',"'":'&#39;'}[char]));
export async function writeJson(file, value) {
  await writeFile(`${file}.tmp`, `${JSON.stringify(value, null, 2)}\n`, 'utf8');
  await rename(`${file}.tmp`, file);
}
export async function loadProject(directory = root) {
  const [english, locales, releases] = await Promise.all([
    readJson(path.join(directory, 'content/en.json')),
    readJson(path.join(directory, 'locales.json')),
    readJson(path.join(directory, 'releases.json'))
  ]);
  if (!Object.keys(english).length || Object.values(english).some(value => typeof value !== 'string' || !value.trim())) throw new Error('English messages must be nonempty strings.');
  if (locales[0]?.code !== 'en' || new Set(locales.map(locale => locale.code)).size !== locales.length) throw new Error('The locale registry must start with English and contain unique codes.');
  for (const locale of locales) {
    if (!/^[a-z]{2,3}(?:-[a-z0-9]{2,8})*$/.test(locale.code) || !/^[a-zA-Z0-9-]+$/.test(locale.lang) || !locale.name?.trim()) throw new Error('Invalid locale registry entry.');
  }
  return { english, locales, releases, directory };
}
const placeholders = text => [...text.matchAll(/\{[A-Za-z][A-Za-z0-9_]*\}/g)].map(match => match[0]).sort().join('|');
export function translationProblems(english, catalogue) {
  const issues = [];
  const messages = catalogue?.messages ?? {};
  for (const [key, source] of Object.entries(english)) {
    const entry = messages[key];
    if (!entry || typeof entry.text !== 'string' || !entry.text.trim()) issues.push(`${key}: missing translation`);
    else if (entry.sourceHash !== sourceHash(source)) issues.push(`${key}: English source changed`);
    else if (placeholders(entry.text) !== placeholders(source)) issues.push(`${key}: placeholders changed`);
  }
  for (const key of Object.keys(messages)) if (!(key in english)) issues.push(`${key}: obsolete translation key`);
  return issues;
}
export async function messagesFor(project, locale) {
  if (locale.code === 'en') return project.english;
  const catalogue = await readJson(path.join(project.directory, `locales/${locale.code}.json`));
  if (catalogue.locale !== locale.code) throw new Error(`Wrong locale in ${locale.code}.json`);
  const issues = translationProblems(project.english, catalogue);
  if (issues.length) throw new Error(`${locale.code}: ${issues.join('; ')}`);
  return Object.fromEntries(Object.entries(catalogue.messages).map(([key, entry]) => [key, entry.text]));
}
export function render(template, values, trusted = {}) {
  return template.replace(/\{\{\{([\w.]+)\}\}\}|\{\{([\w.]+)\}\}/g, (_, raw, key) => {
    if (raw) {
      if (!Object.hasOwn(trusted, raw)) throw new Error(`Unknown trusted template token: ${raw}`);
      return trusted[raw];
    }
    if (!Object.hasOwn(values, key)) throw new Error(`Unknown template token: ${key}`);
    return escapeHtml(values[key]);
  });
}
export function httpsUrl(value, label = 'URL') {
  const url = new URL(value);
  if (url.protocol !== 'https:' || url.username || url.password) throw new Error(`${label} must be an HTTPS URL without credentials.`);
  return url.href;
}
export function deploymentOptions(args = []) {
  const get = name => { const index = args.indexOf(name); if (index < 0) return undefined; if (!args[index + 1] || args[index + 1].startsWith('--')) throw new Error(`Missing ${name} value`); return args[index + 1]; };
  if (args.some((arg, index) => arg.startsWith('--') && !['--base', '--url'].includes(arg))) throw new Error('Supported options: --base, --url');
  const origin = new URL(httpsUrl(get('--url') ?? 'https://nevermute.github.io/NeverMute'));
  if (origin.search || origin.hash) throw new Error('Site URL cannot have a query or fragment.');
  let base = get('--base') ?? origin.pathname;
  if (!base.startsWith('/') || base.includes('..') || /[?#\\\s"<>]/.test(base) || base.includes('//')) throw new Error('Invalid site base path.');
  base = base.replace(/\/$/, '');
  const siteUrl = origin.origin + base;
  return { base, siteUrl };
}
