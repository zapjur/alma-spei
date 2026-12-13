(ns alma-spei.api.reports.repository
  (:require [alma-spei.api.imports.repository :refer [query]]))

(def ^:private bank-payments
  " FROM active_donations AS payment
    JOIN import_batches AS batch ON batch.id = payment.import_batch_id
    JOIN donors AS donor ON donor.id = payment.donor_id
    JOIN import_commit_items AS item ON item.created_payment_batch_id = batch.id
      AND item.donation_id = payment.id AND item.kind = 'new-payment'
    WHERE batch.source_type = 'bank' AND batch.state = 'committed'
      AND payment.received_on BETWEEN ?::date AND ?::date
      AND payment.amount >= COALESCE(?::numeric, payment.amount)
      AND (?::text = 'all' OR donor.is_active = ?)")

(defn- bank-args [{:keys [from to minimum-amount donor-status] :or {donor-status "all"}}]
  [from to minimum-amount donor-status (= donor-status "active")])

(defn bank-totals [tx {:keys [grain] :as filters}]
  (query tx (into [(str "SELECT to_char(date_trunc(?::text, payment.received_on::timestamp), 'YYYY-MM-DD') AS period_start,
                         payment.currency, SUM(payment.amount)::text AS amount, COUNT(*) AS payment_count"
                        bank-payments
                        " GROUP BY 1, 2 ORDER BY 1, 2")
                   grain]
                  (bank-args filters))))

(defn bank-rows [tx filters limit offset]
  (query tx (into [(str "SELECT payment.id AS payment_id, payment.donor_id,
                         to_char(payment.received_on, 'YYYY-MM-DD') AS received_on, payment.amount::text AS amount,
                         payment.currency, batch.id AS batch_id, item.worksheet_index, item.row_number"
                        bank-payments
                        " ORDER BY payment.received_on, payment.id LIMIT ? OFFSET ?")]
                  (conj (bank-args filters) limit offset))))

(defn tax-source-rows [tx batch-id limit offset]
  (query tx ["SELECT s.batch_id, s.worksheet_index, s.row_number,
                     s.normalized_payload ->> 'amount' AS source_amount,
                     CASE WHEN jsonb_exists(s.normalized_payload, 'taxpayer') THEN 'present' ELSE 'absent' END AS taxpayer_presence,
                     CASE WHEN jsonb_exists(s.normalized_payload, 'spouse') THEN 'present' ELSE 'absent' END AS spouse_presence
              FROM staged_rows AS s
              JOIN import_batches AS b ON b.id = s.batch_id
              WHERE b.id = ? AND b.source_type = 'tax' AND b.state IN ('review', 'committed')
                AND s.validation_state = 'valid'
              ORDER BY s.worksheet_index, s.row_number LIMIT ? OFFSET ?"
             batch-id limit offset]))

(defn tax-evidence-rows [tx batch-id tax-year limit offset]
  (query tx ["SELECT e.batch_id, e.worksheet_index, e.row_number, e.donor_id, e.subject_role, e.tax_year
              FROM tax_identification_evidence AS e
              JOIN import_batches AS b ON b.id = e.batch_id
              WHERE b.id = ? AND b.state IN ('review', 'committed')
                AND (?::integer IS NULL OR e.tax_year = ?)
              ORDER BY e.worksheet_index, e.row_number, e.subject_role LIMIT ? OFFSET ?"
             batch-id tax-year tax-year limit offset]))

(defn historical-rows [tx batch-id limit offset]
  (query tx ["WITH eligible AS (
                SELECT id FROM import_batches
                WHERE id = ? AND source_type = 'master' AND state IN ('review', 'committed')
              )
              SELECT o.batch_id, o.worksheet_index, o.row_number, o.column_index,
                     o.observed_value AS value, o.source_value_type, o.observed_year AS year, o.observed_month AS month
              FROM source_observations AS o JOIN eligible AS b ON b.id = o.batch_id
              UNION ALL
              SELECT s.batch_id, s.worksheet_index, s.row_number, (cell ->> 'column')::integer,
                     cell ->> 'value', cell ->> 'source-type',
                     (cell ->> 'year')::integer, (cell ->> 'month')::integer
              FROM staged_rows AS s JOIN eligible AS b ON b.id = s.batch_id
              CROSS JOIN LATERAL jsonb_array_elements(s.normalized_payload -> 'observations') AS cell
              WHERE s.validation_state = 'valid'
                AND NOT EXISTS (
                  SELECT 1 FROM source_observations AS o
                  WHERE o.batch_id = s.batch_id AND o.worksheet_index = s.worksheet_index
                    AND o.row_number = s.row_number AND o.column_index = (cell ->> 'column')::integer
                )
              ORDER BY worksheet_index, row_number, column_index LIMIT ? OFFSET ?"
             batch-id limit offset]))
