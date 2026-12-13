(ns alma-spei.ui.mailings-test
  (:require [alma-spei.ui.auth.views :as auth]
            [alma-spei.ui.mailings.effects :as effects]
            [alma-spei.ui.mailings.events :as events]
            [cljs.test :refer-macros [async deftest is]]))

(def draft {:bank-year " 2026 " :tax-year ""})
(def preview-token "1797216000.AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA")

(defn- ready-db []
  (let [started (events/load-preview {:db {}} [:mailings/preview draft 0])]
    (:db (events/loaded {:db (:db started)}
                        [:mailings/loaded :preview (get-in started [:mailings/request :id])
                         {:data {:filters {:bank-year 2026} :preview-token preview-token}}]))))

(deftest preview-uses-numeric-years-and-downloads-only-current-filters
  (let [preview (events/load-preview {:db {}} [:mailings/preview draft 25])
        url (js/URL. (effects/request-url (:mailings/request preview)) "http://localhost")
        db (ready-db)
        changed (assoc draft :tax-year "2025")
        download (events/download {:db db} [:mailings/download draft "xlsx" "synthetic-token"])]
    (is (= "/api/mailings/preview" (.-pathname url)))
    (is (= "25" (.get (.-searchParams url) "offset")))
    (is (= "2026" (.get (.-searchParams url) "bank-year")))
    (is (nil? (.get (.-searchParams url) "tax-year")))
    (is (events/downloadable? (get-in db [:mailings :preview]) draft))
    (is (not (events/downloadable? (get-in db [:mailings :preview]) changed)))
    (is (= {:filters {:bank-year 2026} :preview-token preview-token :format "xlsx"}
           (get-in download [:mailings/request :input])))
    (is (nil? (events/download {:db (:db download)} [:mailings/download draft "csv" "token"])))
    (is (nil? (events/load-preview {:db (:db download)} [:mailings/preview changed 0])))
    (is (= :validation (get-in (events/load-preview {:db db} [:mailings/preview {:bank-year "0000"} 0])
                               [:db :mailings :preview :error])))))

(deftest successful-download-refreshes-history-and-stale-preview-disables-export
  (let [started (events/download {:db (ready-db)} [:mailings/download draft "csv" "token"])
        id (get-in started [:mailings/request :id])
        blob (js/Blob. #js ["synthetic"])
        success (events/loaded {:db (:db started)} [:mailings/loaded :export id {:blob blob}])
        stale (events/loaded {:db (:db started)} [:mailings/loaded :export id {:error :stale}])
        uncertain (events/loaded {:db (:db started)} [:mailings/loaded :export id {:error :uncertain}])]
    (is (= [:mailings/save-download {:blob blob :format "csv"}] (first (:fx success))))
    (is (= :history (get-in success [:fx 1 1 :slot])))
    (is (= 0 (get-in success [:fx 1 1 :offset])))
    (is (= :loading (get-in success [:db :mailings :history :status])))
    (is (not (events/downloadable? (get-in stale [:db :mailings :preview]) draft)))
    (is (= :uncertain (get-in uncertain [:db :mailings :export :error])))
    (is (nil? (:fx uncertain)))
    (is (nil? (events/loaded {:db {}} [:mailings/loaded :export id {:blob blob}])))
    (is (auth/lost-session? (:db (events/loaded {:db (:db started)} [:mailings/loaded :export id {:error :unauthenticated}]))))
    (is (= :mailings (:screen (auth/route-state {} "#mailings"))))
    (is (= :mailings (:screen (auth/result-state {:accepted-hash "#mailings"} :login {:user {:id "synthetic"}}))))))

(deftest download-posts-preview-token-with-csrf
  (async done
         (let [input {:format "csv" :filters {:bank-year 2026} :preview-token preview-token}]
           (effects/request!
            (fn [url options]
              (is (= "/api/mailings/export" url))
              (is (= "POST" (.-method options)))
              (is (= "synthetic-token" (aget (.-headers options) "X-CSRF-Token")))
              (is (= input (js->clj (js/JSON.parse (.-body options)) :keywordize-keys true)))
              (js/Promise.resolve #js {:ok false :status 409}))
            (fn [response]
              (is (= [:mailings/loaded :export "test" {:error :stale}] response))
              (done))
            {:slot :export :id "test" :csrf "synthetic-token" :input input}))))
