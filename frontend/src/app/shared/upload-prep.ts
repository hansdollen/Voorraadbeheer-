// implements: [A1, AC21, DV18, T21, PA6, AC151, T44] — bestand vóór upload controleren; HEIC (iPhone) in de browser omzetten naar JPEG (server decodeert geen HEIC)
export const MAX_UPLOAD_BYTES = 20 * 1024 * 1024;
/** PA6: los e-factuur-XML (UBL 2.1) max 5 MB, zoals de backend. */
export const MAX_XML_BYTES = 5 * 1024 * 1024;
export type Prepared = { ok: true; file: File } | { ok: false; error: string };
export type Converter = (f: Blob) => Promise<Blob>;

const ext = (name: string) => (name.match(/\.([^.]+)$/)?.[1] ?? '').toLowerCase();

function kind(f: File): 'pass' | 'heic' | 'xml' | 'other' {
  const t = f.type.toLowerCase();
  const e = ext(f.name);
  if (t === 'image/heic' || t === 'image/heif' || e === 'heic' || e === 'heif') return 'heic';
  if (t === 'application/xml' || t === 'text/xml' || e === 'xml') return 'xml';
  if (['application/pdf', 'image/jpeg', 'image/png'].includes(t)) return 'pass';
  if (t === '' && ['pdf', 'jpg', 'jpeg', 'png'].includes(e)) return 'pass';
  return 'other';
}

export async function prepareFile(f: File, convert: Converter): Promise<Prepared> {
  if (f.size === 0) return { ok: false, error: `${f.name} is leeg` };
  const k = kind(f);
  if (k === 'other') return { ok: false, error: `${f.name}: alleen PDF, JPEG, PNG, iPhone-foto (HEIC) of e-factuur (XML)` };
  if (k === 'xml') return f.size > MAX_XML_BYTES ? { ok: false, error: `${f.name} is groter dan 5 MB (e-factuur)` } : { ok: true, file: f };
  let out = f;
  if (k === 'heic') {
    let jpeg: Blob;
    try {
      jpeg = await convert(f);
    } catch {
      return { ok: false, error: `${f.name}: deze browser kan iPhone-foto's (HEIC) niet omzetten. Maak de foto met de knop 'Foto maken' of kies JPEG/PDF.` };
    }
    const name = f.name.replace(/\.[^.]+$/, '') + '.jpg';
    out = new File([jpeg], name, { type: 'image/jpeg' });
    if (jpeg.size > MAX_UPLOAD_BYTES) return { ok: false, error: `${name} is groter dan 20 MB` };
  }
  if (out.size > MAX_UPLOAD_BYTES) return { ok: false, error: `${out.name} is groter dan 20 MB` };
  return { ok: true, file: out };
}

/**
 * Standaard-omzetter: de browser decodeert zelf (Safari kan HEIC; Chrome/Firefox meestal niet -> nette melding).
 * Geen HEIC-bibliotheek: geen extra (LGPL/wasm) afhankelijkheid voor een randgeval; iOS levert via de camera-knop al JPEG.
 */
export const canvasHeicToJpeg: Converter = async (blob) => {
  const bmp = await createImageBitmap(blob);
  const canvas = document.createElement('canvas');
  canvas.width = bmp.width;
  canvas.height = bmp.height;
  const ctx = canvas.getContext('2d');
  if (!ctx) throw new Error('geen canvas');
  ctx.drawImage(bmp, 0, 0);
  bmp.close();
  return new Promise<Blob>((resolve, reject) => canvas.toBlob((b) => (b ? resolve(b) : reject(new Error('toBlob'))), 'image/jpeg', 0.85));
};
