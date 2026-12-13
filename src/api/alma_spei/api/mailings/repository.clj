(ns alma-spei.api.mailings.repository
  (:require [alma-spei.api.imports.repository :refer [one query]]
            [muuntaja.core :as muuntaja])
  (:import [java.time LocalDate]
           [java.util UUID]))

(defn candidates [tx {:keys [bank-year tax-year]} limit]
  (let [from (when bank-year (LocalDate/of bank-year 1 1))
        to (when from (.plusYears from 1))]
    (query tx ["SELECT d.name, d.street, d.postal_code, d.city, g.id AS group_id, g.mailing_header,
                      p.street AS primary_street, p.postal_code AS primary_postal_code, p.city AS primary_city
                FROM donors d
                LEFT JOIN correspondence_group_members m ON m.donor_id = d.id AND m.is_active
                LEFT JOIN correspondence_groups g ON g.id = m.group_id AND g.is_active
                LEFT JOIN correspondence_group_members pm
                  ON pm.group_id = g.id AND pm.donor_id = g.primary_donor_id AND pm.is_active
                LEFT JOIN donors p ON p.id = pm.donor_id AND p.is_active
                WHERE d.is_active
                  AND (?::date IS NULL OR EXISTS (
                    SELECT 1 FROM active_donations payment
                    JOIN import_batches bank ON bank.id = payment.import_batch_id
                    JOIN import_commit_items item ON item.created_payment_batch_id = bank.id
                      AND item.donation_id = payment.id AND item.kind = 'new-payment'
                    WHERE payment.donor_id = d.id AND bank.source_type = 'bank' AND bank.state = 'committed'
                      AND payment.received_on >= ?::date AND payment.received_on < ?::date))
                  AND (?::integer IS NULL OR EXISTS (
                    SELECT 1 FROM tax_identification_evidence evidence
                    JOIN import_batches tax ON tax.id = evidence.batch_id
                    WHERE evidence.donor_id = d.id AND evidence.tax_year = ?
                      AND tax.state IN ('review', 'committed')))
                ORDER BY d.id LIMIT ?"
               from from to tax-year tax-year limit])))

(defn insert-export! [tx actor format row-count filters]
  (one tx ["INSERT INTO mailing_exports(id, created_by, format, row_count, filter_schema_version, filter_snapshot)
            VALUES (?, ?, ?, ?, 1, ?::jsonb) RETURNING id"
           (UUID/randomUUID) actor format row-count (slurp (muuntaja/encode "application/json" filters))]))

(defn history [tx limit offset]
  {:exports
   (mapv (fn [row]
           (-> row
               (dissoc :filter-snapshot)
               (assoc :filters (muuntaja/decode "application/json" (str (:filter-snapshot row))))
               (update :id str)
               (update :created-by str)
               (update :created-at #(str (.toInstant ^java.sql.Timestamp %)))))
         (query tx ["SELECT e.*, u.display_name AS creator_name
                     FROM mailing_exports e JOIN users u ON u.id = e.created_by
                     ORDER BY e.created_at DESC, e.id DESC LIMIT ? OFFSET ?" limit offset]))
   :total (:total (one tx ["SELECT count(*) AS total FROM mailing_exports"]))
   :limit limit
   :offset offset})
