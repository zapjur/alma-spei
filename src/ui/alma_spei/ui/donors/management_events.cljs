(ns alma-spei.ui.donors.management-events
  (:require [alma-spei.ui.donors.detail-events :as detail]
            [alma-spei.ui.donors.events :as list-events]
            [alma-spei.ui.donors.location]
            [re-frame.core :as rf]))

(def path [:donors :detail :management])

(defn open [db [_ kind]]
  (let [card (get-in db [:donors :detail])]
    (if (and (#{:archive :merge} kind) (= :ready (:status card)) (get-in card [:profile :is-active])
             (not (:editing? card)) (not (:management card)) (not= :saving (:save-status card)))
      (assoc-in db path {:kind kind :status :idle})
      db)))

(defn cancel [db _]
  (if (and (get-in db path) (not= :saving (get-in db (conj path :status))))
    (update-in db [:donors :detail] dissoc :management)
    db))

(defn search [db [_ search-term offset]]
  (let [dialog (get-in db path)]
    (if (and (= :merge (:kind dialog)) (= :idle (:status dialog)) (string? search-term)
             (<= (count search-term) 200) (int? offset) (not (neg? offset)))
      (let [request-id (inc (get db :donors-sequence 0))
            query (assoc (:query list-events/initial-state) :search search-term :offset offset :limit 10)]
        {:db (-> db (assoc :donors-sequence request-id)
                 (update-in path dissoc :target :choices)
                 (assoc-in (conj path :search) {:request-id request-id :status :loading :query query}))
         :donors/request {:request-id request-id :query query :result-event :donors/management-found}})
      {:db db})))

(defn found [db [_ request-id {:keys [data error]}]]
  (let [slot (conj path :search)]
    (cond
      (not= request-id (get-in db (conj slot :request-id))) {:db db}
      (#{:unauthenticated :forbidden} error) {:db (list-events/session-failure db error)}
      error {:db (update-in db slot assoc :status :error)}
      :else {:db (update-in db slot assoc :status :ready :result data)})))

(defn differences [source target]
  (filterv #(not= (get source %) (get target %)) detail/editable-fields))

(defn select-target [db [_ id]]
  (let [card (get-in db [:donors :detail])
        dialog (:management card)
        target (some #(when (and (= id (:id %)) (:is-active %)) %) (get-in dialog [:search :result :donors]))]
    (if (and (= :merge (:kind dialog)) (= :idle (:status dialog)) target (not= id (:id card)))
      (update-in db path assoc :target target :choices {})
      db)))

(defn choose-field [db [_ field value]]
  (let [{:keys [profile management]} (get-in db [:donors :detail])]
    (if (and (= :idle (:status management)) (#{"source" "target"} value)
             (:target management) (some #{field} (differences profile (:target management))))
      (assoc-in db (into path [:choices field]) value)
      db)))

(defn input [card]
  (let [{:keys [kind target choices]} (:management card)
        profile (:profile card)]
    (case kind
      :archive {:version (:version profile)}
      :merge (when (and target (= (set (differences profile target)) (set (keys choices))))
               {:target-id (:id target) :source-version (:version profile)
                :target-version (:version target) :field-choices (or choices {})})
      nil)))

(defn save [db [_ csrf]]
  (let [card (get-in db [:donors :detail])
        {:keys [kind status]} (:management card)
        body (input card)]
    (if (and (= :idle status) body csrf (get-in card [:profile :is-active]))
      (let [request-id (inc (get db :donors-sequence 0))]
        {:db (-> db (assoc :donors-sequence request-id)
                 (update-in path assoc :request-id request-id :status :saving :error nil)
                 (assoc-in [:donors :detail :save-status] :saving))
         :donors/card-request {:kind kind :id (:id card) :request-id request-id :input body :csrf csrf}})
      {:db db})))

(defn saved [db [_ request-id {:keys [data error]}]]
  (let [{:keys [kind] :as dialog} (get-in db path)]
    (cond
      (not= request-id (:request-id dialog)) {:db db}
      (#{:unauthenticated :forbidden} error) {:db (list-events/session-failure db error)}
      error {:db (-> db (assoc-in [:donors :detail :save-status] :idle)
                     (update-in path assoc :error error :status (if (#{:conflict :uncertain :not-found} error) :blocked :idle)))}
      :else (if (= :merge kind)
              (let [id (get-in data [:target :id])]
                (update (detail/refresh-after-save db id :merged) :fx conj [:donors/replace-location id]))
              (detail/refresh-after-save db (get-in data [:donor :id]) :archived)))))

(rf/reg-event-db :donors/management-open open)
(rf/reg-event-db :donors/management-cancel cancel)
(rf/reg-event-db :donors/management-select select-target)
(rf/reg-event-db :donors/management-choice choose-field)
(rf/reg-event-fx :donors/management-search (list-events/with-db search))
(rf/reg-event-fx :donors/management-found (list-events/with-db found))
(rf/reg-event-fx :donors/management-save (list-events/with-db save))
(rf/reg-event-fx :donors/management-saved (list-events/with-db saved))
