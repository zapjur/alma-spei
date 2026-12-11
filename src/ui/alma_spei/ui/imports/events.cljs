(ns alma-spei.ui.imports.events
  (:require [alma-spei.common.contracts.imports :as contract]
            [alma-spei.common.contracts.reconciliation :as reconciliation]
            [alma-spei.common.validation :as validation]
            [clojure.string :as str]
            [re-frame.core :as rf]))

(def maximum-file-size (* 5 1024 1024))
(def initial-state {:status :idle :source "bank" :separator "" :file nil :rows [] :offset 0 :limit 25 :total 0})
(defn active? [state] (#{:uploading :loading} (:status state)))
(defn file-error [{:keys [name size]}]
  (cond
    (not (validation/valid? contract/filename name)) :filename
    (not (re-find #"(?i)\.(csv|xlsx)$" name)) :file-type
    (not (and (number? size) (<= 1 size maximum-file-size))) :file-size))
(defn csv? [file] (str/ends-with? (str/lower-case (or (:name file) "")) ".csv"))
(defn selectable? [state]
  (and (:file state) (not (file-error (:file state)))
       (or (not (csv? (:file state))) (contains? #{"," ";"} (:separator state)))))
(defn next-id [db] (inc (get db :imports-sequence 0)))
(defn open [db [_ batch]]
  (-> db (assoc :imports (cond-> (assoc initial-state :form-key (next-id db))
                           (and batch (or (= "cancelled" (:state batch))
                                          (and (= "bank" (:source-type batch)) (= "undone" (:state batch)))))
                           (assoc :status :retry-ready :batch batch :source (:source-type batch))))
      (assoc :imports-sequence (next-id db))))
(defn close [db _] {:db (-> db (dissoc :imports) (assoc :imports-sequence (next-id db))) :imports/abort nil})
(defn choose-file [db [_ file]]
  (if (and (:imports db) (not (active? (:imports db))))
    (update db :imports assoc :file (when file (select-keys file [:name :size])) :error (when file (file-error file)) :columns nil) db))
(defn choose-source [db [_ source]]
  (let [state (:imports db)]
    (if (and (or (#{:idle :error :failed} (:status state))
                 (and (= :retry-ready (:status state)) (= "cancelled" (get-in state [:batch :state]))))
             (validation/valid? contract/source source))
      (assoc-in db [:imports :source] source)
      db)))
(defn separator [db [_ value]]
  (if (and (:imports db) (not (active? (:imports db))) (contains? #{"" "," ";"} value))
    (assoc-in db [:imports :separator] value) db))
(defn retry-available? [{:keys [source status batch]}]
  (and (or (= source (:source-type batch)) (= "cancelled" (:state batch)))
       (or (and (= :failed status) (= "failed" (:state batch)))
           (and (= :retry-ready status) (#{"undone" "cancelled"} (:state batch))))))

(defn start [db [_ file csrf retry? confirmed? policy]]
  (let [{:keys [batch source status] :as state} (:imports db)
        policy (when (= "bank" source) policy)
        can-start? (if retry?
                     (and confirmed? (retry-available? state))
                     (or (= :failed status) (and (#{:idle :error} status) (nil? batch))))]
    (if (and can-start? (selectable? state) file csrf
             (or (nil? policy) (validation/valid? reconciliation/input-policy policy)))
      (let [id (next-id db)]
        {:db (-> db (assoc :imports-sequence id)
                 (update :imports #(cond-> (assoc % :status :uploading :request-id id :error nil :columns nil :progress nil
                                                  :sent? false :rows [] :policy policy :automation-csrf csrf)
                                     (not retry?) (dissoc :batch :batch-id))))
         :imports/upload (cond-> {:request-id id :file file :csrf csrf :separator (:separator state) :source source}
                           policy (assoc :currency (:currency policy))
                           retry? (assoc :retry {:id (:id batch) :version (:version batch)}))})
      {:db db})))
(defn progress [db [_ id percent sent?]]
  (if (and (= id (get-in db [:imports :request-id])) (= :uploading (get-in db [:imports :status])))
    (update db :imports assoc :progress percent :sent? sent?) db))
(defn purge [db error]
  (-> db (dissoc :review :reconciliation-intent) (assoc :execution {:session-error error})
      (assoc :imports (assoc initial-state :status :session-error :error error))
      (assoc :imports-sequence (next-id db))))
(defn purge-result [db error]
  {:db (purge db error) :imports/abort nil :review/abort nil :decision/abort nil :execution/abort nil})
(defn finished [db [_ id {:keys [data error batch batch-id columns]}]]
  (if (not= id (get-in db [:imports :request-id]))
    {:db db}
    (cond
      (#{:unauthenticated :forbidden} error) (purge-result db error)
      data (cond-> {:db (update db :imports #(-> % (assoc :status :ready :batch (:batch data) :rows (:rows data)
                                                          :total (:total data) :offset (:offset data) :limit (:limit data)
                                                          :skipped-empty-rows (:skipped-empty-rows data) :file nil :error nil)
                                                 (dissoc :request-id :batch-id :progress :sent? :automation-csrf)))}
             (and (= "bank" (get-in data [:batch :source-type])) (get-in db [:imports :policy]))
             (assoc :imports/reconcile {:batch-id (get-in data [:batch :id]) :policy (get-in db [:imports :policy]) :csrf (get-in db [:imports :automation-csrf])}))
      :else {:db (update db :imports
                         #(cond-> (assoc % :error error :columns columns :rows [] :status (cond
                                                                                            batch :failed
                                                                                            (or batch-id (= error :uncertain)) :uncertain
                                                                                            :else (case (get-in % [:batch :state])
                                                                                                    "undone" :retry-ready
                                                                                                    "failed" :failed
                                                                                                    :error)))
                            batch (assoc :batch batch :source (:source-type batch) :file nil)
                            batch-id (assoc :batch-id batch-id)))})))

(defn load-page [db offset]
  (let [state (:imports db) id (next-id db) batch-id (or (:batch-id state) (get-in state [:batch :id]))]
    (if (and state batch-id (not (active? state)))
      {:db (-> db (assoc :imports-sequence id)
               (update :imports assoc :status :loading :request-id id :offset offset :rows [] :error nil))
       :imports/page {:request-id id :batch-id batch-id :offset offset :limit 25 :source (:source state)}}
      {:db db})))
(defn reload [db _] (load-page db (get-in db [:imports :offset] 0)))
(defn change-page [db [_ direction]]
  (let [{:keys [status offset limit total]} (:imports db)]
    (if (and (= status :ready)
             (or (and (= direction :next) (< (+ offset limit) total))
                 (and (= direction :previous) (pos? offset))))
      (load-page db (if (= direction :next) (+ offset limit) (max 0 (- offset limit)))) {:db db})))
(defn page-loaded [db [_ id {:keys [data error]}]]
  (if (not= id (get-in db [:imports :request-id])) {:db db}
      (cond
        (#{:unauthenticated :forbidden} error) (purge-result db error)
        error {:db (update db :imports assoc :status :page-error :error error :rows [])}
        :else {:db (update db :imports #(-> % (assoc :status (if (= "failed" (get-in data [:batch :state])) :failed :ready)
                                                     :batch (:batch data) :rows (:rows data) :total (:total data)
                                                     :offset (:offset data) :limit (:limit data) :error nil :file nil)
                                            (dissoc :request-id :batch-id)))})))
(defn reset-screen [db _]
  (case (get-in db [:imports :status])
    :uploading {:db db}
    :loading {:db (open db []) :imports/abort nil}
    {:db (open db [])}))
(defn with-db [handler] (fn [{:keys [db]} event] (handler db event)))
(rf/reg-event-db :imports/open open)
(rf/reg-event-fx :imports/close (with-db close))
(rf/reg-event-db :imports/choose-file choose-file)
(rf/reg-event-db :imports/separator separator)
(rf/reg-event-db :imports/choose-source choose-source)
(rf/reg-event-fx :imports/start (with-db start))
(rf/reg-event-db :imports/progress progress)
(rf/reg-event-fx :imports/finished (with-db finished))
(rf/reg-event-fx :imports/reload (with-db reload))
(rf/reg-event-fx :imports/page (with-db change-page))
(rf/reg-event-fx :imports/page-loaded (with-db page-loaded))
(rf/reg-event-fx :imports/reset (with-db reset-screen))
