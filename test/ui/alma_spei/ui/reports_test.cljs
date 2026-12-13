(ns alma-spei.ui.reports-test
  (:require [alma-spei.ui.auth.views :as auth]
            [alma-spei.ui.reports.effects :as effects]
            [alma-spei.ui.reports.events :as events]
            [cljs.test :refer-macros [async deftest is]]))

(def draft {:from "2026-01-01" :to "2026-01-31" :grain "month" :minimum " 12,3450 " :donor-status "active"})
(def report {:payments [] :totals [] :total-payments 0})

(deftest applied-report-controls-pagination-and-download
  (let [request (events/load-bank {:db {}} [:reports/bank draft 25])
        id (get-in request [:reports/request :id])
        db (:db (events/loaded {:db (:db request)} [:reports/loaded :bank id {:data report}]))
        changed (assoc draft :donor-status "archived")
        export (events/download {:db db} [:reports/download draft "xlsx" "synthetic-token"])
        url (js/URL. (effects/request-url (:reports/request request)) "http://localhost")
        params (.-searchParams url)]
    (is (= "/api/reports/bank" (.-pathname url)))
    (is (= "25" (.get params "offset")))
    (is (= "12.3450" (.get params "minimum-amount")))
    (is (= "2026-01-01" (.get params "from")))
    (is (events/downloadable? (get-in db [:reports :bank]) draft))
    (is (not (events/downloadable? (get-in db [:reports :bank]) changed)))
    (is (= (events/filters draft) (get-in export [:reports/request :filters])))
    (is (= "xlsx" (get-in export [:reports/request :format])))
    (is (nil? (events/download {:db db} [:reports/download changed "csv" "token"])))
    (is (nil? (events/download {:db (:db export)} [:reports/download draft "csv" "token"])))
    (is (= :validation (get-in (events/load-bank {:db db} [:reports/bank (assoc draft :minimum "12,3,4") 0])
                               [:db :reports :bank :error])))))

(deftest stale-replies-and-session-loss
  (let [request (events/load-bank {:db {}} [:reports/bank draft 0])
        id (get-in request [:reports/request :id])]
    (is (nil? (events/loaded {:db (:db request)} [:reports/loaded :bank (gensym) {:data report}])))
    (is (nil? (events/loaded {:db {}} [:reports/loaded :bank id {:data report}])))
    (is (auth/lost-session? (:db (events/loaded {:db (:db request)} [:reports/loaded :bank id {:error :unauthenticated}]))))
    (is (= :reports (:screen (auth/route-state {} "#reports"))))
    (is (= :reports (:screen (auth/result-state {:accepted-hash "#reports"} :login {:user {:id "synthetic"}}))))))

(deftest only-eligible-source-batches-and-explicit-tax-year
  (let [tax {:id "tax" :source-type "tax" :state "review"}
        master {:id "master" :source-type "master" :state "review"}
        choices (events/eligible-batches [tax master (assoc tax :state "cancelled") (assoc tax :source-type "bank")])]
    (is (= [tax master] choices))
    (is (= {:batch-id "tax" :kind "tax-evidence" :tax-year 2025}
           (events/evidence-criteria tax "tax-evidence" "2025")))
    (is (= {:batch-id "tax" :kind "tax-source"}
           (events/evidence-criteria tax "tax-source" "2025")))
    (is (= :validation (get-in (events/load-evidence {:db {}} [:reports/evidence (events/evidence-criteria tax "tax-evidence" "0000") 0])
                               [:db :reports :evidence :error])))))

(deftest download-posts-the-applied-filters
  (async done
         (let [blob (js/Blob. #js ["synthetic"])
               filters (events/filters draft)]
           (effects/request!
            (fn [url options]
              (is (= "/api/reports/bank/export" url))
              (is (= "POST" (.-method options)))
              (is (= "synthetic-token" (aget (.-headers options) "X-CSRF-Token")))
              (is (= {:format "csv" :filters filters} (js->clj (js/JSON.parse (.-body options)) :keywordize-keys true)))
              (js/Promise.resolve #js {:ok true :headers #js {:get (fn [_] "text/csv; charset=utf-8")}
                                       :blob #(js/Promise.resolve blob)}))
            (fn [result]
              (is (= [:reports/loaded :download "test" {:blob blob}] result))
              (done))
            {:slot :download :id "test" :csrf "synthetic-token" :format "csv" :filters filters}))))
