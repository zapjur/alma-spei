# Mailing-list preview and export

The backend reads active donor profiles and explicit active correspondence
groups. A deliverable address contains a street, postal code and city. A group
qualifies when at least one matching member has a complete address. It uses
the saved mailing header and the active primary member's complete address.
An incomplete group is omitted as a unit. Preview reports incomplete matching
profiles and omitted groups separately. Independent recipients sharing an
address keep separate envelopes.

- `GET /api/mailings/preview` accepts optional `bank-year`, `tax-year`, `limit`,
  and `offset` query parameters. Bank year uses committed, unreversed payments
  by receipt date. Tax year uses explicitly linked evidence from eligible
  batches. Supplying both requires both on at least one matching profile.
  Anonymous source rows cannot add a recipient.
- `POST /api/mailings/export` requires staff authentication, the usual CSRF
  token and origin, and JSON with `format`, `filters` and `preview-token`.
  The token binds the selection and filters to the issuing session for ten
  minutes. A changed selection or expired token requires another preview.
  Download covers all preview pages for the same selection.
- `GET /api/mailings/history` returns the paged append-only export history.
  It records the actor, time, format, row count and versioned year filters.
  Names and addresses stay out of the stored filter snapshot.

The four file columns are **Adresat**, **Ulica**, **Kod pocztowy** and
**Miejscowość**. CSV uses UTF-8 and protects spreadsheet-formula prefixes.
XLSX stores text cells. Files are generated in memory and sent with
`Cache-Control: no-store`. The selection is limited to 5,000 matching profiles
and bounded address text. The application stores export metadata and retains
no generated file. Production handling of downloaded files and real personal
data still requires hospice approval. Task #108 provides the staff screen.
