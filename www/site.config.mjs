// One place for the site's identity: its URL (canonical links, llms.txt), repository and summary.
export const SITE = {
  url: process.env.JOUST_SITE_URL ?? 'https://joust.julc.dev',
  repo: 'https://github.com/bloxbean/joust',
  name: 'JOUST',
  tagline: 'State Contract Simplified',
  description:
    'JOUST: Cardano smart contracts as state and actions, in .jsc or Java. It generates the validator (JuLC or Aiken) and typed TypeScript and Java clients.',
};
