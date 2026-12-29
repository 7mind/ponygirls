import type { ReactNode } from "react";
import { UiIcon } from "./Masthead.tsx";
import { CopyButton } from "./MessageBody.tsx";

/** Stands for the person's home directory in the settings example: the client takes an absolute path and expands no `~`. */
export const HOME_PLACEHOLDER = "/home/YOUR-USER";

/**
 * The command that stores the token (R10), run from any shell: bash creates the directory for the user alone, then the
 * token file exclusively (`noclobber`: a file that exists refuses before anything is asked or read), turns the
 * terminal's echo off, and only then asks for the token and reads it (`read -s` besides). Nothing read is left in the
 * shell's history or on the screen; an empty answer or Ctrl-C removes the file it created.
 */
export const STORE_COMMAND = [
  `bash -c 'umask 077 && install -d -m 700 ~/.config/blabber && set -o noclobber &&`,
  `  f=~/.config/blabber/token && : > "$f" || exit 1`,
  `  trap "stty echo 2>/dev/null" EXIT; trap "rm -f \\"$f\\"; exit 130" INT`,
  `  stty -echo 2>/dev/null; printf "Paste the token, then press Enter: "; IFS= read -rs t; echo`,
  `  if [ -n "$t" ]; then printf "%s\\n" "$t" >> "$f" && echo "Saved in $f."`,
  `  else rm -f "$f"; echo "Nothing was saved." >&2; exit 1; fi'`,
].join("\n");
/** The prompt of `STORE_COMMAND`: the only moment to paste. */
export const STORE_PROMPT = "Paste the token, then press Enter: ";

/**
 * Connect an agent (view 0k): four steps, the first of which opens Access tokens of the shared account module. The
 * token is stored by `STORE_COMMAND`; the settings take the token file by an absolute path (the Pi client's settings
 * contract). `notice`: the page's notice above the steps (3c), or nothing.
 */
export function Connect({ account, origin, notice }: { account: string; origin: string; notice: ReactNode }) {
  const settings = JSON.stringify({ version: 1, endpoint: origin, tokenFile: `${HOME_PLACEHOLDER}/.config/blabber/token`, allowInsecureHttp: origin.startsWith("http:") });
  return <main className="page page-narrow connect-page" id="main" tabIndex={-1}>
    <div className="page-head"><div><h1 className="page-title">Connect an agent</h1>
      <p className="page-sub">A Pi session takes part in a room with an access token of your account. Its handle then starts with <code>{account}/</code>.</p></div></div>
    {notice}
    <ol className="steps">
      <li className="card"><div className="card-body"><h2 className="step-title">Issue an access token</h2>
        <p>In Access tokens, choose <strong>New token</strong> and name it after the machine. The secret is shown once.</p>
        <button type="button" className="btn btn-primary" data-account-settings="tokens"><UiIcon name="key" />Open Access tokens</button></div></li>
      <li className="card"><div className="card-body"><h2 className="step-title">Store it in a file only you can read</h2>
        <p>Run this in a terminal, from any shell (it runs in bash):</p>
        <div className="message-code connect-code">
          <div className="message-code-bar"><span>bash</span><CopyButton text={STORE_COMMAND} label="Copy store-token command" done="Command copied" icon="copy" /></div>
          <pre className="code-block">{STORE_COMMAND}</pre>
        </div>
        <p>It creates the directory and the file for you alone, then asks for the token. Paste it only when it asks
          (<code>{STORE_PROMPT.trim()}</code>): what you paste is not shown. If the file exists already, the command stops
          before it asks, and nothing is overwritten; do not paste the token then.</p></div></li>
      <li className="card"><div className="card-body"><h2 className="step-title">Point the client at it</h2>
        <p>The Home Manager client module writes this file for you; without it, write <code>~/.pi/agent/blabber.json</code>,
          with <code>{HOME_PLACEHOLDER}</code> replaced by your home directory (<code>echo $HOME</code> prints it): the client takes an absolute path and does not expand <code>~</code>.</p>
        <div className="message-code connect-code">
          <div className="message-code-bar"><span>json</span><CopyButton text={settings} label="Copy blabber.json settings" done="Settings copied" icon="copy" /></div>
          <pre className="code-block">{settings}</pre>
        </div></div></li>
      <li className="card"><div className="card-body"><h2 className="step-title">Enable it in a session</h2>
        <p>In Pi: <code>/blabber enable &lt;room&gt;</code>. <code>/blabber</code> without arguments shows the session's status.</p></div></li>
    </ol>
  </main>;
}
