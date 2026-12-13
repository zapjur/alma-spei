(ns alma-spei.ui.donors.correspondence-effects
  (:require [alma-spei.common.contracts.correspondence :as contract]
            [alma-spei.common.validation :as validation]
            [re-frame.core :as rf]))

(defn request! [fetch-fn dispatch {:keys [op donor-id group-id cursor request-id csrf input]}]
  (let [write? (#{:create :update :dissolve} op)
        path (case op
               :load (str "/api/donors/" (js/encodeURIComponent donor-id) "/correspondence-group")
               :suggestions (str "/api/donors/" (js/encodeURIComponent donor-id) "/household-suggestions?limit=25"
                                 (when cursor (str "&cursor=" (js/encodeURIComponent cursor))))
               :create "/api/correspondence-groups"
               :update (str "/api/correspondence-groups/" (js/encodeURIComponent group-id))
               :dissolve (str "/api/correspondence-groups/" (js/encodeURIComponent group-id) "/dissolve"))
        schema (case op :load contract/donor-group-response :suggestions contract/suggestions-response contract/group-response)
        reply #(dispatch [:donors/group-result donor-id op request-id % csrf])
        options (cond-> {:method (case op :create "POST" :update "PUT" :dissolve "POST" "GET")
                         :credentials "same-origin" :cache "no-store"
                         :headers {"Accept" "application/json" "X-CSRF-Token" csrf}}
                  write? (assoc :body (js/JSON.stringify (clj->js input)))
                  write? (assoc-in [:headers "Content-Type"] "application/json"))]
    (-> (fetch-fn path (clj->js options))
        (.then (fn [response]
                 (if-not (.-ok response)
                   (reply {:error (case (.-status response) 401 :unauthenticated 403 :forbidden 404 :not-found
                                        409 :conflict 400 :validation (if write? :uncertain :unavailable))})
                   (-> (.json response)
                       (.then (fn [body]
                                (let [data (js->clj body :keywordize-keys true)
                                      group (:group data)
                                      valid? (and (validation/valid? schema data)
                                                  (or (not= op :load)
                                                      (if group
                                                        (and (some #(= donor-id (:id %)) (:members data))
                                                             (= (set (:member-ids group)) (set (map :id (:members data)))))
                                                        (empty? (:members data))))
                                                  (or (not write?)
                                                      (and (or (= op :create) (= group-id (:id group)))
                                                           (= (= op :dissolve) (not (:is-active group)))
                                                           (or (= op :dissolve)
                                                               (and (= (:mailing-header input) (:mailing-header group))
                                                                    (= (:primary-donor-id input) (:primary-donor-id group))
                                                                    (= (set (:member-ids input)) (set (:member-ids group))))))))]
                                  (reply (if valid? {:data data} {:error (if write? :uncertain :invalid-response)})))))
                       (.catch (fn [_] (reply {:error (if write? :uncertain :invalid-response)})))))))
        (.catch (fn [_] (reply {:error (if write? :uncertain :unavailable)}))))))

(rf/reg-fx :donors/group-request #(request! js/fetch rf/dispatch %))
