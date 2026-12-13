(ns alma-spei.integration.mailings-test
  (:require [alma-spei.api.imports.repository :as repository]
            [alma-spei.api.mailings.service :as service]
            [alma-spei.integration.bank-upload-test :as upload]
            [alma-spei.integration.decisions-test :as fixture]
            [alma-spei.integration.execution-test :as execution]
            [clojure.data.csv :as csv]
            [clojure.string :as str]
            [clojure.test :refer [deftest is use-fixtures]]
            [muuntaja.core :as muuntaja])
  (:import [java.util UUID]
           [org.apache.poi.ss.usermodel CellType]
           [org.apache.poi.xssf.usermodel XSSFWorkbook]))

(use-fixtures :each execution/ready)

(defn- donor! [name street]
  (:donor (execution/successful
           (fixture/call :post "/api/donors"
                         {:entity-type "individual" :name name :street street
                          :city "Synthetic City" :postal-code "12-345"}))))

(defn- group! [header primary secondary]
  (execution/successful
   (fixture/call :post "/api/correspondence-groups"
                 {:mailing-header header :primary-donor-id (:id primary)
                  :member-ids [(:id primary) (:id secondary)]})))

(defn- preview [query]
  (execution/successful (fixture/call :get (str "/api/mailings/preview?" query) nil)))

(defn- download [body headers]
  ((:handler upload/*context*) {:request-method :post
                                :uri "/api/mailings/export"
                                :headers (assoc headers "content-type" "application/json")
                                :body (muuntaja/encode "application/json" body)}))

(deftest mailing-download-matches-preview-and-records-only-export-metadata
  (let [primary (donor! "Synthetic primary" "Synthetic Primary 1")
        secondary (donor! "Synthetic secondary" "Synthetic Secondary 2")
        archived (donor! "Synthetic archived" "Synthetic Street 1")
        sibling (donor! "Synthetic distinct household" "Synthetic Street 1")
        _ (donor! "=Synthetic independent" "Synthetic Street 1")
        _ (donor! "Synthetic incomplete" nil)
        incomplete-primary (donor! "Synthetic incomplete primary" nil)
        complete-secondary (donor! "Synthetic complete member" "Synthetic Street 1")]
    (group! "Synthetic family" primary secondary)
    (group! "Synthetic undeliverable family" incomplete-primary complete-secondary)
    (is (= 200 (:status (fixture/call :post (str "/api/donors/" (:id archived) "/archive") {:version (:version archived)}))))
    (let [page (preview "limit=1")
          full (preview "offset=0")
          body {:filters {} :preview-token (:preview-token page)}
          csv-response (download (assoc body :format "csv") (upload/headers))
          xlsx-response (download (assoc body :format "xlsx") (upload/headers))]
      (is (= 3 (:row-count page)))
      (is (= [2 1] ((juxt :skipped-incomplete-profiles :skipped-incomplete-groups) page)))
      (is (= [{:kind "donor" :recipient "=Synthetic independent" :street "Synthetic Street 1"
               :postal-code "12-345" :city "Synthetic City"}] (:rows page)))
      (is (= ["=Synthetic independent" "Synthetic distinct household" "Synthetic family"] (mapv :recipient (:rows full))))
      (is (= ["group" "Synthetic Primary 1"] ((juxt :kind :street) (last (:rows full)))))
      (doseq [response [csv-response xlsx-response]]
        (is (= 200 (:status response)))
        (is (= "no-store" (get-in response [:headers "Cache-Control"]))))
      (with-open [body (:body csv-response)]
        (is (= [["Adresat" "Ulica" "Kod pocztowy" "Miejscowość"]
                ["'=Synthetic independent" "Synthetic Street 1" "12-345" "Synthetic City"]
                ["Synthetic distinct household" "Synthetic Street 1" "12-345" "Synthetic City"]
                ["Synthetic family" "Synthetic Primary 1" "12-345" "Synthetic City"]]
               (vec (csv/read-csv (slurp body :encoding "UTF-8"))))))
      (with-open [body (:body xlsx-response)
                  workbook (XSSFWorkbook. body)]
        (let [cell (.getCell (.getRow (.getSheetAt workbook 0) 1) 0)]
          (is (= CellType/STRING (.getCellType cell)))
          (is (= "=Synthetic independent" (.getStringCellValue cell)))))
      (is (= 403 (:status (download (assoc body :format "csv") (dissoc (upload/headers) "x-csrf-token")))))
      (is (= 401 (:status (download (assoc body :format "csv") (dissoc (upload/headers) "cookie")))))
      (is (= 400 (:status (download (assoc body :format "csv" :filters {:name "Synthetic secret"}) (upload/headers)))))
      (let [expired (update body :preview-token #(str/replace-first % #"^[0-9]+" "0"))]
        (is (= 409 (:status (download (assoc expired :format "csv") (upload/headers))))))
      (repository/query (fixture/ds) ["UPDATE donors SET street = 'Synthetic Updated 2' WHERE id = ?" (UUID/fromString (:id sibling))])
      (is (= 409 (:status (download (assoc body :format "csv") (upload/headers)))))
      (let [history (execution/successful (fixture/call :get "/api/mailings/history" nil))]
        (is (= 2 (:total history)))
        (is (= #{"csv" "xlsx"} (set (map :format (:exports history)))))
        (is (every? #(= [{} 3 (str (:actor upload/*context*))] ((juxt :filters :row-count :created-by) %))
                    (:exports history)))))))

(deftest mailing-selection-uses-committed-bank-and-linked-tax-years
  (let [primary (donor! "Synthetic primary" "Synthetic Primary 1")
        member (donor! "Synthetic member" "Synthetic Member 1")
        other (donor! "Synthetic tax-only donor" "Synthetic Tax 2")
        _ (group! "Synthetic household" primary member)
        committed (execution/commit! (execution/plan! member 1))
        bank-year "bank-year=2026"
        tax-year "tax-year=2025"
        tax-csv (str "\nSynthetic metadata\n" (str/join ";" upload/tax-headings)
                     "\n1;Synthetic;Named;;;;;;12.34\n2;;;;;;;;12.34\n")
        tax (get-in (execution/successful (upload/upload "synthetic-tax.csv" (.getBytes tax-csv "UTF-8")
                                                         {"source" "tax" "separator" ";"} {}))
                    [:batch :id])]
    (is (= 200 (:status committed)))
    (repository/query (fixture/ds)
                      ["INSERT INTO tax_identification_evidence(batch_id, worksheet_index, row_number, donor_id, subject_role, tax_year)
                        VALUES (?,1,4,?,'taxpayer',2025),(?,1,5,NULL,'taxpayer',2025)"
                       (UUID/fromString tax) (UUID/fromString (:id other)) (UUID/fromString tax)])
    (is (= ["Synthetic household"] (mapv :recipient (:rows (preview bank-year)))))
    (is (= ["Synthetic tax-only donor"] (mapv :recipient (:rows (preview tax-year)))))
    (let [page (preview tax-year)
          response (download {:format "csv" :filters (:filters page) :preview-token (:preview-token page)} (upload/headers))]
      (is (= 200 (:status response)))
      (with-open [body (:body response)]
        (is (= "Synthetic tax-only donor" (get-in (vec (csv/read-csv (slurp body))) [1 0]))))
      (is (= {:tax-year 2025}
             (get-in (fixture/call :get "/api/mailings/history" nil) [:body :exports 0 :filters]))))
    (is (empty? (:rows (preview (str bank-year "&" tax-year)))))
    (is (empty? (:rows (preview "bank-year=2025"))))
    (is (= 200 (:status (execution/undo! committed))))
    (is (empty? (:rows (preview bank-year))))
    (is (= 400 (:status (fixture/call :get "/api/mailings/preview?tax-year=0" nil))))
    (is (= 401 (:status (fixture/call :get "/api/mailings/history" nil {:headers {"accept" "application/json"}}))))
    (with-redefs [service/candidate-limit 1]
      (is (= 422 (:status (fixture/call :get "/api/mailings/preview" nil)))))))
