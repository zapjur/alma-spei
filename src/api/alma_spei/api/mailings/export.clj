(ns alma-spei.api.mailings.export
  (:require [clojure.data.csv :as csv])
  (:import [java.io ByteArrayInputStream ByteArrayOutputStream StringWriter]
           [java.nio.charset StandardCharsets]
           [org.apache.poi.xssf.usermodel XSSFWorkbook]))

(defn- rows [recipients]
  (into [["Adresat" "Ulica" "Kod pocztowy" "Miejscowość"]]
        (map (juxt :recipient :street :postal-code :city))
        recipients))

(defn- csv-text [text]
  (if (re-find #"^(?:[\t\r\n]|[\p{Z}\s\p{Cf}]*[=+@\-])" text) (str "'" text) text))

(defn- csv-bytes [values]
  (with-open [writer (StringWriter.)]
    (csv/write-csv writer (map #(map csv-text %) values))
    (.getBytes (.toString writer) StandardCharsets/UTF_8)))

(defn- xlsx-bytes [values]
  (with-open [workbook (XSSFWorkbook.)
              out (ByteArrayOutputStream.)]
    (let [sheet (.createSheet workbook "Lista wysyłkowa")]
      (doseq [[row-index fields] (map-indexed vector values)]
        (let [row (.createRow sheet row-index)]
          (doseq [[column text] (map-indexed vector fields)]
            (.setCellValue (.createCell row column) ^String text))))
      (.write workbook out)
      (.toByteArray out))))

(defn response [format recipients]
  (let [[content-type encode] (case format
                                "csv" ["text/csv; charset=utf-8" csv-bytes]
                                "xlsx" ["application/vnd.openxmlformats-officedocument.spreadsheetml.sheet" xlsx-bytes])]
    {:status 200
     :headers {"Content-Type" content-type
               "Content-Disposition" (str "attachment; filename=\"lista-wysylkowa." format "\"")}
     :body (ByteArrayInputStream. (encode (rows recipients)))}))
