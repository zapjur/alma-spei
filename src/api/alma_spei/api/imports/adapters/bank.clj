(ns alma-spei.api.imports.adapters.bank
  (:require [alma-spei.api.imports.limits :as limits]
            [alma-spei.api.imports.xlsx :as xlsx]
            [alma-spei.api.imports.csv :as csv]
            [clojure.string :as str])
  (:import [java.time LocalDate]
           [java.time.format DateTimeFormatter ResolverStyle]))

(def parse-version "bank-parser-v2")
(def mapping-version "bank-four-columns-v2")
(def date-formats (mapv #(-> (DateTimeFormatter/ofPattern %) (.withResolverStyle ResolverStyle/STRICT))
                        ["uuuu-MM-dd" "dd.MM.uuuu"]))
(defn text-date [value]
  (some (fn [formatter] (try (str (LocalDate/parse value formatter)) (catch Exception _ nil))) date-formats))
(defn numeric-date [value epoch]
  (try
    (let [n (bigdec value) day (.longValueExact n)]
      (when (and (<= 0 day 2958465) (not (and (not epoch) (= 60 day))))
        ;; Integer serial arithmetic avoids binary date conversion and time zones.
        (let [date (.plusDays (LocalDate/of (if epoch 1904 1899) (if epoch 1 12) (if epoch 1 31))
                              (if (and (not epoch) (> day 60)) (dec day) day))]
          (when (<= (.getYear date) 9999) (str date)))))
    (catch Exception _ nil)))
(defn amount [value]
  (when (and (string? value) (re-matches #"[+-]?[0-9]{1,16}(?:[.,][0-9]{1,4})?" value))
    (let [n (bigdec (str/replace value "," "."))]
      (when-not (zero? n) (.toPlainString n)))))

(defn numeric-amount [value]
  (try
    (let [n (bigdec value)]
      (when (and (not (zero? n)) (<= (.scale n) 4)
                 (<= (- (.precision n) (.scale n)) 16))
        (.toPlainString n)))
    (catch Exception _ nil)))

(defn ambiguous-csv-amount? [value]
  (boolean (re-matches #"[+-]?[1-9][0-9]{0,2}\.[0-9]{3}" value)))

(defn normalize-row [number cells epoch source-format]
  (when (> number limits/rows) (limits/reject! 413 "resource-limit"))
  (when (> (count cells) 4) (limits/reject! "invalid-structure"))
  (doseq [cell cells]
    (when (str/includes? (or (:value cell) "") "\u0000") (limits/reject! "invalid-structure"))
    (when (> (count (or (:value cell) "")) limits/cell-characters) (limits/reject! 413 "resource-limit")))
  (let [values (mapv #(str/trim (or (:value %) "")) cells)]
    (when-not (every? str/blank? values)
      (let [[date sender description money] (take 4 (concat values (repeat "")))
            date-cell (first cells)
            parsed-date (if (= "n" (:type date-cell))
                          (when (:date? date-cell) (numeric-date date epoch))
                          (text-date date))
            amount-type (:type (get cells 3))
            ambiguous? (and (= :csv source-format) (ambiguous-csv-amount? money))
            parsed-amount (when (and (not ambiguous?) (contains? #{nil "n" "s" "inlineStr" "str"} amount-type))
                            (if (= "n" amount-type) (numeric-amount money) (amount money)))
            codes (cond-> []
                    (nil? parsed-date) (conj "invalid-date")
                    (str/blank? sender) (conj "missing-sender")
                    (not (contains? #{nil "s" "inlineStr" "str"} (:type (get cells 1)))) (conj "invalid-sender")
                    (not (contains? #{nil "s" "inlineStr" "str"} (:type (get cells 2)))) (conj "invalid-description")
                    (nil? parsed-amount) (conj (if ambiguous? "ambiguous-amount" "invalid-amount")))]
        {:worksheet-index 1 :row-number number
         :payload {:date parsed-date :sender sender :description description :amount parsed-amount :currency nil
                   :source-date date :source-amount money}
         :validation-state (if (seq codes) "invalid" "valid") :validation-codes codes}))))

(defn collect-rows [entries epoch source-format]
  (reduce (fn [result [number cells]]
            (when (and (= :csv source-format) (<= number limits/rows) (> (count cells) 4))
              (throw (ex-info "Invalid bank CSV column count"
                              {:status 400 :code "invalid-structure" :failure-code "invalid-structure"
                               :public-message "Wiersz CSV ma nieprawidłową liczbę kolumn."
                               :columns {:row number :expected 4 :actual (count cells)}})))
            (if-let [row (normalize-row number cells epoch source-format)]
              (update result :rows conj row)
              (update result :skipped-empty-rows inc)))
          {:rows [] :skipped-empty-rows 0} entries))

(defn parse! [file extension separator]
  (try
    (let [result (case extension
                   "csv" (csv/with-rows file separator #(collect-rows % false :csv))
                   "xlsx" (let [{:keys [rows epoch]} (xlsx/read-rows file)] (collect-rows rows epoch :xlsx))
                   (limits/reject! 415 "unsupported-format"))]
      (when (empty? (:rows result)) (limits/reject! "invalid-structure"))
      result)
    (catch clojure.lang.ExceptionInfo e
      (if (:failure-code (ex-data e)) (throw e) (limits/reject! "parse-failed")))
    (catch Exception _ (limits/reject! "parse-failed"))
    (catch StackOverflowError _ (limits/reject! "resource-limit"))))
