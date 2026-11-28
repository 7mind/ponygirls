/**
 * Every secret and message text the run invents or receives (passwords, cookies, tokens, authenticator keys and codes,
 * enrollment codes, message bodies): nothing the driver prints or journals contains one (`redact`).
 */
const SHORTEST = 6;

export class Secrets {
  private readonly values = new Set<string>();

  add<T extends string>(value: T): T {
    if (value.length >= SHORTEST) this.values.add(value);
    return value;
  }

  redact(text: string): string {
    let result = text;
    for (const value of [...this.values].sort((a, b) => b.length - a.length)) {
      result = result.split(value).join("[redacted]");
      const grouped = value.match(/.{1,4}/g)!.join(" ");
      if (grouped !== value) result = result.split(grouped).join("[redacted]");
    }
    return result.replace(/#account-enroll=[A-Za-z0-9_-]+/g, "#account-enroll=[redacted]").replace(/blabber-dev=[^;\s"']+/g, "blabber-dev=[redacted]");
  }
}
