(ns alma-spei.api.donors.correspondence
  (:require [alma-spei.api.audit.donors :as audit]
            [alma-spei.api.auth.crypto :as crypto]
            [alma-spei.api.auth.service :as auth]
            [alma-spei.api.catalog :as catalog]
            [alma-spei.api.donors.repository :as repository]
            [alma-spei.common.contracts.correspondence :as contract]
            [alma-spei.common.contracts.donors :as donors]
            [alma-spei.common.domain.donor-identity :as identity]
            [alma-spei.common.validation :as validation]
            [clojure.string :as str]
            [next.jdbc :as jdbc])
  (:import [java.util UUID]))

(defn fail! [status code message]
  (throw (ex-info message {:status status :code code :public-message message})))

(defn validate! [schema input]
  (when-let [errors (seq (contract/errors schema input))]
    (throw (ex-info "Correspondence validation failed"
                    {:status 400 :code "validation" :public-message "Sprawdź dane grupy korespondencyjnej." :errors errors}))))

(defn uuid! [value]
  (when-not (validation/valid? donors/identifier value)
    (fail! 404 "not-found" "Nie znaleziono grupy korespondencyjnej."))
  (UUID/fromString value))

(defn group [tx id]
  (repository/one tx ["SELECT * FROM correspondence_groups WHERE id=? AND is_active FOR UPDATE" id]))

(defn member-group [tx donor]
  (repository/one tx ["SELECT g.* FROM correspondence_groups g JOIN correspondence_group_members m ON m.group_id=g.id WHERE m.donor_id=? AND m.is_active AND g.is_active FOR UPDATE OF g" donor]))

(defn snapshot [tx row]
  (when (and row (:is-active row))
    {:id (str (:id row)) :mailing-header (:mailing-header row) :primary-donor-id (str (:primary-donor-id row))
     :members (mapv (fn [m] {:id (str (:id m)) :name (:name m)})
                    (repository/query tx ["SELECT d.id,d.name FROM correspondence_group_members m JOIN donors d ON d.id=m.donor_id WHERE m.group_id=? AND m.is_active ORDER BY d.id" (:id row)]))}))

(defn record-change! [tx actor before after]
  (let [ids (set (map :id (concat (:members before) (:members after))))]
    (doseq [id (sort ids)]
      (audit/record! tx actor (UUID/fromString id) "correspondence"
                     {:correspondence-group {:before before :after after}}))))

(defn revise! [tx]
  (repository/query tx ["UPDATE canonical_catalog_state SET revision=revision+1 WHERE singleton"]))

(defn apply-state! [tx actor row header primary members active?]
  (let [before (snapshot tx row) id (:id row)]
    (repository/query tx ["UPDATE correspondence_group_members SET is_active=false WHERE group_id=? AND is_active" id])
    (doseq [member (sort members)]
      (repository/query tx ["INSERT INTO correspondence_group_members(group_id,donor_id,is_active) VALUES (?,?,true) ON CONFLICT (group_id,donor_id) DO UPDATE SET is_active=true" id member]))
    (let [updated (repository/one tx ["UPDATE correspondence_groups SET mailing_header=?,primary_donor_id=?,is_active=?,version=version+1,updated_by=?,updated_at=now() WHERE id=? RETURNING *" header primary active? actor id])
          after (snapshot tx updated)]
      (record-change! tx actor before after)
      (revise! tx)
      updated)))

(defn ensure-members! [tx group-id members]
  (doseq [id (sort members)]
    (let [donor (repository/find-donor tx id true)
          existing (member-group tx id)]
      (when-not (and donor (:is-active donor))
        (fail! 409 "inactive-donor" "Wybrany darczyńca nie istnieje lub jest zarchiwizowany."))
      (when (and existing (not= group-id (:id existing)))
        (fail! 409 "membership-conflict" "Wybrany darczyńca należy już do innej grupy.")))))

(defn ids [input] (mapv #(UUID/fromString %) (:member-ids input)))
(defn current-ids [tx row] (mapv #(UUID/fromString (:id %)) (:members (snapshot tx row))))
(defn check-version! [row input]
  (when-not (= (:version row) (:version input))
    (fail! 409 "stale-group" "Dane grupy zmieniły się. Wczytaj je ponownie.")))

(defn create! [tx actor input]
  (validate! contract/group-input input)
  (let [id (UUID/randomUUID) members (ids input) primary (UUID/fromString (:primary-donor-id input))]
    (ensure-members! tx id members)
    (let [row (repository/one tx ["INSERT INTO correspondence_groups(id,mailing_header,primary_donor_id,created_by,updated_by) VALUES (?,?,?,?,?) RETURNING *" id (:mailing-header input) primary actor actor])]
      (doseq [member (sort members)]
        (repository/query tx ["INSERT INTO correspondence_group_members(group_id,donor_id) VALUES (?,?)" id member]))
      (record-change! tx actor nil (snapshot tx row))
      (revise! tx)
      row)))

(defn update! [tx actor id input]
  (validate! contract/update-input input)
  (let [row (or (group tx (uuid! id)) (fail! 404 "not-found" "Nie znaleziono grupy korespondencyjnej."))
        members (ids input) primary (UUID/fromString (:primary-donor-id input))]
    (check-version! row input)
    (ensure-members! tx (:id row) members)
    (if (and (= (:mailing-header row) (:mailing-header input)) (= (:primary-donor-id row) primary)
             (= (set (current-ids tx row)) (set members)))
      row
      (apply-state! tx actor row (:mailing-header input) primary members true))))

(defn dissolve! [tx actor id input]
  (validate! contract/version-input input)
  (let [row (or (group tx (uuid! id)) (fail! 404 "not-found" "Nie znaleziono grupy korespondencyjnej."))]
    (check-version! row input)
    (apply-state! tx actor row (:mailing-header row) (:primary-donor-id row) [] false)))

(defn archive-member! [tx actor donor]
  (when-let [row (member-group tx donor)]
    (let [remaining (vec (remove #{donor} (current-ids tx row)))
          active? (and (>= (count remaining) 2) (not= donor (:primary-donor-id row)))]
      (apply-state! tx actor row (:mailing-header row) (:primary-donor-id row) (if active? remaining []) active?))))

(defn merge-members! [tx actor source target]
  (let [source-group (member-group tx source) target-group (member-group tx target)]
    (when (and source-group target-group (not= (:id source-group) (:id target-group)))
      (fail! 409 "group-merge-conflict" "Profile należą do różnych grup korespondencyjnych. Najpierw zmień ich członkostwo."))
    (when source-group
      (let [members (conj (set (remove #{source} (current-ids tx source-group))) target)
            active? (>= (count members) 2)
            primary (if (= source (:primary-donor-id source-group)) target (:primary-donor-id source-group))]
        (apply-state! tx actor source-group (:mailing-header source-group) primary (if active? members []) active?)))))

(defn public-group [tx row]
  {:id (str (:id row)) :version (:version row) :mailing-header (:mailing-header row)
   :primary-donor-id (str (:primary-donor-id row)) :is-active (:is-active row)
   :member-ids (mapv :id (:members (snapshot tx row)))})

(defn public-donor [row]
  (assoc (select-keys row (concat repository/profile-fields [:is-active :version])) :id (str (:id row))))

(defn address-key [row]
  (let [street (identity/street-key (:street row))
        postal (identity/postal-key (:postal-code row))
        city (identity/text-key (:city row))]
    (when (every? (complement str/blank?) [street postal city]) [street postal city])))

(defn read-donor! [tx value]
  (when-not (validation/valid? donors/identifier value)
    (fail! 404 "not-found" "Nie znaleziono darczyńcy."))
  (or (repository/find-donor tx (UUID/fromString value) false)
      (fail! 404 "not-found" "Nie znaleziono darczyńcy.")))

(defn donor-group [tx donor]
  (if-let [row (member-group tx (:id donor))]
    {:group (public-group tx row)
     :members (mapv public-donor
                    (repository/query tx ["SELECT d.* FROM donors d JOIN correspondence_group_members m ON m.donor_id=d.id WHERE m.group_id=? AND m.is_active ORDER BY d.id" (:id row)]))}
    {:group nil :members []}))

(defn suggestions [tx donor {:keys [limit cursor] :or {limit 25}}]
  (when-not (:is-active donor)
    (fail! 409 "inactive-donor" "Wybrany profil jest zarchiwizowany."))
  (if-let [address (address-key donor)]
    (let [after (some-> cursor UUID/fromString)
          candidates (repository/query tx ["SELECT * FROM donors WHERE is_active AND id<>? AND (?::uuid IS NULL OR id>?) ORDER BY id LIMIT 1001" (:id donor) after after])]
      (loop [remaining candidates matches [] examined 0 last-id nil]
        (if (or (empty? remaining) (= examined 1000) (= (count matches) limit))
          {:donors matches :next-cursor (when (seq remaining) (str last-id))}
          (let [candidate (first remaining)]
            (recur (rest remaining)
                   (cond-> matches (= address (address-key candidate)) (conj (public-donor candidate)))
                   (inc examined) (:id candidate))))))
    {:donors [] :next-cursor nil}))

(defn read! [ds token csrf action id input]
  (jdbc/with-transaction [tx ds]
    (let [actor (auth/authorize! tx token false false)]
      (when-not (and csrf (crypto/equal? (:csrf-digest actor) (crypto/digest csrf)))
        (fail! 403 "csrf" "Sesja formularza wygasła. Odśwież stronę."))
      (validate! (if (= action :suggestions) contract/suggestions-query [:map {:closed true}]) input)
      (catalog/lock! tx)
      (let [donor (read-donor! tx id)]
        (case action
          :donor-group (donor-group tx donor)
          :suggestions (suggestions tx donor input))))))

(defn execute! [ds token csrf action id input]
  (jdbc/with-transaction [tx ds]
    (let [actor (auth/authorize! tx token false false)]
      (when-not (and csrf (crypto/equal? (:csrf-digest actor) (crypto/digest csrf)))
        (fail! 403 "csrf" "Sesja formularza wygasła. Odśwież stronę."))
      (catalog/lock! tx)
      (public-group tx
                    (case action
                      :create (create! tx (:id actor) input)
                      :update (update! tx (:id actor) id input)
                      :dissolve (dissolve! tx (:id actor) id input))))))
