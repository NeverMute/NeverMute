# NeverMute public website

This is the nontechnical project website, published with GitHub Pages at **https://nevermute.github.io/NeverMute/** after Pages is enabled in repository settings. It explains the idea, offers the current Android release, and identifies desktop clients and server packages as planned. It does not invent downloads or installation commands for unreleased products.

## Build and preview

Use Node.js 22 or later. There are no third-party build dependencies, browser trackers, external fonts, or runtime translation requests.

```sh
cd site
npm test
npm run check
npm run build -- --base /NeverMute --url https://nevermute.github.io/NeverMute
npm run serve
```

Open **http://127.0.0.1:4173/NeverMute/**. The generated `dist/` directory is ignored by Git and is the only directory uploaded to Pages. English is at the root; Russian, Spanish and Simplified Chinese are at `/ru/`, `/es/` and `/zh/`. All content and language links work without JavaScript.

## English is the source

Edit public text in [`content/en.json`](content/en.json). The HTML structure lives in [`templates/home.html`](templates/home.html), styles and interaction code in `assets/`, and application release links in [`releases.json`](releases.json).

Every translation entry in `locales/<code>.json` has a `text` and the SHA-256 `sourceHash` of its exact English source string. The build rejects missing strings, obsolete keys, changed placeholders, and translations whose English source has changed. It never silently publishes an old translation as current. The initial RU, ES and Simplified Chinese catalogues were authored and reviewed as part of this website.

After editing English:

```sh
npm run i18n:sync
npm run i18n:translate -- --all --dry-run
```

Sync adds new keys and preserves existing translations. The dry run reports only the changed or missing messages and makes no network requests. Update those entries, review the result, and commit English and translated catalogues together. Build and deployment automatically generate every language version from the shared template and these catalogues.

### Optional automatic translation

`npm run i18n:translate -- --all` sends only changed or missing English strings to DeepL. It needs `DEEPL_API_KEY` in your local environment. The script selects the documented Free or Pro endpoint from the key suffix, saves results with their source hashes, and marks machine-written entries with `origin: "machine"`. Review those entries before publishing. It does not run during normal builds or deployments, and this site's creation did not call a translation API. Never commit API keys or put them in browser code.

DeepL is an optional external authoring service with its own account, limits and billing; it is not required to build, host, or read the website. See [DeepL authentication](https://developers.deepl.com/docs/getting-started/auth) and [text translation](https://developers.deepl.com/api-reference/translate/request-translation).

### Add a language

1. Add its URL code, HTML language tag, native display name and optional DeepL target code to `locales.json`.
2. Run `npm run i18n:sync` to create its catalogue.
3. Translate its strings manually or run `npm run i18n:translate -- --locale <code>` with your API key.
4. Review the text, run tests and build, and commit the new catalogue and registry entry. Navigation, language alternatives and the sitemap pick it up automatically.

## Downloads and server status

Update `releases.json` when a verified Android release is published. The download is a direct GitHub release asset, not a mirrored APK. Keep the version, SHA-256, size and checksums URL together. Windows, Linux and server entries remain `null` until real packages exist. Their installation instructions should be added only when those packages can actually be installed and tested. DEB/RPM are planned server formats; Flatpak/AppImage belong to the planned Linux desktop client.

## GitHub Pages deployment

The workflow is [`.github/workflows/website.yml`](../.github/workflows/website.yml). Website changes on `codex/project-website` build and deploy automatically; pull requests run checks without deploying. The Android development branch and `main` are preserved.

One-time repository-owner setup: **Settings → Pages → Build and deployment → Source → GitHub Actions**. The `github-pages` environment must allow deployment from `codex/project-website`. The workflow token has deployment permissions only; it cannot perform this initial administrative setup. While Pages is disabled, the workflow builds and uploads the site artifact, skips deployment, and explains this setup in its summary. Enable Pages, then choose **Re-run all jobs** to publish the first build. Future website pushes deploy automatically.
