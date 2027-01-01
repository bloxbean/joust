// The docs' sidebar: the site's order, which the AI artifacts (llms.txt, llms-full.txt) follow too.
// .jsc with npm is the default path: Start here and the tutorials use it, with Java in synced tabs where it applies.
// Java has its own group, "JOUST for Java" (Gradle, the Java subset, the Java runtime and its API references).
// The Aiken backend is a build option for .jsc contracts (Build, test and deploy), not a language.
// Previews (.jsc, the Aiken backend) carry a badge; anything not in a release yet says so in an Aside on its page.
export const SIDEBAR = [
  {
    label: 'Start here',
    items: [
      { label: 'Why JOUST', slug: 'start/why-joust' },
      { label: 'Install JOUST', slug: 'start/install' },
      { label: 'Quick start', slug: 'start/quick-start' },
      { label: 'Your first contract', slug: 'start/first-contract' },
      { label: 'How JOUST works', slug: 'start/how-it-works' },
      { label: 'For Aiken developers', slug: 'start/for-aiken-developers', badge: { text: 'Preview', variant: 'caution' } },
      { label: 'Using Java? JOUST for Java', link: '/java/' },
    ],
  },
  {
    label: 'Tutorials',
    items: [
      { label: 'A counter dApp in the browser', slug: 'tutorials/counter-dapp' },
      { label: 'Deploy to preview', slug: 'tutorials/deploy-preview' },
      { label: 'Vault: deposits, time and payouts', slug: 'tutorials/vault' },
      { label: 'Escrow and crowdfunding', slug: 'tutorials/escrow-crowdfund' },
      { label: 'Token balances in a BigMap', slug: 'tutorials/token-merklemap' },
      { label: 'Bank: owned objects', slug: 'tutorials/bank-owned-objects' },
      { label: 'Pool: batched intents', slug: 'tutorials/pool-batched-intents' },
      { label: 'DEX: native assets and LP tokens', slug: 'tutorials/dex-assets' },
      { label: 'Multisig treasury', slug: 'tutorials/multisig-treasury' },
      { label: 'Oracle and composition', slug: 'tutorials/oracle-composition' },
      { label: 'Staked vault and governance', slug: 'tutorials/staked-vault' },
      { label: 'Upgrading a contract', slug: 'tutorials/upgrades' },
    ],
  },
  {
    label: 'Writing contracts',
    items: [
      { label: 'State and lifecycle', slug: 'contracts/state-and-lifecycle' },
      { label: 'Ctx, funds and payouts', slug: 'contracts/ctx-and-funds' },
      { label: 'Authorisation', slug: 'contracts/authorization' },
      { label: 'Time', slug: 'contracts/time' },
      { label: 'Require and errors', slug: 'contracts/require-and-errors' },
      { label: 'Params, invariants and events', slug: 'contracts/params-invariants-events' },
      { label: 'BigMaps (MerkleMaps)', slug: 'contracts/merklemaps' },
      { label: 'Owned objects', slug: 'contracts/owned-objects' },
      { label: 'Keyed objects', slug: 'contracts/keyed-objects' },
      { label: 'Batched intents', slug: 'contracts/batched-intents' },
      { label: 'Native assets, mints and sends', slug: 'contracts/assets-mints-sends' },
      { label: 'Reads and composition', slug: 'contracts/reads-and-composition' },
      { label: 'Deposits', slug: 'contracts/deposits' },
      { label: 'Staking and governance', slug: 'contracts/staking-and-governance' },
      { label: 'Upgrades and migration', slug: 'contracts/upgrades' },
      { label: 'Fees and script size', slug: 'contracts/fees-and-size' },
      { label: 'Security model', slug: 'contracts/security-model' },
    ],
  },
  {
    label: 'The .jsc language',
    items: [
      { label: '.jsc guide', slug: 'languages/jsc', badge: { text: 'Preview', variant: 'caution' } },
      { label: '.jsc reference', slug: 'languages/jsc-reference' },
      { label: '.jsc standard library', slug: 'languages/jsc-std' },
      { label: 'Editors', slug: 'languages/editors' },
    ],
  },
  {
    label: 'Build, test and deploy',
    items: [
      { label: 'Projects and the joust CLI', slug: 'apps/cli-and-projects' },
      { label: 'Testing', slug: 'contracts/testing' },
      { label: 'Verifying a contract', slug: 'apps/verification' },
      { label: 'The playground', slug: 'apps/playground' },
      { label: 'On-chain backends: JuLC and Aiken', slug: 'languages/aiken-backend', badge: { text: 'Preview', variant: 'caution' } },
      { label: 'Networks and chain providers', slug: 'apps/networks-and-providers' },
    ],
  },
  {
    label: 'Apps in TypeScript and JavaScript',
    items: [
      { label: 'Calling contracts from TypeScript', slug: 'apps/javascript-clients' },
      { label: 'Generated TypeScript types', slug: 'languages/typescript' },
      { label: 'Wallets', slug: 'apps/wallets' },
      { label: 'Pages: worker, Vite, static builds', slug: 'apps/pages' },
      { label: 'Keyed objects in TypeScript', slug: 'apps/keyed-objects-js' },
      { label: 'BigMap mirrors', slug: 'apps/map-mirrors' },
    ],
  },
  {
    label: 'JOUST for Java',
    items: [
      { label: 'JOUST for Java', slug: 'java' },
      { label: 'Quick start: Java & Gradle', slug: 'start/quick-start-java' },
      { label: 'The Java contract subset', slug: 'languages/java' },
      { label: 'Gradle builds', slug: 'apps/gradle-builds' },
      { label: 'The Java off-chain runtime', slug: 'apps/java-runtime' },
      { label: 'Testing with StateHarness', slug: 'java/testing' },
      { label: 'Annotations', slug: 'reference/annotations' },
      { label: 'State API (julc-state-api)', slug: 'reference/state-api' },
      { label: 'Java runtime API', slug: 'reference/java-runtime-api' },
    ],
  },
  {
    label: 'Reference',
    items: [
      { label: 'The joust CLI', slug: 'reference/joust-cli' },
      { label: 'joust.config.json', slug: 'reference/config' },
      { label: '@julclang/state-client', slug: 'reference/state-client' },
      { label: '@julclang/joust-runtime', slug: 'reference/joust-runtime' },
      { label: 'Contract description', slug: 'reference/description-format' },
      { label: 'Examples', slug: 'reference/examples' },
      { label: 'The dev host protocol', slug: 'apps/dev-host' },
      { label: 'Troubleshooting', slug: 'reference/troubleshooting' },
      { label: 'Glossary', slug: 'reference/glossary' },
    ],
  },
  {
    label: 'AI',
    items: [
{ label: 'Using JOUST with AI', slug: 'ai' },
{ label: 'AI starter pack', slug: 'ai/starter-pack' },
{ label: 'llms.txt', link: '/llms.txt', attrs: { target: '_blank' } },
    ],
  },
  {
    label: 'Project',
    items: [
{ label: 'Status and roadmap', slug: 'project/status-and-roadmap' },
{ label: 'Architecture decisions', slug: 'project/architecture-decisions' },
    ],
  },
];
