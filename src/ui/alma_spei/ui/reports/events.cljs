(ns alma-spei.ui.reports.events
  (:require [alma-spei.common.contracts.reports :as contract]
            [alma-spei.common.validation :as validation]
            [alma-spei.ui.reports.effects]
            [clojure.string :as str]
            [re-frame.core :as rf]))

(defn filters [{:keys [from to grain donor-status minimum]}]
  (let [amount (str/replace (str/trim (or minimum "")) "," ".")]
    (cond-> {:period {:kind "date-range" :from from :to to}
             :grain grain :donor-status donor-status}
      (seq amount) (assoc :minimum-amount amount))))

(defn downloadable? [bank draft]
  (and (:data bank) (= (filters draft) (get-in bank [:criteria :filters]))))

(defn eligible-batches [batches]
  (filterv #(and (#{"review" "committed"} (:state %))
                 (#{"tax" "master"} (:source-type %))) batches))

(defn evidence-criteria [batch kind year-text]
  (let [year-text (str/trim (or year-text ""))
        year-query (when (= kind "tax-evidence") (not-empty year-text))]
    (cond-> {:batch-id (:id batch) :kind kind}
      year-query (assoc :tax-year (if (re-matches #"[0-9]{1,4}" year-query)
                                    (js/parseInt year-query 10) year-query)))))

(defn start [db [_ slot criteria]]
  (let [id (gensym "report-")]
    {:db (assoc-in db [:reports slot] {:id id :status :loading :criteria (dissoc criteria :csrf)})
     :reports/request (assoc criteria :id id :slot slot)}))

(defn load-bank [{:keys [db]} [_ draft offset]]
  (let [input (filters draft)
        errors (contract/errors contract/bank-filters input)]
    (if (seq errors)
      {:db (assoc-in db [:reports :bank] {:error :validation :errors errors})}
      (start db [nil :bank {:filters input :offset offset}]))))

(defn load-evidence [{:keys [db]} [_ criteria offset]]
  (if (validation/valid? contract/evidence-query (dissoc criteria :batch-id))
    (start db [nil :evidence (assoc criteria :offset offset)])
    {:db (assoc-in db [:reports :evidence] {:error :validation})}))

(defn download [{:keys [db]} [_ draft format csrf]]
  (let [bank (get-in db [:reports :bank])]
    (when (and (downloadable? bank draft) (not= :loading (get-in db [:reports :download :status])))
      (start db [nil :download {:filters (get-in bank [:criteria :filters]) :format format :csrf csrf}]))))

(defn loaded [{:keys [db]} [_ slot id {:keys [data error blob]}]]
  (let [request (get-in db [:reports slot])]
    (when (= id (:id request))
      (cond-> {:db (cond-> (assoc-in db [:reports slot] {:data data :error error :criteria (:criteria request)
                                                         :status (if error :error :ready)})
                     (= :unauthenticated error) (assoc :reports {:session-error :unauthenticated}))}
        blob (assoc :reports/save-download {:blob blob :format (get-in request [:criteria :format])})))))

(rf/reg-event-fx :reports/bank load-bank)
(rf/reg-event-fx :reports/batches (fn [{:keys [db]} [_ offset]] (start db [nil :batches {:offset offset}])))
(rf/reg-event-fx :reports/evidence load-evidence)
(rf/reg-event-fx :reports/download download)
(rf/reg-event-fx :reports/loaded loaded)
(rf/reg-event-fx :reports/close (fn [{:keys [db]} _] {:db (dissoc db :reports) :reports/abort true}))
(rf/reg-sub :reports/state (fn [db _] (:reports db)))
