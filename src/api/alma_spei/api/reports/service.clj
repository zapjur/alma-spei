(ns alma-spei.api.reports.service
  (:require [alma-spei.api.reports.repository :as repository]
            [alma-spei.common.contracts.reports :as contract]
            [alma-spei.common.validation :as validation]
            [next.jdbc :as jdbc])
  (:import [java.util UUID]))

(defn- check-page! [limit offset]
  (when-not (and (integer? limit) (<= 1 limit 100) (integer? offset) (<= 0 offset Integer/MAX_VALUE))
    (throw (ex-info "Invalid report pagination" {:code "invalid-report-page"}))))

(defn- with-provenance [{:keys [batch-id worksheet-index row-number] :as row} kind]
  (assoc (dissoc row :batch-id :worksheet-index :row-number)
         :kind kind
         :provenance {:batch-id (str batch-id) :worksheet-index worksheet-index :row-number row-number}))

(defn bank-summary!
  "Returns period totals across the date range and a page of contributing payments."
  [ds {:keys [from to grain limit offset] :or {limit 25 offset 0}}]
  (check-page! limit offset)
  (when-not (and (#{"month" "year"} grain)
                 (validation/valid? contract/date-range {:kind "date-range" :from from :to to}))
    (throw (ex-info "Invalid bank report period" {:code "invalid-report-period"})))
  (jdbc/with-transaction [tx ds {:isolation :repeatable-read :read-only true}]
    (let [totals (repository/bank-totals tx grain from to)]
      {:totals totals
       :total-payments (transduce (map :payment-count) + 0 totals)
       :payments (mapv #(-> %
                            (with-provenance "payment")
                            (update :payment-id str)
                            (update :donor-id str))
                       (repository/bank-rows tx from to limit offset))})))

(def ^:private source-sections
  {"tax-source" repository/tax-source-rows
   "tax-evidence" repository/tax-evidence-rows
   "historical-observation" repository/historical-rows})

(defn source-evidence!
  "Returns a page of one evidence type from an explicitly selected import batch."
  [ds {:keys [batch-id kind limit offset] :or {limit 25 offset 0}}]
  (check-page! limit offset)
  (let [read-rows (get source-sections kind)]
    (when-not (and read-rows (instance? UUID batch-id))
      (throw (ex-info "Invalid source evidence selection" {:code "invalid-report-source"})))
    (mapv (fn [row]
            (cond-> (with-provenance row kind)
              (= kind "tax-evidence") (update :donor-id #(some-> % str))))
          (read-rows ds batch-id limit offset))))
