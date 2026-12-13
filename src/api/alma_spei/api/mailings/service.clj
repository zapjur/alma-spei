(ns alma-spei.api.mailings.service
  (:require [alma-spei.api.auth.crypto :as crypto]
            [alma-spei.api.auth.service :as auth]
            [alma-spei.api.mailings.export :as export]
            [alma-spei.api.mailings.repository :as repository]
            [alma-spei.common.domain.donors :as donors]
            [clojure.string :as str]
            [next.jdbc :as jdbc]))

(def candidate-limit 5000)
(def preview-seconds 600)

(defn- complete? [{:keys [street postal-code city]}]
  (every? donors/nonblank-text? [street postal-code city]))

(defn- address [street postal-code city]
  {:street street :postal-code postal-code :city city})

(defn- group-recipient [members]
  (let [{:keys [mailing-header primary-street primary-postal-code primary-city]} (first members)
        destination (address primary-street primary-postal-code primary-city)]
    (when (and (some complete? members) (complete? destination))
      (assoc destination :kind "group" :recipient mailing-header))))

(defn- select-recipients [tx filters]
  (let [candidates (repository/candidates tx filters (inc candidate-limit))]
    (when (> (count candidates) candidate-limit)
      (auth/fail! 422 "mailing-selection-limit" "Wybrano ponad 5000 profili. Zawęź kryteria."))
    (let [groups (group-by :group-id candidates)
          singletons (into [] (comp (filter complete?)
                                    (map (fn [{:keys [name street postal-code city]}]
                                           (assoc (address street postal-code city) :kind "donor" :recipient name))))
                           (get groups nil))
          grouped (vals (dissoc groups nil))
          envelopes (keep group-recipient grouped)
          rows (vec (sort-by (juxt :recipient :postal-code :city :street :kind) (into singletons envelopes)))
          cells (mapcat (juxt :recipient :street :postal-code :city) rows)]
      (when (or (some #(> (count %) 32767) cells)
                (> (transduce (map count) + 0 cells) 4194304))
        (auth/fail! 422 "mailing-selection-limit" "Dane adresowe przekraczają limit eksportu. Zawęź kryteria lub popraw adres."))
      {:rows rows :row-count (count rows)
       :skipped-incomplete-profiles (count (remove complete? candidates))
       :skipped-incomplete-groups (- (count grouped) (count envelopes))})))

(defn- epoch-seconds [] (quot (System/currentTimeMillis) 1000))

(defn- token-signature [sign actor expires filters selection]
  (sign (pr-str ["mailing-preview-v1" (:id actor) (:token-digest actor) expires (into (sorted-map) filters) selection])))

(defn preview! [ds sign actor {:keys [limit offset] :or {limit 25 offset 0} :as query}]
  (let [filters (dissoc query :limit :offset)
        {:keys [rows row-count] :as selection} (select-recipients ds filters)
        expires (+ (epoch-seconds) preview-seconds)
        start (min row-count offset)]
    (assoc selection :rows (subvec rows start (min row-count (+ start limit)))
           :limit limit :offset offset :filters filters
           :preview-token (str expires "." (token-signature sign actor expires filters selection)))))

(defn download! [ds sign actor {:keys [format filters preview-token]}]
  (jdbc/with-transaction [tx ds {:isolation :repeatable-read}]
    (let [[expiry signature] (str/split preview-token #"\.")
          expires (Long/parseLong expiry)
          now (epoch-seconds)]
      (when-not (<= now expires (+ now preview-seconds))
        (auth/fail! 409 "mailing-preview-stale" "Podgląd wygasł. Wczytaj go ponownie."))
      (let [{:keys [rows row-count] :as selection} (select-recipients tx filters)]
        (when-not (crypto/equal? signature (token-signature sign actor expires filters selection))
          (auth/fail! 409 "mailing-preview-stale" "Lista odbiorców zmieniła się. Wczytaj podgląd ponownie."))
        (let [response (export/response format rows)]
          (repository/insert-export! tx (:id actor) format row-count filters)
          response)))))

(defn history! [ds {:keys [limit offset] :or {limit 25 offset 0}}]
  (jdbc/with-transaction [tx ds {:isolation :repeatable-read :read-only true}]
    (repository/history tx limit offset)))
