(ns alma-spei.ui.donors.correspondence-events
  (:require [alma-spei.common.contracts.correspondence :as contract]
            [alma-spei.common.validation :as validation]
            [alma-spei.ui.donors.correspondence-effects]
            [alma-spei.ui.donors.events :as donors]
            [re-frame.core :as rf]))

(def path [:donors :detail :correspondence])
(def dialog-path (conj path :dialog))

(defn request [db op csrf extra]
  (let [id (inc (get db :donors-sequence 0))
        donor-id (get-in db [:donors :detail :id])]
    {:db (-> db (assoc :donors-sequence id)
             (assoc-in (conj path :requests op) id))
     :donors/group-request (merge {:op op :donor-id donor-id :request-id id :csrf csrf} extra)}))

(defn load-group [db [_ csrf]]
  (if (and csrf (get-in db [:donors :detail :id]) (not= :saving (get-in db (conj dialog-path :status))))
    (let [r (request db :load csrf {})]
      (update r :db #(-> % (assoc-in (conj path :status) :loading) (assoc-in (conj path :error) nil))))
    {:db db}))

(defn start [db _]
  (let [card (get-in db [:donors :detail]) state (:correspondence card)
        group (get-in state [:data :group]) members (get-in state [:data :members])]
    (if (and (= :ready (:status state)) (get-in card [:profile :is-active])
             (not (:editing? card)) (not (:management card)) (not (:dialog state)))
      (assoc-in db dialog-path {:status :idle :group group :header (or (:mailing-header group) "")
                                :anchor-id (:id card)
                                :primary (or (:primary-donor-id group) (:id card))
                                :selected (into {} (map (juxt :id identity) (or (seq members) [(:profile card)])))
                                :suggestions {:status :idle :rows [] :next-cursor nil}
                                :search {:status :idle}})
      db)))

(defn cancel [db _]
  (if (and (get-in db dialog-path) (not= :saving (get-in db (conj dialog-path :status))))
    (cond-> (-> db (update-in path dissoc :dialog) (update-in (conj path :requests) dissoc :suggestions))
      (= :blocked (get-in db (conj dialog-path :status))) (assoc-in (conj path :status) :error))
    db))

(defn field [db [_ field value]]
  (if (and (= :idle (get-in db (conj dialog-path :status))) (#{:header :primary} field) (string? value))
    (assoc-in db (conj dialog-path field) value) db))

(defn toggle [db [_ donor]]
  (let [dialog (get-in db dialog-path) id (:id donor) selected (:selected dialog)]
    (if (and (= :idle (:status dialog)) id (:is-active donor)
             (not (and (nil? (:group dialog)) (= id (:anchor-id dialog)))))
      (if (contains? selected id)
        (cond-> (update-in db (conj dialog-path :selected) dissoc id)
          (= id (:primary dialog)) (assoc-in (conj dialog-path :primary) ""))
        (assoc-in db (conj dialog-path :selected id) donor))
      db)))

(defn suggestions [db [_ csrf more?]]
  (let [dialog (get-in db dialog-path) state (:suggestions dialog)]
    (if (and csrf (= :idle (:status dialog)) (not= :loading (:status state))
             (or (not more?) (:next-cursor state)))
      (let [r (request db :suggestions csrf {:cursor (when more? (:next-cursor state))})]
        (update r :db #(assoc-in % (conj dialog-path :suggestions)
                                 (assoc state :status :loading :append? more? :error nil))))
      {:db db})))

(defn search [db [_ term offset]]
  (let [dialog (get-in db dialog-path)]
    (if (and (= :idle (:status dialog)) (string? term) (<= (count term) 200) (int? offset) (not (neg? offset)))
      (let [id (inc (get db :donors-sequence 0))
            query (assoc (:query donors/initial-state) :search term :offset offset :limit 10 :status "active")]
        {:db (-> db (assoc :donors-sequence id) (assoc-in (conj dialog-path :search) {:status :loading :request-id id :query query}))
         :donors/request {:request-id id :query query :result-event :donors/group-search-result}})
      {:db db})))

(defn search-result [db [_ id {:keys [data error]}]]
  (let [slot (conj dialog-path :search)]
    (cond
      (not= id (get-in db (conj slot :request-id))) {:db db}
      (#{:unauthenticated :forbidden} error) {:db (donors/session-failure db error)}
      error {:db (assoc-in db (conj slot :status) :error)}
      :else {:db (update-in db slot assoc :status :ready :result data)})))

(defn payload [dialog]
  {:mailing-header (:header dialog) :primary-donor-id (:primary dialog) :member-ids (vec (sort (keys (:selected dialog))))})

(defn save [db [_ csrf dissolve?]]
  (let [dialog (get-in db dialog-path) group (:group dialog) body (payload dialog)
        op (cond dissolve? :dissolve group :update :else :create)
        input (case op :dissolve {:version (:version group)} :update (assoc body :version (:version group)) body)
        valid? (case op :dissolve (and group (validation/valid? contract/version-input input))
                     :update (validation/valid? contract/update-input input)
                     (validation/valid? contract/group-input input))]
    (if (and csrf (= :idle (:status dialog)) valid?)
      (let [r (request db op csrf {:group-id (:id group) :input input})]
        (update r :db #(-> % (assoc-in (conj dialog-path :status) :saving)
                           (assoc-in (conj dialog-path :error) nil)
                           (assoc-in [:donors :detail :save-status] :saving))))
      {:db db})))

(defn result [db [_ donor-id op id {:keys [data error]}]]
  (let [state (get-in db path) dialog (:dialog state)]
    (cond
      (or (not= donor-id (get-in db [:donors :detail :id])) (not= id (get-in state [:requests op]))) {:db db}
      (#{:unauthenticated :forbidden} error) {:db (donors/session-failure db error)}
      (= op :load) {:db (-> db (update-in path assoc :status (if error :error :ready) :error error :data data)
                            (update-in path dissoc :dialog))}
      (= op :suggestions)
      (if-not dialog {:db db}
              {:db (update-in db (conj dialog-path :suggestions)
                              (fn [s] (if error (assoc s :status :error :error error)
                                          (assoc s :status :ready :error nil :next-cursor (:next-cursor data)
                                                 :rows (vec (concat (when (:append? s) (:rows s)) (:donors data)))))))})
      error {:db (-> db (assoc-in [:donors :detail :save-status] :idle)
                     (update-in dialog-path assoc :error error :status (if (#{:uncertain :conflict :not-found} error) :blocked :idle)))}
      :else {:db (-> db (assoc-in [:donors :detail :save-status] :idle)
                     (update-in path dissoc :dialog)
                     (assoc-in (conj path :notice) "Zapisano zmiany grupy korespondencyjnej.")
                     (assoc-in (conj path :status) :loading))})))

;; CSRF stays out of app-db; the effect returns it only with the completion event.
(defn saved-result [db [_ donor-id op id payload csrf]]
  (let [out (result db [nil donor-id op id payload])]
    (if (and (#{:create :update :dissolve} op) (:data payload)
             (= id (get-in db (conj path :requests op))) (= donor-id (get-in db [:donors :detail :id])))
      (assoc out :fx [[:dispatch [:donors/group-load csrf]] [:dispatch [:donors/card-retry :history]]])
      out)))

(rf/reg-event-db :donors/group-open start)
(rf/reg-event-db :donors/group-cancel cancel)
(rf/reg-event-db :donors/group-field field)
(rf/reg-event-db :donors/group-toggle toggle)
(doseq [[event handler] [[:donors/group-load load-group] [:donors/group-suggestions suggestions]
                         [:donors/group-search search] [:donors/group-search-result search-result]
                         [:donors/group-save save] [:donors/group-result saved-result]]]
  (rf/reg-event-fx event (donors/with-db handler)))
