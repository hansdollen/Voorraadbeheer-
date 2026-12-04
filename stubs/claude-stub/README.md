# claude-stub

WireMock-mappings voor de Messages API (`POST /v1/messages`): 200, 429, 500, 400, refusal, max_tokens.
Gebruikt door de contracttest van `ClaudeExtractor` (T13, AC27) en lokaal via compose (T25) met
`VOORRAAD_EXTRACTION_BASE_URL=http://claude-stub:8080`. Elke foutmelding bevat `VENDOR-SECRET`:
de tests controleren dat die tekst nooit in een fout, de database of de log belandt.
