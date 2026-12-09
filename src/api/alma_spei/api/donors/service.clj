(ns alma-spei.api.donors.service
  (:require [alma-spei.api.audit.donors :as audit]
            [alma-spei.api.catalog :as catalog]
            [alma-spei.api.auth.crypto :as crypto]
            [alma-spei.api.auth.service :as auth]
            [alma-spei.api.donors.correspondence :as correspondence]
            [alma-spei.api.donors.repository :as repository]
            [alma-spei.common.contracts.donors :as contract]
            [alma-spei.common.validation :as validation]
            [clojure.string :as str]
            [muuntaja.core :as muuntaja]
            [next.jdbc :as jdbc])
  (:import [java.util UUID]))

(defn fail! [status code message]
  (throw (ex-info message {:status status :code code :public-message message})))

(defn validate! [schema input]
  (let [errors (contract/errors schema input)]
    (when (seq errors)
      (throw (ex-info "Donor validation failed"
                      {:status 400 :code "validation" :public-message "Sprawdź poprawność danych formularza."
                       :errors errors})))))

(defn public-donor [row]
  (assoc (select-keys row (concat repository/profile-fields [:is-active :version])) :id (str (:id row))))

(defn donor! [tx value lock?]
  (when-not (validation/valid? contract/identifier value)
    (fail! 404 "not-found" "Nie znaleziono darczyńcy."))
  (or (repository/find-donor tx (UUID/fromString value) lock?)
      (fail! 404 "not-found" "Nie znaleziono darczyńcy.")))

(defn check-active-version! [row expected]
  (when-not (= expected (:version row))
    (fail! 409 "stale-donor" "Dane darczyńcy zostały zmienione. Wczytaj aktualny profil."))
  (when-not (:is-active row)
    (fail! 409 "archived-donor" "Wybrany profil jest zarchiwizowany.")))

(defn archive-profile! [tx actor id input]
  (validate! contract/archive-donor input)
  (let [before (donor! tx id true)]
    (check-active-version! before (:version input))
    (correspondence/archive-member! tx actor (:id before))
    (let [after (repository/archive! tx (:id before) actor)]
      (audit/record! tx actor (:id before) "archive" (audit/changes before after))
      {:donor (public-donor after)})))

(defn merge-profile [source target choices]
  (let [differences (into #{} (filter #(not= (get source %) (get target %))) repository/profile-fields)]
    (when-not (= differences (set (keys choices)))
      (fail! 400 "merge-field-choices" "Wybierz wartość dla każdego pola, które różni się między profilami."))
    (into {} (map (fn [field] [field (get (if (= "source" (get choices field)) source target) field)]))
          repository/profile-fields)))

(defn merge-profiles! [tx actor id input]
  (validate! contract/merge-donors input)
  (when-not (validation/valid? contract/identifier id)
    (fail! 404 "not-found" "Nie znaleziono darczyńcy."))
  (let [source-id (UUID/fromString id)
        target-id (UUID/fromString (:target-id input))]
    (when (= source-id target-id)
      (fail! 400 "same-donor" "Wybierz dwa różne profile."))
    ;; Catalogue writers take the advisory lock before taking entity locks.
    (let [profiles (into {} (map (fn [uuid] [uuid (donor! tx (str uuid) true)]))
                         (sort [source-id target-id]))
          source (get profiles source-id)
          target (get profiles target-id)]
      (check-active-version! source (:source-version input))
      (check-active-version! target (:target-version input))
      (let [profile (merge-profile source target (:field-choices input))
            _ (correspondence/merge-members! tx actor source-id target-id)
            archived (repository/archive! tx source-id actor)
            updated (repository/update! tx target-id actor profile)
            source-event (audit/record! tx actor source-id "merge" (audit/changes source archived))
            target-event (audit/record! tx actor target-id "merge" (audit/changes target updated))]
        (repository/record-merge! tx source-id target-id source-event target-event)
        {:source (public-donor archived)
         :target (public-donor updated)
         :moved-donations (repository/move-payments! tx source-id target-id)}))))

(def list-defaults {:status "active" :sort-by "name" :sort-direction "asc" :limit 25 :offset 0})
(def page-defaults {:limit 25 :offset 0})

(defn json-value [value]
  (muuntaja/decode "application/json" (.getBytes (str value) "UTF-8")))

(defn public-event [event]
  {:id (str (:id event)) :actor-id (str (:actor-id event)) :actor-name (:actor-name event)
   :occurred-at (str (.toInstant ^java.sql.Timestamp (:occurred-at event)))
   :action (:action event)
   :changes (mapv (fn [change]
                    {:field (str/replace (:field-name change) "_" "-")
                     :before (json-value (:before-value change))
                     :after (json-value (:after-value change))}) (:changes event))})

(defn execute! [ds token action id input csrf]
  (jdbc/with-transaction [tx ds]
    (let [actor (auth/authorize! tx token false false)]
      (when (#{:create :update :archive :merge} action)
        (when-not (and csrf (crypto/equal? (:csrf-digest actor) (crypto/digest csrf)))
          (fail! 403 "csrf" "Sesja formularza wygasła. Odśwież stronę.")))
      (when (#{:create :update :archive :merge} action) (catalog/lock! tx))
      (case action
        :archive (archive-profile! tx (:id actor) id input)
        :merge (merge-profiles! tx (:id actor) id input)
        :list
        (do (validate! contract/list-query input)
            (let [result (repository/list-donors tx (merge list-defaults input))]
              (update result :donors #(mapv public-donor %))))
        :create
        (do (validate! contract/create-donor input)
            (let [row (repository/create! tx (UUID/randomUUID) (:id actor) input)]
              (audit/record! tx (:id actor) (:id row) "create" (audit/changes nil row))
              {:donor (public-donor row)}))
        :update
        (do (validate! contract/update-donor input)
            (let [before (donor! tx id true)
                  replacement (merge (zipmap repository/profile-fields (repeat nil))
                                     (select-keys input repository/profile-fields))]
              (when-not (= (:version before) (:version input))
                (fail! 409 "stale-donor" "Dane darczyńcy zostały zmienione. Odśwież formularz i sprawdź zmiany."))
              (let [changes (audit/changes before (merge before replacement))]
                (if (empty? changes)
                  {:donor (public-donor before)}
                  (let [after (repository/update! tx (:id before) (:id actor) replacement)]
                    (audit/record! tx (:id actor) (:id before) "update" changes)
                    {:donor (public-donor after)})))))
        (:detail :history)
        (do (validate! contract/page-query input)
            (let [row (donor! tx id false)
                  {:keys [limit offset]} (merge page-defaults input)]
              (if (= action :history)
                (update (repository/history tx (:id row) limit offset) :events #(mapv public-event %))
                (let [payments (repository/payments tx (:id row) limit offset)]
                  {:donor (public-donor row)
                   :donations (mapv (fn [payment]
                                      {:id (str (:id payment)) :amount (.toPlainString ^java.math.BigDecimal (:amount payment))
                                       :currency (:currency payment) :received-on (str (:received-on payment))}) (:donations payments))
                   :donations-total (:total payments)}))))))))
