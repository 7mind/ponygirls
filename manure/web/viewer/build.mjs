import { build } from 'esbuild';
import { mkdir, copyFile, rm, readFile, appendFile } from 'node:fs/promises';
import { fileURLToPath } from 'node:url';
const playerModule = import.meta.resolve('asciinema-player');
await rm('dist', {recursive:true, force:true});
await mkdir('dist');
await build({entryPoints: {
  viewer: 'src/viewer.js',
  editable: 'src/editable.js',
  'graphviz-worker': 'src/graphviz-worker.js',
  'markdown-pdf-worker': 'src/markdown-pdf-worker.js',
  'asciinema-player': fileURLToPath(playerModule),
}, outdir:'dist', bundle:true, format:'esm', minify:true, loader:{'.ttf':'base64'}, legalComments:'eof', target:'es2022'});
for (const file of ['index.html', 'styles.css']) await copyFile(file, `dist/${file}`);
for (const file of ['pdf.worker.min.mjs', 'pdf.renderer.min.mjs']) await copyFile(`node_modules/pdfjs-dist/build/${file}`, `dist/${file}`);
await copyFile(new URL(import.meta.resolve('asciinema-player/dist/bundle/asciinema-player.css')), 'dist/asciinema-player.css');
// Keep the license notices with the bundles that browsers receive.
async function appendLicense(output, name, license) {
  const text = await readFile(license, 'utf8');
  await appendFile(`dist/${output}.js`, `\n/* Bundled ${name}\n${text.replaceAll('*/', '* /')}\n*/\n`);
}
await appendLicense('asciinema-player', 'asciinema-player', new URL('../LICENSE', playerModule));
await appendLicense('markdown-pdf-worker', 'DejaVu fonts', new URL(import.meta.resolve('dejavu-fonts-ttf/LICENSE')));
await appendLicense('markdown-pdf-worker', 'pdfmake', new URL(import.meta.resolve('pdfmake/LICENSE')));
await appendLicense('markdown-pdf-worker', 'PDFKit', new URL('node_modules/pdfkit/LICENSE', import.meta.url));
await appendLicense('markdown-pdf-worker', 'fontkit', new URL('node_modules/fontkit/LICENSE', import.meta.url));
