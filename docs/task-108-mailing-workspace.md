# Mailing-list screen

Open **Listy wysyłkowe** in the sidebar. The optional year fields filter by bank
receipt year, explicitly recorded tax year, or both. **Pokaż podgląd** shows
the envelope count, excluded incomplete profiles and groups, and a paged
recipient list. Correspondence groups have their own row label.

The CSV and XLSX buttons download the applied preview across all pages.
Changing the filters, or receiving an expired or stale preview response,
requires a fresh preview. Successful downloads refresh **Historia eksportów**.
If the download outcome is uncertain, use **Odśwież historię** before retrying.
History lists the employee, generation time, file format, envelope count and
year criteria.

The screen clears the preview and cancels outstanding requests when staff
leave it or lose their session. The session and CSRF checks are enforced by the
[mailing export service](task-107-mailing-export.md).
