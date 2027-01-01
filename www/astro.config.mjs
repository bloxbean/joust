// @ts-check
// The JOUST docsite: a custom landing page (src/pages/index.astro) and Starlight docs (src/content/docs). The llms
// integration publishes the AI artifacts (/llms.txt, /llms-full.txt, /ai/starter-pack.md, /ai/catalog.json).
import { readFileSync } from 'node:fs';
import { defineConfig } from 'astro/config';
import starlight from '@astrojs/starlight';
import llmsIntegration from './scripts/llms-integration.mjs';
import { SITE } from './site.config.mjs';
import { SIDEBAR } from './sidebar.mjs';

// .jsc is JOUST's contract language: its TextMate grammar (js/vscode-joust, ADR-0018 D13; ADR-0021 D9) highlights both versions.
const jscGrammar = JSON.parse(readFileSync(new URL('../js/vscode-joust/syntaxes/jsc.tmLanguage.json', import.meta.url), 'utf8'));

export default defineConfig({
  site: SITE.url,
  // Moved pages keep their old address (READMEs and search engines link them).
  redirects: { '/start/quick-start-npm/': '/start/quick-start/' },
  integrations: [
    starlight({
      title: 'JOUST',
      description: SITE.description,
      // The Knight emblem: navy on the light theme, #eef2fd on the dark one (docs/assets/logo/ in the repository).
      logo: { light: './src/assets/joust-emblem.svg', dark: './src/assets/joust-emblem-on-dark.svg', replacesTitle: false },
      favicon: '/favicon.svg',
      social: [{ icon: 'github', label: 'GitHub', href: SITE.repo }],
      editLink: { baseUrl: `${SITE.repo}/edit/main/www/` },
      lastUpdated: false,
      customCss: ['./src/styles/starlight.css'],
      components: { Head: './src/components/overrides/Head.astro' },
      expressiveCode: {
        themes: ['github-dark-default', 'github-light'],
        shiki: { langs: [jscGrammar] },
        styleOverrides: { borderRadius: '0.6rem' },
      },
      sidebar: SIDEBAR,
    }),
    llmsIntegration(),
  ],
});
