// implements: [AC58, ai_extraction.port, T24] — nep-Anthropic voor E2E: dezelfde Messages-API-vorm als stubs/claude-stub, met per test instelbaar antwoord
import http from 'node:http';

const port = Number(process.env.MOCK_ANTHROPIC_PORT ?? 9101);
const DEFAULT_DOC = {
  supplier_name: 'Henry Schein Dental', supplier_vat: 'NL001234567B01', invoice_number: '2026-118', invoice_date: '2026-11-03', is_credit_note: false, currency: 'EUR',
  total_excl_cents: 10100, vat_cents: 2121, total_incl_cents: 12221,
  lines: [
    { line_no: 1, description: 'Handschoenen nitril M doos 100', supplier_sku: '9008123', quantity: 10, unit: 'doos', unit_price_cents: 695, discount_cents: 0, line_total_cents: 6950, vat_rate: 21, line_type: 'product', category_suggestion: 'Handschoenen', product_match: { product_id: null, confidence: 0 } },
    { line_no: 2, description: 'Desinfectie 1L flacon', supplier_sku: '4455', quantity: 2, unit: 'flacon', unit_price_cents: 1250, discount_cents: 0, line_total_cents: 2500, vat_rate: 21, line_type: 'product', category_suggestion: 'Desinfectie', product_match: { product_id: null, confidence: 0 } },
    { line_no: 3, description: 'Verzendkosten', supplier_sku: null, quantity: 1, unit: null, unit_price_cents: 750, discount_cents: 0, line_total_cents: 750, vat_rate: 21, line_type: 'shipping', category_suggestion: null, product_match: { product_id: null, confidence: 0 } },
  ],
  warnings: [],
};
let next = DEFAULT_DOC;
let calls = 0;

http.createServer((req, res) => {
  const chunks = [];
  req.on('data', (c) => chunks.push(c));
  req.on('end', () => {
    const url = new URL(req.url, 'http://x');
    const json = (status, body) => { res.writeHead(status, { 'Content-Type': 'application/json', 'request-id': 'req_e2e' }); res.end(JSON.stringify(body)); };
    if (req.method === 'POST' && url.pathname === '/__next') { next = JSON.parse(Buffer.concat(chunks).toString() || 'null') ?? DEFAULT_DOC; return json(200, { ok: true }); }
    if (req.method === 'GET' && url.pathname === '/__calls') return json(200, { calls });
    if (req.method === 'POST' && url.pathname.startsWith('/v1/messages')) {
      calls += 1;
      return json(200, {
        id: 'msg_e2e', type: 'message', role: 'assistant', model: 'claude-opus-5-5',
        content: [{ type: 'thinking', thinking: '', signature: 'sig' }, { type: 'text', text: JSON.stringify(next) }],
        stop_reason: 'end_turn', stop_sequence: null, usage: { input_tokens: 1200, output_tokens: 800 },
      });
    }
    json(404, { error: 'onbekend' });
  });
}).listen(port, process.env.MOCK_ANTHROPIC_HOST ?? '127.0.0.1', () => console.log(`mock-anthropic op ${port}`));
