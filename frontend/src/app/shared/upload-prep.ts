export const MAX_UPLOAD_BYTES = 0;
export type Prepared = { ok: true; file: File } | { ok: false; error: string };
export type Converter = (f: Blob) => Promise<Blob>;
export async function prepareFile(_f: File, _convert: Converter): Promise<Prepared> { return { ok: false, error: 'TODO' }; }
