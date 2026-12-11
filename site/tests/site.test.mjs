import test from 'node:test';
import assert from 'node:assert/strict';
import { mkdtemp, readFile, rm } from 'node:fs/promises';
import { tmpdir } from 'node:os';
import path from 'node:path';
import { loadProject, messagesFor, translationProblems, sourceHash, render, deploymentOptions } from '../scripts/lib.mjs';
import { build } from '../scripts/build.mjs';

test('changed English, missing text, and removed keys are detected before publishing', () => {
  const source = { title: 'A direct connection', body: 'Keep {count} posts.' };
  const catalogue = { messages: { title: { sourceHash: sourceHash(source.title), text: 'Прямая связь' }, body: { sourceHash: sourceHash(source.body), text: 'Хранить {count} постов.' } } };
  assert.deepEqual(translationProblems(source, catalogue), []);
  assert.match(translationProblems({ ...source, title: 'A lasting connection' }, catalogue).join(), /English source changed/);
  assert.match(translationProblems({ ...source, added: 'New' }, catalogue).join(), /missing translation/);
  assert.match(translationProblems({ title: source.title }, catalogue).join(), /obsolete translation key/);
  const missingPlaceholder = structuredClone(catalogue); missingPlaceholder.messages.body.text = 'Хранить посты.';
  assert.match(translationProblems(source, missingPlaceholder).join(), /placeholders changed/);
});

test('translations stay plain text and missing template values fail visibly', () => {
  assert.equal(render('<h1>{{title}}</h1>', { title: '<script>"bad"</script>' }), '<h1>&lt;script&gt;&quot;bad&quot;&lt;/script&gt;</h1>');
  assert.throws(() => render('{{unknown}}', {}), /Unknown template token/);
  assert.throws(() => render('{{{title}}}', { title: '<b>Untrusted</b>' }), /Unknown trusted template token/);
});

test('project subdirectory is explicit and unsafe deployment paths are rejected', () => {
  assert.deepEqual(deploymentOptions(['--base', '/NeverMute', '--url', 'https://nevermute.github.io/NeverMute']), { base: '/NeverMute', siteUrl: 'https://nevermute.github.io/NeverMute' });
  assert.throws(() => deploymentOptions(['--base', '/../other']), /Invalid site base/);
  assert.throws(() => deploymentOptions(['--url', 'javascript:alert(1)']), /HTTPS/);
  assert.throws(() => deploymentOptions(['--url', 'https://example.com/?private=value']), /query or fragment/);
});

test('all public languages are complete and generate linked static pages without JavaScript', async () => {
  const project = await loadProject();
  for (const locale of project.locales) assert.equal(Object.keys(await messagesFor(project, locale)).length, Object.keys(project.english).length);
  const output = await mkdtemp(path.join(tmpdir(), 'nevermute-site-test-'));
  try {
    const pages = await build({ output });
    assert.equal(pages.length, project.locales.length);
    for (let index = 0; index < pages.length; index++) {
      const html = await readFile(pages[index].file, 'utf8');
      assert.ok(!html.includes('{{'), 'No unresolved template tokens');
      assert.ok(html.includes(`lang="${project.locales[index].lang}"`));
      assert.ok(html.includes(project.releases.android.url));
      assert.ok(html.includes('hreflang="zh-Hans"'));
      assert.ok(html.includes('hreflang="x-default"'));
      assert.ok(html.includes('/NeverMute/ru/'));
      assert.ok(html.includes('/NeverMute/assets/styles.css'));
      const ids = [...html.matchAll(/\bid="([^"]+)"/g)].map(match => match[1]);
      assert.equal(new Set(ids).size, ids.length, 'Section IDs are unique');
      for (const link of html.matchAll(/href="#([^"]*)"/g)) assert.ok(link[1] && ids.includes(link[1]), `Invalid section link ${link[0]}`);
    }
  } finally {
    assert.equal(path.dirname(output), tmpdir());
    assert.ok(path.basename(output).startsWith('nevermute-site-test-'));
    await rm(output, { recursive: true, force: true });
  }
});
