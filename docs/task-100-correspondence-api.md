# Correspondence group HTTP API

These staff-only routes build on the correspondence group service. Every request
requires an active, unrestricted session, a signed CSRF cookie and matching
session-bound `X-CSRF-Token` header. Mutations also require the configured Origin.
Responses use `Cache-Control: no-store`; errors do not include rejected values.

- `GET /api/donors/:id/correspondence-group` returns `{group, members}`. A donor
  without an active group has a null group and an empty member vector.
- `GET /api/donors/:id/household-suggestions?limit=25&cursor=<uuid>` returns
  `{donors, next-cursor}`. Limit defaults to 25 and is between 1 and 100. Follow
  `next-cursor` until null, including when a page has no matches: each request
  examines at most 1,000 active profiles in UUID order, with one lookahead.
  Changes to the catalog between requests can affect later pages; restart a search
  to see the current catalog. An archived source is rejected.
- `POST /api/correspondence-groups` creates a group and returns `{group}` with
  status 201. `PUT /api/correspondence-groups/:id` updates it, and
  `POST /api/correspondence-groups/:id/dissolve` dissolves it; both return the
  resulting `{group}`. Updates and dissolution require the current version.

Suggestions compare nonempty normalized street, postal code and city using the
existing Unicode, case, whitespace, street-prefix and postal-code normalizers.
Incomplete addresses yield no suggestion. Results are suggestions only: address
equality neither establishes membership nor merges profiles or payments. The
normalization is approved only for this manual suggestion flow; broader identity
and real-source mapping policies remain open. No UI or export is added here.
