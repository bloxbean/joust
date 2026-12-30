# ADR-0016: Keyed objects — one UTxO per key, unique per instance, in a sorted on-chain list

**Status:** Accepted (r8), accepted by the maintainer on 2026-11-11. M1–M3 implemented and merged (PR #37, `f73ea02`)
**Date:** 2026-11-09
**Builds on:** ADR-0001 (A: I1–I14), ADR-0003 (owned objects: I18–I21), ADR-0007 (reserved token kinds: I27), ADR-0009
(invariants, quorums), ADR-0012 (several owned types: I42, I43), ADR-0011 (composition), ADR-0013 (page verifier),
ADR-0015 (npm parity).
**Implementation:** M1–M3 are implemented in PR #37 (see the implementation notes and reviews after §10); M4, keyed
types in asset-aware contracts, is a follow-up ADR.
**Risk:** high. Anyone may spend a *neighbour's* UTxO to relink it. A mistake here moves other users' funds, breaks
uniqueness, or makes keys impossible to insert or remove for good.

## 1. Context

Owned objects (ADR-0003) give each user their own UTxO, so users never contend. But an object is named by the seed it
was created from (`0x4F ‖ blake2b_224(seed)`), and a minting policy cannot see tokens minted in earlier transactions.
So no validator can tell whether an object already exists *for a given key*. Use cases that need exactly that:

- at most one ballot per voter, one claim per address, one position per account (at a time, or ever: D10);
- a name registry or an allow-list whose entries are their own UTxOs (and update in parallel);
- looking an object up by its key, instead of by a seed only its creator knows.

Today the only way to get key uniqueness is a `MerkleMap` in the instance (ADR-0002): every create, update and delete
then writes the one instance UTxO, so writes serialise through it. Issue #22 ("sharded state") and the research doc
(`docs/research/state-oriented-contracts-research.md` §3, `SHARDED` storage: "existence/uniqueness via sorted linked
list or minted key-NFT") asked for this layout; it was never built.

Facts this design relies on:

| # | Fact | Source |
|---|---|---|
| F1 | An asset name is at most 32 bytes | Conway CDDL, `cardano-ledger@7827506b`, `eras/conway/impl/cddl/data/conway.cddl` line 52: `asset_name = bytes .size (0 .. 32)` |
| F2 | A transaction has one redeemer per minting policy, so one JOUST mint redeemer (`Lifecycle`) per contract per transaction. One redeemer *could* describe several operations; this ADR chooses one structural operation per redeemer (§5) | ADR-0003 r2 (Security 9), ADR-0012 D1 |
| F3 | A spend validator can read its own policy's mint redeemer from `tx.redeemers()` (`mintMatches`), as it reads the map verifier's | `ValidatorGenerator.java:1696–1708`; ADR-0002 D9 |
| F4 | Reserved token names today: 32 bytes (instance), 29 bytes `0x4F…` (object), 29 bytes `0x49…` (intent). `isReserved` exists only in asset-aware contracts and keeps user mints (`ByAction`) and method values off these names | ADR-0007 D2b, I27; `ValidatorGenerator.java:1486–1490, 1581` |
| F5 | `BurnInstance` (also used for objects) requires every policy entry to be −1 (`onlyBurns`); only in asset-aware contracts does it also require reserved names | `ValidatorGenerator.java:1966–1980`; ADR-0003 D3 |
| F6 | JuLC exposes `Builtins.lessThanByteString` (Plutus V3): unsigned lexicographic order, a proper prefix sorts first; its JVM body uses `Arrays.compareUnsigned` | `julc-stdlib/.../Builtins.java:370–372` |
| F7 | A contract with owned objects cannot `@Destroy` its instance, and each owned type needs an `@OwnedDestroy` without `@Shared` (an escape hatch) | ADR-0003 r2, ADR-0012 D1; `ContractReader.java:354–362` |
| F8 | The sorted-linked-list pattern: each element a UTxO with a unique NFT and a `next` link; insert consumes the predecessor ("anchor") and checks `anchor < new < anchor.next`; structural checks live in the minting policy | Scalus docs, "Linked List" design pattern, https://scalus.org/docs/design-patterns/linked-list (unversioned page, fetched 2026-11-09; the rules used are restated in §8) |
| F9 | `datumFits` is a runtime check of the datum actually written; `maxDatumBytes` is one declared constant (16..8192) from which `minAda` is derived; integers serialise in CBOR by magnitude | `ValidatorGenerator.java:2040`; `ContractReader.java:280–303, 519–521`; JuLC `PlutusDataCborEncoder` |
| F10 | The runtime refuses an applied script over 15,000 bytes (room for the publishing transaction) | `StateContractHandle.java:156–167` |
| F11 | A type may have several `@OwnedInit` methods; each gets its own creation variant | `ContractReader.java:264–270, 355–360`; `ValidatorGenerator.java:139` |
| F12 | A destroy today allocates everything the UTxO holds, deposit included (`ctx.balance` = all of it; payouts == in + received) | ADR-0001 D3/I8; `ValidatorGenerator.java:354, 389, 423` |
| F13 | A validity interval is `[lower, upper)` with finite bounds checked by the generator; the runtime builds windows of at least one slot; `upper − lower ≤ maxValidityMs` (≥ 60 s) | `ValidatorGenerator.java:2083–2092`; `Window.java:39`; ADR-0001 D3 |

## 2. Threat model and trust assumptions

- **Untrusted:**
  - every transaction builder;
  - other users: they may insert next to you, churn your neighbours, own the node before yours, or race you for a key;
  - the chain provider and indexer the runtime reads: they may hide nodes or return stale or fabricated ones;
  - the prepare service and the Wasm engine (ADR-0013/0015): the page verifies what they prepare (D11).
- **Trusted:**
  - the ledger's phase-1 and phase-2 rules, including the exact-redeemer-set check (every script input, mint and
    withdrawal runs its script; no extraneous redeemers) and mempool admission (a transaction whose lower bound lies in
    the future is not admitted);
  - blake2b-224 collision resistance;
  - JuLC compiling the generated validator faithfully, as for every JOUST contract.
- **At stake:**
  - *funds:* every node's value. A relink spends a node without its owner's signature, so its continuing output is
    pinned (D4b);
  - *uniqueness:* at most one token per (instance, type, key). Removal frees a key, so this is "at a time" unless the
    type has only retiring exits (D10);
  - *liveness:* the list must stay well formed, and every owner must be able to leave with their funds. The retiring
    exit spends only the owner's own UTxO (D10, required by D1). It is guaranteed against third parties under three
    conditions:
    - `C > 0`. With `C = 0`, an attacker can chain relinks of a node in the mempool, so the node always has a pending
      spend;
    - **every party that keyed owned actions authorize is cooperative.** D1 requires each keyed action to be
      authorized, so an anonymous third party cannot spend the node by an action. But an action may authorize someone
      other than the owner (`@SignedBy` of another field, a `@Quorum` of a council, an `@AuthorizedBy` governor). That
      party can spend the node every block and keep racing the owner's retire, as with plain owned objects (ADR-0003's
      escape-hatch risk). The processor warns when a keyed action's authority is not the retire's `@SignedBy` field
      (D1);
    - the retire itself carries no gate that a third party controls (D1), and its body depends on nothing a third
      party controls: no `@Shared`, no `@Reads`, and no `Require` on anything but the node and `Ctx`. The processor
      checks the first two; the third is the author's responsibility.
- **Adversarial churn** (mitigated). Without limits, an attacker could keep a node permanently "in flight", spending it
  with `Link` every block: insert a throwaway key next to it, remove it, insert again. That blocks the owner's updates
  and the inserts into the gaps around it, for fees only. The `Link` cooldown (D9) forces at least `C` between relinks
  of a node, so the owner has exclusive intervals. The retiring exit needs no neighbour at all.
- **Accepted residual risks**, each at the attacker's cost in fees:
  - *Gap blocking.* The owner of the node just before a gap can update it with owned actions every block, which delays
    inserts into that gap and removals of the node after it. Retiring is unaffected.
  - *Timed races.* Under the cooldown, a gap's next structural operation is a race at a known instant (`linkedAt + C`).
    A third party can contest it with one transaction per `C` (about 1,440 a day at 60 s), alternately inserting and
    removing a throwaway key. That delays others' inserts into that gap. The runtime submits at the expiry instant and
    retries (D7).
  - *Squatting.* Where the key is not bound to a signer, anyone can take a victim's key first (front-running). D1's
    `signedKey` and a processor warning address the common case.
- **Out of scope:** privacy (keys are public), and fairness between honest users racing for the same gap.

## 3. Decision

### D1. Declaring a keyed type

An `@Owned` record becomes keyed by naming one of its `byte[]` components as its key:

```java
// Illustrative only.
@Owned(key = "voter", maxKeyBytes = 28, signedKey = true)
public record Ballot(byte[] voter, BigInteger choice) {}

@OwnedInit static Ballot cast(@Shared State s, byte[] voter, BigInteger choice, Ctx ctx) { ... }
@OwnedAction @SignedBy("voter")                  static Ballot change(Ballot b, BigInteger choice) { ... }
@OwnedDestroy(retire = true) @SignedBy("voter")  static JulcList<Payout> leave(Ballot b, Ctx ctx) {
    // Everything but the deposit (D10). A node holding only its deposit pays nothing: payouts must be positive (I7).
    return ctx.balance().signum() > 0 ? Payouts.of(b.voter(), ctx.balance()) : Payouts.none();
}
```

Rules, checked by the processor:
- **The key.** `key` names a `byte[]` component of the record. `maxKeyBytes` is between 1 and 64 (default 32). The
  64-byte limit exists because Plutus `serialiseData` encodes byte strings over 64 bytes in chunks, which would break
  the size rule in D2.
- **The key is fixed** for the object's life (I50). Changing a key means retiring (or removing) and inserting again, in
  two transactions.
- **Binding the key to a signer.** With `signedKey = true`, the key must be a 28-byte key hash that signed the insert
  (a generated check, I53). Otherwise binding is the method's job (`Require`). The processor warns when a keyed
  `@OwnedInit` neither uses `signedKey` nor compares the key with `ctx.caller()` (squatting, §2).
- **Initializers.** Several `@OwnedInit` methods are allowed per keyed type; each gets its own insert variant
  `Insert_<method>` (F11). Keyed types never get the seed-based `CreateObject` arm.
- **Exits (an error otherwise).** Each keyed type needs an `@OwnedDestroy(retire = true)` without `@Shared`. It is the
  escape hatch, since it needs nobody else (D10). It may carry `@SignedBy` and nothing that can stop the owner:
  `@Quorum`, `@AuthorizedBy`, `@ValidAfter`, `@ValidBefore`, `@Payable` and `@Reads` parameters are errors on it.
  Removing exits
  (`@OwnedDestroy` without `retire`, D5) are optional. A type with only retiring exits gives "once ever" uniqueness.
- **Every keyed `@OwnedAction` is authorized (an error otherwise):** it carries `@SignedBy`, `@Quorum` or
  `@AuthorizedBy`. An unauthorized keyed action would let anyone spend the node every block, without a cooldown, and so
  block its owner's retire (§2). The processor warns when the authority is anything but the retire's `@SignedBy` field
  (another field, a quorum, a governor): that party can delay the owner's exit (§2).
- **Checks shared with plain owned methods.** `@Invariant` and events apply to keyed methods as to plain owned methods
  (ADR-0009), and their generated output checks (invariants, reachable `@Quorum` shapes) run on inserted records and
  keyed action results (D4a, D6). As for every creation, an `@OwnedInit` cannot carry `@SignedBy`, `@ValidAfter`,
  `@ValidBefore`, `@Quorum` or `@AuthorizedBy` (there is no current state, `ContractReader.java:749–778`):
  initializers authorize with `Ctx` and `Require`, or with `signedKey`. Keyed actions and the removing destroy carry
  them as plain owned methods do.
- **Cooldown parameters (D9):**
  - `linkCooldownMs` (`C`) is 0, or between 60,000 and 3,600,000 (default 60,000);
  - `linkWindowMs` (`W`) is between 20,000 and `min(900,000, maxValidityMs)` (default `min(120,000, maxValidityMs)`).
    The 900 s cap keeps a won race from locking a gap for long. It is a cap on the on-chain rule, not a promise about
    the page: the runtime derives the effective window from the network's slot length and the page's limits (D7);
  - the runtime refuses to deploy where `W` is shorter than two slots of the target network, and warns where `W` is
    longer than the page verifier's window limit in that network's slots (`maxValiditySlots × slotLength`);
  - `C = 0` must be written explicitly. The processor's warning says that the retiring exit is then no longer guaranteed
    against churn (§2).
- **Limits, refused by the processor in this ADR** (§10 lists them as follow-ups):
  - keyed types in an **asset-aware** contract (`ContractIR.assetAware()`: any `Funds`, sends, mints, accepted assets,
    deposits or a `@Withdraw` handler);
  - keyed types with `MerkleMap` components;
  - `@Into` moves of keyed objects;
  - keyed types in contracts with `@Batched` actions or migration;
  - more than 16 keyed types in a contract;
  - two keyed types with the same simple name;
  - `maxDatumBytes` above 2048 in a contract with keyed types (the transaction envelope, D4c; the runtime also refuses
    keyed initializer and `@Init` arguments over 4,096 serialised bytes);
  - generated names (`Link`, `Remove_*`, `Insert_*`, `anchor`, `removed`) used by the contract.

### D2. Identity, layout, ordering, size

- **The key token.** `(policy, keyId)`, quantity 1, where
  `keyId = 0x4B ‖ blake2b_224(instance ‖ typeId ‖ key)` and `typeId = I2OSP(len(name), 1) ‖ utf8(name)` for the
  record's simple name (at most 255 bytes).
  - It is 29 bytes (F1), a new reserved kind (I44).
  - The instance id has a fixed 32 bytes and `typeId` is length-prefixed, so the preimage is unambiguous.
  - **`typeId` does not depend on declaration order.** The generated validator as a whole does: constructor tags
    follow declaration order, as today. Reordering records therefore changes the script (and its policy id), though not
    the scheme by which keys become token names.
  - Because the name is a function of the key, a client finds an object by key without knowing who created it (D7).
- **The datum.** The contract's datum is a sealed type. For each keyed type `T` it gains three variants, with
  constructor tags assigned by the generator and published in the description. They are distinct from `typeId` and from
  plain `Holding`s:
  - `Head_T(instance, next, linkedAt)`;
  - `Keyed_T(instance, next, linkedAt, value)`;
  - `Retired_T(instance, next, linkedAt, key)`.

  `value` is the user's record, so a live node's key is `value.<key>`. `next` is the next key in the list, or the
  empty byte string at the end. `linkedAt` is the time of the node's last relink (D9). Tag checks are generated
  whenever the contract has a keyed type, even when it has only one owned type (I42 amended).
- **The head.** Each (instance, keyed type) has a head with key `""` and token `keyId(instance, typeId, "")`. Real keys
  are non-empty (I46), so the head is the list's lower sentinel.
- **Value.**
  - A node holds `{lovelace: L, policy.keyId: 1}`, where `L` is at least `minAda` (the deposit, plus the owner's funds);
  - a head or a retired node holds `{lovelace: L ≥ minAda, policy.keyId: 1}`;
  - `minAda` is the contract's.
  - A relink may add lovelace and never remove it (D4b). A retire's output holds `in − payouts + t`, where the payouts
    are exactly `in − minAda` and `t ≥ 0` is a builder's top-up (D10). Neither changes any other asset.
- **The time domain.** `linkedAt` is 0 (a fresh head), or an upper validity bound in `[2³², 2⁶⁴)` POSIX ms. Every
  real chain time lies in that range, and every such integer serialises to exactly 9 CBOR bytes. A `Link` requires its
  upper bound in that range (I54).
- **The size rule (I13 amended).** Every keyed datum that the contract *creates or continues through a user method*
  must fit `maxDatumBytes` with:
  - its `next` replaced by a `maxKeyBytes`-long placeholder;
  - its `linkedAt` replaced by a 9-byte placeholder (2⁶³).

  That is, `datumFits(Keyed_T(instance, pad(maxKeyBytes), 2⁶³, value))` (D4a, D6). Heads and retired nodes have only
  fixed or bounded fields (an instance, a key and `next` of at most `maxKeyBytes`, a 9-byte time), so the processor
  checks statically that their worst case fits `maxDatumBytes`.
  - *Why a relink always fits:* a relink changes only `next` (to at most `maxKeyBytes`, at most a 2-byte CBOR header)
    and `linkedAt` (to 9 bytes), each within its placeholder's encoded size. So the relinked datum is never larger than
    the checked envelope. A relink needs no `datumFits` of its own (D4b).
- **Ordering** is `lessThanByteString` (F6): unsigned lexicographic, a proper prefix first (`"ab" < "ab00"`). The Java
  runtime, the JS client and the engine use the same order; shared vectors include `7f`/`80`, `ab`/`ab00` and the empty
  key. Monotonic keys (sequence numbers, timestamps) all insert at the tail and contend there. Such contracts should key
  by a hash of the value (Q2).

### D3. Heads are created with the instance

`CreateInstance` of a contract with keyed types `T₁…Tₖ` requires:
- **the mint under the policy is exactly** `{instanceId: 1, keyId(instance, typeId(T₁), ""): 1, …,
  keyId(instance, typeId(Tₖ), ""): 1}`, with no other entry (I1 amended, I45);
- **the instance output**, as today (A's creation checks);
- **for each head**, exactly one output holding its token:
  - at the state address, with no reference script;
  - an inline datum `Head_Tᵢ(instance, "", 0)`;
  - lovelace at least `minAda` and no other asset.

The seed makes the instance one-shot (I1), so its heads are one-shot too. Nothing else mints a head (I45), and heads
never burn. F7 already forbids destroying such an instance, so heads live as long as the contract, and their deposits
are a one-time cost of the instance. The runtime funds each head with `max(minAda, ledgerMin(head))`, and the page
verifier bounds what a wallet pays for heads (D11).

### D4. Insert: creating a keyed object

The transaction:
- spends the **anchor** `A` (the head, a node or a retired node of the same instance and type) with `Link`;
- mints exactly one token, `keyId(instance, typeId(T), key)`, with the mint redeemer
  `Insert_<m>(instance, anchor: TxOutRef, args…, [ctx])`, where `<m>` is the `@OwnedInit` method creating a `T`
  (one variant per method, F11);
- outputs `A` relinked (D4b), and the new node.

**D4a. The policy (`Insert_<m>`) checks:**
1. **The anchor.** `A` is an input, spent with the redeemer `Link`. It holds a `0x4B` token of this policy whose name
   equals `keyId(A.instance, typeId(T), key(A))` (I51), where `key(A)` is `""` for a head, `value.<key>` for a node and
   `key` for a retired node. `A.instance == instance`, and `A`'s constructor is `Head_T`, `Keyed_T` or `Retired_T`.
2. **The new key's place.** `key(A) < key`; `A.next == ""` or `key < A.next`; `1 ≤ length(key) ≤ maxKeyBytes` (I46).
3. **The cooldown** (D9, I54) on `A`.
4. **The mint.** Under the policy it is exactly `{keyId(instance, typeId(T), key): 1}`.
5. **The relinked anchor** satisfies `relinked(A, next := key)` (D4b).
6. **The new node.** Exactly one output holds the new token:
   - at the state address, with no reference script;
   - an inline datum `Keyed_T(instance, A.next, upperBound(tx), v)`, where `v = <m>(args, [shared], ctx)` and
     `v.<key> == key`;
   - satisfying the size rule (D2);
   - value exactly `minAda + received`, plus the token.
7. **The usual creation checks, all retained from `CreateObject`:**
   - the `Ctx` checks of ADR-0003;
   - the generated output checks (per-type `@Invariant`s and reachable `@Quorum` shapes, ADR-0009 D2/D4), on `v`;
   - `signedKey` when declared (I53);
   - the instance's reference input, only when `<m>` takes `@Shared`. It must hold `(policy, instance)` at the state
     address, as `sharedState` checks today. The anchor already proves the instance exists, since only its creation
     minted the head (I45).

**D4b. `relinked(X, next := n)`**, shared by insert and remove (I48): exactly one output holds `X`'s token, and it:
- sits at the same address as `X`, with no reference script;
- carries an inline datum equal to `X`'s with exactly two fields replaced, `next := n` and
  `linkedAt := upperBound(tx)`;
- holds at least `X`'s lovelace, and exactly `X`'s other assets (none, in this ADR).

The extra lovelace lets anyone top up a deposit that a raised `coinsPerUTxOByte` has left short. On chain it is a gift
to the node's owner, or stays locked in a head or a retired node. It is never taken out of the anchor. Off chain, the
page bounds it by its own allowance and counts it in the wallet's net outflow; it is not a payment covered by what
the script releases (D11).

There is no `datumFits` check here: by the size rule, any `n` of at most `maxKeyBytes` and any `linkedAt` in the time
domain fit (D2).

**The anchor's spend (`Link`).** It checks, in its own arm:
- its token is a `0x4B` token (I52);
- the policy's mint redeemer, decoded by constructor tag, is an `Insert_*` of its own type, or `Remove_T` of its own
  type, naming this exact input (`TxOutRef`) as its anchor.

Every other check runs once, in the policy (F8's coupling). Since there is one mint redeemer per policy (F2), at most
one `Link` spend of a policy passes per transaction, so a second node cannot ride along unchecked.

**D4c. The transaction envelope.** With `maxDatumBytes` at most 2048 (D1), the estimates are:
- *An insert:* two inline datums of at most 2,048 bytes each. On top of that:
  - the initializer's serialised arguments, up to the 4,096 bytes the runtime admits for a keyed initializer (a
    documented client limit; larger arguments are refused before building);
  - inputs, the mint, the redeemers, a few signatures, and the reference inputs (scripts are read by reference).

  That stays under the 16,384-byte transaction limit, with roughly 6 KB to spare.
- *An instance creation* in a keyed contract carries:
  - the instance datum (at most 2,048 bytes);
  - the `@Init` arguments, which the runtime bounds to 4,096 serialised bytes in a keyed contract;
  - 16 heads at about 120 bytes each;
  - the seed input, the mint and the witnesses.

  That is again about 9 KB.
- *A composition* may add other calls. Its size is the builder's responsibility, and the ledger refuses an oversized
  transaction (no safety impact). The envelope above is what JOUST guarantees for a keyed call on its own.

These are estimates. M2's capacity tests build the worst cases on DevKit.

### D5. Remove: destroying a keyed object and freeing its key

The transaction:
- spends the node `N` with its removing `@OwnedDestroy` redeemer (the owner's logic: payouts, `@SignedBy`);
- spends its predecessor `P` with `Link`;
- burns `N`'s token with `Remove_T(anchor: TxOutRef, removed: TxOutRef)`.

- **The policy** checks:
  - `anchor ≠ removed`, and both are inputs of this instance and type, with I51 for both;
  - `P` is spent with `Link`; `P`'s constructor is `Head_T`, `Keyed_T` or `Retired_T`, and `N`'s is `Keyed_T` (never
    a head or a retired node);
  - `P.next == N.key`, and the cooldown on `P` (D9);
  - the mint under the policy is exactly `{keyId(N): −1}`;
  - `relinked(P, next := N.next)`, and no output holds `N`'s token.
- **`N`'s removing arm** runs the user's destroy, which must allocate everything, deposit included (F12, A's I8). It
  requires the mint redeemer to be `Remove_T` naming its own input as `removed` (I49). The `Ctx`, annotation and
  payout checks of a plain owned destroy are retained.
- **`BurnInstance` refuses `0x4B` tokens in contracts with keyed types** (F5): its generated `onlyBurns` checks names
  there (I49). A burn without a relink would leave `P.next` pointing at a key nobody holds, and the keys between it and
  the old `N.next` could never be inserted again.
- **Liveness.** Removing needs `P`, so anyone can delay it:
  - `P`'s owner, by updating `P`;
  - a third party, by contesting `P`'s cooldown (§2).

  A removing exit is therefore never the escape hatch; the required retiring exit is (D1, D10).

### D6. Every other spend of a node keeps the list

- **A keyed node's `@OwnedAction` arms** check:
  - the token kind (I52), the constructor tag `Keyed_T` (I42), and the datum/token binding (I51);
  - that the continuing output holds the node's own token, and that its datum keeps `instance`, `next`, `linkedAt` and
    `value.<key>` (I50);
  - the size rule (D2);
  - everything a plain owned action checks: `Ctx`, annotations, value and payouts, and the generated output checks
    (invariants, quorum shapes).
- **A head is only ever spent with `Link`.** No user method runs on a head, and no retired node takes owned actions.
- **A plain owned arm** (`isObjectToken`, `0x4F`) never accepts a `0x4B` token, and a keyed arm never accepts a `0x4F`
  token (I52).

### D7. Client and runtime (Java)

- **Lookup by key.** `<Type>Object <type>(byte[] key)` computes `keyId` and asks the provider for the UTxO holding that
  unit. That is one query where the provider can filter by asset (Yaci Store and Blockfrost); otherwise (Ogmios) the
  runtime lists the state address.
- **Validating every result.** It checks the policy and token, the address, the constructor, the instance and the
  key's binding (I51). It reports "not found" as *the provider returned nothing*, never as proven absence, which needs
  Q3.
- **Retired keys.** `<type>(key)` returns a handle whose state is "retired" (no actions). `exists(key)` is true (the
  key is taken). `keys()` lists retired keys, marked.
- **Insert.**
  1. The runtime fixes the transaction's validity window, in slots of the target network, before any method runs. Its
     length is at most `W`, `maxValidityMs` and every composed call's window. When the call goes through a page
     (ADR-0013), it also keeps the page's absolute limits: a start at most `maxStartSlots` and an upper bound at most
     `maxValiditySlots` after the current slot, both converted with the network's slot length (`Window`,
     `SlotChainTime`).
  2. It runs the `@OwnedInit` method on the JVM within that window to learn the key.
  3. It lists the type's nodes. keyIds are hashes, so it lists every UTxO at the state address and decodes the datums,
     keeping this instance's and type's.
  4. It chooses the anchor `A` with `key(A) < key && (A.next == "" || key < A.next)`. When `C > 0` and `A`'s cooldown
     ends after the window's start, it moves the window's start to the first slot whose time is at least
     `A.linkedAt + C` (rounding up, not down), and starts again at step 1, a bounded number of times. When `C = 0` it
     never waits.
  5. When it has waited for a cooldown, it prepares the call only once the window chosen in step 1 satisfies the page's
     limits (its start at most `maxStartSlots` ahead and its upper bound at most `maxValiditySlots` ahead), shortening
     the window if needed, and submits at the expiry. It may send the same signed bytes to several relays.
- **Remove** finds the predecessor the same way. **Retire** (D10) needs no neighbour.
- **Retries never resubmit.** Following ADR-0001 D14, a transaction that was accepted, or whose fate is unknown (an
  ambiguous submission), is never automatically rebuilt.
  - With several relays, the outcome is transaction-wide. Any acceptance, or any unresolved delivery (a timeout, an
    unknown answer), dominates every rejection.
  - Rebroadcasting the *same signed bytes* is always allowed.
  - **A designated input for the whole series.** Before the first attempt of a logical operation (a call or a
    composition), the runtime designates one ordinary wallet UTxO and spends it in **every** attempt of that
    operation, the first included. Conflict is not transitive, so conflicting only with the attempt just before is not
    enough. Any two attempts then share that input, so at most one of the whole series can ever be included, whatever
    any relay or provider claims, and no evidence of non-inclusion is needed. Relays and providers are untrusted (§2).
  - The designated input is never replaced, not even when it appears spent: an apparently spent input may mean an
    earlier attempt landed. It is reserved for its operation: two concurrent operations of one wallet in one JVM never
    share one (M2's multi-thread test funds the wallet with at least as many ADA-only UTxOs as threads).
  - Building *another* transaction after a rejection is allowed only while the designated input can be spent in it.
    Otherwise the runtime raises the existing `PendingTransactionException` (`TxRunner`) and leaves the decision to the
    caller.
  - A rebuild redoes the whole call or composition: the window, every method's JVM result, the shared references and
    the anchor. It may produce a different key, when the key depends on `Ctx`; the conflict rule keeps both keys from
    being inserted.
- **Traversal.** `keys()` walks from the head. A missing link, a duplicate or a cycle in a provider's answer is reported
  as an inconsistent snapshot. It cannot exist on chain (I47).
- **The provider's power.** A lying provider can make a structural call fail, or make a read (`exists`, `keys`)
  wrong. It cannot make the runtime build a transaction that breaks an invariant, because the anchor is checked
  on-chain.
- **Compose (ADR-0011).** In the Java runtime, inserts, removes and retires run inside `Compose`, alongside other
  calls. The compatibility matrix (per contract, per transaction) is in §3.1. A page refuses compositions that contain
  a keyed call, for now (D11). The runtime refuses before building:
  - two structural operations (insert or remove) of one contract;
  - a structural operation together with a `CreateObject`, `BurnInstance` or another mint of the same policy;
  - any *additional* call whose input is also the anchor, predecessor or removed node of a structural operation in the
    same transaction (role overlap). A removal's own required destroy of `N` is part of the operation, not an
    additional call;
  - a composition whose calls' windows cannot fit a `Link` window (at most `W`, starting at or after the anchor's
    cooldown).
- **Runtime changes:**
  - `StateInstance`'s creation mints the heads, each funded with `max(minAda, ledgerMin(head))`;
  - `OwnedObject` gains keyed creation (no seed; an anchor);
  - `TxRunner`'s expected continuing state allows the relinked anchor beside the call's own output;
  - `Window` respects `W`.

### D8. Invariants

**New invariants:**

| ID | Invariant | Decisions |
|---|---|---|
| I44 | In a contract with keyed types, keyed and head tokens are 29 bytes `0x4B ‖ blake2b_224(instance ‖ typeId ‖ key)`, a reserved kind there (I27 amended): no user mint or method value may use the name. Contracts without keyed types are unchanged | D2 |
| I45 | Exactly one head per (instance, keyed type), minted only by `CreateInstance` (whose mint under the policy is exactly the instance token plus the heads), with key `""`; heads never burn | D3 |
| I46 | A keyed token is minted only by an `Insert_*` of its type, alone under the policy, with a `Link`-spent anchor of the same instance and type such that `key(A) < key`, (`A.next == ""` or `key < A.next`), and `1 ≤ len(key) ≤ maxKeyBytes` | D4 |
| I47 | **List integrity:** for each (instance, type), following `next` from the head visits strictly increasing keys. The set visited is exactly the set of `0x4B` units of that instance and type with total supply 1, live or retired, and no such unit has another quantity. Uniqueness: two tokens of one key would need two positions in a strictly increasing list. *(Global; proved per operation in §3.1, and tested by the ledger-model test, §8)* | D3–D6, D9, D10 |
| I48 | A `Link` spend is valid only when the policy's mint redeemer is an `Insert_*`/`Remove_T` of the node's type naming that input as anchor. The anchor continues by `relinked` (D4b): same address, no reference script, the datum with only `next` and `linkedAt` replaced, lovelace not lower, other assets exact | D4, D5 |
| I49 | A keyed token burns only by `Remove_T`, which spends `N` (a `Keyed_T`, ≠ the anchor) and its predecessor `P` (`P.next == N.key`) and relinks `P` to `N.next`. `BurnInstance` refuses `0x4B` tokens; a removing `@OwnedDestroy` requires `Remove_T` naming its own input | D5 |
| I50 | Owned actions on a keyed node continue its own token with `instance`, `next`, `linkedAt` and the key unchanged, and satisfy the size rule and the plain owned checks | D6 |
| I51 | A node's token name is `keyId(datum.instance, typeId(T), key(datum))`, checked whenever a node is spent or used as an anchor or a removed node | D4–D6, D10 |
| I52 | Token kinds decide arms: `0x4B` tokens take only `Link` (heads, nodes, retired nodes), keyed owned arms of their own type (`Keyed_T`), and retire (`Keyed_T`); `0x4F` tokens take only plain owned arms; 32-byte tokens take only shared arms | D2, D4, D6, D10 |
| I53 | With `signedKey`, the inserted key is a 28-byte key hash among the transaction's signatories | D1, D4 |
| I54 | **Cooldown and window.** A `Link` spend requires finite bounds `[lower, upper)` with `upper − lower ≤ W` and `upper ∈ [2³², 2⁶⁴)`. When `C > 0` it also requires `lower ≥ A.linkedAt + C`. In both cases it sets `linkedAt := upper` | D2, D9 |
| I55 | **Retire.** The node continues as `Retired_T(instance, next, linkedAt, key)` with its own token and no other asset under the policy. Its method sees `ctx.balance = in − minAda` and `received = 0`. Its payouts total exactly `ctx.balance`, each tagged (I7). The continuing output holds `minAda + t` lovelace, where `t ≥ 0` is paid by the transaction builder. Its unit is neither minted nor burned | D10 |

**Amended invariants:**

| ID | Before | After (in contracts with keyed types) | Decision |
|---|---|---|---|
| I1 | One seed → exactly one thread token minted | One seed → the instance token plus exactly one head per keyed type, and nothing else under the policy | D3 |
| I3 | Exact value, no lovelace added or skimmed | Except: a relink may add lovelace and never remove it (D4b); a retire's output holds `in − payouts + t`, with payouts exactly `in − minAda` and `t ≥ 0` from the builder (D10). Neither changes other assets | D4b, D10 |
| I6 | `balance` = in − deposit (actions), everything (destroy) | A retiring destroy sees `balance = in − minAda` and `received = 0` (I55) | D10 |
| I8 | A destroy burns its token and allocates everything | A retiring destroy keeps its token and its deposit, and allocates everything else (I55). A removing destroy is unchanged (I49) | D5, D10 |
| I9 | The burn redeemer only burns | …and never a `0x4B` token | D5 |
| I13 | The datum fits `maxDatumBytes` | Keyed datums fit with `next` and `linkedAt` at their placeholders (D2) | D2 |
| I18 | Object tokens minted only by `CreateObject`, from a consumed seed, under a reference input | Holds for `0x4F` tokens; `0x4B` tokens follow I46 (no seed; the anchor proves the instance) | D4 |
| I19 | The datum stays `Holding(instance, …)` | Keyed datums are `Keyed_T`/`Head_T`/`Retired_T`, with `instance` fixed by I50/I48/I55 | D2 |
| I21 | Instance tokens take shared redeemers, `0x4F` tokens owned ones | Extended by I52 | D6 |
| I27 | Reserved: 32 bytes, `0x4F`, `0x49` | Plus `0x4B` (I44) | D2 |
| I42 | Constructor tags checked with several owned types | Also checked whenever a keyed type exists | D2 |

### D9. Link cooldown and window (against churn)

- **`linkedAt`.** Each node and head records `linkedAt`: the upper validity bound of its last relink. It is 0 for a
  fresh head, and a new node starts at the insert's upper bound.
- **The rule (I54).** A `Link` spend requires:
  - finite bounds `[lower, upper)`, with `upper − lower ≤ W` and `upper` in the time domain (D2);
  - when `C > 0`, also `lower ≥ A.linkedAt + C`.

  It sets `linkedAt := upper`. With `C = 0` only the window rule applies.
- **Why these bounds:**
  - *The upper bound.* A relink included at time `t` has `upper > t`, and the next relink cannot be admitted before
    its own lower bound (§2, mempool admission). So the next relink is included at least `C` after this one: an
    **exclusion interval** of at least `C` for further relinks of the node. This defeats stale lower bounds.
  - *The window bound.* Bounding the window by `W`, a constant separate from `C`, stops an attacker from naming a
    far-future upper bound to freeze a node (a freeze lasts at most `W + C`).
- **The values** are `C` (`linkCooldownMs`) and `W` (`linkWindowMs`), with domains in D1. `C = 0` disables the
  cooldown, and the processor warns. A `W` shorter than two slots is refused by the runtime.
- **What it guarantees.** It guarantees an exclusion interval, not a successful transaction. In that interval the
  owner's own actions and the retiring exit are not displaced by relinks. Whether the owner's transaction lands depends
  on the network as always.
- **Waits.** An honest operation that finds a relink just made waits until the relink's `upper + C`. That is at most
  `W + C` after the relink's inclusion (about 3 minutes with the defaults).
- **Throughput.**
  - Each gap admits at most one structural operation per `C` (plus the window actually used).
  - An empty registry has one gap (after the head), so a launch serialises at first: about one insert per 80 s with
    `C = 60 s` and a 20 s window.
  - Capacity then grows with the number of gaps, to about `(n + 1)/(C + w)` operations per second for `n` keys and
    window `w`.
  - A contract expecting a rush of inserts into an empty registry can choose a smaller `C` (or 0), at the price of
    weaker churn protection (Q6).

### D10. Retire: leaving without a neighbour, keeping the key

`@OwnedDestroy(retire = true)` declares a retiring exit; every keyed type has one without `@Shared` (D1).

- **The value rule (I55):**
  - The method sees `ctx.balance = in − minAda`, the node's funds without the deposit, and `received = 0` (a retiring
    destroy cannot be `@Payable`).
  - It must return payouts totalling exactly `ctx.balance`, each tagged against double satisfaction (I7).
  - The continuing output holds `minAda + t` lovelace, `t ≥ 0`. A top-up `t` is paid from the transaction builder's
    own inputs: it is the owner's choice, needed only when a raised `coinsPerUTxOByte` puts the ledger minimum above
    `minAda`. The page bounds it (D11).
- **The arm** also runs every check of a plain owned destroy: `Ctx`, annotations (`@SignedBy`, …), payouts. The node
  continues in place as `Retired_T(instance, next, linkedAt, value.<key>)`:
  - its own token is kept, neither minted nor burned (other mints of the policy in the same transaction are governed by
    the matrix in §3.1);
  - same address, an inline datum, no reference script.
- **What a retired node can do.** It takes only `Link`: it can be an anchor or a predecessor. It is never removed and
  never takes owned actions, so its key stays taken for good, and its deposit (and any top-up) stays locked.
- **What it gives:**
  - an exit that spends only the owner's own UTxO. Neighbours, churn and a hostile predecessor cannot block it, and a
    raised `coinsPerUTxOByte` can be met by the owner's top-up;
  - "once ever" uniqueness, for types whose only exits retire.

### D11. The page verifier and descriptions (ADR-0013, ADR-0015)

- **The description** gains, per keyed type:
  - the key field, `maxKeyBytes`, `signedKey`, `linkCooldownMs`, `linkWindowMs` and `typeId`;
  - the constructor tags of `Head_T`, `Keyed_T` and `Retired_T`;
  - the `Insert_*`, `Remove_T` and `Link` redeemers;
  - and per call, its kind (insert, remove, retire, keyed action).
- **Inputs.** An anchor input is admitted only:
  - with a `Link` redeemer;
  - when the mint redeemer names exactly that input;
  - when its datum and token pass I51 against the description;
  - and, for a remove, when the removed node is the call's target.
- **Outputs.**
  - The anchor's relinked output must satisfy `relinked` (checked by the page).
  - Head outputs are admitted only on an instance creation of a contract with keyed types.
  - For an insert, the page reads the key from the new node's datum and checks that the minted unit is
    `keyId(instance, typeId, key)`.
- **Accounting.** These rules extend ADR-0013's two checks for a single call (`verify.js:362–384`): the wallet's net
  outflow bound, and the check that wallet payouts do not mask transfers of wallet funds to others.
  - **Authenticated input values.** The provider is untrusted (§2), and the balance check authenticates only the *sum*
    of the inputs, not how it splits between them. A removal has two script inputs, so a provider could report the
    node low and the predecessor high and hide a gift to the predecessor (Codex review round 6, F37). So every script
    input's **value** (the anchor or predecessor, the removed node, the target) is read from its producing transaction,
    whose body must hash to the input's transaction id: `chain.verifiedOutput` already does this for the address and
    the datum (`chain.js:36–44`) and gains the value. It hashes the body bytes exactly as served (as
    `ledger.js:103–105` does), never a re-serialised copy, and a body that does not parse is refused.
  - **`Ctx` as a second binding.** `ctx.balance` is checked on chain against the real input
    (`ValidatorGenerator.java:354–356`), with an offset that depends on the operation. The page applies:

    | Operation | Binding of the target's lovelace |
    |---|---|
    | removing destroy | `in = ctx.balance` |
    | keyed action, retire | `in = ctx.balance + minAda` |
    | insert, instance creation | `ctx.balance = 0`; it binds no existing input (the anchor has no `Ctx`) |
    | `Link` (anchor, predecessor) | no `Ctx`: authenticated directly, or solved as the sole remaining input |

    `Ctx` binds lovelace only; token and value shape are checked separately (D2, I51).
  - **Without transaction CBOR** (Ogmios; Yaci Store without `save-cbor`), the page accepts only a call whose script
    inputs are all bound: by `Ctx` (table above), or, for at most one remaining script input, by the balance equation.
    Otherwise it refuses the call. This rests on the page's existing refusals (`verify.js:114–131`: no certificates,
    votes, proposals, donations or non-zero withdrawals) and on its input allowlist (`verify.js:143–166`). So no term
    enters the balance equation unseen, and wallet inputs come from the wallet.
    - *Insert:* the anchor is the one remaining input.
    - *Remove:* the node is bound by its destroy's `Ctx`, and the predecessor is the one remaining input.
    - *Retire, keyed action with `Ctx`:* bound by `Ctx`.
    - *Keyed action without `Ctx`:* its target is the one remaining input.
  - **The page's own allowances.** All are computed from those authenticated input values, with protocol parameters
    bounded like the fee (an absolute cap). Anything above an allowance is refused:
    - per anchor `A`: `allowA = max(0, ledgerMin(relinked(A)) − lovelace(A))`;
    - per retire `R`: `allowR = max(0, ledgerMin(retired(R)) − minAda)`;
    - per head `i`: `depositᵢ = max(minAda, ledgerMin(headᵢ))`, summed over the actual heads, whose encoded sizes may
      differ by constructor tag.
  - **The contributions in the transaction:**
    - `topUpA = lovelace(out(A)) − lovelace(A)`, which must lie in `[0, allowA]`;
    - `topUpR = lovelace(out(R)) − minAda`, which must lie in `[0, allowR]` (D10: the payouts are exactly
      `in − minAda`);
    - every head output must hold exactly `depositᵢ`.
  - **Scope: one keyed call per transaction.** The page verifies a keyed call on its own: an insert, a remove, a
    retire, a keyed action, or an instance creation with heads. It refuses a composition that contains a keyed call.
    Composed accounting (with adoptions, other contracts' sends to the wallet, payable payments of other calls) needs
    its own design, and is a follow-up (§10). Keyed contracts are never asset-aware (D1), so a standalone keyed call
    has no sends and no user mints.
  - **Net outflow.** The wallet's net lovelace loss must be at most:

    ```
    fee
    + (the call creates ? created, its whole new output, payment included : pay)
    + Σ depositᵢ   (heads, on an instance creation)
    + topUpA       (the anchor, on an insert or a remove)
    + topUpR       (on a retire)
    ```

    This is ADR-0013's bound (`verify.js:366–370`: `created` or `pay`, never both), plus the keyed contributions.
  - **Masking.** What the script releases, from the call's own target:
    - *a creation* (instance with heads, or an insert) releases nothing. Its new output, heads and anchor top-up are
      wallet-funded and bounded above; no other party may be paid;
    - *a retire* releases `value(target) − (value(continuation) − topUpR) = in − minAda`;
    - *a removal* releases the whole node plus its page-authorized payment, counted once
      (`value(target) + pay`): a payable removing destroy pays `in + received` (`ValidatorGenerator.java:423`);
    - *a keyed action* releases `value(target) + pay − value(continuation)`: the page-authorized payment, bound to the
      call's `received` (`verify.js:233`), is counted once. So a payable action that pays a beneficiary from the
      payment plus its own funds passes (100 + 10 → 90, beneficiary 20, release 20).

    As today, outputs to parties other than the wallet must be covered by that release minus the wallet's tagged
    payouts. Anchor and head outputs are not "other parties": they are bounded by their allowances. A gift to an anchor
    beyond `allowA` is refused, so the remove-with-gift transaction is refused.
  - **What a lying chain read can cost.** Input values are authenticated, so a lying provider cannot misstate them;
    only the protocol parameters it reports remain, bounded by the absolute cap. So a lie can cost at most each
    allowance (a ledger minimum's shortfall for one output, a few ADA at the capped parameters), locked in a node or a
    head. It cannot move other funds.
  - **Retries through a page** follow D7's designated-input rule. The page records the designated wallet input of a
    keyed call's first attempt (one of its ordinary spending inputs, never a reference or collateral input), and signs
    a retry only when that retry spends the same input. So a hostile service reporting "rejected" cannot get the user
    to sign two transactions that could both land (security review round 6, F24).
    - The record belongs to the logical operation, is persisted (IndexedDB) until the first attempt is settled
      (included, or its input spent elsewhere) or the user abandons the operation, and so survives a reload.
    - After a reload, any keyed call of an operation with an unsettled record must spend that input. A new operation
      starts only by the user's explicit choice.
- **Without the service.** Keyed calls are prepared by the engine (ADR-0015), which needs the provider to list the
  state address (D7).
- **Tamper tests (M3):**
  - a substituted anchor;
  - a skimmed or re-addressed relink, or a relink with a reference script;
  - an extra `Link` input;
  - heads on a non-creation, or an excessive head deposit;
  - an anchor top-up above `allowA`, and the remove-with-gift transaction;
  - a retire top-up above `allowR`;
  - head deposits of differing constructor widths, each funded at the other's amount.

  **Accepted cases (M3):** standalone, after a raised `coinsPerUTxOByte`:
  - a retire with the owner's top-up and a third-party beneficiary (input 100 ADA, deposit 4 ADA, new minimum 5 ADA,
    96 ADA to the beneficiary, 1 ADA plus the fee from the wallet);
  - an insert with an anchor top-up;
  - a creation with heads above `minAda`.

  **Also accepted (M3):** a payable keyed action paying a beneficiary from the payment and its funds; a payable removal
  paying `in + received`; a keyed action and a retire, each with and without transaction CBOR (the `Ctx` offset).

  **Also refused (M3):** the two-input forgery (a removal whose provider reports the node low and the predecessor high,
  hiding a gift); a `Ctx` with the wrong offset; a retry through the page, including after a reload, that does not
  spend the first attempt's designated input; a payable removal with an extra third-party output; a payable keyed
  action with an extra third-party output; any composition containing a keyed call; an insert with an extra output to a
  third party; a
  creation whose payment is claimed twice.

### 3.1. Why I47 holds, and what may share a transaction

**The compatibility matrix.** Under one policy, one transaction may hold:
- **zero or one** minting operation, with the spends it requires:
  - a `CreateInstance`;
  - a `CreateObject_*` (plain types);
  - a `BurnInstance`, with the shared or plain owned destroys it serves;
  - one structural operation: an `Insert_*` (with its anchor's `Link`), or a `Remove_T` (with `P`'s `Link` and `N`'s
    removing destroy);
- plus any number of the following *additional* calls, **on distinct inputs not used by the minting operation**:
  - keyed owned actions;
  - retires;
  - plain owned actions (not destroys, which need `BurnInstance`);
  - shared actions (not destroys);
  - purpose handlers (ADR-0010: certify, vote, propose; `@Withdraw` handlers make a contract asset-aware, refused in
    D1).

Role overlap is impossible on chain, since one input has one redeemer. The runtime also refuses it before building
(D7). Calls of other contracts are unconstrained.

**The proof.** The induction is over every transaction the ledger accepts. At each step, consider every redeemer or arm
that can mint or burn a `0x4B` unit of this policy, or change the datum, address or value of a UTxO holding one. In a
transaction, each `0x4B` input is spent by exactly one arm, and each arm pins the output of its own token. So the effect
on the lists is the union of the effects below, on distinct units:

| Redeemer or arm | Effect on `0x4B` units | Why I47 is preserved |
|---|---|---|
| `CreateInstance` | mints exactly the heads of a fresh instance | **Base.** A fresh instance id is new (I1), so no unit of it existed. Each list is `head → end` |
| `Insert_<m>` | mints one key `k`; relinks `A` | The only mint under the policy (D4a.4). `key(A) < k < A.next`, the new node's `next` is `A`'s old one, and everything else in `A` is pinned (I48). The list gains exactly `k`, still strictly increasing |
| `Remove_T` | burns `N`; relinks `P` | `P.next == N.key`, `N` is a `Keyed_T` (not a head or retired), `P.next := N.next`, no output keeps `N`'s token. The list loses exactly `N.key` |
| retire (D10) | turns `Keyed_T` into `Retired_T`; the same unit | Token, `instance`, `next` and key kept (I55). The list is unchanged; the unit is still counted |
| keyed owned action | continues its own unit | `instance`, `next`, `linkedAt` and the key kept (I50). The list is unchanged |
| `Link` with no structural redeemer naming it | — | Rejected (I48) |
| `CreateObject_*` | mints one `0x4F` unit | Its exact mint has no `0x4B` entry |
| `CreateIntent`, `ByAction`, `Adopt` | — | Absent: `@Batched`, asset-aware contracts and migration cannot coexist with keyed types (D1). `0x4B` is reserved (I44) |
| `BurnInstance` | burns | Refuses `0x4B` (I49) |
| shared, plain owned arms | none on `0x4B` UTxOs | They reject `0x4B` tokens by kind (I52) |
| purpose handlers (ADR-0010: certify, vote, propose) | none | They spend no UTxO and mint nothing under the policy |
| any transaction moving a `0x4B` token elsewhere | — | Spending a `0x4B` UTxO runs one of the arms above, and each pins its token's output |

## 4. Alternatives considered

- **A MerkleMap key set in the instance** (my first suggestion on issue #22). Creation and removal prove absence or
  presence against a root in the instance; updates still touch only the object.
  - *Better than the list:* no other user's UTxO is ever spent, which removes this ADR's main risk, and a shared
    counter can be updated atomically with the insert.
  - *Worse:* every create and delete is a write of the one instance UTxO, so they serialise; it needs an off-chain
    mirror of the key set; and it gives no ordered traversal and no absence evidence by reference input.
  - Q1 asks whether to offer it later as a second index.
- **A sharded MerkleMap key set** (k shard UTxOs, keys assigned by hash prefix).
  - *Better:* k-way parallel creation with no neighbour spends; it reuses ADR-0014's verifier and mirrors.
  - *Worse:* each shard still serialises its writes; k is fixed at deploy; it needs mirrors; and it has no ordering.
  - *Not chosen* for the first version: the maintainer prefers the list, which needs nothing off-chain but the chain.
    It stays the fallback if the list's neighbour risks prove too costly in M1–M2 (Q1).
- **Deterministic names without an index** (a key NFT alone). Not safe: a policy cannot see tokens minted in earlier
  transactions, so a second mint of the same name succeeds in another transaction.
- **The instance as the list head.** Every insert at the front would spend the instance, and the instance's datum would
  need a pointer. Separate heads cost one deposit per type.
- **Ordering by `blake2b(key)`.** It spreads inserts evenly, but gives no ordered traversal and no absence evidence by
  real key. A contract that wants spread can hash its own key (Q2).
- **A `Link` that runs its own structural checks in each node's spend** (no coupling). It would double the code and the
  budget per insert; the policy runs once anyway (F8).

**Contention (an estimate, assuming uniformly random keys).** With `n` existing random keys, the gaps have unequal
lengths, and two new random keys share a gap with probability `2/(n+2)`. So `m` concurrent inserts collide with
probability about `1 − (1 − 2/(n+2))^(m(m−1)/2)`. With `n = 1,000` and `m = 10`, that is about 8.6%; the loser retries,
after the winner's relink plus the cooldown (D9, at most `W + C`). Removes and owners' updates add neighbour collisions
in proportion. Keys that are not uniform (common prefixes, monotonic keys) collide more. While a registry is small,
throughput is bounded by the number of gaps (D9).

## 5. Consequences

**Positive:**
- uniqueness per key with parallel updates, and parallel inserts in different parts of the key space;
- lookup by key; ordered traversal;
- no off-chain mirror;
- an exit (retire) that needs nobody else.

**Negative and limits:**
- **Neighbour contention.** An insert or remove spends a neighbour, so the neighbour's own concurrent update fails and
  retries, and two inserts into one gap race.
- **The cooldown** (D9) caps structural operations per gap, and makes an empty registry fill slowly at first.
- **Gap blocking, timed races and squatting** remain possible at the attacker's cost (§2).
- **Monotonic keys** contend at the tail (D2).
- **Off-chain listing is O(UTxOs at the state address)** for each insert and remove: every instance's and type's UTxOs,
  decoded. A lookup by key is one query only on providers that filter by asset (D7). A cached index is a runtime
  optimisation, not part of this design.
- **One structural operation per contract per transaction.** This is a choice of this ADR's redeemer design, not a
  ledger rule: one redeemer could describe several operations (F2). See §3.1 for what may share a transaction.
- **Locked deposits, and growth.** Heads' and retired nodes' deposits stay locked, with any top-ups. Retired nodes
  accumulate, since retire is the required exit: the state address grows with every key ever used, and so does the
  runtime's listing for each insert and remove (D7).
- **No upgrade path yet.** A keyed registry can be neither migrated (refused, D1) nor destroyed (F7), so it is permanent
  (Q5).
- **Caps.** `maxDatumBytes` ≤ 2048 and keyed initializer arguments ≤ 4,096 serialised bytes (D4c).
- **Script size and budgets** grow by the insert, remove, link and retire arms. This is unmeasured; M1 gates it (§7).
- **An existing limit, not removed here.** A non-`@Payable` initializer creates nodes with exactly `minAda`. After a
  raise of `coinsPerUTxOByte` above the contract's per-byte rate, such inserts fail; this is ADR-0001 §10's limit.

## 6. Compatibility

- **Existing contracts are byte-identical.** Every new check, the `0x4B` reservation in `isReserved` and the name check
  in `onlyBurns`, is generated only in contracts that declare a keyed type. Existing scripts, policy ids, addresses and
  the recorded fixtures (`fixtures/m0`, `m3`) do not change; M1 checks this.
- **Inside a keyed contract,** a 29-byte user token name starting with `0x4B` is reserved. Asset-aware keyed contracts
  are refused in this ADR anyway (D1).
- **Descriptions** gain fields (D11). Older JS clients do not list keyed calls (their kinds are new). They do see a
  keyed contract's `init` again (M3 lists it), which their verifier refuses: its heads are tokens it does not expect.

## 7. Milestones

| M | Scope | Entry gate | Exit criteria |
|---|---|---|---|
| M1 | Processor rules (D1); validator (D2–D6, D9, D10); the harness ledger model (§8); example `registry` (contract and harness tests only), plus a "widest" test contract (two keyed types, a plain owned type with a MerkleMap) | This ADR accepted | **Correctness:** every attack in §8 rejected; the I47 ledger-model test with mutations passes. **Size:** the applied scripts of `registry` and of the widest contract are ≤ 15,000 bytes (F10), measured offline. A combination that does not fit is refused by the processor, or documented as a limit. **Budgets:** the aggregate budget of every script in an insert and in a remove (at the size caps) is within 50% of the per-transaction CPU and memory limits. **Compatibility:** existing examples' validators byte-identical, and `FixturesTest` unchanged |
| M2 | Java runtime and client (D7), including Compose, on DevKit | M1 | **Deployment:** `registry` publishes as a reference script. **Capacity:** the D4c worst cases (an insert at both datum caps with 4,096 bytes of arguments; a creation with 16 heads) are accepted. **Concurrency:** on a pre-populated list, inserts from separate threads into different gaps all land; two inserts into one gap, one retries and lands; an insert into an empty list and at the tail; a contested gap, where an honest insert lands within 3 cooldowns against one contesting attacker. **Hostility:** a hostile predecessor updates every block while the victim retires; a remove while the predecessor is updated retries and lands. **Rejections:** a duplicate key refused on the JVM and, forced past the JVM, on-chain. **Cooldown:** `C = 0` (consecutive operations before the previous upper bound), the minimum `C`, a `C` not aligned
to slots (rounded up), and the default, with boundary times. **Composition:** a time-derived key in a composition is rebuilt. **Submission:** across relays, acceptance plus
rejection, timeout plus rejection, and expiry after an ambiguous delivery are never rebuilt; identical bytes may be
rebroadcast; relays that lie "rejected" twice while the first attempt lands: all three attempts share the designated
input, so only one lands.
**Window:** a future start at the maximum `W` keeps the page's limits, and so does a network with 100 ms slots.
**Envelope:** the `@Init` argument cap with 16 heads |
| M3 | Description, page verifier rules, JS client, engine (D11) | M2 | The registry flows through npm on DevKit; the D11 tamper tests are refused by the page; recorded fixtures replay; ordering vectors agree across Java, JS and on-chain |
| M4 (follow-up ADR) | Keyed types in asset-aware contracts | M3 | A composition matrix for assets, sends and user mints with structural operations; both generator paths covered |

## 8. Verification

- **The harness ledger model (new in M1).** Today `StateHarness.evaluate` runs only the redeemers a test supplies. The
  ledger model applies whole transactions to a UTxO set, with:
  - **a slot clock:** validity intervals are checked, and a transaction is applied only within its window;
  - **protocol parameters:** min-UTxO is checked, so raised `coinsPerUTxOByte` tests are meaningful;
  - **phase-1 checks:** input uniqueness and value conservation;
  - **every required script purpose** (each script input, each minting policy, each withdrawal) derived and run;
  - **exactly the needed redeemers.**

  This mirrors the ledger's rules (trusted, §2), so a test cannot "accept" a transaction whose removed node's script
  never ran.
- **The I47 test.** Random sequences of inserts, removes, retires, updates and clock advances are drawn independently
  of the generated code, and **honest transactions are randomly mutated** (outputs, redeemers, extra inputs, values,
  datums, validity bounds). After every accepted transaction:
  - the head walk must equal a reference sorted set kept by the test;
  - the set of all `0x4B` units of the instance and type held anywhere must equal the walk, each with quantity 1.

  Any mutant the ledger model accepts must leave both true. Anchor values, top-ups and payouts are tracked.
- **The attack suite** (each must be rejected), by operation:
  - *Insert:*
    - the place: `key(A) ≥ key`; `next ≤ key`; the empty key; a key longer than `maxKeyBytes`; a retired key
      inserted again;
    - the anchor:
      - of another instance or type, or of an `Insert_T1` with a `T2` anchor;
      - a redeemer `instance` other than `A.instance`;
      - a forged datum without a key token, or a datum and token that disagree;
      - spent with an owned action instead of `Link`;
    - the relink:
      - lovelace skimmed, or tokens added;
      - another `next`, `linkedAt` other than the upper bound, another field changed;
      - moved to another address or to the other state-address variant;
      - a datum hash, or a reference script;
    - the new node:
      - the wrong `next`, the wrong key field, or the wrong value;
      - two tokens minted;
      - a record that violates an `@Invariant`, or an unreachable `@Quorum` shape;
    - the cooldown and window:
      - `lower < A.linkedAt + C`;
      - a window longer than `W`;
      - an infinite bound;
      - an upper bound outside the time domain;
    - binding: `signedKey` without the signature;
    - processor refusals: an unauthorized keyed action, or a retire with `@Quorum`, `@AuthorizedBy`, `@ValidAfter`,
      `@ValidBefore` or `@Payable`;
    - `@Shared` read from another instance.
  - *Remove:*
    - the roles:
      - `P.next ≠ N.key`;
      - `anchor == removed`;
      - `N` a head or a retired node;
      - `P` and `N` of different instances or types;
      - `P` spent with an owned action;
    - burning:
      - a burn through `BurnInstance`;
      - `N` destroyed with an owned redeemer and no `Remove_T`;
      - `N`'s token kept in an output;
    - the relink: `P` not relinked, or relinked wrong (as for insert);
    - the ledger model's own case: `N`'s redeemer omitted, with its funds redirected.
  - *Retire:*
    - an explicit zero or negative payout;
    - payouts above `ctx.balance` (paying the deposit), below it (funds left in the node), or untagged;
    - an output below `minAda`, with a datum change other than the retire, or with a reference script;
    - minting or burning the node's unit;
    - a retire with `received`.
  - *Link:*
    - a second node spent with `Link`;
    - `Link` on an instance, a plain object or an intent UTxO;
    - `Link` while the mint redeemer is `CreateObject`, `BurnInstance` or `ByAction`;
    - an insert whose anchor is also spent by its owner's action.
  - *Kinds:* a keyed node spent by a plain owned arm, and the reverse; a head spent with anything but `Link`; owned
    actions on a retired node.
  - *Owned actions:* changing `next`, `linkedAt`, the key or the instance; a datum that breaks the size rule; an
    `@Invariant` violated.
  - *Creation:*
    - `CreateInstance`: no head; two heads; a head of an unknown type, of another instance, or with a non-empty `next`;
      an extra keyed token; a user token; a burn; a non-state address;
    - `ByAction` or a method value with a `0x4B` name.
  - *Combinations:* insert or remove with `CreateObject`, a plain destroy or another structural operation of the same
    policy; a role overlap.
  - *Liveness, accepted:*
    - a node at the size limit (padded), then the longest key inserted after it, with a time near 2⁶⁴;
    - a remove where `N.next` is longer than `N.key`;
    - inserts and removes at a raised `coinsPerUTxOByte`, with a top-up;
    - a retire at a raised `coinsPerUTxOByte`, with the owner's top-up;
    - a retire of a node holding only its deposit, with no payouts.
  - *Liveness, a known limit (M1 note):* after a raise of `coinsPerUTxOByte` above the contract's rate, a non-payable
    insert (a node of exactly `minAda`) and a keyed action on a node holding only `minAda` (its value is exact) are
    refused by the ledger's minimum; neither can top up. This is ADR-0001 §10's limit (§5); the retire still works.
- **Independent cross-check with Scalus** (F8). These rules are taken from the page:
  - insert requires `anchor < new < anchor.next` with the anchor reproduced and relinked;
  - exactly one NFT is minted per structural insert and burned per remove;
  - the spend side defers to the minting policy.

  The differences, argued here:
  - Scalus names nodes `prefix ‖ raw key` (keys of at most 32 bytes); JOUST hashes, so keys of up to 64 bytes fit F1;
  - Scalus `deinit`s an empty list, while JOUST heads are permanent (F7);
  - Scalus checks data updates in the policy (`validateElementUpdate`), while JOUST checks them in the node's own arm,
    which runs the user's method;
  - Scalus's spend side only checks that list tokens are minted or burned, while JOUST's `Link` names the exact anchor,
    which is stricter.

  Scalus has no cooldown and no retire; both are JOUST additions against churn.
- **No expected values from the code under test.** Expected lists and values come from the reference model.

## 9. Open questions

- **Q1. A second index later** (a MerkleMap key set, possibly sharded, §4)? It suits contracts that need a shared
  counter updated with each insert, and avoids neighbour spends. *Lean:* not now; revisit after M2, or earlier if M1's
  attack work shows the neighbour risk is costly.
- **Q2. Order by key, or by a hash of the key?** *Lean:* the raw key (an ordered set, absence by neighbours); a
  contract that wants spread hashes its key.
- **Q3. Absence and membership evidence for other methods and contracts** (for example "this voter has not voted",
  checked by another contract with the neighbour as a reference input, `key(A) < K < A.next`)? It is the list's natural
  next step, and the only way to *prove* absence (D7). *Lean:* a follow-up ADR, after M2.
- **Q4. Moves (`@Into`) of keyed objects.** A move would remove from one list and insert into another in one
  transaction, which this ADR's one-operation redeemer cannot express. *Lean:* refuse; revisit with composite
  redeemers.
- **Q5. Upgrading a keyed registry.** Options: a later `Adopt` that carries a list across, a drain (everyone retires or
  removes, then the heads stay), or accepting permanence. *Lean:* accept permanence for now, and record it in the
  example's documentation.
- **Q6. The cooldown's defaults** (`C` = 60 s, `W` = 120 s, capped at 900 s), and `C = 0` (allowed when written
  explicitly, with a warning that the retiring exit is then not guaranteed against churn). This trades launch
  throughput (D9) against churn protection (§2). *Lean:* these defaults; contracts expecting a launch rush lower `C`,
  but not to 0.
- **Q7. The D1 cap versus the script size limit**, and **Q8. the contested-gap bound**: raised by M2's measurements;
  see "Open questions after M2" in the M2 implementation notes.

## 10. Related findings and follow-ups (out of scope)

- Issue #22's other candidates (singleton, immutable, derived, timed, event-sourced) are already expressible; see the
  review on #22. Confidential state is deferred by the maintainer.
- `@Batched` cannot be combined with native assets or MerkleMaps today (`ContractReader`). That limits hot shared state
  more than any missing state kind, and deserves its own ADR.
- **An inherited gap in the page verifier (ADR-0013), found in this review** (Codex round 5, F35). A wallet output
  without a payout tag counts as wallet change, not as a payout (`verify.js:317–322`, `compose.js:266–272`), while
  the budget for other parties is "released minus tagged payouts". When an asset-aware contract's registry-claimed
  `Send` pays the wallet without a datum, the same released value can be granted again to an extra output, funded by
  the wallet's own tokens. Keyed calls cannot trigger it, but existing asset-aware contracts can. It needs its own fix:
  deduct wallet-directed claimed sends from the budget, and test it standalone and composed. Tracked separately.
- **Composed page accounting** (Codex round 5, F33 and F36): adoptions are funded by the prior instance, not the
  wallet; and a payable payment in one call lowers the release available to another. A follow-up specifies composed
  accounting before the page accepts compositions with keyed calls.
- Follow-ups of this ADR: keyed types in asset-aware contracts (M4); MerkleMaps in keyed records; moves (Q4); absence
  evidence (Q3); a second index (Q1); composite structural redeemers; keyed calls in page compositions.

## Revision history

- r1 (2026-11-09): initial proposal.
- r2 (2026-11-09, responds to the reviews of `884a3bb`: S = security review, D = design review, C = Codex):
  - **Size rule:** C F1, S F3, D F1 → the size rule with `next` at `maxKeyBytes` (D2, D4b, D6, I13 amended).
  - **Exact creation mint:** C F2 → the exact creation mint map (D3, I1 amended, I45).
  - **Verification:** C F3, D F8 → the harness ledger model and the mutation-based I47 test (§8).
  - **Size and capacity gates:** C F4, D F8 → the 15,000-byte applied gate, budgets, and the example in M1 (§7).
  - **Transaction-size liveness:** C F5 → caps of 4096 bytes and 16 keyed types, plus capacity tests (D1, D4b).
  - **Initializers:** C F6 → one `Insert_<m>` per initializer; no seed arm for keyed types (D1, D4).
  - **Type identity:** C F7 → `typeId` by name; tags separate; bounds; reserved names (D1, D2).
  - **Asset-aware scope:** C F8, S F9, D F6 → keyed types refused in asset-aware contracts; M4 is a follow-up ADR (D1,
    §7).
  - **`0x4B` reservation:** C F9, S F8, D F4 → reserved only in keyed contracts; existing scripts byte-identical (§6,
    I44).
  - **The relink predicate:** C F10 → one `relinked` predicate with no reference script (D4b).
  - **Anchor predicate:** C F11 → the anchor predicate handles an empty `next` (D7).
  - **Provider assurance:** C F12 → the provider's power scoped; "not found" is not absence (D7).
  - **Corrected facts:** C F13 → F2, F5 and the MerkleMap alternative's wording corrected (§1, §4, §5).
  - **Churn:** S F1, D F7 → the Link cooldown (D9, I54) and the retire exit (D10); churn in §2.
  - **Deposits:** S F2 → relinks may add lovelace (D4b); retire keeps at least `minAda`.
  - **Uniqueness wording:** S F4 → uniqueness "at a time", and "once ever" through retire (§2, D10).
  - **Proof of I47:** S F5 → the amended-invariants table, I52, and the proof in §3.1.
  - **Role checks:** S F6 → explicit role checks in the policy and `Link` (D4a, D5).
  - **Attack list:** S F7, D F8 → the attack list extended (§8).
  - **Squatting:** S F10 → `signedKey` (I53) and the squatting warning (D1).
  - **Invariant amendments and layout:** D F2 → the amendments table and the datum layout (D2, D8).
  - **Page verifier:** D F3 → its rules and tamper tests (D11, M3).
  - **Compose and upgrade:** D F5 → Compose (D7) and Q5.
  - **Alternatives and costs:** D F9 → the sharded MerkleMap alternative, the contention estimate, and the provider
    dependence (§4, D7).
  - **Ordering:** D F10 → ordering defined, with shared vectors (D2).
  - **Nits:** S F11 and D F11 → applied, with the Scalus differences argued in §8.
- r3 (2026-11-09, responds to the round-2 reviews of `7bb696c`):
  - **Retire's value rule:** S F13, C F14, D F12 → `ctx.balance = in − minAda`, no `received`, payouts exactly the
    balance, output `minAda` plus a builder top-up; I3, I6 and I8 amended (D10, I55, D8).
  - **A required retiring exit:** S F12 → every keyed type must have a retiring escape hatch; removing exits are
    optional and never the hatch (D1, D5).
  - **Cooldown parameters:** S F14, C F16, D F14 → a window bound `W` separate from `C`; the `C = 0` branch; domains
    for both; a slot check at deploy; throughput stated (D1, D9, I54, §4, §5, Q6).
  - **Page accounting:** S F15, C F15 → top-ups and head deposits are computed by the page and counted as third-party
    transfers; the remove-with-gift and excessive-deposit tamper tests (D11).
  - **Timed races:** S F16 → documented, with the runtime submitting at expiry and an M2 test (§2, D7, M2).
  - **Nits and attack additions:** S F17, D F15 → the time domain, the attack additions, the §3.1 rows, the creation
    residual (§8, §3.1, §5).
  - **Milestones:** D F13 → the ledger model gains a slot clock and min-UTxO; publication and capacity tests move to M2
    on DevKit (§7, §8).
  - **Size gates:** C F4 → a widest test contract under the size gate, and an aggregate budget gate (M1).
  - **The transaction envelope:** C F5 → including arguments: `maxDatumBytes` ≤ 2048, arguments ≤ 4,096 bytes, and
    capacity tests (D1, D4c, M2).
  - **Timestamp width:** C F17 → the time domain `[2³², 2⁶⁴)` and a 9-byte placeholder in the size rule (D2, I54).
  - **Compose:** C F18 → rebuilt against the final window; no resubmission after acceptance or ambiguity (ADR-0001 D14)
    (D7).
  - **Inherited checks:** C F19 → output checks (invariants, quorum shapes) and plain owned checks retained on inserts
    and keyed actions (D1, D4a, D6).
  - **Mint scope:** C F20 → the compatibility matrix, with effects stated per unit and the proof over distinct inputs
    (§3.1, I50, I55).
  - **Estimates:** C F21 → contention corrected (`2/(n+2)`, about 8.6%), assumptions stated; waits at most `W + C`;
    an exclusion interval, not a guaranteed exit (§4, D9).
  - **Reordering claim:** C F22 → narrowed: `typeId` is order-independent, the script is not (D2).
  - **Structure:** §3.1 moved after D11.
- r4 (2026-11-09, responds to the round-3 reviews of `0479644`; design and security approved, Codex requested
  changes):
  - **Page accounting:** C F15 (P1) → explicit allowances (per anchor, per retire, per head), contribution bounds, the
    net-outflow equation with top-ups and head deposits, and masking with the retire top-up removed from the
    continuation; accepted and refused cases in M3 (D11).
  - **Instance-creation envelope:** C F5 → `@Init` arguments ≤ 4,096 bytes in keyed contracts; compositions are the
    builder's responsibility (D1, D4c, M2).
  - **Retire value wording:** C F14 → `in − payouts + t` in D2 and I3.
  - **Zero-balance retire:** C F23 → the example returns `Payouts.none()`; tests for zero payouts (D1, §8).
  - **Cooldown scheduling:** C F24 → waiting only when `C > 0`, rounding up to a slot; tests (D7, M2).
  - **Initializer annotations:** C F25 → removed from initializers; creations keep their restrictions (D1, D4a).
  - **Role overlap:** C F26 → "zero or one" minting operation with its required spends; overlap applies to additional
    calls (§3.1, D7).
  - **Head deposits:** C F27 → summed per head (D11), funded by the runtime (D3, D7).
  - **Multi-relay outcome:** C F28 → transaction-wide; acceptance or ambiguity dominates; expiry alone does not prove
    absence; M2 cases (D7).
  - **Escape-hatch conditions:** S F18 → stated in §2; unauthorized keyed actions and gated retires are errors;
    `C = 0` explicit, with its consequence in the warning (D1, Q6).
  - **Security nits:** S F19 → withdraw removed from §3.1; the cost of a lying chain read stated; `W` capped at 900 s
    (§3.1, D11, D1).
  - **Page validity limits:** D F16 → `W` ≤ 900 s; prepare no earlier than the page's start limit (D1, D7).
  - **Default `W`:** D F17 → `min(120,000, maxValidityMs)` (D1).
  - **Precision items:** D F18 → retired nodes accumulate (§5); the matrix wording (§3.1); heads funded at
    `max(minAda, ledgerMin)` (D3, D7); `k = 3` in M2.
- r5 (2026-11-09, responds to the round-4 reviews of `f193fa0`; design and security approved, Codex requested
  changes):
  - **Release accounting by role:** C F29 (P1) → signed aggregation before clamping; creations contribute nothing;
    anchors excluded; each retire's top-up added once; the mint adjustment once. Mixed insert/retire and foreign-mint
    compositions accepted in M3, and the deposit-pair attack refused (D11).
  - **Net outflow:** C F30, D F20, S F22 → the transaction-wide formula, with the fee once and `created` or `pay`,
    never both. Inserts count as creations. D4b's off-chain sentence aligned (D4b, D11).
  - **Rebuild by conflict:** C F28, S F21 → another transaction is built only if it re-spends an input of the
    abandoned one, so at most one lands; otherwise `PendingTransactionException` (D7).
  - **Cooperative authorities:** C F31, S F20, D F19 → §2 states that every authorized party must be cooperative. The
    processor warns when a keyed action's authority is not the retire's signer field, and a retire may not take
    `@Reads` (§2, D1).
  - **Effective window:** C F32, D F21 → derived in slots from `W`, `maxValidityMs`, the composition and the page's
    absolute start and upper-bound limits; a deploy-time warning where `W` exceeds the page's limit in that network's
    slots (D1, D7).
- r6 (2026-11-09, responds to the round-5 reviews of `5ab7362`; design and security approved, Codex requested
  changes):
  - **A designated input for a retry series:** C F34 (P1), S F23 → spent by every attempt of an operation, never
    replaced; otherwise `PendingTransactionException`; M2 tests three attempts (D7, M2).
  - **Page accounting scope:** C F33 (P1), C F36, D F22 → the page verifies keyed calls standalone and refuses
    compositions containing one; composed accounting (adoptions, payable payments) becomes a follow-up (D11, D7, §10).
  - **Inherited verifier gap:** C F35 (P1) → a gap in ADR-0013's page verifier (claimed sends to the wallet are not
    deducted from the release budget). Keyed calls cannot trigger it, since keyed contracts are never asset-aware. It
    is recorded in §10 and tracked as its own fix.
- r7 (2026-11-09, responds to the round-6 reviews of `88dcb42`; design and security approved, Codex requested
  changes):
  - **Authenticated input values:** C F37 (P1) → every script input's value comes from its producing transaction, whose
    body hashes to its id (`verifiedOutput` gains the value). Calls with `Ctx` must also agree with `ctx.balance`.
    Without transaction CBOR, only calls whose inputs are bound by `Ctx` or the balance equation pass. The lying-read
    guarantee is restated; the two-input forgery is refused in M3 (D11).
  - **Payable keyed actions:** C F38 → the release counts the page-authorized payment once; accepted and refused cases
    in M3 (D11).
  - **Page retries:** S F24 → the page signs a retry only if it spends the first attempt's designated input (D11, M3).
  - **Designated inputs and citations:** D F23 → one designated input reserved per operation, and enough UTxOs for
    M2's threads; the stale `compose.js` citation removed (D7, D11).
- r8 (2026-11-09, responds to the round-7 reviews of `1109f04`; design and security approved, Codex requested
  changes):
  - **`Ctx` offsets:** C F39 (P1) → `Ctx` binds the target per operation: `in = ctx.balance` for removals,
    `ctx.balance + minAda` for actions and retires; creations and `Link` bind nothing by `Ctx`. Tests with and without
    transaction CBOR, and for a wrong offset (D11, M3).
  - **Payable removals:** C F40 → a removal releases the node plus its authorized payment, once (D11, M3).
  - **Persisted retry record:** D F24, S F25 → the page's designated-input record is per operation, persisted until
    settled, and survives reloads (D11, M3).
  - **Fallback grounding:** D F24, S F25 → the `verify.js:114–131` refusals cited; `verifiedOutput` hashes the body as
    served (D11).
- Accepted (2026-11-11): the maintainer accepted r8 after M1–M3 merged with #37; the text is unchanged.

## Implementation notes (M1)

What M1 built, what it measured, and where the code differs from the text above. The decisions are unchanged.

**Built.**
- *API:* `@Owned(key, maxKeyBytes, signedKey, linkCooldownMs, linkWindowMs)` and `@OwnedDestroy(retire)`.
- *Processor (D1):* `ContractReader` reads keyed types into `ContractIR.KeyedIR` (key field, bounds, `C`, `W`, `typeId`,
  the `Head_T`/`Keyed_T`/`Retired_T` tags) and enforces D1's rules and refusals. `KeyedDiagnosticsTest` covers them.
- *Validator (D2–D6, D9, D10):* generated only when a contract declares a keyed type:
  - `CreateInstance` with heads (I1 amended, I45);
  - `Insert_<m>` (D4a, I46, I53), with `Remove_T` (D5, I49) only for types that have a removing destroy (a type with
    only retiring exits has no burn path at all);
  - the `Link` spend arm (I48), keyed actions (I50), the retire arm (I55), token binding (I51) and kinds (I52) in
    every keyed arm;
  - `onlyBurns` refuses `0x4B` names, and `isReserved` reserves them (I44; unreachable, since asset-aware keyed
    contracts are refused).
- *Shape of the generated code:* the structural checks are generic Data-level helpers (`inserted`, `neighbour`,
  `relinked`, `linkUpper`, `keyedContinues`, `retires`, `keyBound`, `keyOf`) that take a type's `typeId`, tags and
  bounds as arguments. Each keyed arm only runs the user's method and calls one helper. The first per-arm version
  compiled the registry to 15,920 bytes; this one compiles it to 14,717.
- *Byte identity:* the generated validators, scripts (`plutus.json`) and descriptions of every existing example were
  captured before the generator changed and compared after: 96 files, all identical.
- *Testkit:* `Ledger`, the ledger model of §8:
  - a UTxO set and a slot clock, and protocol parameters (`coinsPerUTxOByte`, per-transaction budgets);
  - phase 1: inputs exist, are unique and disjoint from reference inputs; value is conserved; outputs meet the
    minimum `(160 + size) × coinsPerUTxOByte`; key-locked inputs are signed;
  - every required purpose (script inputs, minting policies, script withdrawals) is derived from the transaction,
    with exactly those redeemers;
  - phase 2: every required script runs against the whole transaction, within the summed per-transaction budget.

  Not modelled: collateral, the transaction size limit, datum witnesses and certificates.
- *Example `registry`:*
  - `Ballot`: `signedKey`, retire only, so one ballot per voter ever.
  - `Entry`: a name registry with a removing and a retiring exit, a tier `@Invariant`, and a guardian `@Quorum`.
  - Contract and harness tests only.

**Tests** (`examples/registry`, 48; `julc-state-processor`, `KeyedDiagnosticsTest`, 12; `julc-state-testkit`,
`LedgerTest`, 6; counts after the review below):
- *The attack suite (`RegistryAttacksTest`, by operation as in §8).* Each case starts from an honest control that the
  model accepts, and must be refused **by a script**: a phase-1 refusal fails the test.
- *Combinations and kinds on the widest contract (`WidestTest`):* plain and keyed arms; `Link` under `CreateObject`;
  inserts and removes beside plain creations and destroys; the zero payout.
- *Phase-1 cases (`LedgerModelTest`):* among them, a removed node whose redeemer is omitted and whose funds are
  redirected.
- *Not applicable:* `ByAction`, method values with a `0x4B` name, `CreateIntent` and `Adopt`. Their combinations with
  keyed types are refused by the processor (D1), and those refusals are tested.
- *The I47 test (`ListIntegrityTest`):*
  - Setup: two instances, both types, and random inserts (claim, grant, cast), removes, retires, keyed actions and
    clock advances, drawn from the test's reference model. Keys come from a prefix-rich alphabet (`00 61 62 7f 80 ab
    ff`), with lengths 1–3 and sometimes 64.
  - Mutations: up to four mutants of each honest transaction, one or two mutations each, rebalanced through the
    change output. They change output values, datum leaves, addresses, reference scripts and datum hashes; move
    tokens; mint extra units; change redeemer leaves; swap spend redeemers; add `Link` inputs; change validity
    bounds and signers; and replace anchors.
  - Checks after every accepted transaction: the head walks equal the reference sets (retired keys marked, strictly
    increasing, every list UTxO at the state address with at least `minAda`), and the `0x4B` units held anywhere
    equal the walks' units, each with quantity 1.
  - Accepted mutants: they must differ from their honest transaction only by an anchor top-up, a change to a retired
    node's top-up that keeps at least `minAda` (D10's `t ≥ 0`), or extra signers.
  - Default run (seed 47, 1,000 steps): passes. Seeds 1–9 at 600 steps and seeds 11–12 at 4,000 steps also pass; at
    4,000 steps there are about 2,000 accepted honest transactions and 3,100–3,600 mutants, 92% refused by a script.
    Parameters: `-Djoust.i47.seed`, `-Djoust.i47.steps`, `-Djoust.i47.mutants`.

**Measurements.**
- *Applied script sizes (limit 15,000 bytes):*
  - `RegistryValidator`: 14,717 bytes, two keyed types and every kind of keyed call;
  - `WidestValidator` (test only): 13,248 bytes, two keyed types and a plain owned type without a MerkleMap (after
    the review: the plain type first, a key at index 1, a Ctx-less insert, `C = 0`; 13,342 bytes before).
- *Budgets* (ledger model; whole transaction, every script summed; limits 10,000M CPU and 14M or 16.5M memory). The
  first three rows are at the size caps: 64-byte keys and datums at the envelope limit (307 bytes, next padded to 64).

  | Transaction | CPU | Mem | % of CPU / 14M mem |
  |---|---|---|---|
  | insert, anchor and node at the caps (MINT + Link) | 387.1M | 1,212,522 | 3.9% / 8.7% |
  | remove, P and N at the caps (MINT + Link + destroy) | 426.2M | 1,405,297 | 4.3% / 10.0% |
  | retire at the cap | 190.8M | 655,308 | 1.9% / 4.7% |
  | keyed action (upgrade) at the cap | 229.2M | 712,127 | 2.3% / 5.1% |
  | instance creation with two heads | 382.7M | 1,230,285 | 3.8% / 8.8% |

**Deviations and decisions to confirm.**
- **MerkleMaps are refused in contracts with keyed types (processor error), so the widest contract has no
  MerkleMap.** The ADR's widest contract (two keyed types, a plain owned type with a MerkleMap) does not fit:
  - 18,375 bytes as first written;
  - 15,977 bytes with each keyed type cut to its insert and retire.

  The map verifier's support costs about 5 KB here (the same contract with a plain field instead: 13,297 bytes). M1
  allows refusing a combination that does not fit, and every such contract would fail at deployment
  (`scriptFor`). Lifting this needs smaller scripts, for example the structural checks moved into a shared
  withdraw-zero script, as for MerkleMap claims. **The registry has 283 bytes to spare**, so richer keyed contracts
  will reach the limit soon.
- **`linkUpper` also requires a closed lower bound and an open upper bound,** as `ctxValid` does. The ledger always
  builds such intervals (§2, trusted), so this refuses nothing an honest transaction does.
- **`signedKey` with `maxKeyBytes < 28` is a processor error:** such a type could never be inserted.
- **The retire may not take `@Shared` at all, nor `@Reads`.** §2 says the processor checks these; D1's list of
  errors does not name `@Shared`, and the implementation follows §2.
- **A retire without `@SignedBy` is a processor error** (the coordinator's decision after the review, stricter than
  D1's "may carry `@SignedBy`"): unsigned, anyone could retire anyone's node, and its key, for good.
- **The squatting check** (after the review: F42, F45, F47, F48). The warning is silenced only when `signedKey` is set,
  or when all of these hold, checked syntactically and without flow analysis:
  - the keyed record declares no constructor of its own (compact, canonical or other);
  - every return statement of the initializer is `new T(...)` with exactly as many arguments as `T` has components,
    and its key argument is `<ctx>.caller()` (`<ctx>` being the method's `Ctx` parameter);
  - that parameter is never assigned in the body.

  Anything else warns, including a legitimate equality check or an alias local holding the caller, and the warning
  says how to silence it. JuLC's subset already rejects two of these shapes: a constructor with a statement in its
  body (`JULC0099`) and reassigning `ctx` outside a loop (`JULC0061`). It still allows a reassignment inside a loop,
  so the processor's rule holds either way.
- **Datum names:** in a keyed contract, plain owned types use `Holding_<T>` in the sealed `Holding`, even when there is
  only one, and their arms check their tag (I42 amended).
- **Client and description (M2/M3 scope):**
  - The Java client leaves keyed types out. A keyed contract's generated `deploy()` throws
    `UnsupportedOperationException`, because creating the instance must mint the heads (M2).
  - The description has the complete `Lifecycle`/`Calls` schemas (`Insert_*`, `Remove_T`, `Link`) and an
    `x-joust.keyed` list of the keyed types. It describes no keyed calls, owned types or datums (D11, M3).
  - `PortableGenerator` skips keyed calls and the instance creation; the description lists no creation; the processor
    prints a NOTE that the contract cannot be deployed through the Java client until M2.

**Found while implementing (for M2).**
- **A sub-minimum gift.** A relink may add lovelace to a neighbour (D4b). A gift smaller than an output's ledger
  minimum (about 1.06 ADA here) leaves its owner a payout that cannot stand alone as an output. The retire still works:
  the payout check accepts `paid ≥ owed`, so the owner pads the tagged payout output with their own lovelace. The
  test world does this; **the M2 runtime must pad payout outputs to the ledger minimum** (this also affects plain owned
  payouts below the minimum). Decided after the review: a follow-up for M2.
- **Rejection reasons matter.** Two attacks first passed only because phase 1 refused them, through an expired window
  and an output below the minimum. The suite now requires a script refusal.

**Known gaps.**
- A negative payout is refused by the same check as a zero one (`payoutsPaid`: `lovelace <= 0`), but has no test of
  its own.
- An insert beside a plain destroy is not tested on its own; a remove beside one, and an insert beside a plain
  creation, are.
- The ledger model does not check the 16 KB transaction size, so D4c's envelope is still M2's DevKit capacity test.

**Follow-ups (decided after the review).**
- MerkleMaps stay refused in keyed contracts for M1. Lifting the refusal needs smaller scripts (for example the
  structural checks in a shared withdraw-zero script).
- M2's runtime pads sub-minimum payout outputs to the ledger minimum.

### Review of M1

Three reviews (Codex; an on-chain safety reviewer; a processor and testkit reviewer) of `bcadcde..2687154`. None found
a P0 or P1, and none could build a transaction that breaks the keyed invariants. IDs are the reviewers' own numbers:
Codex's F42–F44; R-A1–A8 the on-chain reviewer's findings 1–8; R-B1–B10 the processor and testkit reviewer's findings
1–10. One row may answer several findings (the reviewers overlapped). Each is fixed in the commits after `2687154`,
unless noted. R-A8 (ledger-model divergences, none of which could hide an on-chain bug) is answered by the R-B7 rows.

| ID | Finding | What changed |
|---|---|---|
| R-A7, R-B2 | A keyed retire may be unsigned: anyone could retire anyone's node | Coordinator's decision: an error (above). `theSquattingWarning` and `atMostSixteenKeyedTypes` now use signed retires |
| (decision) | The MerkleMap refusal and sub-minimum payouts | Both stay as follow-ups (above) |
| F42, R-B3 | The squatting warning was silenced by any mention of `caller()` | First replaced by a comparison-based check, then by the syntactic rule above (F45). Codex's case (`Ballot(voter, owner)`, `new Ballot(voter, ctx.caller())`) warns |
| R-B1 | `signedKey`, `maxKeyBytes`, `linkCooldownMs` or `linkWindowMs` set on a keyless `@Owned` type was silently ignored | A processor error when set to a non-default value |
| R-A5 | A keyed type without `@OwnedInit` could make the `Link` arm emit `(() && ...)` | The reader's existing "needs at least one @OwnedInit" error covers it (now tested), and the generator never emits an empty disjunction |
| R-B8 | The authority warning compared an action with the union of the retires' signers | It compares with each retire's signers |
| R-B6 | The client boundary: a keyed contract's description listed its creation, which no client can perform | The description leaves the creation out, `PortableGenerator` marks it not portable, and the processor prints a NOTE |
| R-B8 | Gaps in `KeyedDiagnosticsTest` | Added: a retire with `@Reads`; `@Migrate`; assets through sends, mints, deposits and `@Withdraw`; `@Admits` alone; parameters `removed` and `instance`; `Head_`/`Keyed_`/`Retired_`/`Remove_T` clashes (nested types were not caught: they now are); quorum and governor authority warnings; `W` above `maxValidityMs`; the accepted boundaries (`maxKeyBytes` 1 and 64, `C` 60,000 and 3,600,000, `W` 20,000 and the cap, 16 keyed types, `maxDatumBytes` 2048, `signedKey` with 28) |
| F43, R-B5 | The ledger model's withdrawals: no reward balances, no witness for key withdrawals | Reward balances (default 0); a withdrawal takes exactly the balance, never a negative amount, and a key credential's needs its witness. A zero script withdrawal works with its redeemer. `LedgerTest` covers it |
| R-B4 | Required signers and vkey witnesses were one list, and input owners became signatories | Kept apart: input owners and required signers must be witnessed, and scripts see only the required signers. I47 now drops required signers while keeping their witness |
| R-B7, R-A8 | Validity bounds off slot boundaries were accepted | Refused in phase 1 |
| R-B7, R-A8 | Reference scripts were sized by a fixed approximation | A registered size per script (`setReferenceScriptSize`); without it, only the framing counts (documented) |
| R-B7 | Redeemers were passed in insertion order | Passed in ledger order (Minting, Spending, Rewarding, then by key) |
| R-B7 | `outputSize`/`minLovelace` were not checked against a real serialisation | `LedgerTest` compares them with cardano-client-lib's serialisation, and they agree. Outputs without a datum now use the legacy array form, as cardano-client-lib writes them |
| F44 | `WidestTest` built the vault creation for Ann inside Bob's transaction, so the creation could fail for its own reason | The creation's caller is a parameter, and Bob's creation is validated alone before it is combined |
| R-A1, R-A3, R-A4 | Widest did not cover a key at index ≥ 1, keyed tags not starting at 0, a Ctx-less insert, or `C = 0` | Widest now has all four, at 13,248 bytes. Infinite bounds, a long window and the cooldown are refused by `linkUpper` alone; `C = 0` accepts a relink before the previous upper bound and refuses a long window |
| R-A2, R-B10 | Refusals were not attributed: the right check refusing was not shown | The ledger model now runs every script and names each failing purpose, and every attack asserts its purpose: MINT for structural attacks (two exceptions with no MINT or with N's own arm refusing, as D5 assigns), and the SPEND of the input for the rest. Traces were not used: with them, the registry exceeds 15,000 bytes and `scriptFor` refuses it |
| R-B9 | `checkLists` did not check a list UTxO's exact value, datum form or reference script | It asserts exactly `{lovelace, its unit}`, an inline datum and no reference script |
| R-B9 | The mutations missed some shapes | Added: an input dropped with its redeemer, a state output added or duplicated, and the fee changed. Accepted mutants are now judged by the list UTxOs they leave: as the honest transaction leaves them (up to the allowed top-ups) or untouched. A mutant touching no list leaves the model unchanged. Such mutants appear: junk outputs without tokens, and transactions that drop the node |
| R-B9 | No honest-looking duplicate inserts | About 6% of the steps insert an existing live or retired key, with the right token and the model's predecessor as anchor. All are refused by the policy (about 55 per 1,000 steps) |
| R-A6 | The raised-minimum liveness limit was untested | Non-payable inserts (`cast`, `grant`) and a keyed action at the raised minimum are refused by the ledger; noted in §8 |
| F45 (Codex re-review) | The comparison-based squatting check could still be fooled: by a discarded `equals`, a negated `Require`, an unrelated `new T(ctx.caller(), ...)` beside the returned one, or a reassignment through a local after the check. A legitimate check through `byte[] c = ctx.caller()` still warned | The comparison-based suppression is gone (the coordinator's decision): only `signedKey`, or every return being `new T(...)` with the key argument `<ctx>.caller()`, silences the warning. `KeyedDiagnosticsTest` has each fooling case, an alias local, two returns of which only one binds, a legitimate equality check (all warn), and the positive cases. The registry's `claim` and `grant` warn, rightly: anyone may take a free name |
| F47 (Codex final check) | The argument position was not tied to the constructor invoked: an extra constructor that swaps its arguments (`new Ballot(ctx.caller(), voter, true)`), or a compact constructor with `voter = owner;`, stored `voter` while the warning stayed silent | Rule (b) applies only if the record declares no constructor of its own and every returned `new T(...)` has exactly as many arguments as `T` has components. Tested: both of Codex's cases, and an extra constructor that is never called (it still warns). JuLC rejects either constructor body anyway (`JULC0099`) |
| F48 (Codex final check) | Reassigning the `Ctx` parameter (`ctx = new Ctx(voter, ...)`) before `return new Ballot(ctx.caller(), voter)` silenced the warning | Rule (b) applies only if the `Ctx` parameter is never assigned anywhere in the body. Tested: Codex's case, and a reassignment inside a loop. JuLC rejects the first (`JULC0061`) but would accept the second |
| F49 (Codex final check) | A parenthesised target, `(ctx) = new Ctx(voter, ...)` in a loop, was not seen as an assignment to the `Ctx` parameter (JuLC itself rejects it, JULC0114, so this was a gap in the warning, not on chain) | Assignment targets are compared without their parentheses; `KeyedDiagnosticsTest` has Codex's case |
| F46 (Codex re-review) | `WidestTest`'s mixed tests (an insert or a remove beside a vault creation) accepted any script failure, and still passed with OpenVault's MINT forced to succeed | The mixed tests (insert or remove beside a vault creation, and a remove beside a plain destroy) require MINT among the failing purposes, while allowing the expected SPEND failures. The standalone acceptance controls stay |

After the review, the I47 test passes for seeds 1–9 and 47 at 1,000 steps, and for seeds 11–12 at 4,000 steps (about
1,900–2,000 honest transactions, about 2,800 mutants and about 230 duplicate inserts each, every one refused).

## Implementation notes (M2)

What M2 built, what it measured on Yaci DevKit (one-second slots, the runtime's 20-second TTL), and where the code
differs from the text above. The decisions are unchanged. This section was corrected after the review of M2: where the
first version overclaimed, the text says so, and the "Review of M2" table at the end lists every change.

**Built.**
- *Runtime (D7):*
  - `KeyedType` (a type's tags, key, bounds, `C`, `W` and redeemer factories), `KeyedList` (lookup by key with I51
    validation, listing, `keys()` from the head, inserts) and `KeyedObject` (keyed actions, removes, retires).
  - `KeyedObjects`: the series of attempts (`series`, `settle`), link windows (`plan`: cooldown rounded up to a slot,
    `W`, the TTL and a page's limits; `withTimeRules`), top-ups and argument sizes. `Designation`: designated inputs and
    how every transaction of the JVM selects wallet UTxOs around them (after the review of M2).
  - `Relay` and `StateRuntime.Builder.relays(...)`: every attempt of a keyed operation goes to every relay; other
    transactions go to the backend alone (after the review). Acceptance dominates an unknown answer (a relay that throws
    or answers nothing included), which dominates rejections. An unknown outcome raises `PendingTransactionException`
    at once and is never rebuilt.
  - `StateContractHandle`: the creation mints and funds the heads (`max(minAda, ledger minimum)`), and refuses `@Init`
    arguments over 4,096 bytes. Making a handle refuses a `W` shorter than two slots, and warns when `W` exceeds the
    page's limit.
  - `Compose`: a composition with a keyed call designates one input after its first pass, spends it in every attempt,
    and rebuilds the whole composition under the same series rules as a single keyed call.
- *Generated client:* per keyed type, `<type>List()`, `<type>(key)`, `<type>Exists`, `<type>Keys`, one insert per
  `@OwnedInit`, and a `<Type>Object` handle with the keyed actions, removes and retires. The M1 stopgap (a keyed
  `deploy()` that threw) is gone. The description and portable exclusions stay until M3.
- *Payouts (decision D-c):* the runtime already padded every payout output to the ledger minimum (`minUtxo`). Keyed
  actions, removes and retires use the same path.

**Exit criteria.** All are DevKit tests in `examples/registry` (`devnet/`, `@Tag("devnet")`, skipped without DevKit)
unless marked JVM.

| Criterion | Test | Evidence |
|---|---|---|
| Deployment as a reference script | `RegistrySmokeDevnetTest` | The registry (14,717 bytes) is published by reference; each of the seven keyed calls reads it and carries no script (asserted since the review) |
| An insert at both datum caps with 4,096 bytes of arguments | `CapacityDevnetTest` | Datums at 2,048 bytes (1,777-byte blob), arguments at 4,096 bytes. The first version put the new node at the tail (its `next` empty), so only the anchor was at the cap; the insert now goes between two 64-byte keys, so both datums are: 2,048 bytes each, transaction 9,142 bytes |
| A creation with 16 heads | `CapacityDevnetTest` | Not feasible (see Deviations). 11 heads with a 3,968-byte `@Init` argument: 6,906 bytes |
| Inserts from separate threads into different gaps | `ConcurrencyDevnetTest` | Four threads (before the first key, two inner gaps, the tail) land with no rejections: exactly four transactions built (asserted since the review), in 3 s after the review's changes |
| Two inserts into one gap | `ConcurrencyDevnetTest`; the retry: `ContestedGapDevnetTest`, `HostilityDevnetTest` (the remove) | Both keys land, in order. When the two threads collide (157 s and 158 s in the first runs), three transactions: the loser is rejected, rebuilt against the winner's node, and lands after its cooldown. The collision is timing-dependent: in a CI run of PR #37 the second thread read the list after the first had landed, anchored on the new node and built once (two transactions, nothing refused), so the test asserts only what is guaranteed (both keys, at least two transactions) and prints whether they collided. A rejection followed by a rebuild that lands is shown deterministically by `ContestedGapDevnetTest` (the honest insert against an attacker) and by `HostilityDevnetTest`'s remove (its first attempt is rejected, the second lands) |
| An empty list and the tail | `ConcurrencyDevnetTest`, `RegistrySmokeDevnetTest` | The first insert anchors at the head; one thread inserts after the last key |
| A contested gap against one attacker | `ContestedGapDevnetTest` | Probabilistic, not met as a bound (see Deviations). The test asserts that the attacker raced the honest insert at one of its instants (an attacker transaction whose window starts inside an honest attempt's window, whoever won), and that the honest insert lands. Runs: 239 s at the third instant (before the review); 159 s at the second; 80 s at the first, twice, with the attacker's transactions built for that instant losing (round 2) |
| A hostile predecessor updating every block while the victim retires | `HostilityDevnetTest` | One attempt, landed in 2 s, while the predecessor was updated 5 times. Not "every block": each update waits for its inclusion, so about every two blocks on DevKit; the test shows the retire does not depend on the predecessor |
| A remove retried against predecessor updates | `HostilityDevnetTest` | The first attempt is rejected (the predecessor moved); the second, with the same designated input, lands |
| Duplicate keys | `DuplicateKeyDevnetTest` | Live and retired keys refused on the JVM. Forced past the JVM: in the first version the node refused a transaction with placeholder budgets (JuLC's evaluator had refused it, so the budgets were never filled in: "overspending the budget"), which shows nothing about the place check. Now the forcing runtime answers generous budgets where local evaluation fails, and the node refuses it with the validator's own error ("terminated because of an error"); as a script failure whose inputs did not move, it is not rebuilt (one attempt) |
| The cooldowns | `CooldownDevnetTest`, `LinkWindowTest` (JVM) | `C = 0`: the next relink starts before the previous upper bound. `C = 60 s` (minimum and default): it starts exactly at `upper + 60` slots. `C = 60.5 s`: `upper + 61`, rounded up. DevKit shows the accepting side; the refusing side (one slot early) is M1's harness (`RegistryAttacksTest.theCooldownAndWindow`, I54) |
| The designated input, pinned | `SubmissionDevnetTest`, `HostilityDevnetTest`, `ComposeDevnetTest` | The first version showed only that the attempts shared *an* input, which in each test was also a script input (the anchor, the removed node, the instance), so the tests would have passed without a designated input. Now each names the one shared ordinary UTxO of the payer, and `attemptsInDifferentGapsShareOnlyTheDesignatedInput_atMostOneLands` has two attempts whose keys (time-derived) fall on both sides of a node `b`, anchored in different gaps: they share the designated input and nothing else; the relay withholds the first and delivers it with the second; the first lands, the second is refused, and the series ends pending. Measured: keys `…3348` (the first attempt's) and `…5288` (`b`) on chain, the second attempt's key never; the exception named both attempts and the designated input |
| `PendingTransactionException` when it is spent elsewhere | `SubmissionDevnetTest` | The wallet spends it while the first attempt is refused: nothing is rebuilt; the exception names the attempt and the designated input |
| A time-derived key in a composition | `ComposeDevnetTest` | Refused once, rebuilt 5 s later with the same designated input; only the second window's key is inserted. Since the review also: an insert followed by a sale depositing into a pot and the pot's collect (output indices after an insert's two outputs) |
| Submission across relays | `SubmissionDevnetTest` | Acceptance plus rejection: one build. Timeout plus rejection: pending, one build, and the delivered attempt lands. An ambiguous delivery: pending, one build, expired and absent. Identical bytes over three relays: one build |
| Relays that lie "rejected" twice while the first attempt lands | `SubmissionDevnetTest` | Three attempts sharing the designated input (an ordinary UTxO of the payer, named by the exception); only the first lands; the runtime then stops (pending). Their fixed key also makes them share the anchor, so the two-gap test above is the one that needs the designated input |
| A future start at the maximum `W`, and 100 ms slots, within page limits | `LinkWindowTest` (JVM) | Planner only; end to end in M3 (see Deviations) |
| The `@Init` argument cap with 16 heads | `CapacityDevnetTest` | Measured with 11 heads, projected to 16 (see Deviations). Arguments over 4,096 bytes are refused |
| Payout padding (D-c) | `RegistrySmokeDevnetTest` | A 0.3 ADA withdrawal pays 1,055,950 lovelace |
| `W` shorter than two slots | `KeyedRuntimeChecksTest` (JVM) | Refused; a `W` above a page's limit is warned |

**Deviations and measurements.**
- *Sixteen heads do not fit a script.* D1 allows 16 keyed types, but no such validator fits the 15,000-byte reference
  script limit, so a creation with 16 heads cannot be built. Minimal keyed types (a key, an owner, one insert, a
  signed retire) measure:

  | Types | 10 | 11 | 12 | 16 |
  |---|---|---|---|---|
  | Script bytes | 14,236 | 14,892 | 15,546 | 18,169 |

  These were measured ad hoc while writing the tests (no test reproduces the 10- and 12-type figures). `Sixteen`
  (16 types) is refused by `scriptFor`, and the test now requires the refusal to name the script size; `Eleven` is
  the creation test. Its measured head (output and mint entry) is 182 bytes. Projected to 16 heads, with the instance
  datum at 2,048 bytes and the same 3,968-byte `@Init` argument, the creation is about 9,830 bytes, matching D4c's
  estimate of about 9 KB. So the exit criteria "a creation with 16 heads" and "the `@Init` cap with 16 heads" are not
  met: they are projections. The D1 cap could be lowered to what fits, or kept for when scripts shrink (open
  question below).
  *Update (2026-12-30, JuLC 0.1.0-pre24):* the COMPACT optimisation profile brings `Sixteen` to 13,464 bytes, within
  the limit. `CapacityDevnetTest` now builds the creation with 16 heads and the 3,968-byte `@Init` argument on DevKit
  and checks it fits 16,384 bytes: it measures 7,826 bytes. Both exit criteria are now measured rather than projected,
  with `Sixteen`'s small instance datum; the 2,048-byte datum case stays the projection above.
- *The contested gap is a race, and the bound is probabilistic.* On one node, each contested instant is won by
  whichever client's transaction arrives first. Both clients submit at the same slot, and the attacker uses this same
  runtime, so it wins about half of the instants: "within 3 cooldowns" holds with probability about 7/8 per run against
  an attacker with the same latency, not always (the first measured run took 3). Against an attacker with a latency
  edge (closer to the block producers, or submitting a few milliseconds after the slot boundary instead of polling)
  there is no bound: it can hold the gap for as long as it pays about one fee per `C` (§2: 1,440 a day at 60 s). That
  is the "timed races" residual of §2, a griefing cost, not a safety issue: nothing it does breaks an invariant, and
  the retiring exit is unaffected. The M2 criterion "lands within 3 cooldowns" is therefore not met as stated (open
  question below). The test now asserts that the attacker raced the honest insert at one of its instants, whoever
  won (the first version asserted nothing of the kind, and its `attempts <= 9` could not fail; the first fix required
  an attacker transaction to land during the wait, which fails whenever the honest insert wins its first race, as it
  did in a round-2 full build), and gives the honest client 8 retries
  instead of the default 3: with 3, a fair race gives up in about 1 run in 16, which would test the retry budget
  rather than the race.
- *Window criteria on the JVM: the planner only.* DevKit runs one-second slots, so "100 ms slots" and "a future start
  at the maximum `W`" are checked by `LinkWindowTest` against `KeyedObjects.plan`, with the page verifier's defaults
  (60 start slots, 900 validity slots). In the Java runtime, page limits are opt-in (`StateRuntime.Builder.pageLimits`);
  the wallet path (`prepare`) applies none, and refuses keyed calls until M3. The criterion is met for the planner
  only; end to end in M3.
- *One wallet, many threads.* At first, QuickTx's coin selection could spend another operation's designated input as
  a fee input. That operation was then rejected, and could have read its own input as spent: a false pending. In the
  first four-thread run, 3 of 7 attempts were rejected this way. The first fix filtered selection only while some input
  was reserved, and exempted the thread's own operation; the review showed races around that check, unfiltered paths
  (reference-script publication, wallet preparation, seeds) and nested builds inheriting the exemption. Now every
  transaction of the JVM selects through `Designation` (see "After the review of M2" below), the exemption belongs to
  the operation, and the scope is stated: one JVM.
- *Compositions and the cooldown.* A call without time rules (for example, `setOpen`) has no window of its own, so a
  composition with a cooling insert simply starts after the cooldown. A refusal needs a call whose own window ends
  before the cooldown does. The test uses `Stamps.now` (C = 0, from the tip) together with a cooling claim. It is
  refused before building, as "the calls' validity windows do not overlap".
- *Retries.* The first version rebuilt every definite rejection, script failures included (the forced duplicate was
  refused 4 times), and compositions without the 2 s pause; standalone operations and compositions now share one
  series: after 2 s for the provider's index, up to `maxRetries` (default 3), a rejection or transient refusal is
  rebuilt, and a build or script failure only if an input it spent has moved. Each rebuild checks first that the
  designated input is unspent.
- *The page and the wallet path.* `Compose.prepare()` (CIP-30 wallets, ADR-0013) designates no input. The first
  version said pages refuse keyed compositions until M3 (D11), but the Java `prepare()` itself accepted them; it now
  refuses them, and a `WalletAccount` payer of a standalone keyed call is refused up front. The at-most-one guarantee
  does not cover the wallet path until M3.

**Compatibility.** The generated validators, scripts and descriptions of every existing example are byte-identical
to the pre-ADR baseline (96 files). `FixturesTest` passes with the recorded fixtures unchanged. That first claim did not
cover what M2 changed (the generated clients and the runtime): `FixturesTest` only checks that each fixture hashes to
its recorded hash. Since the review, the baseline also holds every existing example's generated `*Client.java` and
`*Portable.java` (27 files, taken from `a5758df`): 123 files, all byte-identical after the review's changes.
`ReplayTest` and `DescribedReplayTest` rebuild the recorded transactions from their chain snapshots, through the
selection path every transaction now takes (`Designation`), and pass. For transactions that are not keyed, submission
is the pre-M2 code (one backend submit; a serialisation failure is pending, as before), and selection with nothing
designated returns the provider's own lists. The second review (E) confirmed all 27 non-keyed generated clients and all
52 generated sources of the 21 non-registry examples byte-identical from `35e0841` to `4bac87d`. What is unchanged
for transactions that are not keyed is their *bytes* (generated code, and transactions built with nothing designated),
and their submission. Their *runtime behaviour* is not identical (Codex round 3): every build now takes its payer's lock
and claims its inputs; preparations and publication preparations claim theirs; explicit seed and funding picks are
claimed for their scope; a build is refused if an explicit input was designated meanwhile; a nested build for another
payer on one thread is refused; `SlotChainTime.slotToPosixMs` throws on overflow instead of wrapping; an interrupt
while waiting for inclusion is now pending; and the `Tx` the runtime builds into records its inputs (it builds the
same transaction). See "Selection around designated inputs" below for what changes while a keyed operation of the
same wallet runs.

**After the review of M2 (how the runtime now reads D7).** These refine D7 without changing a decision; the table below
maps them to the findings.
- *Which transactions use relays.* Only attempts of an operation with a designated input (a keyed call, a composition
  with one). Relays are called in parallel, each given `relayTimeout` (default 60 s); no answer by then is an unknown
  delivery (R-E8). At most 64 relay calls run at once in the JVM; an unanswered one is cancelled (interrupted) when its
  attempt stops waiting, still an unknown delivery, and one that ignores interrupts keeps its thread until it returns; a
  relay that cannot start because every thread is busy is unknown too (F70). A rejection counts as one whether or not it gives a reason (F67). Every other transaction (calls that are not keyed, deployments, reference scripts, wallet submissions)
  goes to the backend alone, through the pre-M2 code: ADR-0001 D14's trust in the backend is unchanged for them.
- *How a series ends.* A series rebuilds, under its designated input, after a rejection or a transient refusal; after a
  build failure or a phase-2 script failure only if an input the attempt spent, or a reference input it read (the
  instance, `@Reads`), has moved. Once any attempt was handed to a relay (whatever the relay answered), every exit from
  the series goes through one rule (the first version missed the back-off, a failing log and `Error`s; F62, R-E1,
  R-E9): it ends in a failure (`ContentionException`, or a rebuild's own error such as "key already taken") only after
  the provider's tip has passed the end of every handed-out attempt's window by `settlementSlots` (default 2; R-E7) and
  the designated input is still unspent. Otherwise it is pending. Structurally (Codex round 3, F69): everything after an
  attempt (classifying it, logging, the back-off, settling) runs in one guard whose only outcomes are another attempt,
  a definite failure that `settle` confirmed (or one before any hand-out), or `PendingTransactionException` with the
  operation's record; anything unexpected there after a hand-out, an `Error` included, ends pending with the original
  failure as its cause. Unreadable reference metadata counts as moved. The guard's own rescue uses a diagnostic that
  never throws, and the series' cleanup fails closed: a clock that cannot convert keeps the input reserved rather than
  replacing the outcome (round 4). The guarantee is about the runtime's own code: extension points (a `ChainTime`, a
  `Relay`, an evaluator, an `onBuilt` observer) are assumed to return or throw, not to block forever.
  Every attempt with a designated input has a finite window: a link window, the call's own, or, for a call that uses
  no time, the runtime's TTL (the first version built those with no validity bound at all, so they could never be
  settled; F65, R-E2), starting at the current slot (F74). So the wait is at most that window: on DevKit the 20-second
  TTL. The settlement depth is bounded (at most 100,000 slots), and its arithmetic fails closed (pending, reserved; F75).
- *Pending, and resuming after it.* `PendingTransactionException` names every handed-out attempt (`attempts()`, the
  last also as `txHash()`) and the designated input (`designatedInput()`). The input, and every input the handed-out
  attempts spend, stay reserved in this JVM until the attempts' windows (and the settlement depth) have passed. A caller resumes by looking the attempts up: if one landed, the operation happened;
  if none did and the designated input is unspent once their windows have passed, it did not, and a new call is safe.
  Reservations are per JVM: separate processes sharing a wallet must use separate UTxOs (or wallets), or coordinate
  outside JOUST.
- *Selection around designated inputs.* Every transaction the runtime builds selects wallet UTxOs through one place
  (`Designation`): designated inputs of other operations are never selected (fees, collateral, seeds, funding,
  reference-script publication, the verifiers, wallet preparation), and a build that ends up spending one (an explicit
  input picked earlier) is refused. Claims keep an operation from designating what another transaction holds: a seed
  or funding input from its pick (under the address's lock) until its build claims it; a built transaction's inputs
  until it is resolved; a keyed attempt's inputs, once handed out, until its series ends, even after a relay said
  "rejected" (the operation's own rebuilds may reuse them, no one else's; F64); a prepared (wallet) transaction's until
  its TTL once it is returned (a preparation that fails releases them; F71), a publication without a validity bound for
  10 minutes. Picks belong to the outermost scope on the thread (a deployment, an owned creation, an intent, a
  preparation, a whole composition), which releases them once the transaction was built and claimed its own inputs, or
  when nothing was built (F71). Picks skip inputs another keyed operation holds, and a keyed attempt's build refuses an
  explicit input another keyed operation holds (F72). Claims are identities, so two claims of the same inputs are
  released separately (F66). `reserve` reads its candidates under the address's lock. A thread that holds one payer's
  lock cannot take another's: a nested build for a second payer (an evaluator or callback building) is refused before
  it could block, so two payers' builds never wait on each other (F73). What the first version overclaimed (F63, R-E4,
  R-E5), and what holds now:
  - Plain transactions do not skip claimed inputs (a wallet with one UTxO still serves two plain calls one after the
    other). So a plain call of the same wallet can spend the fee or collateral input of a keyed attempt waiting for its
    window, which then fails and is rebuilt (liveness only; R-E5a).
  - A designated UTxO is withheld from plain calls while its operation runs and while a pending operation lingers; a
    wallet whose only UTxO is designated cannot build a plain call meanwhile (R-E5b).
  - Builds of one payer are serialised in the JVM: the lock is held across `buildAndSign`, including its provider
    reads and script evaluation (R-E6). A slow provider delays that payer's other builds; an evaluator that waited for
    another build of the same payer would deadlock.
  - Inputs that application code collects explicitly from a wallet are not claimed before the build; if a keyed
    operation designated one meanwhile, the build is refused.
  - **A limit: transactions without a validity bound.** A reference-script or verifier publication (built by
    `submitPlain` or prepared for a wallet) has no TTL, and adding one would change those transactions' bytes. Its
    claims end after a fixed 10 minutes, which is bookkeeping, not evidence: a publication withheld or pending for longer
    can still land, and could then spend an input a keyed operation designated after the claim ended (that operation
    would then end pending: liveness, not a double landing). Publish reference scripts and verifiers before keyed
    traffic, as the runtime already does on first use, or keep such wallets apart.

**Accepted limits (the round-4 review).** None lets two attempts of one series land; each costs liveness or resources.
- *Relays that ignore interrupts.* A cancelled relay call that ignores its interrupt keeps its pool thread until it
  returns; with 64 such calls running, further relays cannot start and their deliveries count as unknown (pending).
- *Waits across threads under a payer's lock.* The per-thread rule refuses a second payer's lock on the same thread; it
  cannot see an evaluator or callback that hands a build to another thread and waits for it. Such a wait can deadlock;
  evaluators and callbacks must not wait for other builds.
- *Observers are diagnostic.* `onBuilt` sees every built and prepared transaction before the runtime decides whether to
  return it. A transaction an observer keeps, signs or submits is not tracked: if the runtime then releases its claims
  (nothing was returned), a keyed operation may designate an input it spends.
- *Unbounded publications.* Their claims end after 10 minutes (above).
  - "Pre-M2 selection" therefore holds for plain transactions only while none of the wallet's UTxOs is designated or
    claimed by a keyed attempt. With nothing designated, builds are byte-identical to the pre-M2 ones.
- *Windows.* A keyed attempt waits for its window's start on the current slot (the machine's clock and the network's
  slot configuration), not the tip block's slot, and is never handed out after its window has closed (rebuilt instead).
  A removing destroy's `@ValidAfter`/`@ValidBefore` narrow its link window, or refuse it before building.
- *Top-ups.* What a keyed operation adds to reach a ledger minimum computed from the provider's parameters is bounded by
  `topUpAllowance` (default 10 ADA).
- *Wallets.* `Compose.prepare()` refuses keyed calls, and a `WalletAccount` payer of a keyed call is refused before
  anything is reserved, until M3 designates inputs for wallets.

### Open questions after M2

For the maintainer; each is recorded, not decided.
- **The D1 cap of 16 keyed types.** The script size limit binds first: about 11 minimal keyed types fit the
  15,000-byte reference-script limit today (10: 14,236 bytes; 12: 15,546), so a 16-type contract compiles but cannot be
  published (`scriptFor` refuses it, by size). *Lean:* keep 16 as the design limit (scripts shrink as JuLC improves, and
  a contract that does not fit is refused, not broken), state in D1 that the size limit binds first, and consider a
  processor error when a keyed contract's compiled script exceeds 15,000 bytes (it compiles the script anyway).
- **"An honest insert lands within 3 cooldowns".** True with probability about 7/8 against an attacker with the same
  latency; unbounded against a faster one, at the attacker's cost in fees (Deviations). *Lean:* reword the M2 criterion
  as that probabilistic statement, and keep §2's "timed races" as an accepted residual; a tie-breaker that favours an
  insert over a throwaway relink (D9) would be a follow-up design question, not an M2 fix.
- **Classifying the backend's answers for calls that are not keyed.** `Relay.of` now calls a 5xx, 408 or 429 unknown,
  but only keyed attempts use it; a plain call keeps ADR-0001's pre-M2 rule, where any non-2xx answer is a rejection
  and `StateInstance.call` may rebuild if its state moved, which a 504 after acceptance would make a double
  application. This predates M2. *Lean:* apply the same classification to plain calls in a separate change (a behaviour
  change for every contract, so not in M2).
- **Reservations across processes.** Designations are per JVM. *Lean:* document it (done above) and leave coordination
  across processes to the application (separate UTxOs or wallets); revisit if the server (ADR-0013) runs several
  workers for one wallet.
- **Compositions with a cooling insert are order-dependent** (R-C16, not fixed): `Window.open` starts a later call's
  window at the first window recorded, so the insert must be the first call that uses time, else the windows "do not
  overlap". *Lean:* a follow-up that intersects windows by their constraints rather than by the first start.

### Review of M2

Three reviews of `35e0841..a5758df`: Codex (F50–F61), a runtime reviewer (R-C1–R-C21) and a generator, test and ADR
reviewer (R-D1–R-D14). None found a P0, and none built a transaction that breaks the keyed invariants; each found that
the at-most-one guarantee stopped at the end of a series. IDs are the reviewers' own. One row may answer several
findings. Each is fixed in the commits after `a5758df`, unless the row says otherwise. "Where" names the main place;
`R/` is `julc-state-runtime/src/main/java/org/julclang/state/runtime/`, `T/` is the registry's test sources.

| ID | Finding | What changed | Where |
|---|---|---|---|
| F54, R-C1 | In a composition, an insert's relinked anchor and a keyed creation's heads were neither counted nor verified: later calls' output indices (sends, deposits) were off | `Capture.record` takes the call's extra continuing outputs: counted, and verified after the build like the call's own | `R/TxRunner.java`; `ComposeOutputsTest` (JVM); `ComposeDevnetTest.anInsertBeforeADepositKeepsTheOutputIndices` (an insert, a `Stall.sell` depositing into a `Pot`, the pot's `collect`: the pot is output #3, its deposit claim right) |
| F51, R-C2, R-D1, R-C11 | A series could end in a definite-looking failure (`ContentionException`, or a rebuild's `RequireException`) while a handed-out attempt could still land; a caller retrying it would designate another input | Once any attempt was handed out, a series ends in a failure only after the provider's tip has passed every attempt's window and the designated input is still unspent; otherwise `PendingTransactionException`. A pending operation keeps its input reserved until those windows have passed (plus 10 s). Compositions run the same series | `R/KeyedObjects.java` (`series`, `settle`), `R/Designation.java` (`releaseAt`), `R/Compose.java`; `KeyedSeriesTest` |
| F50, R-C3, R-C4, R-C10 | UNKNOWN was tracked by its (nullable) message; a relay that threw overrode an acceptance or forced a rebuild; an interrupt after delivery was a plain failure; `Relay.of` called every non-2xx a rejection | UNKNOWN is tracked by answer; a relay that throws or answers null is UNKNOWN, and the other relays still get the bytes; an interrupt while waiting for a handed-out transaction raises `PendingTransactionException` (the flag kept); `Relay.of` calls a 4xx with a body a rejection, and a 5xx, 408, 425, 429, an empty body or no status unknown | `R/TxRunner.java` (`deliver`, `sleepOrPending`), `R/Relay.java` (`classify`); `KeyedSubmissionTest` |
| R-C5, F50 (non-keyed) | Relays applied to every call, so lying relays could make a plain call rebuild after its own transaction landed | Relays carry only attempts of operations with a designated input (keyed calls and keyed compositions). Every other transaction goes to the backend alone, through the pre-M2 code, so non-keyed submission is unchanged | `R/TxRunner.java` (`submitToBackend`), `R/StateRuntime.java` (javadoc) |
| R-C7, R-D4 | `Compose.prepare()` accepted keyed calls with no designated input | Refused ("wallets prepare keyed calls from ADR-0016 M3") | `R/Compose.java`; `ComposeDevnetTest.prepareRefusesKeyedCallsUntilM3` |
| F55, R-C6, R-D5 | A removing destroy ignored its `@ValidAfter`/`@ValidBefore` | The link window is intersected with them (ends at or before each deadline; its start must have reached each `@ValidAfter` time), and an empty intersection is refused before building, as `Window.open` does; a composition's window is checked against them too | `R/KeyedObjects.java` (`withTimeRules`, `checkTimeRules`), `R/KeyedObject.java`; `LinkWindowTest.aRemovesTimeRulesNarrowItsLinkWindowOrRefuseIt` |
| F52, F53, R-C12, R-C13, R-C14, R-C15, R-D8 | Reservations: the "nothing reserved" fast path raced; `submitPlain`, `prepare`, reference-script publication, the verifiers and seed picks were unfiltered; a nested build on the thread inherited the operation's exemption; the filtered builder dropped CCL's script supplier; `reserve` tried one candidate per read | One place, `Designation`: every builder filters designated inputs (`submit`, `submitPlain`, `prepare`, `prepareReferenceScript`, `VerifierHandle.prepare`), and so do seed and funding picks. The exemption belongs to the operation (`TxRunner.designated`), not the thread. The builder is made as `QuickTxBuilder(backend)` makes itself (the 4-argument constructor with `DefaultScriptSupplier`), and with nothing designated returns the provider's own lists, so non-keyed builds are byte-identical. `reserve` tries every candidate, largest first, within one read. Building and designating for one address are serialised, and a built transaction's inputs are claimed until it is resolved, so an operation cannot designate an input another transaction has just selected; a keyed attempt also skips inputs of other unresolved transactions | `R/Designation.java`, `R/TxRunner.java`, `R/StateContractHandle.java`, `R/VerifierHandle.java`; `KeyedSeriesTest` |
| R-C9 | Nothing checked that a built attempt spends its designated input | Checked on the signed body before anything is handed out; a failure is a defect (`JoustException`), never retried | `R/TxRunner.java` (`requireSpends`); `KeyedSubmissionTest` |
| R-C8 | Top-ups computed from the provider's protocol parameters were unbounded | Bounded by `StateRuntime.Builder.topUpAllowance` (default 10 ADA, about the honest worst case): the relinked anchor and predecessor, the retired node, padded payouts and the heads; refused above it, naming the output | `R/KeyedObjects.java` (`topUp`), `R/KeyedList.java`, `R/KeyedObject.java`, `R/StateContractHandle.java`; `KeyedSubmissionTest` |
| F56 | A keyed call's `@Reads` were fetched once, so every rebuild used a spent reference and its stale state | The generated client passes them as `ForeignReads.Ref`s, read again at the start of every attempt (UTxO and state from one read); plain calls are unchanged | `ClientGenerator`, `R/ForeignReads.java`, `R/Call.java`, `R/KeyedObject.java`; `KeyedDiagnosticsTest.aKeyedCallsReadsAreResolvedPerAttempt` |
| F57, R-C18 | Waiting for a window's start used the tip block's slot (slots pass without blocks) and could wait forever | The wait is on the current slot (this machine's clock, the network's slot configuration), at most two hours ahead (D9's longest cooldown is one); an attempt whose window closed before it was handed out is refused as transient and rebuilt with the same designated input | `R/TxRunner.java` (`awaitWindow`), `R/ChainTime.java` (`currentSlot`) |
| F58, R-C19, R-D9.3, R-D11 | `PendingTransactionException.txHash()` held the designated out-ref; `onSubmitted` was dead | Pending and Contention exceptions carry `attempts()` (every handed-out attempt's hash, in order; `txHash()` is the last) and `designatedInput()`, separately. `onSubmitted` is gone: attempts are recorded on the designated input as they are handed out | `R/PendingTransactionException.java`, `R/ContentionException.java`; `SubmissionDevnetTest` asserts both |
| F59, R-C16, R-D9.2 | Compose rebuilt at once (no back-off); an anchor moved or cooling between the probe and the build was not retried; a transient refusal of the first pass was rethrown | One series for both: 2 s back-off; an anchor or predecessor that moved between the passes is a transient refusal (rebuilt); the first pass designates before its own failure is examined, so a transient one is retried | `R/Compose.java`, `R/KeyedList.java`, `R/KeyedObject.java` |
| F60, R-C17, R-D9.4 | Waiting for a page's start limit in a remove used up a retry | The remove waits and prepares again inside the attempt, as the insert does | `R/KeyedObject.java` (`PageWait`) |
| R-C21, R-D9.1 | Deterministic failures were retried | A `WalletAccount` payer is refused before anything is reserved. A build failure (the builder, its script evaluation, the post-build checks) or a node rejection whose every reason is a phase-2 script failure is rebuilt only if an input the attempt spent has moved (then it was contention); otherwise it is reported (after the series has settled) | `R/SubmitException.java` (`Kind`), `R/KeyedObjects.java` (`inputsMoved`); `KeyedSeriesTest` |
| F61, R-D2 | The tests cited for the designated input would pass without it: their attempts already shared a script input | Each now names the shared ordinary payer UTxO (`M2Kit.designatedInput`). A new test has attempts that conflict only through it: a time-derived key, with a node `b` between the first attempt's key and the second's, so they are anchored in different gaps; the relay withholds the first, delivers it with the second; the first lands, the second is refused, the series ends pending | `T/devnet/SubmissionDevnetTest.attemptsInDifferentGapsShareOnlyTheDesignatedInput_atMostOneLands`; `KeyedSubmissionTest` for the pre-delivery check |
| R-D6 | The contested-gap claim understated the risk; the test could not fail on its criterion | The notes state the bound as probabilistic for an equal-latency attacker and none against a faster one (a griefing cost, not a safety issue); the test asserts that the attacker raced the honest insert at one of its instants (corrected in round 2: requiring an attacker transaction to land during the wait failed when the honest insert won its first race). It keeps 8 retries: with the default 3, a fair race gives up in about 1 run in 16, which would test the budget, not the race | `T/devnet/ContestedGapDevnetTest.java`; below |
| R-D3 | The forced duplicate reached the node with placeholder budgets, so the node refused a starved budget | The forcing runtime's evaluator answers generous budgets where JuLC's evaluation fails; the node runs the validator with real units and refuses it with the validator's error ("terminated because of an error", not "overspending the budget"); as a script failure whose inputs did not move, it is not rebuilt | `T/../runtime/DuplicateKeyDevnetTest.java` |
| R-C20 | The new `ContractSpec(…, boolean, List)` overload made `(…, stakeSelf, null)` ambiguous | A static factory `ContractSpec.keyed(...)` instead | `R/ContractSpec.java`, `ClientGenerator` |
| R-D7 | The compatibility evidence did not cover generated clients | The baseline now holds every existing example's generated `*Client.java` and `*Portable.java` (27 files, taken from `a5758df`), 123 files in all; byte-identical. `FixturesTest` only checks hashes: `ReplayTest`/`DescribedReplayTest` rebuild the recorded transactions | below |
| R-D10 | A lookup of the empty key returned the head | Keys of no valid length are refused; a lookup never returns a head | `R/KeyedList.java` |
| R-D11 | Generated keyed members were not reserved; a keyed destroy's burn redeemer was a misleading string | The processor refuses a view named like a keyed member (`<type>`, `<type>List`, `<type>Exists`, `<type>Keys`), a keyed action or destroy named like a handle member, and two types with one constant (`FooBar`, `Foo_Bar`). The burn redeemer is `KeyedObject.RUNTIME_BURN` | `ContractReader`, `ClientGenerator`; `KeyedDiagnosticsTest.theGeneratedClientsKeyedMembers` |
| R-D12 | Capacity: only one datum at the cap; vacuous assertions; unreproducible size table | The insert goes between two 64-byte keys (anchor and node both carry a 64-byte `next` and the blob); the `<= 16,384` assertion is gone; the `Sixteen` refusal must name the script size; the table is marked as measured ad hoc | `T/devnet/CapacityDevnetTest.java`; below |
| R-D13 | Weak assertions | The cooling composition must be refused as "do not overlap" with nothing built; four threads in four gaps build exactly four transactions; every smoke call reads the reference script and carries none; the pending exception names the designated input; "updates every block" reworded; the cooldown's refusing side rests on M1's harness (`RegistryAttacksTest`, I54) | `T/devnet/*` |
| R-D14 | The window criteria test a planner the page path does not use | Marked "planner only; end to end in M3" | below |
| R-D9.5 | `submitSigned`/`submitPlain` ignore relays | By design now (R-C5): relays only carry keyed attempts | — |

**Round 2.** Two re-reviews of `a5758df..4bac87d`: Codex (F62–F68, and the status of F50–F61: eight resolved, four
partly) and a concurrency and failure-path reviewer (R-E1–R-E9, with JVM reproductions). Neither found two attempts of
one series able to land; both found exits and bookkeeping that let a series *report* in a way that invites a second
operation while the first may still land.

| ID | Finding | What changed | Where |
|---|---|---|---|
| F62, R-E1, R-E9 | The retry back-off (an interrupt, a throwing log consumer) and `Error`s bypassed settlement and released the input at once | The back-off runs outside the catch, guarded: an interrupt or a failure there becomes the series' failure and goes through `settle` (an interrupt keeps its flag and ends pending while an attempt may land). Logging cannot fail the series. The input is released at once only when the outcome is definite; any other exit, an `Error` included, keeps it until the attempts' windows have passed | `R/KeyedObjects.java` (`series`, `settle`); `KeyedSeriesTest` (an interrupt during the back-off with `maxRetries` 3; a throwing log; an `Error`) |
| F65, R-E2 | Keyed actions and retires that use no time were built with no validity window: recorded as ending at `Long.MAX_VALUE`, which wrapped into a past time, so the input was released at once and the series could never settle | Every attempt with a designated input gets a finite window (the runtime's TTL when the call has none; compositions likewise); `handedOut` refuses an unbounded one; `SlotChainTime.slotToPosixMs` is exact (throws on overflow) and the runtime saturates instead of wrapping. Non-keyed transactions are unchanged | `R/TxRunner.java`, `R/Designation.java`, `R/SlotChainTime.java`; `UntimedKeyedPendingDevnetTest` (`Registry.change` going pending: a 20 s window, reserved until it passes, then released; the attempt never lands) |
| F64, R-E5a | A keyed attempt's claims were dropped when a relay said "rejected", though the attempt may still land; a pending publication dropped its claims | A handed-out attempt's inputs are held by its operation until the series ends (released when definite, kept pending otherwise); the operation's own rebuilds may reuse them, other operations may not. A pending publication keeps its claims for 10 minutes (it has no validity bound) | `R/Designation.java` (`Claim`, `hold`), `R/TxRunner.java`; `KeyedSeriesTest` |
| F66, R-E3 | Lingering claims were keyed by their input list: two equal lists lost one release | Claims are identities, each released at its own time | `R/Designation.java`; `KeyedSeriesTest.twoClaimsOfTheSameInputsAreReleasedSeparately` |
| F67 | A rejection without a reason was not counted as a rejection | Counted apart from its reason | `R/TxRunner.java` (`deliver`); `KeyedSubmissionTest` (all-null, and mixed in both orders) |
| F68 | A build or script failure was judged deterministic from the spent inputs only, so a moved reference input (`@Reads`, the instance) stopped the series | The attempt's dependencies include the reference inputs it reads (keyed calls and keyed compositions) | `R/KeyedObject.java`, `R/KeyedList.java`, `R/Compose.java`; `KeyedSeriesTest.aBuildFailureAfterOnlyAReferenceMoved_isContentionAndRebuilt` |
| F63, R-E4 | Explicit seed and funding picks, and prepared transactions, were outside the claim protocol; `reserve` read its candidates before taking the lock | Seeds (deploy, owned creations, intents) and prepare's funding input are picked and claimed under the address's lock; a build refuses an input designated by another operation since it was picked; prepared transactions claim their inputs until their TTL (reference-script and verifier preparations, which have none, for 10 minutes); `reserve` reads under the lock. Inputs application code collects itself are covered only by the build's refusal (the ADR says so) | `R/Designation.java` (`pick`, `build`, `reserve`), `R/StateContractHandle.java`, `R/VerifierHandle.java`, `R/TxRunner.java`; `KeyedSeriesTest` |
| R-E8 | Relays were called one after another with no deadline | In parallel, each with `relayTimeout` (default 60 s); no answer by then is unknown | `R/TxRunner.java`, `R/StateRuntime.java`; `KeyedSubmissionTest` |
| R-E7 | A definite failure needed only the tip at the window's end | `StateRuntime.Builder.settlementSlots` (default 2) past the last window, for `settle` and the linger | `R/KeyedObjects.java`, `R/StateRuntime.java` |
| R-E5b | A designated sole UTxO blocks plain calls during the operation and its linger | Documented ("Selection around designated inputs") | — |
| R-E6 | One lock per payer across `buildAndSign` serialises that payer's builds and holds across provider reads | Documented (same place). Narrowing the lock to selection and claim would need an optimistic rebuild of plain transactions, which risks their byte-identity; not done | — |

**Round 3.** Codex re-reviewed `4bac87d..32813d0`: no P0; F69 (P1), F70–F74 (P2), F75 (P3), and residual scenarios
for F63, F64 and F68. The fixes aim at the class of bug, not the instance.

| ID | Finding | What changed | Where |
|---|---|---|---|
| F69 | Classifying a failure (`inputsMoved` reading a reference without amounts) ran inside the catch and could escape settlement after a hand-out | `series` is one guard: after `attempt.apply`, classification, logging, the back-off and `settle` run in `next(...)`; its only outcomes are a retry, a definite failure (no hand-out, or `settle` confirmed), or Pending with the record; anything unexpected after a hand-out (an `Error` included) ends Pending with the original failure as cause. `inputsMoved` treats null or unreadable metadata as moved, inside its guard | `R/KeyedObjects.java`; `KeyedSeriesTest` (a reference without amounts after a SCRIPT rejection; a failure while classifying; an `Error` after a hand-out) |
| F68 (residual) | Ordinary calls' reference inputs in a keyed composition were not registered | Structural: the `Tx` every call builds into (`TxRunner.newTx`, a composition's shared one) records the script inputs it spends and the references it reads, whichever call added them; `TxRunner.submit` notes them for a designated attempt. The per-call noting is gone | `R/TxRunner.java` (`RecordingTx`); `KeyedSeriesTest.aBuildFailureAfterOnlyAReferenceMoved_isContentionAndRebuilt_throughTheTransactionsOwnRecord` (an ordinary shared read and a `Call`'s reads, through `submit`) |
| F74 | The synthesized untimed window started at the tip block's slot | It starts at the current slot (the clock `awaitWindow` checks), with checked arithmetic; designated attempts only | `R/TxRunner.java` (`untimedWindow`); `KeyedSeriesTest` (a tip 40 slots stale) |
| F73 | Locked preparations could deadlock across two payers through an evaluator | A thread holding one payer's lock that asks for another's is refused before it could block (`Designation.locked`); same-payer reentry still works | `R/Designation.java`; `KeyedSeriesTest.aNestedBuildForAnotherPayerIsRefusedBeforeItCouldBlock` |
| F70 | Relay deadlines left unbounded worker threads running | A bounded pool (64 threads); unanswered calls are cancelled when the attempt stops waiting (still unknown); a relay that cannot start is unknown. A relay ignoring interrupts holds its thread until it returns (documented) | `R/TxRunner.java`; `KeyedSubmissionTest` |
| F71, F63 (residual) | Picks returned no handle; failed preparations kept their claims | Picks belong to the outermost scope on the thread (deployment, owned creation, intent, preparation, composition) and are released when it closes, after the build claimed its own inputs; a preparation releases its claim when it fails and keeps it until its TTL only when it returns a prepared transaction; reference-script and verifier preparations likewise | `R/Designation.java` (`scope`, `pick`), `R/TxRunner.java`, `R/StateContractHandle.java`, `R/OwnedObject.java`, `R/IntentHandle.java`, `R/VerifierHandle.java`, `R/Compose.java`; `KeyedSeriesTest` |
| F72 | Explicit inputs bypassed the exclusion of another keyed operation's claims | Picks skip inputs another keyed operation holds; a keyed attempt's build refuses an explicit input held by another keyed operation (plain builds keep their pre-M2 rule) | `R/Designation.java` (`pickable`, `build`); `KeyedSeriesTest` |
| (round-3 build) | The first full build after F72's fix failed three DevKit tests (two inserts into one gap, the contested gap, a remove against an updated predecessor): a handed-out attempt held *all* its inputs, script inputs included, so another operation's build of the same anchor or predecessor was refused locally ("held by another keyed operation") instead of contending on chain | Only wallet inputs are claimed: the script inputs a transaction spends (recorded by its `Tx`) are left out of every claim, so contention for a shared list node stays the ledger's, as D7 intends. The three tests pass again | `R/Designation.java` (`build`), `R/TxRunner.java`; `KeyedSeriesTest.scriptInputsAreNeverClaimed_soConcurrentOperationsStillContendForAnAnchorOnChain` |
| F75 | `settlementSlots` overflow could fake a definite failure | Bounded to 100,000 in the builder; settlement and the linger use checked arithmetic and fail closed | `R/StateRuntime.java`, `R/KeyedObjects.java` |
| F63, F64 (residual) | Unbounded publications' claims expire after 10 minutes though the transaction can still land | Documented as a limit ("Selection around designated inputs"): a TTL would change those transactions' bytes. Liveness only | — |
| (Codex §3) | "No non-keyed behaviour changed" was too broad | The compatibility paragraph now separates bytes (unchanged) from behaviour (locks, claims, refusals, checked slot arithmetic, recording `Tx`) | above |

**Round 4.** Codex re-reviewed `32813d0..370f050`: no P0 or P1; F76 and F77 (P2); F69 qualified for extension
points; the limits above accepted once documented.

| ID | Finding | What changed | Where |
|---|---|---|---|
| F76 | An explicit pick treated every keyed operation's held inputs as foreign, so a keyed composition's rebuild could not pick the seed its own earlier attempt used | Picks carry the current operation (a keyed composition's capture knows it); its own held inputs stay pickable, other operations' do not, and designated inputs never are. The pick's temporary claim stays its own, apart from the operation's | `R/Designation.java` (`pickable`), `R/TxRunner.java` (`currentOperation`), `R/Compose.java`, `R/StateContractHandle.java`; `KeyedSeriesTest.anOperationsRebuildMayRepickTheSeedItsEarlierAttemptHolds` (only the designation and the seed exist) |
| F77 | A publication preparation whose observer threw an `Error` left its claim forever | The whole post-build lifecycle is in one `finally` (`TxRunner.exportPrepared`): returned, claimed for the fixed bound; anything thrown, released | `R/TxRunner.java`, `R/StateContractHandle.java`, `R/VerifierHandle.java`; `KeyedSeriesTest.aPublicationWhoseObserverThrowsAnError_releasesItsClaim` |
| F69 (qualified) | The guard's rescue formatted an arbitrary exception, and the cleanup converted slots with a clock that may throw | A never-throwing diagnostic; cleanup that fails closed (the reservation kept) without replacing Pending; the guarantee stated for the runtime's own code, with extension points assumed to return or throw | `R/KeyedObjects.java`; `KeyedSeriesTest` (a throwing clock while lingering; an exception whose accessors throw) |
| (section 4) | Limits to accept | Documented above ("Accepted limits") | — |

After the first round's changes, a full `./gradlew build --continue` with Yaci DevKit up passed (43 min; the three
tests that need a browser or a Web Image skip, as before), the compatibility baseline (123 files) was byte-identical, and
`fixtures/m0` unchanged. After round 2, the first full build (45 min) failed only `ContestedGapDevnetTest`, whose
round-1 assertion was wrong (above); with it corrected, `./gradlew build --continue` with DevKit up passes (26 min: the
test tasks whose inputs had not changed since the first run were up to date, the registry's ran in full), the baseline
(123 files) is byte-identical, and `fixtures/m0` is unchanged. After round 3, the first full build (40 min) failed three registry DevKit tests (the claims of
script inputs, fixed above); after that fix, `./gradlew build --continue` with DevKit up passes (44 min; the API and DSL
test tasks, unchanged, were up to date; the same three tests skip), the baseline (123 files) is byte-identical,
`ReplayTest` and `DescribedReplayTest` rebuild the recorded transactions byte for byte, and `fixtures/m0` is unchanged.

## Implementation notes (M3)

What M3 built, how each exit criterion is shown, and where the code differs from the text above. The decisions are
unchanged; the deviations below are the conservative readings chosen where the text left a choice.

**Built.**
- *Description (D11):* `x-joust.keyed` describes each keyed type: its value record, key field and index, `maxKeyBytes`,
  `signedKey`, `linkCooldownMs`, `linkWindowMs`, `typeId`, the `Head_T`/`Keyed_T`/`Retired_T` tags and datum
  definitions, the `Link` and `Remove_T` redeemers, and the type's inserts, keyed actions, removes and retires. Each
  keyed call is described with its kind (`keyedInit`, `keyedAction`, `keyedRemove`, `keyedRetire`), its redeemer and a
  recipe (an insert's redeemer fields start with `instance`, `anchor`; a removal's burn is `Remove_T`); the keyed
  contract's creation is listed again (M1 had left it out). The spend validator's datum names every list datum.
  `x-joust.tokens` gains `keyed`. Portable steps include keyed methods. `RegistryDescriptionTest` checks the tags,
  `typeId`s and redeemer indexes against the generated validator's permits and the Java client.
- *Runtime (Java):* `KeyedType` takes Data values (a described contract: no record class, no reflection);
  `ContractSpec.described(…, keyed)`; `DescribedContract` runs every keyed kind and the creation with heads.
  `Compose.designate(ref).prepare()` prepares a keyed call for a wallet: the built transaction must spend the page's
  designated input (checked after the build), and a creation's seed is that input. `prepare()` refuses a keyed call
  without a designated input, and one composed with any other call (D11). A link window that would start beyond the
  page's start limit is refused with `prepare again at slot N` (an engine cannot wait; D7 step 5). *(Since ADR-0020
  §12.1 the slot travels as a structured field, `retryAtSlot`, and clients never read it from the text.)*
- *Engine:* the request's `designated` and `pageLimits` (default 60 and 900 slots, validated) reach the runtime. Only
  keyed calls read `pageLimits`; `designated` is honoured for any prepared call that carries one (the JS client sends
  it only with keyed calls), and refused by `Compose.submit()` and nested compositions (R-G2).
- *Page (js/state-client):* `verifyKeyed` (keyed.js), reached through `verifyPrepared` for every keyed call and a keyed
  contract's creation; `retries.js` records each operation's designated input (IndexedDB in a browser, memory in
  Node; one record per wallet and network); `JoustContract.runKeyed` designates (the largest lovelace-only UTxO of at
  least 5 ADA at the funding address), records before the wallet signs, prepares again when the engine names a slot,
  submits a window at its start, and keeps the record while an attempt may land (`PendingKeyedOperation`).
  `JoustKeyedList` (`find`, `exists`, `keys` walked from the head with I51 validation, `insert`) and `JoustKeyedObject`;
  `joust-gen` generates keyed members; `verifyComposed`/`runComposed` refuse keyed calls; `parseTx` gives each output's
  encoded size and `verifiedOutput` its value.
- *joust-runtime:* keyed calls prefetch the state address listing.

**Exit criteria.**

| Criterion | Test | Evidence |
|---|---|---|
| The registry flows through npm on DevKit | `js/joust-runtime/test/examples.test.js` "Registry" | Built by the toolchain engine (`joust build`), every call prepared by the Wasm engine and verified by the page: the creation with both heads, a ballot (`signedKey`) and its change, a payable claim, a payable upgrade, a withdrawal, a second claim after a fresh node (the engine named the slot; the page waited 32 s and prepared again), a removal relinking its predecessor after its cooldown, two retires, lookups and the head walk; a page composition with a keyed call refused. The toolchain builds the registry byte-identical to Gradle (`ToolchainParityTest`). `DescribedRegistryDevnetTest` runs every kind through the JVM's wallet path |
| The D11 tamper tests are refused by the page | `js/state-client/test/keyed.test.js` (transactions built with CSL; with and without transaction CBOR), `examples.test.js` (engine-built, DevKit) | Refused: a substituted anchor; a skimmed, re-addressed, reference-scripted or re-timed relink; an extra `Link` input; a head minted by an insert; an excessive head deposit; heads of differing constructor widths (tags 0 and 7) each funded at the other's amount; an anchor top-up above `allowA`; the remove-with-gift; a retire top-up above `allowR`; the two-input forgery (with CBOR by the authenticated values, without by `Ctx`; on DevKit by `Ctx`); a wrong `Ctx` offset (action, retire, removal; with and without CBOR); payable actions and removals with an extra third-party output; an insert paying a third party; a creation whose payment is claimed twice; compositions containing a keyed call; a retry not spending the first attempt's designated input, also after a reload (on DevKit, `examples.test.js` "Registry": a wallet says "rejected" while withholding its signed first attempt, which leaves a record; after a reload over the same store, a hostile service prepares the retry on another wallet input and the page refuses it before asking the wallet; an honest retry spends the designated input and lands, the record ends, and the withheld first attempt then cannot land. Settlement, tombstones and expiry are unit-tested in `keyed-retries.test.js`: an attempt that may have landed, "failed" only when the wallet and the provider both show the input, the page clock, abandon and acknowledge); I5's ten generic tamperings of an engine-built keyed action. Accepted: an insert with and without CBOR; after a raised `coinsPerUTxOByte`, an insert with an anchor top-up, a creation with heads above `minAda`, and a retire with the owner's top-up and a third-party beneficiary (100 ADA in, deposit 4, minimum 5, 96 out); a payable keyed action paying a beneficiary from the payment and its funds (100 + 10 → 90, 20); a payable removal paying `in + received`; a keyed action and a retire with and without CBOR |
| Recorded fixtures replay | `fixtures/m3/registry` (recorded with `JOUST_RECORD`), `EngineFixturesTest` | 22 engine-prepared registry calls (the creation, inserts, keyed actions including I5's honest preparations, removals, retires), each prepared again on the JVM from its request and snapshot, byte for byte, beside the 192 earlier ones; existing fixtures unchanged. `fixtures/m0` gains nothing: the registry's JVM DevKit tests (M2) were not re-recorded, since their concurrency and relay tests do not replay as single calls |
| Ordering vectors agree across Java, JS and on-chain | `fixtures/keyed/order-vectors.json`; `KeyedVectorsTest` (registry), `keyed.test.js` | 22 ordered pairs (`7f`/`80`, `ab`/`ab00`, `00`/`0000`, the empty key, …) and 7 keyIds: the Java runtime's key ids and listing order, the JS client's, and the registry validator on the ledger model (an insert after a smaller key accepted, after a larger one refused by the policy; 10 pairs) |
| (From M2) wallets prepare keyed calls with a designated input | `DescribedRegistryDevnetTest`, `ComposeDevnetTest.prepareRefusesKeyedCallsWithoutADesignatedInput`, `WalletDesignationTest` | Every kind, the creation, `grant` and the `@Quorum` `recover` included, prepared for a `WalletAccount`, spending the designated input; each, the creation included (since the review, R-G1), refused without one and in a composition |
| (From M2) a future start at the maximum `W`, and 100 ms slots, within the page's limits, end to end | `js/joust-runtime/test/keyed-window.test.js`, `examples.test.js` | The recorded cooling insert prepared again by the Wasm engine under a 100 ms clock: 30 s before the cooldown ends the engine names the slot to prepare again at (tip + 300 − 60); 5 s before, it builds a window starting 50 slots ahead, cut to the page's 900 slots (85 s, below `W`), which the page accepts; under one-second slots the window is `W`-bounded. On DevKit the cooled insert started within the start limit and landed |

**Deviations and decisions.**
- *A keyed contract's creation is designated too.* D11 names keyed calls; a creation with heads is verified with them,
  and the page records a designated input for it as well (the seed is that input), so a retried creation cannot make
  two instances. Conservative; nothing in the ADR forbids it.
- *The page's form of D7 (rewritten after the review of M3: F78, R-F2, F79, R-F3, F82).* D7's guarantee is that at
  most one attempt of an operation lands, whatever relays or providers claim. In a page it reads:
  - *While any attempt can still land, every attempt spends the record's designated input.* "Can still land" is
    judged by the page's own clock: the deployment's pinned `slotConfig` (validated as the verifier validates it; an
    invalid clock or a non-finite slot means "can still land", F87), less a skew margin of at least the 120 slots the
    verifier tolerates between the chain API's tip and the page's clock (R-F8; the page's own `maxTipSkewSlots` when it
    sets one, F91), and never later than that tip (the
    earlier of the two, which can only delay the judgement). The chain API's answers about the tip or the input's
    spentness never move the designated input. The page assumes its own clock is within that margin of true time.
  - *Only once every attempt's window has passed by that clock (plus two slots) may the record end:* as "failed" only
    when a wallet view read under the lock and the chain API both still show the designated input; otherwise as "it
    may have landed: check" (R-F7). Either way the call that ends a record reports it and starts nothing. "Failed"
    deletes the record: nothing of it can land, and the next call is the new operation. "May have landed" leaves a
    *tombstone* that refuses every later keyed call of the wallet until the application acknowledges it
    (`acknowledgeKeyed`, `abandonKeyed`, `opts.abandon`): an application that retries blindly on any error cannot
    start a new operation behind the user's back (F90). Without a valid slot clock a record never expires (an attempt
    without a known deadline, `validTo` null, likewise; R-F14); only the user's explicit abandon ends it.
  - *An attempt is recorded before the wallet is asked to sign, and a signing error never removes it:* an error does
    not prove no signature escaped. Keeping it is always safe (retries spend the same input); it only delays expiry.
  - *A confirmation through `awaitTx` ends the record.* If the chain API lied about it, the attempt may still land
    later; a later call is a new operation the application asked for after being told the first succeeded, so two
    landings are two operations, not one applied twice. (A retry the application makes after a *failure* is still
    bound to the record.)
  - *One keyed call in flight per network, never queued* (round 3: F90, F92). A keyed call that starts while another
    is in flight on the network, in the page or in another tab of its origin (Web Locks, `ifAvailable`), is refused at
    once (`KeyedCallInProgress`). The slot is reserved synchronously at the call's entry, before any await (the
    wallet's and co-signers' reads), and the cross-tab lock is taken before those reads too (round 4, F95: a call
    still reading its wallet could otherwise outlast another's confirmation and start a new operation). So every call
    starts after the previous one's outcome was delivered: a retry cannot
    be bound, while it waits, to an operation that ends before it runs (a queued retry could otherwise find the record
    gone and designate a new input), and a review cannot wait for a call queued behind its own (round 2's queueing lock
    and review guard are replaced by this rule). The call holds its slot through its whole lifecycle (record, prepare,
    cooldown waits, review, signing, submission). It is per network, not per wallet, because a wallet's record is
    matched by any overlap of its key hashes, which two views of one wallet need not share in full (R-F9: the cost is
    that one page runs one keyed call at a time). Stores refuse a stale revision (a record written before revisions
    existed, never released, counts as revision 0; F89).
  - *Abandon and acknowledge.* Both check the slot at entry, as a call does (F95). Outside a call, `abandonKeyed`
    deletes the wallet's record or tombstone (the explicit way to drop a live operation), and `acknowledgeKeyed`
    deletes only a tombstone, refusing a live operation (R-F16). During the review of that wallet's own call, an
    `abandonKeyed` made through a client whose store is over the same storage as the reviewing call's (its scope: each
    memory store is its own, a seeded copy included; IndexedDB stores over one database share one) and holds that
    call's record (both checked before anything is marked; F97, F98) is recorded for that call, which then deletes its record under its revision, signed attempts
    included, with the warning that an earlier signature may still land, whether the review callback returns or
    throws (F93, R-F13). Any rejection from the review, a falsy one included, refuses the call (F96). Anything else
    while a call is in flight is refused at once.
  One record per wallet (its key hashes) and network, so any keyed call of that wallet is a retry of the pending
  operation until it ends. Retries are the application's calls; only the cooldown wait is automatic.
- *Synthetic tamper transactions.* The registry has no payable removal and no beneficiary-paying action, DevKit cannot
  raise `coinsPerUTxOByte`, and its heads share a constructor width. Those cases run on transactions built with CSL
  against variants of the registry's description (a payable `release`, `minAda` 4 ADA, head tags 7–9): the page reads
  only the description, so the rules are the same; the validator's side of each case is M1's attack suite.
- *The page's absolute cap on `coinsPerUTxOByte`* is 20,000 (`KEYED_LIMITS`; mainnet 4,310). Allowances are computed
  from each output's own encoded size, as the ledger does; since the review (R-F1) every datum the page checks must be
  in the ledger's own encoding (re-encoded by the page and compared byte for byte), a relink may grow only by the
  longer `next`, `linkedAt`'s and the lovelace's widths over its authenticated input, and each allowance is capped at
  10 ADA (`maxTopUp`, as the JVM's `topUpAllowance`).
- *Relinks re-encode the node's datum canonically* (round 3, F94): a node may be written in any encoding of its Data,
  except one whose value holds a Plutus map that cardano-client-lib would change: a repeated key (it keeps one entry
  per key; R-F17) or keys out of canonical order (it writes maps in canonical key order: shorter encoded key first,
  then bytewise; F99). A relink would then change the Data, which the page and the validator refuse. Before building,
  the runtime relinks the datum as it would and compares every other field with the original (decoded keeping each
  entry in order), and refuses with a clear message instead of a failed script evaluation. Such a node blocks inserts
  and removals next to it. Contracts whose keyed values hold maps must keep their keys unique and in canonical order;
  a lint, or a relink that keeps the entries as written (cardano-client-lib), is a follow-up.
- *Without transaction CBOR* (DevKit's Yaci Store), a service that lies in `Ctx` together with the provider is not
  detected by the page: the node's value is then bound to the lie, the validator refuses the transaction on chain
  (collateral at risk, bounded by `maxCollateral`), and nothing moves. This is D11's binding rule as written.
- *The page's clock is required (F80).* A keyed call is refused unless the deployment pins a valid `slotConfig` and
  the chain API's tip agrees with the page's clock within 120 slots; `linkedAt == upper` then always runs, and inserts
  and removals are checked against W, the time domain and the anchor's or predecessor's cooldown (F81). The runtime
  pins the clock in keyed contracts' deployments.
- *Not covered by the page yet* (refused): `@AuthorizedBy` on keyed calls (also refused by the described dispatcher),
  and the experimental Wasm recompute of keyed steps: a page configured with `portable` is refused a keyed call, with
  that reason, rather than skipping the recomputation (F84). Portable steps exist for keyed actions and destroys
  (`RegistryPortable`, compiled and tested in the build; `RETIRES` marks the retires, whose "ends" keeps the node as
  `Retired_T`; R-G5). The JVM prepare service (`julc-state-server`) refuses keyed calls and, since the review (R-G1), a
  keyed contract's creation: the engine prepares them (D11, "without the service").
  *Forward note (ADR-0020 §12.3, r11):* `-Ajoust.portable` is retired, with `RegistryPortable` and its test; the
  `portable` option is removed and fails closed: a client given one is refused at construction (F84's "refused rather
  than skipped", for every call, not only keyed ones). The registry's keyed steps (`change`, `leave`,
  `retire`, ...) are checked off chain by the engine's replays instead (`ReplayDifferentialTest`, `fixtures/m3/registry`).
- *Wallet preparation and fees.* With a designated input, `prepare()` skips its extra funding pick (the designated input
  gives the change output; picking the largest UTxO again could pick it twice).

**Measurements.** Scripts are unchanged from M2 (the registry 14,717 bytes). The npm DevKit flow takes about 200 s
(one insert waits 32 s for a cooldown, the removal waits for its predecessor's). The fixtures of inserts and removals
are about 450 KB each: their snapshots hold the listing of the registry's state address, about 620 UTxOs left by every
DevKit run of the registry's tests (D7's documented O(UTxOs at the state address)); keyed actions and retires look up
their node by unit only (3.1 MB in all). This size depends on the address's history: a re-recording on a fresh DevKit
gives far smaller files (R-G10, deferred). The registry's description is 38,665
bytes. The engines built for M3 (GraalVM 25.3.4.1 Web Image): runtime 20,736,226 bytes of Wasm, toolchain 30,388,004.

**Builds.** With Yaci DevKit up, `./gradlew build --continue` passes (51 min; 502 test cases; the three that need a
browser, the dApp's built page or a Web Image skip, as before), the baseline (123 files) is byte-identical,
`fixtures/m0` is unchanged and `fixtures/m3` gains only the registry group. `ConcurrencyDevnetTest`'s two threads
collided in this run (three transactions). The JS suites pass: `js/state-client` (20 tests, 1 s), `js/joust-runtime`
(25, one skipped for want of a Blockfrost preview key; 20 min, the registry's flow about 200 s of it) and `js/joust`
(4, the template page in Chromium included; 3 min).

### Decisions after M3 (the maintainer, 2026-11-10)

The four open questions recorded after M3 were decided:
- **One pending keyed operation per wallet in a page: kept.** A per-operation identity may come later, if an
  application needs parallel keyed calls.
- **`coinsPerUTxOByte`: both bounds kept,** the page's configurable per-byte cap (20,000) and the 10 ADA cap on each
  allowance.
- **`x-joust.keyed`'s shape change: the description stays version 2.**
- **Ending a record on confirmation (`awaitTx` success): kept.** A second-source lookup by transaction hash, where the
  provider offers one, is a follow-up; the same follow-up would tell which attempt landed. Until then a settled
  operation whose input is gone is reported as "may have landed: check".

### Review of M3

Three reviews of `4974be5..bb20acd`: Codex (F78–F85), a page and JS security reviewer (R-F1–R-F5, with repros) and a
Java, tests and evidence reviewer (R-G1–R-G11). None found a P0, and none built a ledger-valid transaction that breaks
a keyed invariant. Two P1s: a padded datum could raise the page's allowances, and the page's retry record could move to
a new designated input on the chain API's word. IDs are the reviewers' own; one row may answer several findings. Each
is fixed in the commits after `bb20acd`, unless the row says otherwise. `S/` is `js/state-client/`, `R/` is
`julc-state-runtime/src/main/java/org/julclang/state/runtime/`.

| ID | Finding | What changed | Where |
|---|---|---|---|
| R-F1 (P1) | The allowances (a relink's or a retire's top-up, a head's deposit) came from the served output's size, which a service could pad (a datum's bytes as an indefinite bytestring of empty chunks: a 50 ADA gift at mainnet's parameters, 245 ADA at the cap) | Every datum the page checks must be in the ledger's own encoding (`canonicalHex`, re-encoded ignoring the served bytes); a relink may grow only by the longer `next`, `linkedAt`'s and the lovelace's widths over its authenticated input; each allowance is capped at 10 ADA. The reviewer's repro is refused three ways; the 22 recorded engine-built transactions are canonical and accepted | `S/src/pdata.js`, `S/src/keyed.js`; `keyed.test.js` (a padded relink, head and retired node; the cap) |
| F78, R-F2 (P1) | The retry record ended on the chain API's word (a tip past the windows, an input reported spent; and an `awaitTx` success), after which a new operation could designate another input: two attempts could both land | The page's form of D7 (above): the record ends only once every attempt's window has passed by the page's own clock (never later than the tip), as failed or "may have landed"; until then every attempt spends the designated input whatever the chain API says; without a clock, only an explicit abandon ends it. `awaitTx` success still ends it, argued above | `S/src/retries.js`, `S/src/client.js`; `keyed-retries.test.js` (a lying tip, a lying "spent", a new larger wallet input, a reload, page-clock expiry, abandon) |
| F79, R-F3 | The record's read-modify-write was not atomic across calls or tabs: a second call could drop an in-flight record or overwrite an attempt | Every keyed call runs under one lock per network (Web Locks across tabs, an in-process mutex otherwise); stores keep a revision and refuse a stale write or delete | `S/src/retries.js`, `S/src/client.js`; `keyed-retries.test.js` (two calls sharing a store around review: the second waits, both attempts kept, stale revisions refused). The IndexedDB store's revision check is not exercised in a browser (deferred: no new test dependency) |
| F82 | A signing error removed the recorded attempt | A signing error keeps it (`PendingKeyedOperation`) | `S/src/client.js`; `keyed-retries.test.js` |
| F80 | Without `slotConfig` the page bound nothing to time: a far-future window passed | A keyed call needs a valid `slotConfig`, and the tip must agree with the page's clock (120 slots); `linkedAt == upper` always runs; the runtime pins the clock in keyed deployments | `S/src/keyed.js`, `js/joust-runtime/src/index.js`; `keyed.test.js` |
| F81 | The page did not check a structural operation's cooldown or W | Inserts and removals: the window at most W, the upper bound in the time domain, the start at or after the anchor's or predecessor's `linkedAt + C` | `S/src/keyed.js`; `keyed.test.js` (an insert and a removal while cooling, a window wider than W) |
| F83 | A keyed action named `read` replaced the generated JS wrapper's accessor | `read`, `o` and `constructor` are reserved handle members in the processor; joust-gen refuses a clash | `ClientGenerator.KEYED_HANDLE_MEMBERS`, `S/src/codegen.js`; `KeyedDiagnosticsTest`, `keyed.test.js` |
| F84 | A page configured with `portable` skipped the recomputation for keyed calls silently | Refused with that reason | `S/src/client.js` |
| F85 | The DevKit I5 loop passed on the stale plan alone | The hostile service sends a matching plan; each tampering must be a `VerificationError` that is not a plan mismatch; a separate stale-plan case | `js/joust-runtime/test/examples.test.js` |
| R-F4 | An insert's and a creation's `ctx.balance` was not checked | Must be 0 | `S/src/keyed.js`; `keyed.test.js` |
| R-F5 | The DevKit D11 case was refused by the engine, not the page; the reloaded hostile retry never reached its service; `verifiedOutput` untested on real CBOR; the window test ran without the clock | The engine prepares with the page's input and a hostile service skims the relink (refused by the page: "skims"); after a reload a service preparing on another wallet input is reached and refused, then an honest retry lands and the withheld first attempt cannot; `verifiedOutput` on CSL-built CBOR (honest and forged); the window test pins the clock, and all 22 recorded transactions pass with it | `examples.test.js`, `keyed.test.js`, `keyed-window.test.js` |
| R-G1 | Java did not treat a keyed contract's creation as a keyed call: `prepare()` built it without a designated input, and composed; julc-state-server served it | `prepare()` refuses it without a designated input and in a composition (a flag of its own in the capture, so the JVM's compositions keep M2's rules); julc-state-server refuses it; four overclaims corrected (§6 and the notes) | `R/Compose.java`, `R/StateContractHandle.java`, `R/TxRunner.java`, `JoustServer.java`; `DescribedRegistryDevnetTest` |
| R-G2 | `designate` was ignored by `submit()` and nested compositions | Refused there; the note on what reads `designated` corrected | `R/Compose.java`; `WalletDesignationTest` |
| R-G3 | `Designation.given` had no floor and reported a failed read as "spent" | At least 5 ADA; a failed read and a wallet beyond the 2,000 UTxOs read are reported as such | `R/Designation.java`; `WalletDesignationTest` |
| R-G4 | The engine's `pageLimits` were not validated | Two integers, start ≥ 0, validity ≥ 1, else refused by name | `Prepare.java` |
| R-G5 | Keyed portable steps were untested, and a retire's "ends" was misleading | `RETIRES` marks them (keyed contracts only); the registry generates `RegistryPortable`, and a test runs `change` and `leave` | `PortableGenerator.java`, `examples/registry/build.gradle`; `RegistryPortableTest` |
| R-G6 | The vectors skipped the runtime's own predecessor choice and the on-chain `key < A.next` | `KeyedOrderVectorsTest` (`KeyedType.keyId`, `KeyedList.predecessor`); `KeyedVectorsTest.theNextComparisonAgreesOnChain` (9 pairs, the head as anchor) | runtime and registry tests |
| R-G7 | The description test did not compare field shapes | Every list datum, `Lifecycle` and `Calls` constructor's fields and index against the validator's records | `RegistryDescriptionTest` |
| R-G8 | No JVM tests for the wallet path; `recover` and `grant` not run | `WalletDesignationTest` (given's refusals, designate's scope, the "prepare again at slot" arithmetic); `grant`, `recover` and the creation's refusals in `DescribedRegistryDevnetTest`. The late seed collect and a `requireSpends` failure in `prepare` stay DevKit-only (deferred) | runtime tests |
| R-G9 | `ConcurrencyDevnetTest`'s weakened assertion can hardly fail | Deferred: forcing the collision needs a relay barrier around the second thread's listing; the retry stays proven by `ContestedGapDevnetTest` and `HostilityDevnetTest` | — |
| R-G10 | `fixtures/m3/registry` is 3.1 MB, from the address's history | Deferred: content-addressing snapshots changes the replay format; the notes say the size depends on history | — |
| R-G11 | The description put `Link` before the batch redeemers | `Link` follows them, as in the validator (D1 refuses the combination anyway) | `DescriptionWriter.java` |

Disputed: none. Reviewer F's R-F3 is graded P3 and Codex's F79 P1 for the same race; it is fixed as a P1.

After the review's changes, `./gradlew build --continue` with DevKit up passes (47 min; 509 test cases; the same three
skip), the baseline (123 files) is byte-identical, `EngineFixturesTest` replays all 214 engine fixtures byte for byte
(the engine's request handling changed only in refusals), `fixtures/m0` is unchanged, and the JS suites pass:
`js/state-client` 29, `js/joust-runtime` 26 (one skipped, a Blockfrost preview key) and `js/joust` 4 (the template page
in Chromium included).

**Round 2.** Re-reviews of `bb20acd..dcc3a86`: Codex (F86–F89; 14 earlier findings resolved, 8 partly) and the page
reviewer (R-F6–R-F10). One P1 (R-F7), and R-F1's remainder outside the datum (F86, R-F10). Each repro was run before
and after the fix.

| ID | Finding | What changed | Where |
|---|---|---|---|
| R-F7 (P1) | After the windows, "failed" was decided by the wallet or the chain API (either), from a wallet view taken before the lock, and the same call then started a new operation: one call applied twice on one lie (`settle-lie2.mjs failed`: two signed attempts, `a0` then `a1`) | "Failed" needs a wallet view read under the lock and the chain API both; otherwise "may have landed". The call that ends a record reports it and starts nothing. After: one signed attempt | `S/src/retries.js`, `S/src/client.js`; `keyed-retries.test.js` |
| F86, R-F10 | Padding the inline datum's tag-24 wrapper (outside the canonical Data) still raised the allowances: a 4.9 ADA anchor gift without CBOR, a 7.8 ADA head, a 4.6 ADA retire top-up (`padded-wrapper.mjs`: accepted, `topUpA` 10 ADA) | Every ledger minimum comes from the output the page itself would write (address, canonical value, `[1, #6.24(datum)]`), and every checked output must be encoded that way. The page's encoding matches all 31 datum-bearing recorded outputs. After: refused, with and without CBOR | `S/src/ledger.js` (`pageOutputSize`), `S/src/keyed.js`; `keyed.test.js` |
| R-F6 (superseded in round 3: F94) | The canonical-datum rule refused honest engine relinks next to a node another writer encoded with definite-length lists (`definite-anchor.mjs`, `definite-any.mjs`: refused), so anyone could block page inserts and removals there | A relink's datum must be its input's with instance, next and linkedAt canonical and every further field byte for byte as the input carried it (the engine keeps those bytes; no Java change). After: accepted; a relink that re-encodes the value is refused | `S/src/keyed.js`, `S/src/pdata.js` (`withoutRaw`); `keyed.test.js` |
| R-F8 | A 30 s margin under a 120-slot tip tolerance: a fast page clock with a matching lying tip ended a live record (`settle-lie2.mjs skew`: `a0` then `a3`) | The margin is at least the tolerance; the assumption on the page's clock stated above. After: one signed attempt | `S/src/retries.js`; `keyed-retries.test.js` |
| F87 | A malformed `slotConfig` made settlement's comparisons NaN and deleted a live record | One validator for the verifier and settlement; an invalid clock or a non-finite slot is pending, decided before anything is deleted | `S/src/retries.js`; `keyed-retries.test.js` (missing `zeroTimeMs`, a bad field, none) |
| F88 (superseded in round 3: F90, F92) | `abandonKeyed` (or another keyed call) from `onReview` deadlocked on the call's own lock | A call made during another call's review is refused at once (`KeyedCallInReview`); an abandon during review is recorded for the reviewing call, which ends without signing | `S/src/retries.js`, `S/src/client.js`; `keyed-retries.test.js` |
| F89 | Records without a revision could not be retried | They count as revision 0 (no version without revisions was ever released or pushed, so no such records exist; no migration) | `S/src/retries.js`; `keyed-retries.test.js` |
| R-F9 (P3) | The lock is per network and held through long waits | Kept, documented above with the reason; abandon from a review no longer waits for it | ADR |
| F80 (leftover) | A non-numeric tip skipped the tip check | Refused | `S/src/keyed.js` |
| F85 (leftover) | The I5 loop accepted any verifier reason | Each tampering must be refused for its own reason (a table of ten) | `examples.test.js` |
| R-G8 (leftover) | `recover` ran with the caller as its only guardian | Deferred: a second guardian's co-signature needs a two-key signing path in the JVM test; the page side of co-signers is ADR-0009's | — |

**Round 3.** Re-reviews of `dcc3a86..dfbedb5`: Codex (F90–F94) and the page reviewer (R-F11–R-F15). One P1 (F90).
Each repro was run before and after the fix.

| ID | Finding | What changed | Where |
|---|---|---|---|
| F90 (P1) | A retry queued behind another found the record ended by that one ("may have landed") and, the record gone, designated a new input: Codex's probe signed a second attempt on `a3` | Keyed calls are never queued: a call while another is in flight on the network (page, or another tab through Web Locks `ifAvailable`) is refused at once; a "may have landed" end leaves a tombstone that refuses later calls until acknowledged. The probe's second retry is refused; blind retries afterwards are refused; no second designated input | `S/src/retries.js` (`exclusiveKeyed`), `S/src/client.js`; `keyed-retries.test.js` (expiry and `awaitTx` variants) |
| F92 | A call queued while the first was preparing deadlocked the first's review that awaited it | The same rule: the second call is refused at once, the review continues | `keyed-retries.test.js` (prepare, second call, review) |
| F93, R-F13 | An abandon during the review of a retry left the record (it deleted only records without attempts), and applied to whichever review was active on the network (`abandon-review.mjs`: record kept, `a0`, 1 attempt) | The reviewing call deletes its record under its revision, signed attempts included, with the warning; callbacks that return and that throw; another wallet's abandon is refused. After: record gone | `S/src/client.js`; `keyed-retries.test.js` |
| F94, R-F11 | Round 2's byte-equal rule refused honest relinks next to nodes in encodings CCL normalises (non-minimal integers, chunked short bytes, tag 102: `encoded-any.mjs`, six cases refused) | The engine re-encodes every relinked datum canonically (`KeyedType.relinked`, Java), and the page requires the canonical encoding. After: accepted; a relink keeping the input's bytes is refused | `R/KeyedType.java`, `S/src/keyed.js`; `keyed.test.js` (four encodings) |
| R-F12 | Without transaction CBOR, the chain API's datum bytes set the relink allowance (`padded-provider.mjs 3000 nocbor`: accepted, 10 ADA) | Allowances and the growth bound from canonical bytes only. After: refused with and without CBOR | `S/src/keyed.js` |
| F91, R-F15 | Settlement ignored a page's own `maxTipSkewSlots` | One set of effective limits for verification and settlement | `S/src/client.js`; `keyed-retries.test.js` (300 slots through the client; 100 ms slots directly) |
| R-F14 | `validTo: null` counted as slot 0 (`settle-null.mjs`: "may have landed") | Unknown deadline, pending | `S/src/retries.js` |

**Round 4.** Re-reviews of `dfbedb5..b9f712f`: Codex (F95–F97; 7 earlier findings fixed, 3 partly) and the page reviewer
(R-F16, R-F17). One P1 (F95). Each repro was run before and after the fix, and the new tests fail on the round-3 code.

| ID | Finding | What changed | Where |
|---|---|---|---|
| F95 (P1) | The slot was taken only after the wallet's reads: a call invoked while another was confirming, its wallet read slow, found the slot free and the record gone, and started a new operation (Codex's probe: `a0` then `a3`, two signatures) | The slot is reserved synchronously at the call's entry, before any await, and the cross-tab lock before the wallet's reads; abandon and acknowledge check it at entry too. After: the late call is refused at once, one signature | `S/src/retries.js` (`exclusiveKeyed`), `S/src/client.js`; `keyed-retries.test.js` |
| R-F16 | `acknowledgeKeyed` also deleted a live record (`acknowledge-live.mjs`: two signed attempts, `a0` then `a1`) | It removes only a tombstone and refuses a live operation; `abandonKeyed` drops one explicitly. After: refused, the record kept | `S/src/client.js`; `keyed-retries.test.js` |
| F96 | A falsy rejection from `onReview` (`null`, `undefined`, `false`, `0`, `''`) counted as approval and was signed | Any rejection refuses the call and is rethrown | `S/src/client.js`; `keyed-retries.test.js` (each value, fresh and retried) |
| F97 | An abandon during review matched the wallet, not the store: another client's abandon cancelled the reviewing call's operation and left its own | The requesting client's store must hold the reviewing call's record, checked before anything is marked (by record id; round 5 adds the storage scope, F98) | `S/src/client.js`; `keyed-retries.test.js` (two stores, one wallet) |
| R-F17 (P3) | A node whose value holds a Plutus map with a repeated key cannot be relinked through cardano-client-lib (it keeps one entry per key, so the Data would change) | The runtime refuses to relink such a node, with a clear message (checked with JuLC's decoder, which keeps every entry). "Whatever encoding the node's writer chose" excludes repeated map keys (and, round 5, keys out of canonical order: F99); a contract lint against maps in keyed values is a follow-up | `R/KeyedType.java` (`requireRelinkable`), `R/KeyedList.java`, `R/KeyedObject.java`; `KeyedRelinkTest` |

**Round 5.** Codex's re-review of `b9f712f..874bd41` (F98, F99): F95, F96 and R-F16 fixed; F97 and R-F17 partly. Each
repro was run before and after the fix, and the new tests fail on the round-4 code.

| ID | Finding | What changed | Where |
|---|---|---|---|
| F98 (P2, F97's rest) | An abandon during review applied through any store holding a record with the reviewing call's id: a client over a seeded copy of the records (`memoryRetryStore(await A.all())`) cancelled A's signed operation and kept its own copy (Codex: `A remaining: 0 B remaining: 1`) | Each store has a scope (every memory store its own; IndexedDB stores by database, so wrappers over one database share one; a store without one is its own). The flight records its store's scope; an abandon applies only through a store of that scope holding the record. After: the copy's abandon is refused and A goes on; through a second wrapper over the same storage it applies | `S/src/retries.js` (`scopeOf`), `S/src/client.js`; `keyed-retries.test.js` (a seeded copy; two wrappers over one store; scopes) |
| F99 (P3, R-F17's rest) | A neighbour whose map keys are unique but out of canonical order could not be relinked: cardano-client-lib writes maps in canonical key order, so the relink changed the Data and the build failed in script evaluation (`f99-repro/map-order.mjs` on the recorded removal `020-release`: reversed keys `Script evaluation failed for Mint[0]`) | The runtime's guard relinks the datum as it would and compares every field but `next` and `linkedAt` with the original (JuLC's decoder keeps each entry in order), refusing a repeated key or an order change with a clear message before building. Keeping the order would need cardano-client-lib to write maps as given; documented with the repeated-key limit. After: reversed refused with the message, duplicates as before, sorted keys built | `R/KeyedType.java` (`requireRelinkable`); `KeyedRelinkTest` (reversed, length-first and nested maps refused; sorted, empty and nested sorted accepted) |

**Final review.** Codex's holistic review of M3 (`4974be5..19ecee5`): no P0 or P1; one P2 (F100) and one P3 (F101).
Round 2's byte-preserved relinks and queueing lock were confirmed gone from the code; their rows (R-F6, F88) are marked
superseded above.

| ID | Finding | What changed | Where |
|---|---|---|---|
| F100 (P2) | joust-gen left plain owned creations and lookups out of the names it reserved before emitting keyed members, so in a contract with both, a keyed accessor silently replaced a plain owned member of the same name (Codex's probe: a plain creation `entryExists` beside keyed `Entry`; the generated `entryExists` answered `true` and made no creation call) | Every member of the generated instance (its own, calls, owned creations and lookups, keyed accessors and inserts) is reserved before any is emitted, and two of one name are refused in either order with a joust-gen error naming both. All 31 example descriptions that generated before generate identically; the two M2 test contracts it refused before (`Odd`, `Stamps`: an insert named like its keyed lookup) are still refused. The processor does not refuse the clash: Java's generated client overloads these members (calls take the Account first), and `Odd`/`Stamps` are Java-only DevKit contracts that depend on it; so the clash is refused where it exists, in joust-gen (and `joust build`, which runs it). After: the probe is refused at generation | `S/src/codegen.js`; `keyed.test.js` (six clashes in both directions; a mixed plain/keyed client dispatching each member to its own operation) |
| F101 (P3) | The exit-evidence row described an obsolete DevKit retry scenario (a rejected attempt landing, the retry refused as settled) | The row now describes the test as it runs (a withheld first attempt, a hostile prepare refused before the wallet is asked, an honest retry landing, the withheld bytes unable to land) and cites the settlement unit tests separately | ADR |
| — (hygiene) | `withoutRaw` in `pdata.js` was unused after round 3 | Removed | `S/src/pdata.js` |

