(ns alma-spei.integration.reports-test
  (:require [alma-spei.api.imports.repository :as import-repository]
            [alma-spei.api.reports.service :as reports]
            [alma-spei.common.contracts.reports :as contract]
            [alma-spei.common.validation :as validation]
            [alma-spei.integration.bank-upload-test :as upload]
            [alma-spei.integration.decisions-test :as review]
            [alma-spei.integration.execution-test :as execution]
            [alma-spei.integration.review-test :as donor-fixture]
            [clojure.string :as str]
            [clojure.test :refer [deftest is use-fixtures]])
  (:import [java.util UUID]))

(use-fixtures :each execution/ready)

(defn- commit-payments! [donor date currency rows]
  (let [batch review/batch
        plan (with-redefs [review/batch #(batch (str/replace % "2026-01-02" date))
                           review/financial (assoc review/financial :currency currency)]
               (execution/plan! donor rows))]
    (execution/commit! plan)))

(deftest bank-totals-use-exact-committed-payments-and-retain-provenance
  (let [donor (donor-fixture/create-donor "Synthetic report organization" true)
        january (commit-payments! donor "2026-01-31" "PLN" 2)
        february (commit-payments! donor "2026-02-01" "EUR" 1)
        ds (review/ds)
        period {:from "2026-01-31" :to "2026-02-01" :grain "month" :limit 2}]
    (is (= [200 200] (mapv :status [january february])))
    (review/donation! donor)
    (let [{:keys [payments totals total-payments]} (reports/bank-summary! ds period)
          january-batch (get-in january [:body :batch :id])
          yearly (reports/bank-summary! ds (assoc period :grain "year" :offset 2))]
      (is (= 3 total-payments))
      (is (= [{:period-start "2026-01-01" :currency "PLN" :amount "24.6800" :payment-count 2}
              {:period-start "2026-02-01" :currency "EUR" :amount "12.3400" :payment-count 1}]
             totals))
      (is (= #{{:batch-id january-batch :worksheet-index 1 :row-number 1}
               {:batch-id january-batch :worksheet-index 1 :row-number 2}}
             (set (map :provenance payments))))
      (is (every? #(validation/valid? contract/payment-row %) payments))
      (is (= [["2026-01-01" "EUR"] ["2026-01-01" "PLN"]]
             (mapv (juxt :period-start :currency) (:totals yearly))))
      (is (= (get-in february [:body :batch :id]) (get-in yearly [:payments 0 :provenance :batch-id])))
      (is (= 3 (:total-payments (reports/bank-summary! ds (assoc period :from "2026-01-01")))))
      (is (= 1 (:total-payments (reports/bank-summary! ds (assoc period :from "2026-02-01"))))))
    (is (= 200 (:status (execution/undo! february))))
    (is (= 2 (:total-payments (reports/bank-summary! ds period))))
    (is (thrown? clojure.lang.ExceptionInfo (reports/bank-summary! ds (assoc period :to "2026-01-30"))))))

(defn- upload-source! [source csv]
  (-> (upload/upload (str "synthetic-" source ".csv") (.getBytes ^String csv "UTF-8")
                     {"source" source "separator" ";"} {})
      execution/successful
      (get-in [:batch :id])
      UUID/fromString))

(deftest source-evidence-preserves-anonymous-rows-and-physical-locators
  (let [ds (review/ds)
        master (upload-source! "master" (str (str/join ";" upload/master-headings) "\n"
                                             "Synthetic name;;;;;;12.34;true\n"))
        tax (upload-source! "tax" (str "\nSynthetic metadata\n" (str/join ";" upload/tax-headings) "\n"
                                       "1;;;;;;;;12.34\n"
                                       "2;Synthetic;Taxpayer;;Synthetic;Spouse;;;12.34\n"))
        read-section #(reports/source-evidence! ds {:batch-id %1 :kind %2})]
    (import-repository/query ds ["INSERT INTO source_observations
                                  (batch_id,worksheet_index,row_number,column_index,observed_value,source_value_type,observed_year)
                                  VALUES (?,1,2,7,'12.34','number',2021)" master])
    (import-repository/query ds ["INSERT INTO tax_identification_evidence
                                  (batch_id,worksheet_index,row_number,subject_role)
                                  VALUES (?,1,5,'taxpayer'),(?,1,5,'spouse')" tax tax])
    (let [history (read-section master "historical-observation")
          tax-rows (read-section tax "tax-source")
          evidence (read-section tax "tax-evidence")]
      (is (= [[7 "12.34" "number" 2021] [8 "true" "text" 2022]]
             (mapv (juxt :column-index :value :source-value-type :year) history)))
      (is (= [{:kind "tax-source" :provenance {:batch-id (str tax) :worksheet-index 1 :row-number 4}
               :source-amount "12.34" :taxpayer-presence "absent" :spouse-presence "absent"}
              {:kind "tax-source" :provenance {:batch-id (str tax) :worksheet-index 1 :row-number 5}
               :source-amount "12.34" :taxpayer-presence "present" :spouse-presence "present"}]
             tax-rows))
      (is (= [["spouse" nil nil] ["taxpayer" nil nil]] (mapv (juxt :subject-role :donor-id :tax-year) evidence)))
      (is (every? #(validation/valid? contract/report-row %) (concat history tax-rows evidence)))
      (is (= (subvec tax-rows 1) (reports/source-evidence! ds {:batch-id tax :kind "tax-source" :limit 1 :offset 1})))
      (is (empty? (read-section master "tax-source")))
      (is (= {:totals [] :total-payments 0 :payments []}
             (reports/bank-summary! ds {:from "2021-01-01" :to "2026-12-31" :grain "year"})))
      (is (zero? (execution/count-of "donors"))))))
