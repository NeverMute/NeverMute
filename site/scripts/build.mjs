import { cp, mkdir, readFile, writeFile } from 'node:fs/promises';
import path from 'node:path';
import { pathToFileURL } from 'node:url';
import { root, loadProject, messagesFor, render, escapeHtml, httpsUrl, deploymentOptions } from './lib.mjs';

export async function build({ directory = root, output = path.join(directory, 'dist'), ...options } = {}) {
  const { base, siteUrl } = { ...deploymentOptions(), ...options };
  const project = await loadProject(directory);
  const template = await readFile(path.join(directory, 'templates/home.html'), 'utf8');
  const android = project.releases.android;
  if (!android || !/^\d+\.\d+\.\d+/.test(android.version) || !/^[a-f0-9]{64}$/.test(android.sha256)) throw new Error('A verified Android release is required.');
  for (const field of ['url', 'checksums']) {
    const url = new URL(httpsUrl(android[field], `Android ${field}`));
    if (url.host !== 'github.com' || !url.pathname.startsWith('/NeverMute/NeverMute/releases/download/')) throw new Error('Android downloads must reference this project’s GitHub releases.');
  }
  const relativeHome = locale => `${base}/${locale.code === 'en' ? '' : `${locale.code}/`}`;
  const canonical = locale => `${siteUrl}/${locale.code === 'en' ? '' : `${locale.code}/`}`;
  const alternates = project.locales.map(locale => `<link rel="alternate" hreflang="${escapeHtml(locale.lang)}" href="${escapeHtml(canonical(locale))}">`).join('\n') + `\n<link rel="alternate" hreflang="x-default" href="${escapeHtml(`${siteUrl}/`)}">`;
  const pages = [];
  // Validate every catalogue before writing any output; stale translations never get deployed silently.
  const allMessages = await Promise.all(project.locales.map(locale => messagesFor(project, locale)));
  for (let index = 0; index < project.locales.length; index++) {
    const locale = project.locales[index];
    const values = { ...allMessages[index], 'html.lang': locale.lang, 'page.canonical': canonical(locale), 'asset.prefix': `${base}/assets/`,
      'urls.home': relativeHome(locale), 'urls.github': 'https://github.com/NeverMute/NeverMute',
      'urls.docs': 'https://github.com/NeverMute/NeverMute/blob/codex/android-preview/README.md',
      'urls.license': 'https://github.com/NeverMute/NeverMute/blob/main/LICENSE',
      'urls.android': android.url, 'urls.checksums': android.checksums,
      'app.version': android.version, 'language.current': locale.name };
    const languageLinks = project.locales.map(item => `<a href="${escapeHtml(relativeHome(item))}" lang="${escapeHtml(item.lang)}" hreflang="${escapeHtml(item.lang)}"${item.code === locale.code ? ' aria-current="page"' : ''}>${escapeHtml(item.name)}</a>`).join('\n');
    const html = render(template, values, {'language.links': languageLinks, 'head.alternates': alternates});
    pages.push({ file: path.join(output, locale.code === 'en' ? '' : locale.code, 'index.html'), html, url: canonical(locale) });
  }
  await mkdir(output, { recursive: true });
  await cp(path.join(directory, 'assets'), path.join(output, 'assets'), { recursive: true });
  for (const page of pages) { await mkdir(path.dirname(page.file), { recursive: true }); await writeFile(page.file, page.html, 'utf8'); }
  await writeFile(path.join(output, '.nojekyll'), '');
  await writeFile(path.join(output, 'sitemap.xml'), `<?xml version="1.0" encoding="UTF-8"?>\n<urlset xmlns="http://www.sitemaps.org/schemas/sitemap/0.9">${pages.map(page => `<url><loc>${escapeHtml(page.url)}</loc></url>`).join('')}</urlset>\n`);
  await writeFile(path.join(output, 'robots.txt'), `User-agent: *\nAllow: /\nSitemap: ${siteUrl}/sitemap.xml\n`);
  return pages;
}
if (process.argv[1] && import.meta.url === pathToFileURL(process.argv[1]).href) {
  try { const pages = await build(deploymentOptions(process.argv.slice(2))); console.log(`Built ${pages.length} languages in site/dist.`); }
  catch (error) { console.error(error.message); process.exitCode = 1; }
}
