/** The answer of a scripted model: one new episode whose claim cites the event that holds `needle`, or NOTHING when no event of the request does. */
export function journalAnswer(request: string, needle: string, title: string, claim: string): string {
  let id: string | undefined;
  for (const line of request.split('\n')) {
    const header = /^(e\d+) \| /u.exec(line);
    if (header !== null) id = header[1];
    else if (id !== undefined && line.includes(needle)) return `EPISODE: new\nTITLE: ${title}\nKIND: experiment\nOBJECTIVE ${id}: ${claim}\nSTATUS: ongoing`;
  }
  return 'NOTHING';
}
