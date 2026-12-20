// Types for @julclang/state-client (ADR-0013).

export type Int = bigint | number | string;
export type Hex = string;
export type DataHex = string;

/** A native-asset value: [[policyHex, [[assetNameHex, quantity]]]]. */
export type AssetsJson = Array<[Hex, Array<[Hex, Int]>]>;

export interface Pay {
  lovelace?: Int;
  assets?: AssetsJson;
}

/** The CIP-30 API a wallet's enable() returns (the calls the client uses). */
export interface Cip30Api {
  getNetworkId(): Promise<number>;
  getUtxos(): Promise<string[] | null>;
  getUsedAddresses(): Promise<string[]>;
  getChangeAddress(): Promise<string>;
  signTx(tx: string, partialSign?: boolean): Promise<string>;
  submitTx(tx: string): Promise<string>;
}

export interface Deployment {
  policy: Hex;
  address: string;
  networkId: number;
  referenceScripts?: string[];
}

/** A normalised UTxO, as chain providers answer (ADR-0015 §13.9). */
export interface ProviderUtxo {
  txHash: Hex; index: number; address: string; value: Array<{ unit: string; quantity: string }>;
  datumHash: Hex | null; inlineDatum: Hex | null; referenceScriptHash: Hex | null;
}

/**
 * A chain provider (ADR-0015 §13.9), the counterpart of cardano-client-lib's BackendService: it backs both the engine's
 * reads and the page's chain view. protocolParams() answers Blockfrost's parameter object.
 */
export interface ChainProvider {
  readonly name?: string;
  tip(): Promise<{ slot: number; hash: Hex; height: number | null; epoch: number | null; time: number | null }>;
  protocolParams(): Promise<Record<string, unknown>>;
  utxos(address: string): Promise<ProviderUtxo[]>;
  assetUtxos?(address: string, unit: string): Promise<ProviderUtxo[]>;
  output(ref: string): Promise<ProviderUtxo | null>;
  scriptCbor(hash: Hex): Promise<Hex | null>;
  submit(cbor: Hex): Promise<Hex>;
  awaitTx(hash: Hex, o?: { timeoutMs?: number; intervalMs?: number }): Promise<boolean>;
  txCbor?(hash: Hex): Promise<Hex | null>;
  account?(stakeAddress: string): Promise<{ registered: boolean | undefined; rewards: bigint }>;
}

export declare function blockfrostProvider(baseUrl: string, o?: { projectId?: string; fetchImpl?: typeof fetch }): ChainProvider & { base: string; get(path: string, o?: { allow404?: boolean }): Promise<any> };
export declare function ogmiosProvider(url: string, o?: { fetchImpl?: typeof fetch }): ChainProvider & { rpc(method: string, params?: object): Promise<any> };
export declare function chainOf(provider: ChainProvider): Chain;

export interface Chain {
  readonly provider?: ChainProvider;
  registered(stakeAddress: string): Promise<boolean | undefined>;
  rewards(stakeAddress: string): Promise<bigint>;
  tip(): Promise<number>;
  params(): Promise<Record<string, unknown>>;
  utxo(ref: string): Promise<{ address: string; value: Map<string, bigint>; referenceScriptHash: Hex | null; inlineDatum: Hex | null } | null>;
  utxosAt(address: string): Promise<Array<{ ref: string; address: string; value: Map<string, bigint>; inlineDatum: Hex | null }>>;
  findUnit(address: string, unit: string): Promise<{ ref: string; address: string; value: Map<string, bigint>; inlineDatum: Hex | null } | null>;
  submit(cbor: Hex): Promise<Hex>;
  awaitTx(hash: Hex, o?: { timeoutMs?: number; intervalMs?: number }): Promise<boolean>;
}

export interface Service {
  prepare(request: unknown): Promise<{ cbor: Hex; txHash: Hex; validTo: number; signers: Hex[] }>;
  view(request: unknown): Promise<unknown>;
}

export interface Report {
  fee: bigint;
  walletNet: bigint;
  next: unknown;
  redeemer: unknown;
  created: Hex | null;
  events?: unknown;
  outputs: Array<{ address: string; value: Map<string, bigint> }>;
}

export interface Review {
  contract: string;
  call: { kind: string; meta: unknown; args: unknown; pay: Pay; instance?: Hex; object?: Hex };
  report: Report;
  txHash: Hex;
}

export interface JoustOptions {
  /** @deprecated ignored: transactions are read with cardano-js-sdk */
  CSL?: unknown;
  deployment: Deployment;
  service: Service;
  chain: Chain;
  limits?: Partial<typeof DEFAULT_LIMITS>;
  onReview?: (review: Review) => Promise<void>;
  /** Where keyed operations' designated inputs are recorded (ADR-0016 D11); IndexedDB in a browser, else memory. */
  retryStore?: RetryStore;
}

export interface CallResult {
  txHash: Hex;
  report: Report;
}

export declare const DEFAULT_LIMITS: { maxCollateral: bigint; maxValiditySlots: number; maxStartSlots: number; feeMargin: bigint };
export declare class VerificationError extends Error {
  problems: string[];
  report: Report;
}
export declare class JoustContract {
  constructor(o: JoustOptions & { description: unknown });
  deploy(wallet: Cip30Api, args?: object, pay?: Pay): Promise<CallResult & { instance: Hex }>;
  at(instance: Hex): JoustInstance;
  /** Abandons the wallet's unsettled keyed operation (the user's explicit choice; an earlier attempt may still land). */
  abandonKeyed(wallet: Cip30Api): Promise<unknown>;
  /** Acknowledges the wallet's ended keyed operation that may have landed (its tombstone). */
  acknowledgeKeyed(wallet: Cip30Api): Promise<unknown>;
}
export declare class JoustInstance {
  readonly id: Hex;
  read(): Promise<{ ref: string; state: unknown; lovelace: bigint } | null>;
  state(): Promise<unknown>;
  call(wallet: Cip30Api, name: string, args?: object, pay?: Pay): Promise<CallResult>;
  create(wallet: Cip30Api, name: string, args?: object, pay?: Pay): Promise<CallResult & { object: Hex }>;
  object(objectId: Hex): JoustObject;
  objects(): Promise<Array<{ id: Hex; type: string; value: unknown; lovelace: bigint }>>;
  /** The list of a keyed type (ADR-0016), by its simple name. */
  keyed(type: string): JoustKeyedList;
}
/** One keyed type's list in one instance (ADR-0016): lookup by key, the walk from the head, inserts. */
export declare class JoustKeyedList {
  unit(key: Hex): string;
  find(key: Hex): Promise<{ ref: string; key: Hex; retired: boolean; value: unknown; lovelace: bigint } | null>;
  exists(key: Hex): Promise<boolean>;
  keys(): Promise<Array<{ key: Hex; retired: boolean; value: unknown }>>;
  insert(wallet: Cip30Api, method: string, args?: object, pay?: Pay, opts?: { abandon?: boolean }): Promise<CallResult & { key: Hex }>;
  object(key: Hex): JoustKeyedObject;
}
export declare class JoustKeyedObject {
  readonly key: Hex;
  call(wallet: Cip30Api, name: string, args?: object, pay?: Pay, opts?: { cosigners?: Cip30Api[]; abandon?: boolean }): Promise<CallResult>;
  read(): Promise<{ ref: string; key: Hex; retired: boolean; value: unknown; lovelace: bigint } | null>;
}
/** A record store for keyed operations' designated inputs (ADR-0016 D11); IndexedDB in a browser. */
export interface RetryStore {
  /** The storage it reads and writes: stores share a scope exactly when they share records (default: the store itself). */
  scope?: unknown;
  all(): Promise<unknown[]>;
  put(record: unknown): Promise<void>;
  delete(id: string): Promise<void>;
}
export declare function memoryRetryStore(): RetryStore;
export declare function indexedDbRetryStore(name?: string): RetryStore;
export declare function defaultRetryStore(): RetryStore;
/** Thrown while a keyed operation of the wallet may still land: retry the same call, or abandon it explicitly. */
export declare class PendingKeyedOperation extends Error {
  readonly record: { designated: string; attempts: Array<{ txHash: string; validTo: number | null }> };
}
/** Thrown at once when a keyed call starts while another is in flight on the network (calls are never queued). */
export declare class KeyedCallInProgress extends Error {}
export declare function verifyKeyed(o: unknown): Promise<{ problems: string[]; report: Report }>;
export declare function keyIdOf(instance: Hex, typeId: Hex, key: Hex): Hex;
export declare function typeIdOf(simple: string): Hex;
export declare function compareKeys(a: Hex, b: Hex): number;
export declare class JoustObject {
  readonly id: Hex;
  call(wallet: Cip30Api, name: string, args?: object, pay?: Pay): Promise<CallResult>;
  read(): Promise<{ ref: string; type: string; value: unknown; lovelace: bigint } | null>;
}
export declare function httpService(baseUrl: string, o?: { fetchImpl?: typeof fetch }): Service;
export declare function blockfrostChain(baseUrl: string, o?: { projectId?: string; fetchImpl?: typeof fetch }): Chain;
export declare function verifyPrepared(o: unknown): Promise<{ problems: string[]; report: Report }>;

/** The anchors a publication is checked against: the verified snapshot's, never the host's deployment. */
export interface PublicationAnchors {
  description: any;
  policy: Hex;
  address: string;
  language: string;
  outputVerifier?: { hash: Hex; language: string; address: string };
  mapVerifier?: { hash: Hex; language: string; address: string };
}
export type PublicationKind = 'referenceScript' | 'stakeRegistration' | 'verifier';
/** A `prerequisites` entry the page asked to publish, or its ID ("kind:scriptHash"). */
export type PublicationPrerequisite = string | { id: string; kind?: string; target?: string; present?: unknown };
export interface PublicationExpected {
  id: string; kind: string; scriptHash: Hex; language: string | null;
  /** The holder address (bech32) for a publication with a script, else null. */
  target: string | null;
  holder: boolean; registration: boolean;
  credential: { type: 'script'; hash: Hex } | null;
  rewardAddress: string | null;
  shared: boolean;
}
export declare const PUBLICATION_KINDS: PublicationKind[];
export declare function publicationExpectation(o: { prerequisite: PublicationPrerequisite; anchors: PublicationAnchors; networkId: number }):
  { problems: string[]; expected: PublicationExpected };
/**
 * Protocol 1's check of a `publish` result before the wallet signs it (D13; ADR-0024 D7 step 3). Problems are
 * "<code>/<check>: why" with the conformance kit's check ids; violations are their codes. Empty problems: sign.
 */
export declare function verifyPublication(o: {
  prepared: { cbor: Hex; txHash: Hex; validFrom?: Int | null; validTo?: Int | null; signers?: Hex[] };
  prerequisite: PublicationPrerequisite;
  anchors: PublicationAnchors;
  /** The contract asked about (fully qualified); checked against the description's title when given. */
  contract?: string;
  /** The wallet's payer address (bech32): the publish request's `address`. */
  payer: string;
  networkId: number;
  /** The slot and window the page sent with `publish`. */
  now: Int;
  ttlSlots: Int;
  chain: {
    params: Record<string, any>;
    utxo(ref: string): Promise<{ address: string; value: Map<string, bigint> } | null>;
    /** The script hashes at a holder address, or null when the provider did not answer. */
    scriptsAt(address: string): Promise<Hex[] | null>;
    registration(scriptHash: Hex): Promise<boolean | 'unknown' | null>;
  };
  limits?: { maxFee?: Int };
}): Promise<{ problems: string[]; violations: string[]; expected?: PublicationExpected; fee?: bigint; deposit?: bigint;
  holders?: Array<{ address: string; lovelace: bigint; minimum: bigint }> }>;
/** Plutus data without a ledger library (pdata.js). */
export type PlutusData = { constr: number; fields: PlutusData[] } | { int: bigint } | { bytes: Uint8Array } | { list: PlutusData[] }
  | { map: Array<[PlutusData, PlutusData]> };
export declare function codec(description: unknown): {
  encode(schema: unknown, value: unknown, path?: string): PlutusData;
  decode(schema: unknown, data: PlutusData | Hex, path?: string): unknown;
};
export declare function decodeData(cbor: Hex | Uint8Array): PlutusData;
export declare function encodeData(d: PlutusData): Uint8Array;
export declare function dataHex(d: PlutusData): Hex;
export declare function parseTx(cbor: Hex): any;
export declare function txHash(cbor: Hex): Hex;
export declare function toJson(v: unknown): unknown;
export declare function instanceIdOf(txHash: Hex, index: number): Hex;
export declare function objectIdOf(txHash: Hex, index: number): Hex;

/** A snapshot UTxO (ADR-0015's encoding, as protocol 1's reads carry it). */
export interface SnapshotUtxo {
  tx_hash: Hex; output_index: number; address: string; amount: Array<{ unit: string; quantity: string | number }>;
  data_hash?: Hex | null; inline_datum?: Hex | null; reference_script_hash?: Hex | null;
}
/**
 * Protocol 1's D13 check of a dev host's `prepare` or `publish` result before signing (ADR-0024 I2): the conformance
 * kit's ReferenceChecker in JavaScript. The input has the verifier vectors' shape; only `result` is the host's, every
 * other field is the client's own (its request, its pinned anchors, the trusted chain's UTxOs and parameters). Never
 * throws; empty problems: the body may be reviewed and signed. A MerkleMap call's claims and MPF proofs are checked as
 * the reference checks them (anchors.mapVerifier needed).
 */
export declare function verifyHostResult(input: {
  method: 'prepare' | 'publish';
  request: { now: Int; ttlSlots: Int; call?: Record<string, any>; contract?: string; prerequisite?: string; address?: string };
  networkId: number;
  maxFee: Int;
  anchors: PublicationAnchors;
  resolved: Record<string, SnapshotUtxo>;
  node?: { scriptsAt: Record<string, Hex[]>; registrations: Record<Hex, boolean | 'unknown'> };
  clock?: { zeroSlot: Int; zeroTimeMs: Int; slotLengthMs: Int };
  protocolParams: Record<string, any>;
  result: { prepared: Record<string, any> };
}): { problems: string[]; sites: string[];
  report?: { plan: Record<string, any>; walletNet: Record<string, string>; signers: Hex[]; created: Hex | null;
    before: unknown; after: unknown; removed: boolean } };
/** Plutus data from hex as the pinned JuLC decoder reads it (byte strings of at most 64 bytes per chunk); throws. */
export declare function plutusData(hex: Hex): unknown;

/** ADR-0026 D6: a description's x-joust.onchain, checked (null for a JuLC description); throws on a malformed entry. */
export declare function onchainOf(description: object): { backend: 'aiken'; scriptHash: Hex } | null;
/** Throws unless an Aiken description's scriptHash is the hash of the unapplied script it is paired with. */
export declare function checkScriptPairing(description: object, unappliedHash: Hex): void;
/** The problems of a deployment against its description (an Aiken contract without @Params: policy = scriptHash). */
export declare function deploymentProblems(description: object, deployment: { policy?: Hex } | undefined): string[];
