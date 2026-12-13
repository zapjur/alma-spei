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

(def export-payment-limit 5000)

(defn- read-bank! [ds filters limit offset exporting?]
  (jdbc/with-transaction [tx ds {:isolation :repeatable-read :read-only true}]
    (let [totals (repository/bank-totals tx filters)
          total (transduce (map :payment-count) + 0 totals)]
      (when (and exporting? (> total limit))
        (throw (ex-info "Report export limit exceeded"
                        {:status 422 :code "report-export-limit"
                         :public-message "Raport zawiera ponad 5000 wpłat. Zawęź kryteria i spróbuj ponownie."})))
      {:totals totals
       :total-payments total
       :payments (mapv #(-> %
                            (with-provenance "payment")
                            (update :payment-id str)
                            (update :donor-id str))
                       (repository/bank-rows tx filters limit offset))})))

(defn bank-summary!
  "Returns period totals across the date range and a page of contributing payments."
  [ds {:keys [from to limit offset] :or {limit 25 offset 0} :as filters}]
  (check-page! limit offset)
  (when-not (validation/valid? contract/bank-filters
                               (assoc (select-keys filters [:grain :donor-status :minimum-amount])
                                      :period {:kind "date-range" :from from :to to}))
    (throw (ex-info "Invalid bank report period" {:code "invalid-report-period"})))
  (read-bank! ds filters limit offset false))

(defn bank-export! [ds filters]
  (read-bank! ds filters export-payment-limit 0 true))

(def ^:private source-sections
  {"tax-source" repository/tax-source-rows
   "tax-evidence" repository/tax-evidence-rows
   "historical-observation" repository/historical-rows})

(defn- read-evidence [ds {:keys [batch-id kind tax-year limit offset]
                          :or {limit 25 offset 0}} lookahead?]
  (check-page! limit offset)
  (let [read-rows (get source-sections kind)]
    (when-not (and read-rows (instance? UUID batch-id))
      (throw (ex-info "Invalid source evidence selection" {:code "invalid-report-source"})))
    (let [fetch-limit (if lookahead? (inc limit) limit)
          rows (if (= kind "tax-evidence")
                 (read-rows ds batch-id tax-year fetch-limit offset)
                 (read-rows ds batch-id fetch-limit offset))]
      (mapv (fn [row]
              (cond-> (with-provenance row kind)
                (= kind "tax-evidence") (update :donor-id #(some-> % str))))
            rows))))

(defn source-evidence!
  "Returns a page of one evidence type from an explicitly selected import batch."
  [ds criteria]
  (read-evidence ds criteria false))

(defn source-page! [ds criteria]
  (let [limit (:limit criteria 25)
        rows (read-evidence ds criteria true)]
    {:rows (subvec rows 0 (min limit (count rows))) :has-more (> (count rows) limit)}))
