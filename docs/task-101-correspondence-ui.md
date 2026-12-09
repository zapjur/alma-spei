# Correspondence groups on the donor card

The donor card displays the active correspondence group, its mailing header,
primary recipient and links to member profiles. An active donor can start a group
or edit an existing one in a native dialog. Staff explicitly select members from
address suggestions or the active donor search; a shared address does not select
anyone automatically and each donor keeps a separate payment history.

The dialog follows suggestion cursors even when a page is empty. Removing members
can dissolve a group after confirmation when fewer than two remain. A removed
primary recipient must be replaced for a group that continues. Writes include the
group version and are not automatically retried after an uncertain result. A
conflict or uncertain outcome requires a fresh read before another attempt.
Session-bound CSRF is sent on the group reads as well as writes.

Escape and Cancel close the dialog before a write; the dialog initially focuses
Cancel and restores focus to its opener when closed. While saving, cancellation
is disabled. The backend remains authoritative for validation, active membership,
concurrent updates and audit. Browser and assistive-technology testing remain
separate review activities; development and tests use synthetic data only.
