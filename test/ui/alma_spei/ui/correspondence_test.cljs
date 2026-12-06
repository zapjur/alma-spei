(ns alma-spei.ui.correspondence-test
  (:require [alma-spei.ui.donors.correspondence-events :as events]
            [alma-spei.ui.donors.correspondence-effects :as effects]
            [alma-spei.ui.donors.events :as donors]
            [cljs.test :refer-macros [deftest is async]]))

(def a {:id "00000000-0000-0000-0000-000000000001" :name "Synthetic A" :is-active true})
(def b {:id "00000000-0000-0000-0000-000000000002" :name "Synthetic B" :is-active true})
(def group {:id "00000000-0000-0000-0000-000000000003" :mailing-header "Synthetic group"
            :primary-donor-id (:id a) :member-ids [(:id a) (:id b)] :is-active true :version 3})

(defn card-db [data]
  {:donors (assoc donors/initial-state :detail {:id (:id a) :status :ready :profile a
                                                :correspondence {:status :ready :data data}})})

(deftest creation-requires-explicit-second-member-and-refreshes-after-save
  (let [db (events/start (card-db {:group nil :members []}) [])
        db (events/field db [:donors/group-field :header "Synthetic group"])]
    (is (= #{(:id a)} (set (keys (get-in db (conj events/dialog-path :selected))))))
    (is (= db (events/toggle db [:donors/group-toggle a])))
    (is (nil? (:donors/group-request (events/save db [:donors/group-save "csrf" false]))))
    (let [db (events/toggle db [:donors/group-toggle b])
          saving (events/save db [:donors/group-save "csrf" false])
          request (:donors/group-request saving)
          saved (events/saved-result (:db saving) [:donors/group-result (:id a) :create (:request-id request) {:data {:group group}} "csrf"])]
      (is (= :create (:op request)))
      (is (= #{(:id a) (:id b)} (set (get-in request [:input :member-ids]))))
      (is (= {:db (:db saving)} (events/save (:db saving) [:donors/group-save "csrf" false])))
      (is (= [[:dispatch [:donors/group-load "csrf"]] [:dispatch [:donors/card-retry :history]]] (:fx saved)))
      (is (nil? (get-in saved (into [:db] events/dialog-path)))))))

(deftest group-edit-conflict-and-uncertain-write-require-reload
  (let [db (events/start (card-db {:group group :members [a b]}) [])
        saving (events/save db [:donors/group-save "csrf" false])
        id (get-in saving [:donors/group-request :request-id])]
    (is (= 3 (get-in saving [:donors/group-request :input :version])))
    (doseq [error [:conflict :uncertain]]
      (let [out (events/saved-result (:db saving) [:donors/group-result (:id a) :update id {:error error} "csrf"])]
        (is (= :blocked (get-in out (into [:db] (conj events/dialog-path :status)))))
        (is (nil? (:donors/group-request (events/save (:db out) [:donors/group-save "csrf" false]))))
        (let [closed (events/cancel (:db out) [])]
          (is (= :error (get-in closed (conj events/path :status))))
          (is (= closed (events/start closed []))))))))

(deftest suggestion-continuation-and-stale-replies
  (let [db (events/start (card-db {:group nil :members []}) [])
        first-request (events/suggestions db [:donors/group-suggestions "csrf" false])
        id (get-in first-request [:donors/group-request :request-id])
        cursor (:id b)
        result (events/saved-result (:db first-request) [:donors/group-result (:id a) :suggestions id {:data {:donors [] :next-cursor cursor}} "csrf"])
        more (events/suggestions (:db result) [:donors/group-suggestions "csrf" true])]
    (is (= cursor (get-in more [:donors/group-request :cursor])))
    (is (= {:db (:db more)} (events/saved-result (:db more) [:donors/group-result (:id a) :suggestions id {:data {:donors [b] :next-cursor nil}} "csrf"])))
    (let [closed (events/cancel (:db more) [])]
      (is (= {:db closed} (events/saved-result closed [:donors/group-result (:id a) :suggestions (get-in more [:donors/group-request :request-id]) {:data {:donors [b]}} "csrf"]))))))

(deftest removing-primary-requires-a-new-choice-or-dissolution
  (let [db (events/start (card-db {:group group :members [a b]}) [])
        removed (events/toggle db [:donors/group-toggle a])
        dissolve (events/save removed [:donors/group-save "csrf" true])]
    (is (= "" (get-in removed (conj events/dialog-path :primary))))
    (is (nil? (:donors/group-request (events/save removed [:donors/group-save "csrf" false]))))
    (is (= :dissolve (get-in dissolve [:donors/group-request :op])))
    (is (= {:version 3} (get-in dissolve [:donors/group-request :input])))))

(deftest suggestion-read-sends-csrf-and-retains-empty-page-cursor
  (async done
         (effects/request!
          (fn [url options]
            (is (.includes url "/household-suggestions?limit=25"))
            (is (= "GET" (.-method options)))
            (is (= "synthetic-csrf" (aget (.-headers options) "X-CSRF-Token")))
            (js/Promise.resolve #js {:ok true :status 200 :json #(js/Promise.resolve (clj->js {:donors [] :next-cursor (:id b)}))}))
          (fn [event]
            (is (= [:donors/group-result (:id a) :suggestions 9 {:data {:donors [] :next-cursor (:id b)}} "synthetic-csrf"] event))
            (done))
          {:op :suggestions :donor-id (:id a) :request-id 9 :csrf "synthetic-csrf"})))

(deftest unknown-write-outcome-is-not-retried
  (async done
         (let [calls (atom 0)]
           (effects/request!
            (fn [_ _] (swap! calls inc) (js/Promise.reject (js/Error. "Synthetic failure")))
            (fn [event] (is (= 1 @calls)) (is (= :uncertain (get-in event [4 :error]))) (done))
            {:op :update :donor-id (:id a) :group-id (:id group) :request-id 3 :csrf "csrf" :input {:version 3}}))))
