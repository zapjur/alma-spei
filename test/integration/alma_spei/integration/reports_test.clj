(ns alma-spei.integration.reports-test
  (:require [alma-spei.api.imports.repository :as import-repository]
            [alma-spei.api.reports.service :as reports]
            [alma-spei.common.contracts.reports :as contract]
            [alma-spei.common.validation :as validation]
            [alma-spei.integration.bank-upload-test :as upload]
            [alma-spei.integration.decisions-test :as review]
            [alma-spei.integration.execution-test :as execution]
            [alma-spei.integration.review-test :as donor-fixture]
            [clojure.data.csv :as csv]
            [clojure.string :as str]
            [clojure.test :refer [deftest is use-fixtures]]
            [muuntaja.core :as muuntaja])
  (:import [java.util UUID]
           [org.apache.poi.ss.usermodel CellType]
           [org.apache.poi.xssf.usermodel XSSFWorkbook]))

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

(defn- download [body headers]
  ((:handler upload/*context*) {:request-method :post
                                :uri "/api/reports/bank/export"
                                :headers (assoc headers "content-type" "application/json")
                                :body (muuntaja/encode "application/json" body)}))

(deftest report-http-shares-precise-filters-and-totals-with-downloads
  (let [donor (donor-fixture/create-donor "Synthetic export donor" true)
        batch review/batch
        plan (with-redefs [review/batch #(batch (str/replace % "12.3400" "12.3450"))]
               (execution/plan! donor 2))
        committed (execution/commit! plan)
        path "/api/reports/bank?from=2026-01-01&to=2026-01-31&grain=month"
        criteria {:period {:kind "date-range" :from "2026-01-01" :to "2026-01-31"}
                  :grain "month" :minimum-amount "12.3450" :donor-status "active"}
        query (str path "&minimum-amount=12.3450&donor-status=active&limit=1&offset=1")
        page (review/call :get query nil)
        csv-response (download {:format "csv" :filters criteria} (upload/headers))
        xlsx-response (download {:format "xlsx" :filters criteria} (upload/headers))]
    (is (= 200 (:status committed)))
    (is (= 200 (:status page)))
    (is (= "no-store" (get-in page [:headers "Cache-Control"])))
    (is (= "24.6900" (get-in page [:body :totals 0 :amount])))
    (is (= "12.3450" (get-in page [:body :payments 0 :amount])))
    (is (= 2 (get-in page [:body :total-payments])))
    (is (= 1 (count (get-in page [:body :payments]))))
    (doseq [[response extension] [[csv-response "csv"] [xlsx-response "xlsx"]]]
      (is (= 200 (:status response)))
      (is (= "no-store" (get-in response [:headers "Cache-Control"])))
      (is (= (str "attachment; filename=\"zestawienie-wplat." extension "\"")
             (get-in response [:headers "Content-Disposition"]))))
    (with-open [body (:body csv-response)]
      (let [rows (vec (csv/read-csv (slurp body :encoding "UTF-8")))]
        (is (= ["Kwota" "24.69" "12.35" "12.35"] (mapv #(nth % 4) rows)))
        (is (= (get-in committed [:body :batch :id]) (get-in rows [2 8])))))
    (with-open [body (:body xlsx-response)
                workbook (XSSFWorkbook. body)]
      (let [sheet (.getSheetAt workbook 0)
            cells (mapv #(.getCell (.getRow sheet %) 4) (range 4))]
        (is (every? #(= CellType/STRING (.getCellType %)) cells))
        (is (= ["Kwota" "24.69" "12.35" "12.35"] (mapv #(.getStringCellValue %) cells)))))
    (is (zero? (get-in (review/call :get (str path "&minimum-amount=12.3451") nil) [:body :total-payments])))
    (is (zero? (get-in (review/call :get (str path "&donor-status=archived") nil) [:body :total-payments])))
    (is (= 403 (:status (download {:format "csv" :filters criteria} (dissoc (upload/headers) "x-csrf-token")))))
    (is (= 401 (:status (download {:format "csv" :filters criteria} (dissoc (upload/headers) "cookie")))))
    (is (= 400 (:status (download {:format "csv" :filters (assoc-in criteria [:period :from] 2026)} (upload/headers)))))
    (with-redefs [reports/export-payment-limit 1]
      (is (= 422 (:status (download {:format "csv" :filters criteria} (upload/headers))))))
    (is (= 400 (:status (review/call :get (str path "&limit=1&limit=2") nil))))
    (is (= 400 (:status (review/call :get (str path "&minimum-amount=12,34") nil))))))

(deftest evidence-http-returns-only-explicit-tax-years-when-filtered
  (let [tax (upload-source! "tax" (str "\nSynthetic metadata\n" (str/join ";" upload/tax-headings) "\n"
                                       "1;Synthetic;Taxpayer;;Synthetic;Spouse;;;12.34\n"))
        route (str "/api/reports/sources/" tax)
        evidence (str route "?kind=tax-evidence")]
    (import-repository/query (review/ds)
                             ["INSERT INTO tax_identification_evidence
                               (batch_id,worksheet_index,row_number,subject_role,tax_year)
                               VALUES (?,1,4,'taxpayer',2025),(?,1,4,'spouse',NULL)" tax tax])
    (let [initial (review/call :get (str evidence "&limit=1") nil)
          filtered (review/call :get (str evidence "&tax-year=2025") nil)]
      (is (= 200 (:status initial)))
      (is (true? (get-in initial [:body :has-more])))
      (is (= [{:tax-year 2025 :subject-role "taxpayer"}]
             (mapv #(select-keys % [:tax-year :subject-role]) (get-in filtered [:body :rows]))))
      (is (false? (get-in filtered [:body :has-more]))))
    (is (= 400 (:status (review/call :get (str route "?kind=tax-source&tax-year=2025") nil))))
    (is (= 401 (:status (review/call :get evidence nil {:headers {"accept" "application/json"}}))))))
