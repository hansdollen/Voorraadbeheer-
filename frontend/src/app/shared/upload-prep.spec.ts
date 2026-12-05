// implements: [A1, AC21, DV18, T21] — bestand vóór upload controleren; HEIC (iPhone) omzetten naar JPEG in de browser
import { MAX_UPLOAD_BYTES, prepareFile } from './upload-prep';

const file = (name: string, type: string, size: number) => {
  const f = new File([new Uint8Array(Math.min(size, 16))], name, { type });
  Object.defineProperty(f, 'size', { value: size });
  return f;
};
const neverConvert = async () => { throw new Error('mag niet aangeroepen worden'); };

describe('prepareFile', () => {
  it('20 MB exact mag; 20 MB + 1 byte -> melding (backend blijft de echte grens)', async () => {
    expect(await prepareFile(file('a.pdf', 'application/pdf', MAX_UPLOAD_BYTES), neverConvert)).toMatchObject({ ok: true });
    expect(await prepareFile(file('a.pdf', 'application/pdf', MAX_UPLOAD_BYTES + 1), neverConvert)).toEqual({ ok: false, error: 'a.pdf is groter dan 20 MB' });
    expect(MAX_UPLOAD_BYTES).toBe(20 * 1024 * 1024);
  });

  it('leeg bestand -> melding', async () => {
    expect(await prepareFile(file('leeg.pdf', 'application/pdf', 0), neverConvert)).toEqual({ ok: false, error: 'leeg.pdf is leeg' });
  });

  it.each([
    ['f.pdf', 'application/pdf'],
    ['f.jpg', 'image/jpeg'],
    ['f.JPEG', ''],
    ['f.png', 'image/png'],
  ])('%s (%s) gaat ongewijzigd door', async (name, type) => {
    const f = file(name, type, 1000);
    expect(await prepareFile(f, neverConvert)).toEqual({ ok: true, file: f });
  });

  it.each([['f.docx', 'application/vnd.openxmlformats-officedocument.wordprocessingml.document'], ['f.gif', 'image/gif'], ['f', '']])('%s -> niet toegestaan', async (name, type) => {
    expect(await prepareFile(file(name, type, 1000), neverConvert)).toEqual({ ok: false, error: `${name}: alleen PDF, JPEG, PNG, iPhone-foto (HEIC) of e-factuur (XML)` });
  });

  it('HEIC/HEIF -> omgezet naar JPEG met .jpg-naam', async () => {
    const jpeg = new Blob([new Uint8Array([0xff, 0xd8, 0xff])], { type: 'image/jpeg' });
    const convert = vi.fn().mockResolvedValue(jpeg);
    for (const [name, type] of [['IMG_1.HEIC', 'image/heic'], ['IMG_2.heif', ''], ['IMG_3.heic', 'image/heif']] as const) {
      const r = await prepareFile(file(name, type, 5000), convert);
      expect(r.ok).toBe(true);
      if (r.ok) {
        expect(r.file.type).toBe('image/jpeg');
        expect(r.file.name).toBe(name.replace(/\.[^.]+$/, '.jpg'));
      }
    }
    expect(convert).toHaveBeenCalledTimes(3);
  });

  it('HEIC die de browser niet kan lezen -> uitleg wat de gebruiker kan doen', async () => {
    const r = await prepareFile(file('IMG_9.heic', 'image/heic', 5000), async () => { throw new Error('decode'); });
    expect(r).toEqual({ ok: false, error: "IMG_9.heic: deze browser kan iPhone-foto's (HEIC) niet omzetten. Maak de foto met de knop 'Foto maken' of kies JPEG/PDF." });
  });

  it('omgezette JPEG boven 20 MB -> melding', async () => {
    const big = new Blob([new Uint8Array(8)], { type: 'image/jpeg' });
    Object.defineProperty(big, 'size', { value: MAX_UPLOAD_BYTES + 1 });
    expect(await prepareFile(file('x.heic', 'image/heic', 1000), async () => big)).toEqual({ ok: false, error: 'x.jpg is groter dan 20 MB' });
  });
});
