# Financial report API and exports

The report routes require a live staff session. Responses use `Cache-Control: no-store`.

- `GET /api/reports/bank` accepts `from`, `to` and `grain` (month or year).
  Optional fields are `minimum-amount`, `donor-status`, `limit` and `offset`.
  Totals cover all filtered payments. The payment list is paginated.
- `GET /api/reports/sources/{batch-id}` accepts a `kind` of `tax-source`,
  `tax-evidence` or `historical-observation` and optional `limit` and `offset`.
  Only the tax-evidence section accepts `tax-year`, which matches a recorded year.
- `POST /api/reports/bank/export` requires the existing CSRF token and origin.
  Supply a JSON `format` (csv or xlsx) and `filters` with `grain`, a
  `period` of kind `date-range` containing `from` and `to`, and optional
  `minimum-amount` and `donor-status`. The download includes all matching bank
  rows and totals, up to 5,000 payments. Larger requests return 422 and can be
  narrowed by filter.

The minimum compares the signed canonical payment amount to the exact decimal
threshold. It is optional. Profile status refers to the current donor record.
Amounts are exact in the API. CSV and XLSX display payment amounts and totals
to two decimal places using `HALF_UP`. Totals are rounded once from their exact
sum, so they can differ from the sum of individually rounded display rows.
XLSX cells use text to preserve decimal digits. The download uses Polish
headings and contains payment and source identifiers for tracing.

Historical and tax values are accessible through the source evidence route.
Their period, currency, and attribution rules remain open. The bank download
does not assign or aggregate these source amounts.
