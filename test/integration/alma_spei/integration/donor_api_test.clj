(ns alma-spei.integration.donor-api-test
  (:require [alma-spei.api.audit.donors :as audit]
            [alma-spei.api.auth.service :as auth]
            [alma-spei.api.catalog :as catalog]
            [alma-spei.common.contracts.donors :as contract]
            [alma-spei.common.contracts.correspondence :as group-contract]
            [alma-spei.common.validation :as validation]
            [alma-spei.api.db.migrations :as migrations]
            [alma-spei.api.donors.repository :as repository]
            [alma-spei.api.donors.correspondence :as correspondence]
            [alma-spei.api.donors.service :as service]
            [alma-spei.api.http.auth :as auth-http]
            [alma-spei.api.http.routes :as routes]
            [alma-spei.api.system :as system]
            [alma-spei.integration.database-test :as fixture]
            [clojure.string :as str]
            [clojure.test :refer [deftest is use-fixtures]]
            [migratus.core :as migratus]
            [muuntaja.core :as muuntaja]
            [next.jdbc :as jdbc]
            [ring.util.codec :as codec])
  (:import [java.net URI]
           [java.net.http HttpClient HttpRequest HttpResponse$BodyHandlers]
           [java.time LocalDate]
           [java.util UUID]))

(def ^:dynamic *context* nil)
(def profile {:entity-type "individual" :name "Synthetic Żółć" :city "Synthetic City"})

(defn ready [f]
  (fixture/isolated-database
   (fn []
     (let [ds (:runtime fixture/*database*)
           actor (UUID/randomUUID)
           settings {:csrf-secret "synthetic-donor-test-signing-key" :origin "http://127.0.0.1:3000" :secure-cookie false}]
       (migratus/migrate (migrations/migration-config (:migrator fixture/*database*)))
       (repository/query ds ["INSERT INTO users(id,username,display_name) VALUES (?,'synthetic.donor','Synthetic Donor Staff')" actor])
       (let [csrf (auth-http/signed-csrf (:csrf-secret settings))
             session (jdbc/with-transaction [tx ds] (auth/issue-session! tx (auth/user-row tx actor) csrf))]
         (binding [*context* {:ds ds :actor actor :token (:token session) :csrf csrf :settings settings
                              :handler (routes/handler ds 2 settings)}]
           (f)))))))

(use-fixtures :each ready)

(defn call
  ([method path] (call method path nil {}))
  ([method path input] (call method path input {}))
  ([method path input overrides]
   (let [{:keys [handler settings csrf token]} *context*
         [uri query] (str/split path #"\?" 2)
         request (merge {:request-method method :uri uri :query-string query
                         :headers {"accept" "application/json" "content-type" "application/json"
                                   "origin" (:origin settings) "x-csrf-token" csrf
                                   "cookie" (str "alma-session=" token "; alma-csrf=" csrf)}} overrides)
         response (handler (cond-> request input (assoc :body (muuntaja/encode "application/json" input))))]
     (update response :body #(muuntaja/decode "application/json" %)))))

(defn create! [input]
  (let [response (call :post "/api/donors" input)]
    (is (= 201 (:status response)))
    (get-in response [:body :donor])))

(defn donor-path [donor] (str "/api/donors/" (:id donor)))

(deftest province-validation-at-the-http-boundary
  (let [created (create! (assoc profile :province "małopolskie"))]
    (is (= "małopolskie" (:province created)))
    (doseq [value ["MALOPOLSKIE" "malopolskie" "małopolskie " "Synthetic City"]]
      (is (= 400 (:status (call :post "/api/donors" (assoc profile :province value)))))
      (is (= 400 (:status (call :put (donor-path created) (assoc profile :version 1 :province value))))))
    (is (= 200 (:status (call :put (donor-path created) (assoc profile :version 1 :province nil)))))))

(defn group-action [action id input]
  (let [{:keys [ds token csrf]} *context*]
    (correspondence/execute! ds token csrf action id input)))

(deftest correspondence-http-lifecycle-and-errors
  (let [a (create! profile) b (create! profile) c (create! profile)
        group-path "/api/correspondence-groups"
        input {:mailing-header "Synthetic household" :primary-donor-id (:id a) :member-ids [(:id a) (:id b)]}
        empty-response (call :get (str (donor-path a) "/correspondence-group"))
        created (call :post group-path input)
        id (get-in created [:body :group :id])
        path (str group-path "/" id)]
    (is (= {:group nil :members []} (:body empty-response)))
    (is (= 201 (:status created)))
    (is (validation/valid? group-contract/group-response (:body created)))
    (is (= "no-store" (get-in created [:headers "Cache-Control"])))
    (let [found (call :get (str (donor-path b) "/correspondence-group"))]
      (is (= 200 (:status found)))
      (is (validation/valid? group-contract/donor-group-response (:body found)))
      (is (= #{(:id a) (:id b)} (set (map :id (get-in found [:body :members]))))))
    (is (= "stale-group" (get-in (call :put path (assoc input :version 8)) [:body :code])))
    (let [response (call :put path (assoc input :version 1 :primary-donor-id (:id c)))]
      (is (= 400 (:status response)))
      (is (= ["primary-donor-id"] (get-in response [:body :errors 0 :field])))
      (is (= "Wybierz głównego adresata z członków grupy." (get-in response [:body :errors 0 :message]))))
    (is (= 200 (:status (call :post (str (donor-path c) "/archive") {:version 1}))))
    (let [rejected (call :put path (assoc input :version 1 :member-ids [(:id a) (:id c)]))]
      (is (= 409 (:status rejected)))
      (is (= "inactive-donor" (get-in rejected [:body :code])))
      (is (not (str/blank? (get-in rejected [:body :message])))))
    (is (= 200 (:status (call :put path (assoc input :version 1 :mailing-header "Synthetic changed")))))
    (is (= 200 (:status (call :post (str path "/dissolve") {:version 2}))))
    (is (nil? (get-in (call :get (str (donor-path a) "/correspondence-group")) [:body :group])))))

(deftest household-suggestions-are-bounded-and-never-create-memberships
  (let [source (create! (assoc profile :street "ulica Słoneczna 1" :postal-code "00-001"))
        b (create! (assoc profile :street "ul. słoneczna 1" :postal-code "00-001"))
        c (create! (assoc profile :street "UL SŁONECZNA 1" :postal-code "00-001"))
        other (create! (assoc profile :street "ul. Słoneczna 2" :postal-code "00-001"))
        missing (create! (assoc profile :postal-code "00-001"))
        path (str (donor-path source) "/household-suggestions")
        first-page (call :get (str path "?limit=1"))
        cursor (get-in first-page [:body :next-cursor])
        second-page (call :get (str path "?limit=1&cursor=" cursor))
        result (concat (get-in first-page [:body :donors]) (get-in second-page [:body :donors]))]
    (is (= 200 (:status first-page)))
    (is (= "no-store" (get-in first-page [:headers "Cache-Control"])))
    (is (validation/valid? group-contract/suggestions-response (:body first-page)))
    (is (= #{(:id b) (:id c)} (set (map :id result))))
    (is (not (contains? (set (map :id result)) (:id other))))
    (is (= [] (get-in (call :get (str (donor-path missing) "/household-suggestions")) [:body :donors])))
    (is (= 400 (:status (call :get (str path "?limit=101")))))
    (is (= 200 (:status (call :post (str (donor-path b) "/archive") {:version 1}))))
    (is (= #{(:id c)} (set (map :id (get-in (call :get path) [:body :donors])))))
    (is (= 200 (:status (call :post (str (donor-path source) "/archive") {:version 1}))))
    (is (= 409 (:status (call :get path))))
    (is (= 0 (:total (repository/one (:ds *context*) ["SELECT count(*) AS total FROM correspondence_group_members"]))))))

(deftest correspondence-routes-require-session-and-bound-csrf
  (let [a (create! profile) b (create! profile)
        input {:mailing-header "Synthetic household" :primary-donor-id (:id a) :member-ids [(:id a) (:id b)]}
        created (call :post "/api/correspondence-groups" input)
        id (get-in created [:body :group :id])
        {:keys [ds actor csrf token settings]} *context*
        headers {"accept" "application/json" "content-type" "application/json" "origin" (:origin settings)
                 "x-csrf-token" csrf "cookie" (str "alma-session=" token "; alma-csrf=" csrf)}
        other (auth-http/signed-csrf (:csrf-secret settings))
        routes [[:get (str (donor-path a) "/correspondence-group") nil]
                [:get (str (donor-path a) "/household-suggestions") nil]
                [:post "/api/correspondence-groups" input]
                [:put (str "/api/correspondence-groups/" id) (assoc input :version 1)]
                [:post (str "/api/correspondence-groups/" id "/dissolve") {:version 1}]]]
    (doseq [[method path body] routes]
      (is (= 401 (:status (call method path body {:headers (assoc headers "cookie" (str "alma-csrf=" csrf))}))))
      (is (= 403 (:status (call method path body {:headers (dissoc headers "x-csrf-token")}))))
      (is (= 403 (:status (call method path body {:headers (assoc headers "x-csrf-token" other "cookie" (str "alma-session=" token "; alma-csrf=" other))}))))
      (when (not= method :get)
        (is (= 403 (:status (call method path body {:headers (assoc headers "origin" "http://invalid.example")}))))))
    (is (= 401 (:status (call :post "/api/correspondence-groups" nil
                              {:headers (assoc headers "cookie" (str "alma-csrf=" csrf))
                               :body (java.io.ByteArrayInputStream. (.getBytes "{" "UTF-8"))}))))
    (repository/query ds ["UPDATE sessions SET expires_at=now()-interval '1 minute' WHERE user_id=?" actor])
    (doseq [[method path body] routes]
      (is (= 401 (:status (call method path body)))))
    (repository/query ds ["UPDATE sessions SET expires_at=now()+interval '1 hour' WHERE user_id=?" actor])
    (repository/query ds ["UPDATE users SET active=false WHERE id=?" actor])
    (doseq [[method path body] routes]
      (is (= 401 (:status (call method path body)))))
    (repository/query ds ["UPDATE users SET active=true WHERE id=?" actor])
    (repository/query ds ["INSERT INTO local_credentials(user_id,password_hash,password_change_required) VALUES (?,'synthetic-unused-hash',true)" actor])
    (doseq [[method path body] routes]
      (is (= "password-change-required" (get-in (call method path body) [:body :code]))))))

(deftest household-suggestions-continue-after-scan-limit
  (let [source (create! (assoc profile :street "ul. Słoneczna 1" :postal-code "00-001"))
        {:keys [ds actor]} *context*
        path (str (donor-path source) "/household-suggestions")]
    (repository/query ds ["INSERT INTO donors(id,entity_type,name,street,postal_code,city,created_by,updated_by) SELECT ('10000000-0000-0000-0000-' || lpad(n::text,12,'0'))::uuid,'individual','Synthetic Candidate',CASE WHEN n=1001 THEN 'ul. Słoneczna 1' ELSE 'Synthetic Elsewhere' END,'00-001','Synthetic City',?,? FROM generate_series(1,1001) AS n" actor actor])
    (let [first-page (call :get path)
          cursor (get-in first-page [:body :next-cursor])
          next-page (call :get (str path "?cursor=" cursor))]
      (is (= [] (get-in first-page [:body :donors])))
      (is (string? cursor))
      (is (= ["10000000-0000-0000-0000-000000001001"] (mapv :id (get-in next-page [:body :donors]))))
      (is (nil? (get-in next-page [:body :next-cursor]))))))

(deftest correspondence-create-update-audit-and-archive
  (let [a (create! profile) b (create! profile) c (create! profile)
        input {:mailing-header "Synthetic household" :primary-donor-id (:id a)
               :member-ids (mapv :id [a b c])}
        _ (repository/query (:ds *context*) ["INSERT INTO donations (id,donor_id,amount,currency,received_on,created_by) VALUES (?,?,10,'PLN','2026-01-01',?)"
                                             (UUID/randomUUID) (UUID/fromString (:id a)) (:actor *context*)])
        payments (repository/query (:ds *context*) ["SELECT * FROM donations"])
        before (catalog/version (:ds *context*))
        group (group-action :create nil input)
        id (str (:id group))]
    (is (> (catalog/version (:ds *context*)) before))
    (is (validation/valid? group-contract/group group))
    (is (= 3 (count (:member-ids group))))
    (let [history (get-in (call :get (str (donor-path a) "/history")) [:body])]
      (is (validation/valid? contract/history-response history))
      (is (some #(= "correspondence" (:action %)) (:events history))))
    (is (thrown? clojure.lang.ExceptionInfo (group-action :update id (assoc input :version 9))))
    (let [updated (group-action :update id (assoc input :version 1 :mailing-header "Synthetic changed"))]
      (is (= 2 (:version updated)))
      (is (= 200 (:status (call :post (str (donor-path b) "/archive") {:version 1}))))
      (is (= 2 (count (:members (correspondence/snapshot (:ds *context*) (correspondence/group (:ds *context*) (UUID/fromString (:id group))))))))
      (is (= 200 (:status (call :post (str (donor-path a) "/archive") {:version 1}))))
      (is (= payments (repository/query (:ds *context*) ["SELECT * FROM donations"])))
      (is (nil? (correspondence/group (:ds *context*) (UUID/fromString (:id group))))))))

(deftest correspondence-merge-conflicts-and-transfer
  (let [a (create! profile) b (create! profile) c (create! profile) d (create! profile)
        first-group (group-action :create nil {:mailing-header "Synthetic one" :primary-donor-id (:id a) :member-ids [(:id a) (:id b)]})
        second-group (group-action :create nil {:mailing-header "Synthetic two" :primary-donor-id (:id c) :member-ids [(:id c) (:id d)]})
        conflict (call :post (str (donor-path a) "/merge") {:target-id (:id c) :source-version 1 :target-version 1 :field-choices {}})]
    (is (= 409 (:status conflict)))
    (is (= 2 (count (:member-ids first-group))))
    (group-action :dissolve (str (:id second-group)) {:version 1})
    (is (= 200 (:status (call :post (str (donor-path a) "/merge") {:target-id (:id c) :source-version 1 :target-version 1 :field-choices {}}))))
    (let [group (correspondence/group (:ds *context*) (UUID/fromString (:id first-group)))
          snapshot (correspondence/snapshot (:ds *context*) group)]
      (is (= (:id c) (:primary-donor-id snapshot)))
      (is (= #{(:id b) (:id c)} (set (map :id (:members snapshot))))))))

(deftest correspondence-concurrent-updates-and-access-control
  (let [a (create! profile) b (create! profile) c (create! profile)
        input {:mailing-header "Synthetic household" :primary-donor-id (:id a) :member-ids [(:id a) (:id b)]}
        {:keys [ds token csrf]} *context*
        group (group-action :create nil input) id (str (:id group))
        gate (promise)
        change! (fn [header] (future @gate
                                     (try (group-action :update id (assoc input :version 1 :mailing-header header))
                                          :saved
                                          (catch clojure.lang.ExceptionInfo e (:code (ex-data e))))))
        changes [(change! "Synthetic first") (change! "Synthetic second")]]
    (deliver gate true)
    (is (= #{:saved "stale-group"} (set (mapv deref changes))))
    (is (thrown? clojure.lang.ExceptionInfo (correspondence/execute! ds token "wrong" :create nil input)))
    (is (thrown? clojure.lang.ExceptionInfo (correspondence/execute! ds "invalid" csrf :create nil input)))
    (is (= 200 (:status (call :post (str (donor-path c) "/archive") {:version 1}))))
    (is (thrown? clojure.lang.ExceptionInfo
                 (group-action :create nil {:mailing-header "Synthetic rejected" :primary-donor-id (:id a)
                                            :member-ids [(:id a) (:id c)]})))
    (is (= 1 (:total (repository/one ds ["SELECT count(*) AS total FROM correspondence_groups"]))))))

(deftest correspondence-merge-within-one-group-dissolves-singleton
  (let [a (create! profile) b (create! profile)
        group (group-action :create nil {:mailing-header "Synthetic household" :primary-donor-id (:id a)
                                         :member-ids [(:id a) (:id b)]})]
    (is (= 200 (:status (call :post (str (donor-path a) "/merge")
                              {:target-id (:id b) :source-version 1 :target-version 1 :field-choices {}}))))
    (is (nil? (correspondence/group (:ds *context*) (UUID/fromString (:id group)))))
    (is (nil? (correspondence/member-group (:ds *context*) (UUID/fromString (:id b)))))))

(deftest correspondence-audit-failure-rolls-back-group-and-revision
  (let [a (create! profile) b (create! profile)
        input {:mailing-header "Synthetic household" :primary-donor-id (:id a) :member-ids [(:id a) (:id b)]}
        group (group-action :create nil input) ds (:ds *context*) revision (catalog/version ds)]
    (is (thrown? Exception
                 (with-redefs [audit/record! (fn [& _] (throw (ex-info "Synthetic failure" {})))]
                   (group-action :update (str (:id group)) (assoc input :version 1 :mailing-header "Synthetic changed")))))
    (is (= revision (catalog/version ds)))
    (is (= "Synthetic household" (:mailing-header (correspondence/group ds (UUID/fromString (:id group))))))
    (is (= 2 (count (:members (correspondence/snapshot ds (correspondence/group ds (UUID/fromString (:id group))))))))))

(deftest staff-crud-and-field-history
  (let [donor (create! (assoc profile :street "Synthetic Street" :postal-code "00-001"))
        path (donor-path donor)
        detail (call :get path)
        updated (call :put path (assoc profile :name "Synthetic Changed" :version 1))
        history (call :get (str path "/history"))
        events (get-in history [:body :events])
        changes (mapcat :changes events)]
    (is (= 200 (:status detail)))
    (is (= [] (get-in detail [:body :donations])))
    (is (= 0 (get-in detail [:body :donations-total])))
    (is (= 200 (:status updated)))
    (is (= 2 (get-in updated [:body :donor :version])))
    (is (nil? (get-in updated [:body :donor :street])))
    (is (= 200 (:status history)))
    (is (= 2 (get-in history [:body :total])))
    (is (= #{"create" "update"} (set (map :action events))))
    (is (every? #(= (str (:actor *context*)) (:actor-id %)) events))
    (is (every? #(= "Synthetic Donor Staff" (:actor-name %)) events))
    (is (some #(= {:field "name" :before "Synthetic Żółć" :after "Synthetic Changed"} %) changes))
    (is (some #(= {:field "street" :before "Synthetic Street" :after nil} %) changes))
    (is (not (contains? (get-in detail [:body :donor]) :created-by)))
    (is (= "no-store" (get-in history [:headers "Cache-Control"])))
    (is (= 1 (count (get-in (call :get (str path "/history?limit=1&offset=1")) [:body :events]))))))

(deftest validation-and-missing-resources
  (is (= 400 (:status (call :post "/api/donors" nil
                            {:body (java.io.ByteArrayInputStream. (.getBytes "{invalid-json" "UTF-8"))}))))
  (doseq [input [(dissoc profile :name) (assoc profile :postal-code "SYNTHETIC-REJECTED")
                 (assoc profile :created-by (str (:actor *context*))) (assoc profile :is-active false)]]
    (let [response (call :post "/api/donors" input)]
      (is (= 400 (:status response)))
      (is (= "validation" (get-in response [:body :code])))
      (is (seq (get-in response [:body :errors])))
      (is (not (str/includes? (str (:body response)) "SYNTHETIC-REJECTED")))))
  (is (= 0 (:total (repository/one (:ds *context*) ["SELECT count(*) AS total FROM donors"]))))
  (is (= 0 (:total (repository/one (:ds *context*) ["SELECT count(*) AS total FROM donor_audit_events"]))))
  (doseq [path ["/api/donors/invalid" (str "/api/donors/" (UUID/randomUUID))]]
    (is (= 404 (:status (call :get path))))
    (is (= 404 (:status (call :get (str path "/history"))))))
  (doseq [query ["limit=0" "limit=101" "limit=999999999999999999999" "offset=-1" "limit=2&limit=3"
                 "sort-by=password_hash" "sort-direction=wrong" "status=deleted" "unknown=true"]]
    (is (= 400 (:status (call :get (str "/api/donors?" query)))))))

(deftest literal-search-filter-sort-and-pagination
  (let [a (create! (assoc profile :street "ul. Słoneczna 9"))
        b (create! (assoc profile :name "Synthetic 100%" :entity-type "business"))
        c (create! (assoc profile :name "Synthetic Organization" :entity-type "organization"))
        path "/api/donors"]
    (repository/query (:ds *context*) ["UPDATE donors SET is_active=false WHERE id=?" (UUID/fromString (:id c))])
    (is (= 2 (get-in (call :get path) [:body :total])))
    (is (= 3 (get-in (call :get (str path "?status=all")) [:body :total])))
    (is (= [(:id c)] (mapv :id (get-in (call :get (str path "?status=archived")) [:body :donors]))))
    (is (= [(:id b)] (mapv :id (get-in (call :get (str path "?entity-type=business")) [:body :donors]))))
    (is (= [(:id a)] (mapv :id (get-in (call :get (str path "?search=" (codec/url-encode "żółć"))) [:body :donors]))))
    (doseq [term ["zolc" "sloneczna" "Synthetic City"]]
      (is (some #(= (:id a) (:id %)) (get-in (call :get (str path "?search=" (codec/url-encode term))) [:body :donors]))))
    (is (= [(:id b)] (mapv :id (get-in (call :get (str path "?search=%25")) [:body :donors]))))
    (is (= 0 (get-in (call :get (str path "?search=" (codec/url-encode "' OR true --"))) [:body :total])))
    (let [asc (get-in (call :get path) [:body :donors])
          desc (get-in (call :get (str path "?sort-direction=desc")) [:body :donors])
          page (:body (call :get (str path "?limit=1&offset=1")))]
      (is (= (reverse (map :id asc)) (map :id desc)))
      (is (= 2 (:total page)))
      (is (= [(:id (second asc))] (mapv :id (:donors page)))))
    (is (= [] (get-in (call :get (str path "?offset=100")) [:body :donors])))))

(deftest authorization-and-session-bound-csrf
  (let [headers {"accept" "application/json" "content-type" "application/json"}
        csrf (:csrf *context*)
        token (:token *context*)
        signed-other (auth-http/signed-csrf (get-in *context* [:settings :csrf-secret]))]
    (doseq [path ["/api/donors" "/api/donors/00000000-0000-0000-0000-000000000001"
                  "/api/donors/00000000-0000-0000-0000-000000000001/history"]]
      (is (= 401 (:status (call :get path nil {:headers headers})))))
    (is (= 403 (:status (call :post "/api/donors" profile {:headers headers}))))
    (is (= 401 (:status (call :post "/api/donors" profile
                              {:headers (assoc headers "origin" (get-in *context* [:settings :origin])
                                               "x-csrf-token" csrf "cookie" (str "alma-csrf=" csrf))}))))
    (is (= 403 (:status (call :post "/api/donors" profile
                              {:headers (assoc headers "origin" "http://other" "x-csrf-token" csrf
                                               "cookie" (str "alma-session=" token "; alma-csrf=" csrf))}))))
    (is (= 403 (:status (call :post "/api/donors" profile
                              {:headers (assoc headers "origin" (get-in *context* [:settings :origin])
                                               "x-csrf-token" signed-other
                                               "cookie" (str "alma-session=" token "; alma-csrf=" signed-other))}))))
    (repository/query (:ds *context*) ["INSERT INTO local_credentials(user_id,password_hash,password_change_required) VALUES (?,'synthetic-unused-hash',true)" (:actor *context*)])
    (is (= 403 (:status (call :get "/api/donors"))))
    (repository/query (:ds *context*) ["UPDATE local_credentials SET password_change_required=false"])
    (repository/query (:ds *context*) ["UPDATE sessions SET expires_at=now()-interval '1 second'"])
    (is (= 401 (:status (call :get "/api/donors"))))))

(deftest stale-edits-concurrency-and-audit-failure
  (let [donor (create! profile)
        path (donor-path donor)
        gate (promise)
        ds (:ds *context*)
        token (:token *context*)
        csrf (:csrf *context*)
        edit (fn [name]
               (future @gate
                       (try (service/execute! ds token :update (:id donor) (assoc profile :version 1 :name name) csrf)
                            200 (catch clojure.lang.ExceptionInfo e (:status (ex-data e))))))
        a (edit "Synthetic Concurrent A")
        b (edit "Synthetic Concurrent B")]
    (deliver gate true)
    (is (= #{200 409} #{@a @b}))
    (is (= 409 (:status (call :put path (assoc profile :version 1)))))
    (let [current (get-in (call :get path) [:body :donor])
          input (assoc (select-keys current repository/profile-fields) :version (:version current))]
      (is (= 200 (:status (call :put path input))))
      (is (= 2 (get-in (call :get (str path "/history")) [:body :total])))
      (with-redefs [audit/record! (fn [& _] (throw (ex-info "Synthetic audit failure" {})))]
        (is (= 500 (:status (call :put path (assoc input :name "Synthetic Must Roll Back")))))
        (is (= 500 (:status (call :post "/api/donors" (assoc profile :name "Synthetic Must Not Exist"))))))
      (is (= current (get-in (call :get path) [:body :donor])))
      (is (= 1 (get-in (call :get "/api/donors") [:body :total])))
      (is (= 2 (get-in (call :get (str path "/history")) [:body :total]))))))

(deftest paginated-exact-payment-read-and-real-http
  (let [donor (create! profile)
        path (donor-path donor)
        ds (:ds *context*)
        id (UUID/fromString (:id donor))]
    (dotimes [_ 2]
      (repository/query ds ["INSERT INTO donations(id,donor_id,amount,currency,received_on,created_by) VALUES (?,?,?,'PLN',?,?)"
                            (UUID/randomUUID) id 9999999999999999.9999M (LocalDate/of 2026 1 2) (:actor *context*)]))
    (let [response (call :get (str path "?limit=1"))]
      (is (= 200 (:status response)))
      (is (= 2 (get-in response [:body :donations-total])))
      (is (= 1 (count (get-in response [:body :donations]))))
      (is (= "9999999999999999.9999" (get-in response [:body :donations 0 :amount])))
      (is (= "2026-01-02" (get-in response [:body :donations 0 :received-on]))))
    (let [port (fixture/free-port)
          running (system/start! {:environment :test :database (:settings fixture/*database*)
                                  :http {:host "127.0.0.1" :port port} :auth (:settings *context*)})]
      (try
        (let [request (-> (HttpRequest/newBuilder (URI/create (str "http://127.0.0.1:" port path)))
                          (.header "Cookie" (str "alma-session=" (:token *context*)))
                          (.header "Accept" "application/json") .GET .build)
              response (.send (HttpClient/newHttpClient) request (HttpResponse$BodyHandlers/ofString))]
          (is (= 200 (.statusCode response)))
          (is (= (:id donor) (get-in (muuntaja/decode "application/json" (.getBytes (.body response) "UTF-8")) [:donor :id]))))
        (finally (system/stop! running))))))

(defn donor-action [action profile input]
  (let [{:keys [ds token csrf]} *context*]
    (service/execute! ds token action (:id profile) input csrf)))

(defn merge-input [source target choices]
  {:target-id (:id target) :source-version (:version source) :target-version (:version target)
   :field-choices choices})

(deftest merge-archives-source-preserves-each-payment-and-records-lineage
  (let [source (create! (assoc profile :street "Synthetic Source Street"))
        target (create! (assoc profile :street "Synthetic Target Street"))
        {:keys [ds actor]} *context*
        source-id (UUID/fromString (:id source))
        target-id (UUID/fromString (:id target))
        payment-ids (vec (repeatedly 2 #(UUID/randomUUID)))]
    (doseq [payment payment-ids]
      (repository/query ds ["INSERT INTO donations(id,donor_id,amount,currency,received_on,created_by) VALUES (?,?,12.30,'PLN','2026-01-05',?)"
                            payment source-id actor]))
    (let [revision (catalog/version ds)
          before (repository/query ds ["SELECT id,amount,currency,received_on,created_by,created_at FROM donations ORDER BY id"])
          response (call :post (str (donor-path source) "/merge") (merge-input source target {:street "source"}))
          result (:body response)
          line (repository/one ds ["SELECT source_donor_id,target_donor_id FROM donor_merges"])
          source-audit (:events (donor-action :history source {}))
          target-audit (:events (donor-action :history target {}))]
      (is (= 200 (:status response)))
      (is (validation/valid? contract/merge-response result))
      (is (= 2 (:moved-donations result)))
      (is (= [false 2] ((juxt :is-active :version) (:source result))))
      (is (= ["Synthetic Source Street" 2] ((juxt :street :version) (:target result))))
      (is (= {:source-donor-id source-id :target-donor-id target-id} line))
      (is (= before (repository/query ds ["SELECT id,amount,currency,received_on,created_by,created_at FROM donations ORDER BY id"])))
      (is (= (set payment-ids) (set (map :donation-id (repository/query ds ["SELECT donation_id FROM donor_merge_payments"])))))
      (is (= #{[target-id 2]} (set (map (juxt :donor-id :version) (repository/query ds ["SELECT donor_id,version FROM donations"])))))
      (is (= [{:field "is-active" :before true :after false}] (:changes (first source-audit))))
      (is (= [{:field "street" :before "Synthetic Target Street" :after "Synthetic Source Street"}] (:changes (first target-audit))))
      (is (every? #(= "merge" (:action (first %))) [source-audit target-audit]))
      (is (= (str actor) (:actor-id (first source-audit))))
      (is (< revision (catalog/version ds)))
      (is (= [(:id target)] (mapv :id (:donors (donor-action :list nil {})))))
      (is (thrown? Exception (migratus/down (migrations/migration-config (:migrator fixture/*database*)) 202611290001))))))

(deftest archive-preserves-financial-attribution-and-rejects-stale-versions
  (let [source (create! profile)
        {:keys [ds actor]} *context*
        id (UUID/fromString (:id source))
        payment (UUID/randomUUID)]
    (repository/query ds ["INSERT INTO donations(id,donor_id,amount,currency,received_on,created_by) VALUES (?,?,12.30,'PLN','2026-01-05',?)"
                          payment id actor])
    (let [revision (catalog/version ds)
          result (donor-action :archive source {:version 1})]
      (is (= #{:donor} (set (keys result))))
      (is (= [false 2] ((juxt :is-active :version) (:donor result))))
      (is (= {:donor-id id :version 1} (repository/one ds ["SELECT donor_id,version FROM donations WHERE id=?" payment])))
      (is (= "archive" (:action (first (:events (donor-action :history source {}))))))
      (is (< revision (catalog/version ds)))
      (is (= "stale-donor" (try (donor-action :archive source {:version 1}) nil
                                (catch clojure.lang.ExceptionInfo e (:code (ex-data e)))))))))

(deftest merge-needs-explicit-choices-is-atomic-and-serializes-competing-requests
  (let [source (create! (assoc profile :name "Synthetic Source"))
        target (create! (assoc profile :name "Synthetic Target"))
        input (merge-input source target {:name "target"})
        ds (:ds *context*)
        status #(try (donor-action :merge source %) :ok
                     (catch clojure.lang.ExceptionInfo e (:code (ex-data e))))]
    (is (= "merge-field-choices" (status (assoc input :field-choices {}))))
    (is (= "same-donor" (status (assoc input :target-id (:id source)))))
    (is (= "stale-donor" (status (assoc input :target-version 3))))
    (let [revision (catalog/version ds)]
      (with-redefs [repository/move-payments! (fn [& _] (throw (ex-info "Synthetic transaction failure" {})))]
        (is (thrown? Exception (donor-action :merge source input))))
      (is (= revision (catalog/version ds)))
      (is (empty? (repository/query ds ["SELECT * FROM donor_merges"])))
      (is (= source (:donor (donor-action :detail source {})))))
    (let [gate (promise)
          first-request (future @gate (status input))
          second-request (future @gate (status input))]
      (deliver gate true)
      (is (= #{:ok "stale-donor"} #{(deref first-request 10000 :timeout)
                                    (deref second-request 10000 :timeout)})))))

(deftest management-routes-require-active-staff-and-session-bound-csrf
  (let [source (create! profile)
        target (create! profile)
        {:keys [ds actor csrf token settings]} *context*
        other (auth-http/signed-csrf (:csrf-secret settings))
        headers {"accept" "application/json" "content-type" "application/json" "origin" (:origin settings)
                 "x-csrf-token" csrf "cookie" (str "alma-session=" token "; alma-csrf=" csrf)}
        endpoints [[(str (donor-path source) "/archive") {:version 1}]
                   [(str (donor-path source) "/merge") (merge-input source target {})]]]
    (doseq [[endpoint input] endpoints]
      (is (= 401 (:status (call :post endpoint input {:headers (assoc headers "cookie" (str "alma-csrf=" csrf))}))))
      (is (= 403 (:status (call :post endpoint input {:headers (dissoc headers "x-csrf-token")}))))
      (is (= 403 (:status (call :post endpoint input {:headers (assoc headers "origin" "http://invalid.example")}))))
      (is (= 403 (:status (call :post endpoint input {:headers (assoc headers "x-csrf-token" other
                                                                      "cookie" (str "alma-session=" token "; alma-csrf=" other))})))))
    (repository/query ds ["INSERT INTO local_credentials(user_id,password_hash,password_change_required) VALUES (?,'synthetic-unused-hash',true)" actor])
    (doseq [[endpoint input] endpoints]
      (let [response (call :post endpoint input)]
        (is (= 403 (:status response)))
        (is (= "password-change-required" (get-in response [:body :code])))))
    (is (= 0 (:total (repository/one ds ["SELECT count(*) AS total FROM donor_merges"]))))
    (is (= 2 (:total (repository/one ds ["SELECT count(*) AS total FROM donors WHERE is_active"]))))))

(deftest management-routes-return-safe-errors-for-invalid-and-stale-requests
  (let [source (create! profile)
        target (create! profile)
        input (merge-input source target {})
        merge-path (str (donor-path source) "/merge")
        target-archive-path (str (donor-path target) "/archive")]
    (doseq [[endpoint request expected-status code]
            [[merge-path (assoc input :target-id (:id source)) 400 "same-donor"]
             [merge-path (assoc input :target-version 9) 409 "stale-donor"]
             [target-archive-path {:version "1"} 400 "validation"]]]
      (let [response (call :post endpoint request)]
        (is (= expected-status (:status response)))
        (is (= code (get-in response [:body :code])))
        (is (not (str/blank? (get-in response [:body :message]))))))
    (is (= 200 (:status (call :post target-archive-path {:version 1}))))
    (let [response (call :post merge-path (assoc input :target-version 2))]
      (is (= 409 (:status response)))
      (is (= {:code "archived-donor" :message "Wybrany profil jest zarchiwizowany."} (:body response))))))
