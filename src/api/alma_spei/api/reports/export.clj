(ns alma-spei.api.reports.export
  (:require [clojure.data.csv :as csv])
  (:import [java.io ByteArrayInputStream ByteArrayOutputStream StringWriter]
           [java.math BigDecimal RoundingMode]
           [java.nio.charset StandardCharsets]
           [org.apache.poi.xssf.usermodel XSSFWorkbook]))

(def ^:private headings
  ["Rodzaj pozycji" "Początek okresu" "Data wpłaty" "Waluta" "Kwota" "Liczba wpłat"
   "Identyfikator wpłaty" "Identyfikator darczyńcy" "Identyfikator importu" "Arkusz" "Wiersz"])

(defn- decimal-display [amount]
  (.toPlainString (.setScale (BigDecimal. ^String amount) 2 RoundingMode/HALF_UP)))

(defn- rows [{:keys [totals payments]}]
  (into [headings]
        (concat
         (map (fn [{:keys [period-start currency amount payment-count]}]
                ["Suma okresu" period-start "" currency (decimal-display amount) payment-count "" "" "" "" ""])
              totals)
         (map (fn [{:keys [received-on currency amount payment-id donor-id provenance]}]
                ["Wpłata" "" received-on currency (decimal-display amount) ""
                 payment-id donor-id (:batch-id provenance) (:worksheet-index provenance) (:row-number provenance)])
              payments))))

(defn- csv-cell [index value]
  (let [text (str value)]
    (if (and (not= index 4)
             (re-find #"^(?:[\t\r\n]|[\p{Z}\s]*[=+@\-])" text))
      (str "'" text)
      text)))

(defn- csv-bytes [report]
  (with-open [writer (StringWriter.)]
    (csv/write-csv writer (map #(map-indexed csv-cell %) (rows report)))
    (.getBytes (.toString writer) StandardCharsets/UTF_8)))

(defn- xlsx-bytes [report]
  (with-open [workbook (XSSFWorkbook.)
              out (ByteArrayOutputStream.)]
    (let [sheet (.createSheet workbook "Zestawienie wpłat")]
      (doseq [[row-index values] (map-indexed vector (rows report))]
        (let [row (.createRow sheet row-index)]
          (doseq [[column value] (map-indexed vector values)]
            ;; Strings preserve exact decimal text and never become formulas.
            (.setCellValue (.createCell row column) ^String (str value)))))
      (.write workbook out)
      (.toByteArray out))))

(defn response [format report]
  (let [[content-type encode] (case format
                                "csv" ["text/csv; charset=utf-8" csv-bytes]
                                "xlsx" ["application/vnd.openxmlformats-officedocument.spreadsheetml.sheet" xlsx-bytes])]
    {:status 200
     :headers {"Content-Type" content-type
               "Content-Disposition" (str "attachment; filename=\"zestawienie-wplat." format "\"")}
     :body (ByteArrayInputStream. (encode report))}))
