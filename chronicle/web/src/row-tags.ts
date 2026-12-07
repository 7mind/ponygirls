// What a row of the Archive list and of a Search result card shows of a conversation's tags. A row carries the first
// ROW_TAG_BOUND of them in the server's order and no total (the server's ArchiveRows.shownTags; a case on each side
// holds the two equal to tests/archive-row-tags.json). A row that carries exactly that many is at the bound: its
// conversation may have more, and nothing the row shows is their number.
export const ROW_TAG_BOUND = 32;
export function atTagBound(tags: readonly string[]): boolean { return tags.length === ROW_TAG_BOUND; }
/** The count after the first `shown` tags of a line: `+N` of the tags the row carries, ` or more` after it for a row at the bound; null when the line shows them all. */
export function moreTagsLabel(tags: readonly string[], shown: number): string | null {
  const more = tags.length - shown;
  return more <= 0 ? null : atTagBound(tags) ? `+${more} or more` : `+${more}`;
}
/** What a row at the bound says of the tags it does not carry. */
export const TAG_BOUND_NOTE = `The first ${ROW_TAG_BOUND} tags in alphabetical order; this conversation may have more.`;
/** The tooltip of a row's tags: the carried tags, and for a row at the bound a line that says they are the first ones and how any tag finds the conversation. */
export function tagsTooltip(tags: readonly string[]): string {
  const carried = tags.join(', ');
  return atTagBound(tags) ? `${carried}\n${TAG_BOUND_NOTE} tag:"name" finds it by any of its tags.` : carried;
}
/** The last element of a list of all carried tags of a row at the bound: no tag, and no filter. */
export const MORE_TAGS = 'more…';
