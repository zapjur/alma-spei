(ns alma-spei.ui.imports-test
  (:require [alma-spei.ui.display :as display]
            [alma-spei.ui.imports.cancellation :as cancellation]
            [alma-spei.ui.imports.decision-views :as decisions]
            [alma-spei.ui.imports.effects :as effects]
            [alma-spei.ui.imports.events :as events]
            [alma-spei.ui.imports.views :as views]
            [re-frame.core :as rf]
            [re-frame.db :as rf-db]
            [cljs.test :refer-macros [deftest is]]))

(def id "00000000-0000-0000-0000-000000000001")
(def other-id "00000000-0000-0000-0000-000000000002")
(def batch {:id id :file-id other-id :attempt-number 1 :retry-of nil :source-type "bank" :original-filename "synthetic.csv"
            :byte-count 100 :created-by other-id :created-at "2026-11-08T10:00:00Z" :updated-at "2026-11-08T10:00:00Z"
            :version 2 :state "review" :failure-code nil :parse-version "bank-parser-v1" :mapping-version "bank-four-columns-v1"
            :total-rows 26 :valid-rows 25 :invalid-rows 1 :reviewed-rows 0})
(def row {:worksheet-index 1 :row-number 1 :validation-state "valid" :errors []
          :payload {:date "2026-01-02" :sender "Synthetic Żółć" :description "Synthetic description"
                    :amount "9999999999999999.9999" :currency nil :source-date "02.01.2026" :source-amount "9999999999999999,9999"}})
(def data {:batch batch :rows (mapv #(assoc row :row-number (inc %)) (range 25)) :total 26 :limit 25 :offset 0 :skipped-empty-rows 1})
(def failed-batch (assoc batch :state "failed" :failure-code "parse-failed" :total-rows nil :valid-rows nil :invalid-rows nil :reviewed-rows nil))
(def descriptor {:name "synthetic.csv" :size 100})
(defn selected [] (-> (events/open {} [])
                      (events/choose-file [:imports/choose-file descriptor])
                      (events/separator [:imports/separator ";"])))
(defn started [] (events/start (selected) [:imports/start :synthetic-file "synthetic-csrf" false false]))
(defn ready [] (:db (events/finished (:db (started)) [:imports/finished 2 {:data data}])))

(deftest cancelled-attempt-can-be-retried-with-another-source
  (let [cancelled (assoc batch :state "cancelled" :source-type "master")
        opened (events/open {} [:imports/open cancelled])
        changed (events/choose-source opened [:imports/choose-source "tax"])]
    (is (= "master" (get-in opened [:imports :source])))
    (is (= "tax" (get-in changed [:imports :source])))
    (is (events/retry-available? (:imports changed)))
    (is (cancellation/eligible? (assoc batch :state "review")))
    (is (cancellation/eligible? (assoc batch :state "approved")))
    (is (not (cancellation/eligible? (assoc batch :state "committed"))))))
(deftest currency-selection-is-required-for-the-new-policy
  (let [db (selected)
        invalid (events/start db [:imports/start :synthetic-file "synthetic-csrf" false false {:currency "XYZ" :new-donor-type nil}])
        valid (events/start db [:imports/start :synthetic-file "synthetic-csrf" false false {:currency "PLN" :new-donor-type nil}])]
    (is (nil? (:imports/upload invalid)))
    (is (= "PLN" (get-in valid [:imports/upload :currency])))))

(deftest client-file-preflight-and-explicit-csv-separator
  (is (nil? (events/file-error descriptor)))
  (is (nil? (events/file-error {:name "SYNTHETIC.XLSX" :size 10})))
  (doseq [[file error] [[{:name "synthetic.xls" :size 10} :file-type]
                        [{:name "../synthetic.csv" :size 10} :filename]
                        [{:name "synthetic.csv" :size 0} :file-size]
                        [{:name "synthetic.csv" :size (inc events/maximum-file-size)} :file-size]]]
    (is (= error (events/file-error file))))
  (let [db (events/choose-file (events/open {} []) [:imports/choose-file descriptor])]
    (is (not (events/selectable? (:imports db))))
    (is (= {:db db} (events/start db [:imports/start :file "csrf" false false])))
    (is (events/selectable? (:imports (events/separator db [:imports/separator ","])))))
  (is (events/selectable? {:file {:name "synthetic.xlsx" :size 10}})))

(deftest upload-progress-and-double-submit-guards
  (let [start (started) db (:db start)
        progressed (events/progress db [:imports/progress 2 52 false])
        sent (events/progress progressed [:imports/progress 2 100 true])]
    (is (= :uploading (get-in db [:imports :status])))
    (is (= :synthetic-file (get-in start [:imports/upload :file])))
    (is (= "synthetic-csrf" (get-in start [:imports/upload :csrf])))
    (is (not (contains? (:imports db) :csrf)))
    (is (= descriptor (get-in db [:imports :file])))
    (is (= 52 (get-in progressed [:imports :progress])))
    (is (true? (get-in sent [:imports :sent?])))
    (is (= {:db db} (events/start db [:imports/start :file "csrf" false false])))
    (is (= db (events/choose-file db [:imports/choose-file {:name "other.xlsx" :size 5}])))
    (is (= db (events/separator db [:imports/separator ","])))
    (is (= {:db db} (events/reset-screen db [])))))

(deftest persisted-report-includes-invalid-counts-and-bounded-pages
  (let [db (ready) page (events/change-page db [:imports/page :next])]
    (is (= :ready (get-in db [:imports :status])))
    (is (= 1 (get-in db [:imports :batch :invalid-rows])))
    (is (= (:rows data) (get-in db [:imports :rows])))
    (is (nil? (get-in db [:imports :file])))
    (is (= {:batch-id id :offset 25 :limit 25 :request-id 3 :source "bank"} (:imports/page page)))
    (is (= [] (get-in page [:db :imports :rows])))
    (is (= {:db (:db page)} (events/change-page (:db page) [:imports/page :next])))
    (let [done (:db (events/page-loaded (:db page) [:imports/page-loaded 3 {:data (-> data (dissoc :skipped-empty-rows) (assoc :offset 25 :rows [(assoc row :row-number 26)]))}]))]
      (is (= {:db done} (events/change-page done [:imports/page :next])))
      (is (= 0 (get-in (events/change-page done [:imports/page :previous]) [:imports/page :offset]))))
    (is (= "9999999999999999.9999" (get-in row [:payload :amount])))))

(deftest source-reports-are-visible-without-expanding-bank-details
  (doseq [source ["master" "tax"]]
    (let [state {:batch (assoc batch :source-type source) :source "bank"}
          section (views/report-section state)]
      (is (= :section (first section)))
      (is (nil? (:aria-label (second section))))
      (is (.includes (pr-str (views/report-table state)) ":aria-label \"Raport wierszy importu\""))
      (is (= [views/report-table state] (nth section 2)))
      (is (= [views/pagination state] (nth section 3)))))
  (let [section (views/report-section {:batch batch})]
    (is (= :details (first section)))
    (is (not (:open (second section))))
    (is (= [:summary "Szczegóły odczytu pliku"] (nth section 2)))))

(deftest polish-display-keeps-exact-decimal-rounding-and-hides-technical-details
  (doseq [[raw expected] [["10.0000" "10,00"] ["30" "30,00"] ["1.235" "1,24"]
                          ["-1.235" "-1,24"] ["-0.004" "0,00"] ["9999999999999999.9999" "10000000000000000,00"]]]
    (is (= expected (display/amount raw))))
  (is (= "02.01.2026" (display/calendar-date "2026-01-02")))
  (is (= "Wiersz 1" (display/source-row batch row)))
  (is (= "Arkusz 1, wiersz 1" (display/source-row (assoc batch :original-filename "sample.XLSX") row)))
  (let [item (assoc row :ordinal 1 :kind "new-payment"
                    :payload {:amount "125.0000" :received-on "2026-01-02" :target-id id :donation-id other-id
                              :evidence "Automatyczna analiza bank-exact-identity-v2; waluta potwierdzona dla pliku: PLN."})
        markup (pr-str (decisions/preview-item item batch))
        report (pr-str (views/report-table {:batch batch :rows [row] :policy {:currency "PLN"}}))]
    (doseq [visible ["125,00" "02.01.2026" "Wiersz 1" "Dopasowano automatycznie. Waluta"]]
      (is (.includes markup visible)))
    (doseq [hidden [id other-id "bank-exact-identity-v2"]]
      (is (not (.includes markup hidden))))
    (is (.includes report "PLN"))
    (is (not (.includes report "Arkusz")))))

(deftest failed-attempt-requires-explicit-confirmation-and-reselected-file
  (let [db (:db (events/finished (:db (started)) [:imports/finished 2 {:error :invalid-file :batch failed-batch :batch-id id}]))
        selected (events/choose-file db [:imports/choose-file descriptor])
        retry (events/start selected [:imports/start :file "csrf" true true])]
    (is (= :failed (get-in db [:imports :status])))
    (is (nil? (get-in db [:imports :file])))
    (is (= {:db db} (events/start db [:imports/start :file "csrf" true true])))
    (is (= {:db selected} (events/start selected [:imports/start :file "csrf" true false])))
    (let [fresh (events/start selected [:imports/start :file "csrf" false false])]
      (is (= :file (get-in fresh [:imports/upload :file])))
      (is (nil? (get-in fresh [:imports/upload :retry])))
      (is (nil? (get-in fresh [:db :imports :batch]))))
    (is (= {:id id :version 2} (get-in retry [:imports/upload :retry])))
    (is (= :uploading (get-in retry [:db :imports :status])))
    (is (= :failed (get-in (events/finished (:db (started)) [:imports/finished 2 {:error :uncertain :batch failed-batch}]) [:db :imports :status])))))

(deftest uncertain-outcomes-never-automatically-reupload
  (let [failed (events/finished (:db (started)) [:imports/finished 2 {:error :uncertain :batch-id id}])
        db (:db failed) reload (events/reload db [])]
    (is (= #{:db} (set (keys failed))))
    (is (= :uncertain (get-in db [:imports :status])))
    (is (= {:db db} (events/start db [:imports/start :file "csrf" false false])))
    (is (= id (get-in reload [:imports/page :batch-id])))
    (is (not= (get-in db [:imports :form-key]) (get-in (events/reset-screen db []) [:db :imports :form-key])))))

(deftest stale-progress-and-results-cannot-repopulate-another-screen
  (let [db (:db (started)) closed (:db (events/close db [])) reopened (events/open closed [])]
    (is (= {:db closed} (events/finished closed [:imports/finished 2 {:data data}])))
    (is (= {:db reopened} (events/finished reopened [:imports/finished 2 {:data data}])))
    (is (= reopened (events/progress reopened [:imports/progress 2 80 false])))
    (is (nil? (:imports closed)))
    (is (> (:imports-sequence reopened) 2))))

(deftest auth-failures-purge-source-data-and-block-retry
  (doseq [error [:unauthenticated :forbidden]]
    (let [db (:db (events/finished (:db (started)) [:imports/finished 2 {:error error}]))]
      (is (= :session-error (get-in db [:imports :status])))
      (is (= [] (get-in db [:imports :rows])))
      (is (nil? (get-in db [:imports :file])))
      (is (nil? (get-in db [:imports :batch])))
      (is (= {:db db} (events/start db [:imports/start :file "csrf" false false])))))
  (let [loading (:db (events/reload (ready) []))
        purged (:db (events/page-loaded loading [:imports/page-loaded 3 {:error :unauthenticated}]))]
    (is (nil? (get-in purged [:imports :batch])))))

(defn fake-xhr []
  (let [calls (atom []) xhr #js {:upload #js {}}]
    (set! (.-open xhr) (fn [& args] (swap! calls conj (into [:open] args))))
    (set! (.-setRequestHeader xhr) (fn [& args] (swap! calls conj (into [:header] args))))
    (set! (.-send xhr) (fn [& args] (swap! calls conj (into [:send] args))))
    (set! (.-abort xhr) (fn [] (swap! calls conj [:abort]) (when (.-onabort xhr) ((.-onabort xhr)))))
    {:xhr xhr :calls calls}))
(defn respond! [xhr status body]
  (set! (.-status xhr) status)
  (set! (.-responseText xhr) (js/JSON.stringify (clj->js body)))
  ((.-onload xhr)))

(deftest xhr-upload-sends-browser-multipart-and-real-progress
  (let [{:keys [xhr calls]} (fake-xhr) received (atom []) file (js/File. #js ["Synthetic"] "synthetic.csv")]
    (effects/request! (constantly xhr) #(swap! received conj %) {:request-id 7 :file file :csrf "synthetic-csrf" :separator ";"} true)
    (is (= [:open "POST" "/api/imports/upload" true] (first @calls)))
    (is (true? (.-withCredentials xhr)))
    (is (not-any? #(= [:header "Content-Type"] (subvec % 0 (min 2 (count %)))) @calls))
    (let [body (second (last @calls))]
      (is (= file (.get body "file")))
      (is (= "bank" (.get body "source")))
      (is (= ";" (.get body "separator"))))
    ((.. xhr -upload -onprogress) #js {:lengthComputable true :loaded 1 :total 2})
    ((.. xhr -upload -onload))
    (respond! xhr 201 data)
    ((.-onerror xhr))
    (is (= [[:imports/progress 7 50 false] [:imports/progress 7 100 true] [:imports/finished 7 {:data data}]] @received))))

(deftest xhr-explicit-retry-and-validated-failure-metadata
  (let [{:keys [xhr calls]} (fake-xhr) received (atom [])]
    (effects/request! (constantly xhr) #(swap! received conj %) {:request-id 1 :file (js/File. #js ["Synthetic"] "synthetic.csv")
                                                                 :csrf "csrf" :separator ";" :retry {:id id :version 2}} true)
    (let [body (second (last @calls))]
      (is (= id (.get body "retry-batch-id")))
      (is (= "2" (.get body "version")))
      (is (= "true" (.get body "confirmed"))))
    (respond! xhr 400 {:code "parse-failed" :message "Synthetic private message" :batch failed-batch :batch-id id})
    (is (= [[:imports/finished 1 {:error :invalid-file :batch failed-batch :batch-id id}]] @received))))

(deftest xhr-errors-never-reflect-arbitrary-server-text-or-exceptions
  (doseq [[status expected] [[401 :unauthenticated] [403 :forbidden] [409 :duplicate] [413 :too-large] [415 :file-type] [503 :busy] [500 :uncertain]]]
    (let [{:keys [xhr]} (fake-xhr) received (atom [])]
      (effects/request! (constantly xhr) #(swap! received conj %) {:request-id 1 :file (js/File. #js ["Synthetic"] "synthetic.xlsx") :csrf "csrf"} true)
      (respond! xhr status {:message "Synthetic private value" :batch {:unexpected "Synthetic private value"} :batch-id "private"})
      (is (= [[:imports/finished 1 {:error expected}]] @received))))
  (doseq [callback ["onerror" "ontimeout" "onabort"]]
    (let [{:keys [xhr]} (fake-xhr) received (atom [])]
      (effects/request! (constantly xhr) #(swap! received conj %) {:request-id 1 :file (js/File. #js ["Synthetic"] "synthetic.csv") :csrf "csrf"} true)
      ((aget xhr callback))
      (is (= [[:imports/finished 1 {:error :uncertain}]] @received)))))

(deftest pages-validate-batch-identity-offset-and-contract
  (doseq [[body expected] [[(dissoc data :skipped-empty-rows) {:data (dissoc data :skipped-empty-rows)}]
                           [(assoc (dissoc data :skipped-empty-rows) :batch (assoc batch :id other-id)) {:error :invalid-response}]
                           [(assoc (dissoc data :skipped-empty-rows) :offset 25) {:error :invalid-response}]
                           [(assoc (dissoc data :skipped-empty-rows) :rows []) {:error :invalid-response}]
                           [{:unexpected true} {:error :invalid-response}]]]
    (let [{:keys [xhr calls]} (fake-xhr) received (atom [])]
      (effects/request! (constantly xhr) #(swap! received conj %) {:request-id 3 :batch-id id :offset 0 :limit 25} false)
      (is (= [:open "GET" (str "/api/imports/" id "/rows?limit=25&offset=0") true] (first @calls)))
      (respond! xhr 200 body)
      (is (= [[:imports/page-loaded 3 expected]] @received)))))

(deftest abort-prevents-late-events-and-registered-handlers-use-app-db
  (let [{:keys [xhr calls]} (fake-xhr) received (atom [])]
    (effects/request! (constantly xhr) #(swap! received conj %) {:request-id 3 :batch-id id :offset 0 :limit 25} false)
    (effects/abort!)
    (respond! xhr 200 (dissoc data :skipped-empty-rows))
    (is (= [:abort] (last @calls)))
    (is (= [] @received)))
  (let [before @rf-db/app-db captured (atom nil)]
    (try
      (reset! rf-db/app-db {})
      (with-redefs [effects/request! (fn [_ _ input upload?] (reset! captured [input upload?]))]
        (rf/dispatch-sync [:imports/open])
        (rf/dispatch-sync [:imports/choose-file descriptor])
        (rf/dispatch-sync [:imports/separator ";"])
        (rf/dispatch-sync [:imports/start :file "csrf" false false])
        (is (= :uploading (get-in @rf-db/app-db [:imports :status])))
        (is (= 2 (get-in @captured [0 :request-id])))
        (is (not (contains? @rf-db/app-db :db)))
        (rf/dispatch-sync [:imports/close])
        (is (nil? (:imports @rf-db/app-db))))
      (finally (reset! rf-db/app-db before)))))

(deftest malformed-upload-success-keeps-a-validated-batch-id-for-read-recovery
  (let [{:keys [xhr]} (fake-xhr) received (atom [])]
    (effects/request! (constantly xhr) #(swap! received conj %) {:request-id 8 :file (js/File. #js ["Synthetic"] "synthetic.csv") :csrf "csrf"} true)
    (respond! xhr 201 (assoc data :rows []))
    (is (= [[:imports/finished 8 {:error :uncertain :batch-id id}]] @received))))

(deftest recorded-server-failure-is-distinct-from-an-unknown-outcome
  (let [{:keys [xhr]} (fake-xhr) received (atom [])]
    (effects/request! (constantly xhr) #(swap! received conj %) {:request-id 9 :file (js/File. #js ["Synthetic"] "synthetic.csv") :csrf "csrf"} true)
    (respond! xhr 500 {:code "internal-error" :batch failed-batch :batch-id id})
    (is (= [[:imports/finished 9 {:error :processing-failed :batch failed-batch :batch-id id}]] @received))))

(deftest upload-hands-source-settings-to-analysis-only-after-success
  (let [policy {:currency "PLN" :new-donor-type "individual"}
        start (events/start (selected) [:imports/start :file "csrf" false false policy])
        id (get-in start [:imports/upload :request-id])
        result (events/finished (:db start) [:imports/finished id {:data data}])]
    (is (= {:batch-id (:id batch) :policy policy :csrf "csrf"} (:imports/reconcile result)))
    (is (nil? (get-in result [:db :imports :automation-csrf])))
    (is (nil? (:imports/reconcile (events/finished (:db start) [:imports/finished id {:error :uncertain}]))))
    (is (nil? (:imports/reconcile (events/finished (:db start) [:imports/finished (inc id) {:data data}]))))))

(deftest staged-source-selection-keeps-bank-analysis-and-retries-separate
  (doseq [[source payload] [["master" {:name "Przykładowa Osoba" :observations []}]
                            ["tax" {:amount "1234.50"}]]]
    (let [db (events/choose-source (selected) [:imports/choose-source source])
          start (events/start db [:imports/start :file "csrf" false false {:currency "PLN" :new-donor-type nil}])
          request (:imports/upload start)
          stage-data (-> data (assoc-in [:batch :source-type] source)
                         (update :rows #(mapv (fn [item] (assoc item :payload payload)) %)))
          failed (assoc failed-batch :source-type source)
          ready (events/finished (:db start) [:imports/finished 2 {:data stage-data}])
          failed-db (:db (events/finished (:db start) [:imports/finished 2 {:error :invalid-file :batch failed}]))
          retry (-> failed-db (events/choose-file [:imports/choose-file descriptor])
                    (events/start [:imports/start :file "csrf" true true]))]
      (is (= source (:source request)))
      (is (effects/valid-page? stage-data request true))
      (is (not (effects/valid-page? stage-data (assoc request :source "bank") true)))
      (is (nil? (:imports/reconcile ready)))
      (is (= source (get-in (events/change-page (:db ready) [:imports/page :next]) [:imports/page :source])))
      (let [switched (events/choose-source failed-db [:imports/choose-source "bank"])]
        (is (= "bank" (get-in switched [:imports :source])))
        (is (not (events/retry-available? (:imports switched)))))
      (is (= source (get-in retry [:imports/upload :source])))
      (is (= :failed (get-in (events/finished (:db retry) [:imports/finished 3 {:error :retry-conflict}]) [:db :imports :status]))))))

(deftest report-columns-retain-source-details-and-anonymous-status
  (let [tax-values (mapv second (views/report-columns "tax"))
        master-values (mapv second (views/report-columns "master"))]
    (is (= ["Wpis anonimowy" "—" nil "12,30"] (mapv #(% {:amount "12.30"}) tax-values)))
    (is (= ["Jan Próba, Adres A" "Anna Test, Adres B"]
           (mapv #(% {:taxpayer {:first-name "Jan" :surname "Próba" :address "Adres A"}
                      :spouse {:first-name "Anna" :surname "Test" :address "Adres B"}})
                 (take 2 tax-values))))
    (is (= "2021: tak, Kolumna 13: 12" ((last master-values) {:observations [{:year 2021 :value "tak"}
                                                                             {:column 13 :value "12"}]})))))

(deftest fresh-upload-and-sidebar-reset-clear-failed-and-uncertain-batch-state
  (let [failed (:db (events/finished (:db (started)) [:imports/finished 2 {:error :invalid-file :batch failed-batch :batch-id id}]))
        selected (events/choose-file failed [:imports/choose-file descriptor])
        fresh (events/start selected [:imports/start :changed-file "csrf" false false])
        conflict (events/finished (:db fresh) [:imports/finished 3 {:error :duplicate}])
        reset (:db (events/reset-screen failed []))]
    (is (nil? (get-in fresh [:db :imports :batch-id])))
    (is (= :error (get-in conflict [:db :imports :status])))
    (is (= :duplicate (get-in conflict [:db :imports :error])))
    (is (= events/initial-state (dissoc (:imports reset) :form-key)))
    (is (not= (get-in failed [:imports :form-key]) (get-in reset [:imports :form-key])))))
