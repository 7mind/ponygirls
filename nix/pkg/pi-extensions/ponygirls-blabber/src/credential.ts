/**
 * Which token the membership was confirmed with. A membership belongs to the
 * account the token names; when the token file is replaced while the session
 * is enabled, the cursor and owner of the last attach are not the new
 * account's. The binding keeps a digest of the token of the last successful
 * attach, in memory only, and refuses every other request of the membership
 * that would carry another token, before it is sent.
 */
import { createHash } from "node:crypto";
import { CLIENT_CODE, clientFailure, type TokenUse } from "./client.ts";

/** SHA-256 of the token, hexadecimal. */
export function tokenDigest(token: string): string {
  return createHash("sha256").update(token, "utf8").digest("hex");
}

export const CREDENTIAL_CHANGED_DETAIL = "the token changed since the last attach; nothing was sent";

export class CredentialBinding {
  /** The digest of the token the last successful attach used; null before the first. */
  private confirmed: string | null = null;
  /** The digest of the token each attach request was sent with, until it is confirmed or forgotten with the request. */
  private readonly attempts = new WeakMap<object, string>();

  /**
   * Called with the token just read for a request, before it is sent. An
   * attach may carry any token; another request of the membership only the
   * confirmed one. Before the first attach there is nothing to compare with.
   */
  admit(use: TokenUse, token: string): void {
    const digest = tokenDigest(token);
    if (use.operation === "attach") {
      this.attempts.set(use.request, digest);
      return;
    }
    if (this.confirmed !== null && digest !== this.confirmed) throw clientFailure(CLIENT_CODE.credentialChanged, CREDENTIAL_CHANGED_DETAIL);
  }

  /**
   * The attach `request` succeeded and answered it: the membership's requests
   * carry its token from now on. Whether that replaced another confirmed token.
   */
  confirm(request: object): boolean {
    const digest = this.attempts.get(request);
    if (digest === undefined) throw new Error("an attach succeeded without the token it carried having been admitted");
    this.attempts.delete(request);
    const replaced = this.confirmed !== null && this.confirmed !== digest;
    this.confirmed = digest;
    return replaced;
  }
}
