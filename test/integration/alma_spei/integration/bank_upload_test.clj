(ns alma-spei.integration.bank-upload-test
  (:require [alma-spei.api.auth.service :as auth]
            [alma-spei.api.fs.private-files :as private]
            [alma-spei.api.db.migrations :as migrations]
            [alma-spei.api.http.auth :as auth-http]
            [alma-spei.api.http.imports :as http]
            [alma-spei.api.http.routes :as routes]
            [alma-spei.api.imports.adapters.bank :as bank]
            [alma-spei.api.imports.adapters.master :as master]
            [alma-spei.api.imports.fingerprint :as fingerprint]
            [clojure.string :as str]
            [alma-spei.api.imports.limits :as limits]
            [alma-spei.api.imports.repository :as repository]
            [alma-spei.api.imports.service :as service]
            [alma-spei.api.system :as system]
            [alma-spei.common.contracts.imports :as contract]
            [alma-spei.common.validation :as validation]
            [alma-spei.dev.bank-fixtures :as fixture]
            [alma-spei.integration.database-test :as database]
            [clojure.test :refer [deftest is use-fixtures]]
            [migratus.core :as migratus]
            [muuntaja.core :as muuntaja]
            [next.jdbc :as jdbc]
            [ring.middleware.multipart-params :as multipart-params])
  (:import [java.io ByteArrayInputStream ByteArrayOutputStream InputStream]
           [java.net URI]
           [java.net.http HttpClient HttpRequest HttpRequest$BodyPublishers HttpResponse$BodyHandlers]
           [java.util UUID]))

(def ^:dynamic *context* nil)
(def boundary "synthetic-boundary-35")
(defn ready [f]
  (database/isolated-database
   (fn []
     (let [ds (:runtime database/*database*) actor (UUID/randomUUID)
           settings {:csrf-secret "synthetic-bank-test-key" :origin "http://127.0.0.1:3000" :secure-cookie false}]
       (migratus/migrate (migrations/migration-config (:migrator database/*database*)))
       (repository/query ds ["INSERT INTO users(id,username,display_name) VALUES (?,'synthetic.bank','Synthetic Bank Staff')" actor])
       (let [csrf (auth-http/signed-csrf (:csrf-secret settings))
             session (jdbc/with-transaction [tx ds] (auth/issue-session! tx (auth/user-row tx actor) csrf))]
         (binding [*context* {:ds ds :actor actor :token (:token session) :csrf csrf :settings settings
                              :handler (routes/handler ds 2 settings)}]
           (f)))))))
(use-fixtures :each ready)

(deftest master-province-normalization
  (let [row (fn [value] (master/normalize-row 2 (mapv #(hash-map :value % :type "s")
                                                      ["Synthetic Donor" "" "" "" value ""])))]
    (is (= "małopolskie" (get-in (row "MALOPOLSKIE") [:payload :province])))
    (is (= "valid" (:validation-state (row "MALOPOLSKIE"))))
    (is (= "invalid" (:validation-state (row "Synthetic Unknown"))))))

(defn multipart [filename bytes fields]
  (let [out (ByteArrayOutputStream.)
        write! (fn [text] (.write out (.getBytes ^String text "UTF-8")))]
    (doseq [[name value] fields]
      (write! (str "--" boundary "\r\nContent-Disposition: form-data; name=\"" name "\"\r\n\r\n" value "\r\n")))
    (write! (str "--" boundary "\r\nContent-Disposition: form-data; name=\"file\"; filename=\"" filename "\"\r\nContent-Type: application/octet-stream\r\n\r\n"))
    (.write out ^bytes bytes)
    (write! (str "\r\n--" boundary "--\r\n"))
    (.toByteArray out)))
(defn headers []
  {"accept" "application/json" "content-type" (str "multipart/form-data; boundary=" boundary)
   "origin" (get-in *context* [:settings :origin]) "x-csrf-token" (:csrf *context*)
   "cookie" (str "alma-session=" (:token *context*) "; alma-csrf=" (:csrf *context*))})
(defn upload
  ([] (upload "synthetic.csv" (.getBytes fixture/sample-csv "UTF-8") {"source" "bank" "separator" ";"} {}))
  ([filename bytes fields overrides]
   (let [request (merge {:request-method :post :uri "/api/imports/upload" :headers (headers)
                         :body (ByteArrayInputStream. (multipart filename bytes fields))} overrides)
         response ((:handler *context*) request)]
     (update response :body #(muuntaja/decode "application/json" %)))))
(defn page [id query]
  (let [response ((:handler *context*) {:request-method :get :uri (str "/api/imports/" id "/rows")
                                        :query-string query :headers (headers)})]
    (update response :body #(muuntaja/decode "application/json" %))))
(defn count-of [table] (:n (repository/one (:ds *context*) [(str "SELECT count(*) AS n FROM " table)])))
(defn canonical-counts [] (mapv count-of ["donors" "donations" "donor_audit_events" "donor_audit_changes"]))

(deftest upload-rejects-unsupported-currency-before-reserving-a-batch
  (let [bytes (.getBytes fixture/sample-csv "UTF-8")]
    (doseq [currency ["XYZ" "PNL" "pln" "zł" ""]]
      (let [response (upload "synthetic.csv" bytes {"source" "bank" "separator" ";" "currency" currency} {})]
        (is (= 400 (:status response)))
        (is (= "invalid-currency" (get-in response [:body :code])))))
    (is (zero? (count-of "import_batches")))
    (is (= 201 (:status (upload "synthetic.csv" bytes {"source" "bank" "separator" ";" "currency" "PLN"} {}))))))

(deftest successful-csv-and-xlsx-with-complete-paged-report
  (let [csv (upload) xlsx (upload "synthetic.xlsx" (fixture/zip-bytes (fixture/entries)) {"source" "bank"} {})
        batch (get-in csv [:body :batch]) id (:id batch)]
    (is (= 201 (:status csv)))
    (is (= 201 (:status xlsx)))
    (is (= "review" (:state batch)))
    (is (= 2 (:version batch)))
    (is (= 2 (:total-rows batch)))
    (is (= 0 (:reviewed-rows batch)))
    (is (= (str (:actor *context*)) (:created-by batch)))
    (is (= [2 3] (mapv :row-number (get-in xlsx [:body :rows]))))
    (is (= ["12.3400" "-2.50"] (mapv #(get-in % [:payload :amount]) (get-in csv [:body :rows]))))
    (is (= 1 (count (get-in (page id "limit=1&offset=1") [:body :rows]))))
    (is (= [] (get-in (page id "offset=100") [:body :rows])))
    (doseq [query ["limit=101" "offset=-1" "limit=1&limit=2" "unknown=true"]]
      (is (= 400 (:status (page id query)))))
    (is (= "no-store" (get-in csv [:headers "Cache-Control"])))
    (is (= [0 0 0 0] (canonical-counts)))))

(deftest invalid-rows-remain-visible-and-no-header-is-invented
  (let [response (upload "invalid.csv" (.getBytes "2026-01-02;Synthetic;;12.00\n2026-02-30;;;0\n\n" "UTF-8")
                         {"source" "bank" "separator" ";"} {})
        rows (get-in response [:body :rows])]
    (is (= 201 (:status response)))
    (is (= 1 (get-in response [:body :skipped-empty-rows])))
    (is (= 1 (get-in response [:body :batch :invalid-rows])))
    (is (= [1 2] (mapv :row-number rows)))
    (is (= #{"missing-sender" "invalid-date" "invalid-amount"} (set (map :code (:errors (second rows))))))
    (is (= 2 (count-of "staged_rows")))
    (is (= [0 0 0 0] (canonical-counts)))))

(deftest bank-csv-with-extra-columns-reports-the-row-and-width
  (let [response (upload "synthetic.csv" (.getBytes "2026-01-02;Synthetic;;12.00;extra\n" "UTF-8")
                         {"source" "bank" "separator" ";"} {})]
    (is (= 400 (:status response)))
    (is (= "invalid-structure" (get-in response [:body :code])))
    (is (= {:row 1 :expected 4 :actual 5} (get-in response [:body :columns])))
    (is (= 0 (count-of "staged_rows")))))

(deftest authentication-csrf-and-busy-deny-before-reading
  (let [reads (atom 0)
        body (proxy [InputStream] [] (read [] (swap! reads inc) -1))
        call (fn [h] (upload "synthetic.csv" (byte-array 0) {} {:headers h :body body}))]
    (is (= 403 (:status (call (dissoc (headers) "x-csrf-token")))))
    (is (= 403 (:status (call (assoc (headers) "origin" "http://other.invalid")))))
    (is (= 401 (:status (call (assoc (headers) "cookie" (str "alma-csrf=" (:csrf *context*)))))))
    (let [csrf (auth-http/signed-csrf (get-in *context* [:settings :csrf-secret]))]
      (is (= 403 (:status (call (assoc (headers) "x-csrf-token" csrf "cookie" (str "alma-session=" (:token *context*) "; alma-csrf=" csrf)))))))
    (.acquire http/parser-permit)
    (try (is (= 503 (:status (call (headers))))) (finally (.release http/parser-permit)))
    (is (= 0 @reads))
    (repository/query (:ds *context*) ["UPDATE sessions SET expires_at=now()-interval '1 second'"])
    (is (= 401 (:status (call (headers)))))
    (is (= 0 @reads))
    (is (= 0 (count-of "import_files"))))
  (is (= 401 (:status (page (str (UUID/randomUUID)) nil)))))

(deftest measured-size-and-format-limits-do-not-trust-content-length
  (with-redefs [limits/body-bytes 128]
    (doseq [length [nil "1"]]
      (is (= 413 (:status (upload "synthetic.csv" (.getBytes fixture/sample-csv "UTF-8") {"source" "bank" "separator" ";"}
                                  {:headers (cond-> (headers) length (assoc "content-length" length))}))))))
  (with-redefs [limits/file-bytes 10]
    (is (= 413 (:status (upload)))))
  (is (= 415 (:status (upload "synthetic.xls" (byte-array [1]) {"source" "bank"} {}))))
  (is (= 400 (:status (upload "synthetic.csv" (byte-array [1]) {"source" "bank" "separator" ";" "extra" "private"} {}))))
  (is (= 400 (:status (upload "synthetic.csv" (byte-array [1]) {"source" "tax"} {}))))
  (is (= 0 (count-of "import_files"))))

(deftest multipart-part-limit-rejection-returns-a-validation-error
  (with-redefs [multipart-params/parse-multipart-params
                (fn [_ {:keys [max-file-count]}]
                  (throw (ex-info "Max file count exceeded" {:max-file-count max-file-count})))]
    (let [response (upload)]
      (is (= 400 (:status response)))
      (is (= "invalid-structure" (get-in response [:body :code])))
      (is (zero? (count-of "import_batches"))))))

(deftest duplicates-are-rejected-before-parser-and-retries-require-original-bytes
  (let [bytes (.getBytes fixture/sample-csv "UTF-8")
        failed (with-redefs [bank/parse! (fn [& _] (limits/reject! "parse-failed"))] (upload))
        batch (repository/one (:ds *context*) ["SELECT * FROM import_batches"])
        fields {"source" "bank" "separator" ";" "currency" "PLN"
                "retry-batch-id" (str (:id batch)) "version" "2" "confirmed" "true"}]
    (is (= 400 (:status failed)))
    (is (= (str (:id batch)) (get-in failed [:body :batch-id])))
    (is (= "failed" (get-in failed [:body :batch :state])))
    (is (= 2 (get-in failed [:body :batch :version])))
    (is (= "failed" (:state batch)))
    (with-redefs [bank/parse! (fn [& _] (throw (Exception. "Synthetic parser must not run")))]
      (is (= 409 (:status (upload "renamed.csv" bytes {"source" "bank" "separator" ";"} {})))))
    (is (= 409 (:status (upload "synthetic.csv" (.getBytes "different bytes" "UTF-8") fields {}))))
    (is (= 1 (count-of "import_batches")))
    (let [response (upload "renamed.csv" bytes fields {})]
      (is (= 201 (:status response)))
      (is (= "synthetic.csv" (get-in response [:body :batch :original-filename])))
      (is (= 2 (get-in response [:body :batch :attempt-number])))
      (is (= 2 (count-of "import_batches"))))
    (is (= 409 (:status (upload "synthetic.csv" bytes fields {}))))
    (is (= [0 0 0 0] (canonical-counts)))))

(deftest staging-is-atomic-and-failure-bookkeeping-survives-session-revocation
  (let [original repository/stage-row! written (atom 0)]
    (with-redefs [repository/stage-row! (fn [& args]
                                          (if (= 2 (swap! written inc)) (throw (Exception. "Synthetic insert fault")) (apply original args)))]
      (is (= 500 (:status (upload)))))
    (is (= 0 (count-of "staged_rows")))
    (is (= "failed" (:state (repository/one (:ds *context*) ["SELECT state FROM import_batches"])))))
  (let [original bank/parse!]
    (with-redefs [bank/parse! (fn [& args]
                                (repository/query (:ds *context*) ["UPDATE sessions SET expires_at=now()-interval '1 second'"])
                                (apply original args))]
      (is (= 401 (:status (upload "revoked.csv" (.getBytes (str fixture/sample-csv "\n") "UTF-8") {"source" "bank" "separator" ";"} {})))))
    (is (= 0 (count-of "staged_rows")))
    (is (= 2 (:n (repository/one (:ds *context*) ["SELECT count(*) AS n FROM import_batches WHERE state='failed'"])))))
  (is (= [0 0 0 0] (canonical-counts))))

(deftest startup-recovers-interrupted-reservations-with-audit
  (let [measured {:file-hash-sha256 (apply str (repeat 64 "a")) :byte-count 10}
        result (service/reserve! (:ds *context*) (:token *context*) {:source-type "bank" :original-filename "interrupted.csv"} measured)]
    (service/recover-interrupted! (:ds *context*))
    (service/recover-interrupted! (:ds *context*))
    (let [batch (repository/batch-row (:ds *context*) (UUID/fromString (get-in result [:batch :id])))]
      (is (= "failed" (:state batch)))
      (is (= "processing-interrupted" (:failure-code batch)))
      (is (= 2 (:version batch)))
      (is (= 2 (count-of "import_batch_events"))))))

(deftest real-http-multipart-upload
  (let [port (database/free-port)
        running (system/start! {:environment :test :database (:settings database/*database*)
                                :http {:host "127.0.0.1" :port port} :auth (:settings *context*)})]
    (try
      (let [bytes (multipart "synthetic.csv" (.getBytes fixture/sample-csv "UTF-8") {"source" "bank" "separator" ";"})
            builder (HttpRequest/newBuilder (URI/create (str "http://127.0.0.1:" port "/api/imports/upload")))
            _ (doseq [[key value] (headers)] (.header builder key value))
            request (-> builder (.POST (HttpRequest$BodyPublishers/ofByteArray bytes)) .build)
            response (.send (HttpClient/newHttpClient) request (HttpResponse$BodyHandlers/ofString))]
        (is (= 201 (.statusCode response)))
        (is (= 2 (get-in (muuntaja/decode "application/json" (.getBytes (.body response) "UTF-8")) [:batch :valid-rows])))
        (is (= [0 0 0 0] (canonical-counts))))
      (finally (system/stop! running)))))

(deftest temporary-files-are-private-and-cleaned-after-success-and-failure
  (let [original http/create-upload-directory paths (atom [])]
    (with-redefs [http/create-upload-directory
                  (fn []
                    (let [path (original)]
                      (swap! paths conj path)
                      (is (= path (private/assert-private! path true)))
                      (when (= :posix (private/kind path))
                        (is (= "rwx------" (java.nio.file.attribute.PosixFilePermissions/toString
                                            (java.nio.file.Files/getPosixFilePermissions path private/nofollow)))))
                      path))]
      (is (= 201 (:status (upload))))
      (is (= 409 (:status (upload))))
      (is (= 400 (:status (upload "malformed.xlsx" (.getBytes "synthetic malformed" "UTF-8") {"source" "bank"} {}))))
      (with-redefs [limits/body-bytes 100] (is (= 413 (:status (upload))))))
    (is (= 4 (count @paths)))
    (is (every? #(java.nio.file.Files/notExists % (make-array java.nio.file.LinkOption 0)) @paths))))

(deftest trailing-body-bytes-cannot-bypass-request-budget
  (let [content (multipart "synthetic.csv" (.getBytes fixture/sample-csv "UTF-8") {"source" "bank" "separator" ";"})
        bytes (byte-array (+ (alength content) 1024))]
    (System/arraycopy content 0 bytes 0 (alength content))
    (with-redefs [limits/body-bytes (inc (alength content))]
      (is (= 413 (:status (upload "ignored.csv" (byte-array 0) {} {:body (ByteArrayInputStream. bytes)})))))
    (is (= 0 (count-of "import_files")))))

(deftest unsafe-storage-stops-before-staging-and-releases-parser-permit
  (doseq [target [#'private/create-temp-directory! #'private/create-file!]]
    (with-redefs-fn {target (fn [& _] (throw (java.io.IOException. "Synthetic private storage detail")))}
      (fn []
        (let [result (upload)]
          (is (= 500 (:status result)))
          (is (= "private-storage-unavailable" (get-in result [:body :code])))
          (is (not (.contains (pr-str (:body result)) "Synthetic private storage detail")))
          (is (= 0 (count-of "import_files")))))))
  (is (= 201 (:status (upload)))))

(def master-headings
  (vec (concat ["Imię i nazwisko" "Ulica" "Kod pocztowy" "Miejscowość" "Województwo" "Płeć"]
               (map str (range 2021 2026))
               ["1,5%"] (map #(str "Miesiąc " %) (range 1 13)) ["Suma"])))

(defn master-sheet [last-row extra]
  (let [headings (map-indexed (fn [index heading]
                                (str "<c r='" (char (+ (int \A) index)) "1' t='inlineStr'><is><t>" heading "</t></is></c>"))
                              master-headings)]
    (str "<worksheet xmlns='" fixture/main-ns "'><sheetData><row r='1'>"
         (apply str headings) "</row>"
         "<row r='3'><c r='A3' t='inlineStr'><is><t>Żaneta Przykładowa</t></is></c>"
         "<c r='G3'><v>12.50</v></c><c r='M3' t='b'><v>1</v></c>" extra "</row>"
         (when last-row (str "<row r='" last-row "'/>"))
         "</sheetData></worksheet>")))

(defn with-master-file [bytes run]
  (let [file (java.nio.file.Files/createTempFile "synthetic-master-" ".input" (make-array java.nio.file.attribute.FileAttribute 0))]
    (try
      (java.nio.file.Files/write file ^bytes bytes (make-array java.nio.file.OpenOption 0))
      (run (.toFile file))
      (finally (java.nio.file.Files/deleteIfExists file)))))

(deftest master-adapter-stages-its-own-rule-and-rejects-duplicates-before-parsing
  (let [bytes (fixture/zip-bytes (fixture/entries {:sheet (master-sheet nil "")}))
        ds (:ds *context*) token (:token *context*)
        before (canonical-counts)
        parser-calls (atom 0)
        stage (fn [file]
                (let [measured (with-open [input (java.io.FileInputStream. file)]
                                 (fingerprint/measure input limits/file-bytes))
                      batch (:batch (service/reserve! ds token {:source-type "master" :original-filename "synthetic.xlsx"} measured))
                      _ (swap! parser-calls inc)
                      parsed (master/parse! file "xlsx" nil)]
                  (:batch (service/stage! ds token batch parsed master/parse-version master/mapping-version))))]
    (with-master-file bytes
      (fn [file]
        (let [batch (stage file)
              [row] (:rows (service/rows! ds token (:id batch) {}))]
          (is (= 1 (:valid-rows batch)))
          (is (= [1 3] ((juxt :worksheet-index :row-number) row)))
          (is (= {:name "Żaneta Przykładowa"
                  :observations [{:column 7 :year 2021 :source-type "number" :value "12.50"}
                                 {:column 13 :source-type "boolean" :value "1"}]}
                 (:payload row)))
          (is (= master/mapping-version (:rule-version (repository/one ds ["SELECT rule_version FROM staged_rows"]))))
          (is (= 409 (try (stage file) nil (catch clojure.lang.ExceptionInfo error (:status (ex-data error))))))
          (is (= 1 @parser-calls))
          (is (= before (canonical-counts))))))))

(deftest master-csv-preserves-positions-and-stages-incomplete-rows
  (let [csv (str (str/join ";" master-headings) "\n\n"
                 "Żaneta Przykładowa;;;;;;tak\n"
                 ";Ulica bez nazwy\n")]
    (with-master-file (.getBytes csv "UTF-8")
      (fn [file]
        (let [{:keys [rows skipped-empty-rows]} (master/parse! file "csv" ";")]
          (is (= 1 skipped-empty-rows))
          (is (= [3 4] (mapv :row-number rows)))
          (is (= ["valid" "invalid"] (mapv :validation-state rows)))
          (is (= ["invalid-master-name"] (:validation-codes (second rows)))))))))

(deftest master-xlsx-rejects-formulas-macros-merged-cells-and-limits
  (doseq [[parts expected]
          [[(fixture/entries {:sheet (master-sheet nil "<c r='Y3'><f>SUM(G3:X3)</f><v>12</v></c>")}) "unsupported-format"]
           [(assoc (fixture/entries {:sheet (master-sheet nil "")}) "xl/vbaProject.bin" "mock") "unsupported-format"]
           [(fixture/entries {:sheet (str/replace (master-sheet nil "") "</worksheet>" "<mergeCells><mergeCell ref='A3:B3'/></mergeCells></worksheet>")}) "unsupported-format"]
           [(fixture/entries {:sheet (master-sheet 50001 "")}) "resource-limit"]]]
    (with-master-file (fixture/zip-bytes parts)
      (fn [file]
        (is (= expected (try (master/parse! file "xlsx" nil) nil
                             (catch clojure.lang.ExceptionInfo error (:code (ex-data error)))))))))
  (with-master-file (byte-array (inc limits/file-bytes))
    (fn [file]
      (is (= 413 (try (master/parse! file "xlsx" nil) nil
                      (catch clojure.lang.ExceptionInfo error (:status (ex-data error)))))))))

(def tax-headings ["Lp." "Imię podatnika" "Nazwisko podatnika" "Adres podatnika"
                   "Imię małżonka" "Nazwisko małżonka" "Adres małżonka"
                   "Cel szczegółowy" "Kwota przekazana"])

(defn tax-sheet []
  (let [row (fn [number values]
              (str "<row r='" number "'>"
                   (apply str (map-indexed
                               (fn [index value]
                                 (when value
                                   (let [ref (str (char (+ (int \A) index)) number)]
                                     (if (string? value)
                                       (str "<c r='" ref "' t='inlineStr'><is><t>" value "</t></is></c>")
                                       (str "<c r='" ref "'><v>" (:numeric value) "</v></c>")))))
                               values))
                   "</row>"))]
    (str "<worksheet xmlns='" fixture/main-ns "'><sheetData>"
         (row 2 ["Syntetyczna informacja techniczna"])
         (row 3 tax-headings)
         (row 4 [nil "Jan" "Przykładowy" "Adres A" "Anna" "Przykładowa" "Adres B" "Cel fikcyjny" {:numeric "1.234567890123456789E+3"}])
         (row 6 [nil nil nil nil nil nil nil nil {:numeric "0.00"}])
         (row 7 [nil "Jan" nil nil nil nil nil nil "błędna wartość"])
         "</sheetData></worksheet>")))

(deftest tax-upload-stages-distinct-roles-anonymous-evidence-and-safe-errors
  (let [before (canonical-counts)
        bytes (fixture/zip-bytes (fixture/entries {:sheet (tax-sheet)}))
        response (upload "synthetic-tax.xlsx" bytes {"source" "tax"} {})
        body (:body response)
        paged (:body (page (get-in body [:batch :id]) "limit=1&offset=2"))]
    (is (= 201 (:status response)))
    (is (validation/valid? contract/upload-response body))
    (is (= "tax" (get-in body [:batch :source-type])))
    (is (= [4 6 7] (mapv :row-number (:rows body))))
    (is (= {:amount "1234.567890123456789"
            :taxpayer {:first-name "Jan" :surname "Przykładowy" :address "Adres A"}
            :spouse {:first-name "Anna" :surname "Przykładowa" :address "Adres B"}
            :purpose "Cel fikcyjny"}
           (get-in body [:rows 0 :payload])))
    (is (= {:amount "0.00"} (get-in body [:rows 1 :payload])))
    (is (validation/valid? contract/rows-response paged))
    (is (= "invalid" (get-in paged [:rows 0 :validation-state])))
    (is (= [{:code "invalid-tax-amount" :message "Nieprawidłowa kwota przekazana."}]
           (get-in paged [:rows 0 :errors])))
    (is (= 409 (:status (upload "renamed.xlsx" bytes {"source" "master"} {}))))
    (is (= 1 (count-of "import_batches")))
    (is (= before (canonical-counts)))))

(deftest source-dispatch-preserves-authorization-limits-and-retry-source
  (let [header (str/join ";" tax-headings)
        text (str "\nInformacja techniczna\n" header "\n;;;;;;;;12,30\n")
        bytes (.getBytes text "UTF-8")
        fields {"source" "tax" "separator" ";"}
        master-bytes (fixture/zip-bytes (fixture/entries {:sheet (master-sheet nil "")}))]
    (doseq [source ["master" "tax"]]
      (is (= 403 (:status (upload "sample.csv" bytes (assoc fields "source" source)
                                  {:headers (dissoc (headers) "x-csrf-token")}))))
      (is (= 401 (:status (upload "sample.csv" bytes (assoc fields "source" source)
                                  {:headers (assoc (headers) "cookie" (str "alma-csrf=" (:csrf *context*)))}))))
      (with-redefs [limits/file-bytes 10]
        (is (= 413 (:status (upload "sample.csv" bytes (assoc fields "source" source) {}))))))
    (let [failed (upload "sample.csv" bytes (assoc fields "source" "master") {})
          retry-fields (assoc fields "retry-batch-id" (get-in failed [:body :batch-id])
                              "confirmed" "true" "version" "2")]
      (is (= 400 (:status failed)))
      (is (= 409 (:status (upload "sample.csv" bytes retry-fields {})))))
    (let [master (upload "synthetic-master.xlsx" master-bytes {"source" "master"} {})
          batch (get-in master [:body :batch])
          id (:id batch)]
      (is (= 201 (:status master)))
      (is (validation/valid? contract/upload-response (:body master)))
      (is (validation/valid? contract/rows-response (:body (page id nil))))
      (is (= "master" (:source-type batch))))
    (let [tax (upload "new-tax.csv" (.getBytes (str text ";;;;;;;;5\n") "UTF-8") fields {})]
      (is (= 201 (:status tax)))
      (is (= "12.30" (get-in tax [:body :rows 0 :payload :amount]))))))

(deftest bank-upload-reports-ambiguous-decimals-as-invalid
  (let [text "2026-01-02;Synthetic One;Opis;1.000\n2026-01-03;Synthetic Two;Opis;0.125\n"
        response (upload "ambiguous.csv" (.getBytes text "UTF-8") {"source" "bank" "separator" ";"} {})
        body (:body response)
        id (get-in body [:batch :id])
        paged (:body (page id "limit=1"))]
    (is (= 201 (:status response)))
    (is (= [1 1] ((juxt :valid-rows :invalid-rows) (:batch body))))
    (is (= "bank-parser-v2" (get-in body [:batch :parse-version])))
    (is (= "1.000" (get-in paged [:rows 0 :payload :source-amount])))
    (is (nil? (get-in paged [:rows 0 :payload :amount])))
    (is (= [{:code "ambiguous-amount" :message (get contract/row-messages "ambiguous-amount")}]
           (get-in paged [:rows 0 :errors])))
    (is (= "0.125" (get-in body [:rows 1 :payload :amount])))
    (is (= [0 0] (subvec (canonical-counts) 0 2)))))
(deftest a-terminal-carriage-return-does-not-create-a-phantom-row
  (let [rows ["2026-01-02;Synthetic One;\"Opis\rz nową linią\";12.30"
              "2026-01-03;Synthetic Two;Fikcyjna wpłata;4.50"
              "2026-01-04;Synthetic Three;Fikcyjna wpłata;7.00"]]
    (doseq [[filename separators] [["cr.csv" ["\r" "\r" "\r"]]
                                   ["mixed.csv" ["\r\n" "\n" "\r"]]]]
      (let [text (apply str (map str rows separators))
            response (upload filename (.getBytes text "UTF-8") {"source" "bank" "separator" ";"} {})
            body (:body response)]
        (is (= 201 (:status response)))
        (is (= [1 2 3] (mapv :row-number (:rows body))))
        (is (= 3 (:total body)))
        (is (zero? (get-in body [:batch :invalid-rows])))
        (is (= "Opis\rz nową linią" (get-in body [:rows 0 :payload :description])))))))
