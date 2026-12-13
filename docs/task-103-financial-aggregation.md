# Financial aggregation service

The read-only service groups committed bank payments by receipt month or year
and original currency. The requested date range is inclusive. Totals add the
stored signed decimal amounts exactly. Payment pages use the same snapshot as
the totals and trace every included payment to its original import batch,
worksheet and row. The service excludes reversed payments and counts only
payments created by a bank import, once per payment.

Source evidence is paged by import batch and record type. Tax rows retain their
reported amount and whether taxpayer or spouse fields were present. An anonymous
tax row has a source locator and no donor identity. Tax identification records
retain their separate roles and any recorded donor and tax year. Historical
observations retain their source type and value. For a master cell with both
staged and persisted evidence, the persisted observation supplies the record.

Tax and historical amounts remain outside bank totals. Assigning tax amounts to
periods or currencies, interpreting historical cells, treating refunds, and
reconciling overlapping sources require hospice approval. Task #104 covers
authenticated HTTP access and export. End-to-end report filters and the user
interface follow in #104 and #105.
