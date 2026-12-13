# Financial reports screen

Open **Zestawienia finansowe** in the sidebar. Bank reports support an inclusive
date range, grouping by month or year, an optional minimum payment amount, and
current donor status. The minimum accepts a Polish decimal comma. Apply the
filters before downloading CSV or XLSX. The download uses the same server filters
as the table and includes matching payments across the report pages.

**Dane źródłowe** lists eligible tax and master imports by file and upload time.
The source view shows physical worksheet and row references. Tax identification
can be filtered by an explicitly recorded tax year. The source amount and
available subject fields are shown for each row, including anonymous rows.
Period totals for anonymous amounts and a bank-payment filter for 1.5% status
await the corresponding source policy and API support.

Closing the report screen or ending the session clears the report data and
cancels pending requests. Browser routing opens the reports screen at `#reports`.
