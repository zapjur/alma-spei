(ns alma-spei.ui.mailings.events
  (:require [alma-spei.common.contracts.mailings :as contract]
            [alma-spei.common.validation :as validation]
            [alma-spei.ui.mailings.effects]
            [clojure.string :as str]
            [re-frame.core :as rf]))

(defn filters [draft]
  (into {}
        (keep (fn [[key value]]
                (when-let [value (not-empty (str/trim (or value "")))]
                  [key (if (re-matches #"[0-9]{1,4}" value) (js/parseInt value 10) value)])))
        (select-keys draft [:bank-year :tax-year])))

(defn downloadable? [preview draft]
  (and (:data preview) (not (:stale? preview)) (= (filters draft) (get-in preview [:data :filters]))))

(defn- start [db slot request state]
  (let [id (gensym "mailing-")]
    {:db (assoc-in db [:mailings slot] (assoc state :id id :status :loading))
     :mailings/request (assoc request :id id :slot slot)}))

(defn load-history [db offset]
  (start db :history {:offset offset} {:offset offset :data (get-in db [:mailings :history :data])}))

(defn load-preview [{:keys [db]} [_ draft offset]]
  (when-not (= :loading (get-in db [:mailings :export :status]))
    (let [filters (filters draft)
          errors (contract/errors contract/filters filters)]
      (if (seq errors)
        {:db (assoc-in db [:mailings :preview] {:error :validation :errors errors})}
        (start (update db :mailings dissoc :export) :preview {:filters filters :offset offset} {:offset offset})))))

(defn download [{:keys [db]} [_ draft format csrf]]
  (let [preview (get-in db [:mailings :preview])
        input (assoc (select-keys (:data preview) [:filters :preview-token]) :format format)]
    (when (and (downloadable? preview draft)
               (validation/valid? contract/export-request input)
               (not= :loading (get-in db [:mailings :export :status])))
      (start db :export {:input input :csrf csrf} {:format format}))))

(defn loaded [{:keys [db]} [_ slot id {:keys [data error blob]}]]
  (let [active (get-in db [:mailings slot])]
    (when (= id (:id active))
      (let [db (assoc-in db [:mailings slot] (assoc (dissoc active :id) :status (if error :error :ready)
                                                    :data (or data (:data active)) :error error))]
        (cond
          (= :unauthenticated error) {:db (assoc db :mailings {:session-error :unauthenticated})}
          (and (= slot :export) (= :stale error)) {:db (assoc-in db [:mailings :preview :stale?] true)}
          blob (let [{:keys [db] :mailings/keys [request]} (load-history db 0)]
                 {:db db
                  :fx [[:mailings/save-download {:blob blob :format (:format active)}]
                       [:mailings/request request]]})
          :else {:db db})))))

(rf/reg-event-fx :mailings/preview load-preview)
(rf/reg-event-fx :mailings/history (fn [{:keys [db]} [_ offset]] (load-history db offset)))
(rf/reg-event-fx :mailings/download download)
(rf/reg-event-fx :mailings/loaded loaded)
(rf/reg-event-fx :mailings/close (fn [{:keys [db]} _] {:db (dissoc db :mailings) :mailings/abort true}))
(rf/reg-sub :mailings/state (fn [db _] (:mailings db)))
