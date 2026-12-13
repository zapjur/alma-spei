(ns alma-spei.common.reports-test
  (:require [alma-spei.common.contracts.reports :as reports]
            [alma-spei.common.validation :as validation]
            [clojure.string :as str]
            #?(:clj [clojure.test :refer [deftest is]]
               :cljs [cljs.test :refer-macros [deftest is]])))

(def sample-id "00000000-0000-0000-0000-000000000001")
(def locator {:batch-id sample-id :worksheet-index 1 :row-number 2})

(deftest calendar-date-validation-is-portable
  (doseq [date ["0001-01-01" "2024-02-29" "2000-02-29" "9999-12-31"]]
    (is (reports/calendar-date? date)))
  (doseq [date [nil 20240101 "" "0000-01-01" "1900-02-29" "2023-02-29" "2024-04-31"
                "2024-00-01" "2024-13-01" "2024-01-00" "2024-1-01" "2024-01-01 "]]
    (is (not (reports/calendar-date? date)))))

(deftest filter-periods-are-explicit-and-ordered
  (let [range-filter {:period {:kind "date-range" :from "2024-02-29" :to "2024-03-01"}}
        year-filter {:period {:kind "tax-year" :year 2024} :donor-status "active" :tax-evidence "unknown"}]
    (is (validation/valid? reports/filters range-filter))
    (is (validation/valid? reports/filters year-filter))
    (doseq [bad [{} {:period nil} (assoc-in range-filter [:period :to] "2023-01-01")
                 (assoc-in range-filter [:period :from] "2023-02-29")
                 (assoc-in range-filter [:period :year] 2024)
                 (assoc-in year-filter [:period :year] 0) (assoc-in year-filter [:period :year] 10000)
                 (assoc-in year-filter [:period :from] "2024-01-01")
                 (assoc year-filter :tax-evidence "no") (assoc year-filter :donor-status "deleted")
                 (assoc year-filter :unknown "synthetic-private-value")]]
      (is (not (validation/valid? reports/filters bad))))))

(deftest decimal-thresholds-are-strings-without-rounding
  (let [base {:period {:kind "tax-year" :year 2024}}]
    (doseq [value ["0" "0.0000" "1.2" "9999999999999999.9999"]]
      (is (validation/valid? reports/filters (assoc base :minimum-amount value))))
    (doseq [value [nil 1 1.2 "" "-1" "+1" "01" ".1" "1." "1,20" "1e2"
                   "10000000000000000" "1.00001" " 1"]]
      (is (not (validation/valid? reports/filters (assoc base :minimum-amount value)))))))

(deftest distinct-source-rows-preserve-unknowns-and-provenance
  (let [payment {:kind "payment" :payment-id sample-id :donor-id sample-id :received-on "2024-02-29"
                 :amount "-1234567890123456.7890" :currency "PLN" :provenance nil}
        tax {:kind "tax-source" :provenance locator :source-amount "12345678901234567890.12345"
             :taxpayer-presence "absent" :spouse-presence "unknown"}
        evidence {:kind "tax-evidence" :provenance locator :donor-id nil :subject-role "spouse" :tax-year nil}
        historical {:kind "historical-observation" :provenance locator :column-index 7 :value "unknown"
                    :source-value-type "text" :year nil :month nil}]
    (doseq [row [payment tax evidence historical]]
      (is (validation/valid? reports/report-row row)))
    (is (validation/valid? reports/report-row (assoc payment :provenance locator)))
    (is (validation/valid? reports/report-row (assoc tax :spouse-presence "absent")))
    (doseq [bad [(assoc payment :amount 1.2) (assoc payment :amount "1.23")
                 (assoc payment :received-on "2023-02-29") (assoc tax :currency "PLN")
                 (assoc tax :donor-id sample-id) (assoc tax :spouse-presence "anonymous") (assoc evidence :source-amount "10")
                 (assoc historical :donor-id sample-id) (assoc historical :month 13)
                 (assoc-in historical [:provenance :row-number] 0)]]
      (is (not (validation/valid? reports/report-row bad))))))

(deftest validation-messages-are-polish-and-do-not-echo-input
  (let [input {:period {:kind "tax-year" :year 2024} :minimum-amount "synthetic-private-value"}
        errors (reports/errors reports/filters input)]
    (is (seq errors))
    (is (= "Podaj kwotę jako liczbę dziesiętną z kropką, z maksymalnie czterema miejscami po przecinku."
           (:message (first errors))))
    (is (not (str/includes? (str errors) "synthetic-private-value")))))
