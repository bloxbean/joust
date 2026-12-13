// The npm build publishes flat client and script paths. Preflight them as a set before accepting
// any manifest or writing any output. Keep builds portable across case-sensitive and insensitive filesystems.
export function outputCollision(contracts, validators = []) {
  const names = new Map([['contracts.json', 'the contract bundle'], ['validators.json', 'the validator list']]);
  function claim(item, suffixes) {
    const owner = item.packageName + '.' + item.name;
    for (const suffix of suffixes) {
      const path = item.name + suffix;
      const key = path.normalize('NFC').toLowerCase();
      const previous = names.get(key);
      if (previous) return `${previous} and ${owner} both write ${path}. Choose distinct names for generated files.`;
      names.set(key, owner);
    }
  }
  for (const contract of contracts) {
    const error = claim(contract, ['.js', '.d.ts', '.json', '.plutus']);
    if (error) return error;
  }
  for (const validator of validators) {
    const error = claim(validator, ['.plutus']);
    if (error) return error;
  }
}
