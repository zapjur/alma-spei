(ns alma-spei.dev.source-fixtures
  (:require [alma-spei.dev.bank-fixtures :as workbook]
            [clojure.java.io :as io]
            [clojure.string :as str]))

(def master-rows
  [(vec (concat ["Imię i nazwisko" "Ulica" "Kod pocztowy" "Miejscowość" "Województwo" "Płeć"]
                (map str (range 2021 2026))
                ["1,5%"]
                (map #(str "Miesiąc " %) (range 1 13))
                ["Suma" nil]))
   (vec (concat ["SYNTETYCZNE — Przykładowa Osoba" "ul. Fikcyjna 1" "00-000" "Przykładowo" "mazowieckie" nil]
                ["tak" {:number "42.50"} nil "nie" {:number "75.00"} nil]
                [{:number "11.25"}] (repeat 11 nil) [nil nil]))])

(def tax-rows
  [[]
   ["DANE SYNTETYCZNE — przykładowy wykaz 1,5%"]
   ["Lp." "Imię podatnika" "Nazwisko podatnika" "Adres podatnika"
    "Imię małżonka" "Nazwisko małżonka" "Adres małżonka" "Cel szczegółowy" "Kwota przekazana"]
   [{:number "1"} "Jan" "Przykładowy" "ul. Fikcyjna 1"
    "Anna" "Testowa" "ul. Umowna 2" "Cel syntetyczny" {:number "112.30"}]
   [{:number "2"} nil nil nil nil nil nil nil {:number "5.00"}]])

(defn cell-text [value]
  (if (map? value) (:number value) (or value "")))

(defn csv-cell [value]
  (let [text (cell-text value)]
    (if (re-find #"[;\r\n\"]" text)
      (str "\"" (str/replace text "\"" "\"\"") "\"")
      text)))

(defn csv [rows]
  (str (str/join "\n" (map #(str/join ";" (map csv-cell %)) rows)) "\n"))

(defn worksheet [rows]
  (let [row-xml (fn [index values]
                  (let [number (inc index)]
                    (when (seq values)
                      (str "<row r='" number "'>"
                           (apply str
                                  (map-indexed
                                   (fn [column value]
                                     (when (some? value)
                                       (let [ref (str (char (+ (int \A) column)) number)]
                                         (if (map? value)
                                           (str "<c r='" ref "'><v>" (cell-text value) "</v></c>")
                                           (str "<c r='" ref "' t='inlineStr'><is><t>"
                                                (str/escape value {\& "&amp;" \< "&lt;" \> "&gt;"})
                                                "</t></is></c>")))))
                                   values))
                           "</row>"))))]
    (str "<worksheet xmlns='" workbook/main-ns "'><sheetData>"
         (apply str (map-indexed row-xml rows)) "</sheetData></worksheet>")))

(defn generate! [args]
  (when (< 1 (count args))
    (throw (ex-info "Usage: bb source-fixtures [output-directory]" {})))
  (let [directory (io/file (or (first args) "target/synthetic-workbooks"))]
    (.mkdirs directory)
    (doseq [[name rows] [["synthetic-master" master-rows] ["synthetic-tax" tax-rows]]]
      (spit (io/file directory (str name ".csv")) (csv rows) :encoding "UTF-8")
      (with-open [output (io/output-stream (io/file directory (str name ".xlsx")))]
        (.write output (workbook/zip-bytes (workbook/entries {:sheet (worksheet rows)})))))
    (println "Synthetic workbooks written to" (.getPath directory))))
