// Copyright (C) 2026 sh1vvy. Original Daylight implementation.
// The gate: only the real Daylight app, on a real phone, gets a token for Daylight's services.
//
// The phone makes a key in its secure hardware with the server's challenge in it. The hardware
// signs a certificate saying which app asked (package and signing certificate), whether the phone
// is locked and running its own software, and that the key never leaves the chip; that chain ends
// at Google's attestation root. The server checks all of it, then hands out a short-lived token.
// Taking the app apart finds no keys to Daylight's accounts: those stay here.

import * as asn1js from 'asn1js';
import * as pkijs from 'pkijs';

pkijs.setEngine('webcrypto', new pkijs.CryptoEngine({ name: 'webcrypto', crypto, subtle: crypto.subtle }));

export const PACKAGE = 'com.sh1vvy.daylight.next';
const KEY_DESCRIPTION = '1.3.6.1.4.1.11129.2.1.17';
const CHALLENGE_MS = 10 * 60_000;
export const TOKEN_MS = 24 * 60 * 60_000;
const ROOTS_URL = 'https://android.googleapis.com/attestation/root';
const STATUS_URL = 'https://android.googleapis.com/attestation/status';

export class Refused extends Error {
  constructor(why) {
    super(why);
    this.why = why;
  }
}

const enc = new TextEncoder();
const b64url = (bytes) => btoa(String.fromCharCode(...new Uint8Array(bytes))).replace(/\+/g, '-').replace(/\//g, '_').replace(/=+$/, '');
const unb64 = (s) => Uint8Array.from(atob(s.replace(/-/g, '+').replace(/_/g, '/')), (c) => c.charCodeAt(0));
const hex = (bytes) => [...new Uint8Array(bytes)].map((b) => b.toString(16).padStart(2, '0')).join('');

async function hmac(secret, text) {
  const key = await crypto.subtle.importKey('raw', enc.encode(secret), { name: 'HMAC', hash: 'SHA-256' }, false, ['sign']);
  return b64url(await crypto.subtle.sign('HMAC', key, enc.encode(text)));
}

function same(a, b) {
  if (a.length !== b.length) return false;
  let diff = 0;
  for (let i = 0; i < a.length; i++) diff |= a.charCodeAt(i) ^ b.charCodeAt(i);
  return diff === 0;
}

export const validInstall = (install) => /^[a-f0-9]{32}$/.test(String(install));

/**
 * A challenge for [install] (the app's own random id for this install) the server will recognise
 * for ten minutes, without keeping it anywhere. The hardware signs it, so the install is attested too.
 */
export async function challenge(secret, install, now) {
  if (!validInstall(install)) throw new Refused('bad_install');
  const body = `${now}.${b64url(crypto.getRandomValues(new Uint8Array(16)))}.${install}`;
  return `${body}.${await hmac(secret, body)}`;
}

/** The install a challenge was made for, if it's ours and fresh. */
async function freshChallenge(secret, value, now) {
  const [time, rand, install, mac] = String(value).split('.');
  if (!time || !rand || !install || !mac || !same(mac, await hmac(secret, `${time}.${rand}.${install}`))) return null;
  return now - Number(time) >= 0 && now - Number(time) < CHALLENGE_MS ? install : null;
}

/**
 * A token for one install, good for a day: "<install>.<until>.<mac>". [kind] keeps tokens for
 * different doors apart: 't' for Daylight's services, 'u' for the keepsake build's updates.
 */
export async function token(secret, install, now, kind = 't') {
  const body = `${install}.${now + TOKEN_MS}`;
  return { token: `${body}.${await hmac(secret, `${kind}:${body}`)}`, until: now + TOKEN_MS };
}

/** The install a [kind] token was given to, or null when it's forged or out of date. */
export async function holder(secret, value, now, kind = 't') {
  const [install, until, mac] = String(value ?? '').split('.');
  if (!install || !until || !mac || !same(mac, await hmac(secret, `${kind}:${install}.${until}`))) return null;
  return Number(until) > now ? install : null;
}

let roots = null;
let rootsAt = 0;
let revoked = null;
let revokedAt = 0;

async function googleRoots(now) {
  if (!roots || now - rootsAt > 24 * 60 * 60_000) {
    const pems = await (await fetch(ROOTS_URL)).json();
    roots = await Promise.all(pems.map((pem) => spki(certificate(unpem(pem)))));
    rootsAt = now;
  }
  return roots;
}

async function revokedSerials(now) {
  if (!revoked || now - revokedAt > 60 * 60_000) {
    const status = await (await fetch(STATUS_URL)).json();
    revoked = new Set(Object.keys(status.entries ?? {}).map((s) => s.toLowerCase()));
    revokedAt = now;
  }
  return revoked;
}

const unpem = (pem) => unb64(pem.replace(/-----[^-]+-----/g, '').replace(/\s+/g, ''));

function certificate(der) {
  const parsed = asn1js.fromBER(der);
  if (parsed.offset === -1) throw new Refused('bad_certificate');
  return new pkijs.Certificate({ schema: parsed.result });
}

const spki = async (cert) => hex(cert.subjectPublicKeyInfo.toSchema().toBER(false));

/**
 * Checks a phone's attestation [chain] (base64 DER, leaf first) for [expected] challenge: signed
 * link by link up to one of Google's roots, nothing revoked, made in secure hardware for this app
 * signed by one of [signers] (SHA-256 of the signing certificate, hex), on a phone that is
 * locked and running verified software (unless [lockedOnly] is false). Returns the install's id
 * (from the challenge, which the hardware signed) and the app's signing digests.
 */
export async function attest(chain, expected, { secret, signers, lockedOnly = true, now }) {
  if (!Array.isArray(chain) || chain.length < 2 || chain.length > 8) throw new Refused('bad_chain');
  const install = await freshChallenge(secret, expected, now);
  if (!install) throw new Refused('stale_challenge');
  const certs = chain.map((c) => certificate(unb64(String(c))));
  for (let i = 0; i < certs.length - 1; i++) {
    if (!(await certs[i].verify(certs[i + 1]))) throw new Refused('broken_chain');
  }
  const root = certs.at(-1);
  if (!(await root.verify())) throw new Refused('broken_chain');
  if (!(await googleRoots(now)).includes(await spki(root))) throw new Refused('not_google');
  const gone = await revokedSerials(now);
  if (certs.some((c) => gone.has(hex(c.serialNumber.valueBlock.valueHexView).replace(/^0+/, '')))) throw new Refused('revoked');

  const ext = certs[0].extensions?.find((e) => e.extnID === KEY_DESCRIPTION);
  if (!ext) throw new Refused('no_attestation');
  const description = asn1js.fromBER(ext.extnValue.valueBlock.valueHexView).result.valueBlock.value;
  const securityLevel = description[1].valueBlock.valueDec;
  if (securityLevel < 1) throw new Refused('software_key');
  const said = new TextDecoder().decode(description[4].valueBlock.valueHexView);
  if (said !== expected) throw new Refused('wrong_challenge');
  const fields = (list) => new Map(list.valueBlock.value.map((v) => [v.idBlock.tagNumber, v.valueBlock.value[0]]));
  const software = fields(description[6]);
  const hardware = fields(description[7]);

  // Which app asked: the package and the certificates it's signed with.
  const appId = software.get(709) ?? hardware.get(709);
  if (!appId) throw new Refused('no_app');
  const [packages, digests] = asn1js.fromBER(appId.valueBlock.valueHexView).result.valueBlock.value;
  const names = packages.valueBlock.value.map((p) => new TextDecoder().decode(p.valueBlock.value[0].valueBlock.valueHexView));
  if (!names.includes(PACKAGE)) throw new Refused('wrong_app');
  const signedBy = digests.valueBlock.value.map((d) => hex(d.valueBlock.valueHexView));
  if (!signedBy.some((d) => signers.includes(d))) throw new Refused('wrong_signer');

  // A locked phone running the software its maker signed.
  const trust = hardware.get(704);
  if (lockedOnly) {
    if (!trust) throw new Refused('no_root_of_trust');
    const [, locked, state] = trust.valueBlock.value;
    if (!locked.valueBlock.value || state.valueBlock.valueDec !== 0) throw new Refused('unlocked_phone');
  }
  return { install, signedBy };
}
