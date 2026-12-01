import pdfmake from 'pdfmake';
import { create as openFont } from 'fontkit';
import normal from 'dejavu-fonts-ttf/ttf/DejaVuSans.ttf';
import bold from 'dejavu-fonts-ttf/ttf/DejaVuSans-Bold.ttf';
import italic from 'dejavu-fonts-ttf/ttf/DejaVuSans-Oblique.ttf';
import boldItalic from 'dejavu-fonts-ttf/ttf/DejaVuSans-BoldOblique.ttf';
import mono from 'dejavu-fonts-ttf/ttf/DejaVuSansMono.ttf';

const files = { 'normal.ttf':normal, 'bold.ttf':bold, 'italic.ttf':italic, 'bold-italic.ttf':boldItalic, 'mono.ttf':mono };
const faces = {
  Sans: { normal:'normal.ttf', bold:'bold.ttf', italics:'italic.ttf', bolditalics:'bold-italic.ttf' },
  Mono: { normal:'mono.ttf', bold:'mono.ttf', italics:'mono.ttf', bolditalics:'mono.ttf' },
};
const MAX_PDF_BYTES = 32 * 1024 * 1024;
const RIGHT_TO_LEFT_TEXT = /[\p{Bidi_Control}\p{Script=Hebrew}\p{Script=Arabic}\p{Script=Syriac}\p{Script=Thaana}\p{Script=Nko}\p{Script=Adlam}]/u;

// pdfmake does not reorder RTL runs and silently uses glyph 0 for missing characters.
function assertFontCoverage(content) {
  const charsets = new Map();
  function visit(node, style) {
    if (Array.isArray(node)) {
      for (const child of node) visit(child, style);
    } else if (typeof node === 'string') {
      if (RIGHT_TO_LEFT_TEXT.test(node)) throw new PdfExportLimit('PDF export does not support right-to-left text.');
      const face = (style.bold ? 'bold' : '') + (style.italics ? 'italics' : '') || 'normal';
      const file = faces[style.font][face];
      if (!charsets.has(file)) charsets.set(file,
        new Set(openFont(Uint8Array.from(atob(files[file]), ch => ch.charCodeAt(0))).characterSet));
      const covered = charsets.get(file);
      for (const character of node) {
        const point = character.codePointAt(0);
        if (point < 0x20 || covered.has(point)) continue;
        throw new PdfExportLimit(`PDF fonts do not cover U+${point.toString(16).toUpperCase().padStart(4, '0')}.`);
      }
    } else {
      const nested = { font:node.font ?? style.font, bold:node.bold ?? style.bold, italics:node.italics ?? style.italics };
      for (const child of [node.text, node.stack, node.ul, node.ol, node.table?.body])
        if (child !== undefined) visit(child, nested);
    }
  }
  visit(content, { font:'Sans', bold:false, italics:false });
}
class PdfExportLimit extends Error {}

self.onmessage = async ({ data }) => {
  try {
    assertFontCoverage(data.content);
    pdfmake.addVirtualFileSystem(files);
    pdfmake.addFonts(faces);
    pdfmake.setUrlAccessPolicy(() => false);
    const pdf = await pdfmake.createPdf(data).getBlob();
    if (pdf.size > MAX_PDF_BYTES) throw new PdfExportLimit('The PDF exceeds the 32 MiB export limit.');
    self.postMessage({ pdf });
  } catch (error) {
    self.postMessage({ error:error instanceof PdfExportLimit ? error.message : 'The PDF renderer could not lay out this document.' });
  }
};
