(ns alma-spei.api.http.reports
  (:require [alma-spei.api.auth.crypto :as crypto]
            [alma-spei.api.auth.service :as auth]
            [alma-spei.api.http.auth :as auth-http]
            [alma-spei.api.reports.export :as export]
            [alma-spei.api.reports.service :as service]
            [alma-spei.common.contracts.reports :as contract]
            [ring.middleware.params :refer [wrap-params]])
  (:import [java.util UUID]))

(def ^:private bank-query-keys
  {"from" :from "to" :to "grain" :grain "minimum-amount" :minimum-amount
   "donor-status" :donor-status "limit" :limit "offset" :offset})
(def ^:private evidence-query-keys
  {"kind" :kind "tax-year" :tax-year "limit" :limit "offset" :offset})

(defn- query-input [allowed params]
  (into {}
        (map (fn [[field value]]
               (let [key (get allowed field :unknown)]
                 [key (if (and (#{:limit :offset :tax-year} key)
                               (string? value) (re-matches #"[0-9]{1,10}" value))
                        (Long/parseLong value)
                        value)])))
        params))

(defn- validate! [schema input]
  (when-let [errors (seq (contract/errors schema input))]
    (throw (ex-info "Invalid report request"
                    {:status 400 :code "validation" :public-message "Sprawdź parametry zestawienia."
                     :errors (vec errors)})))
  input)

(defn- flatten-period [filters]
  (into (dissoc filters :period) (select-keys (:period filters) [:from :to])))

(defn- read-bank [ds params]
  (let [{:keys [from to] :as criteria} (query-input bank-query-keys params)
        input (assoc (dissoc criteria :from :to) :period {:kind "date-range" :from from :to to})]
    {:status 200
     :body (service/bank-summary! ds (flatten-period (validate! contract/bank-query input)))}))

(defn- read-evidence [ds batch-id params]
  (let [criteria (validate! contract/evidence-query (query-input evidence-query-keys params))
        id (try (UUID/fromString batch-id) (catch IllegalArgumentException _ nil))]
    (when-not (and id (= (str id) batch-id))
      (auth/fail! 400 "validation" "Nieprawidłowy identyfikator importu."))
    {:status 200 :body (service/source-page! ds (assoc criteria :batch-id id))}))

(defn- download [ds settings actor request]
  (let [csrf (get-in request [:cookies "alma-csrf" :value])]
    (when-not (and (= (:origin settings) (get-in request [:headers "origin"]))
                   (auth-http/valid-csrf? (:csrf-secret settings) csrf)
                   (crypto/equal? csrf (get-in request [:headers "x-csrf-token"]))
                   (crypto/equal? (:csrf-digest actor) (crypto/digest csrf)))
      (auth/fail! 403 "csrf" "Sesja formularza wygasła. Odśwież stronę."))
    (when (seq (:query-params request))
      (auth/fail! 400 "validation" "Parametry eksportu podaj w formularzu."))
    (let [{:keys [format filters]} (validate! contract/export-request (:body-params request))]
      (export/response format (service/bank-export! ds (flatten-period filters))))))

(defn- endpoint [ds settings action]
  (wrap-params
   (fn [request]
     (try
       (let [actor (auth/authorize! ds (get-in request [:cookies "alma-session" :value]) false false)]
         (case action
           :bank (read-bank ds (:query-params request))
           :evidence (read-evidence ds (get-in request [:path-params :batch-id]) (:query-params request))
           :export (download ds settings actor request)))
       (catch clojure.lang.ExceptionInfo e
         (let [{:keys [status code public-message errors]} (ex-data e)]
           (if status
             {:status status :body (cond-> {:code code :message public-message}
                                     errors (assoc :errors errors))}
             (throw e))))))))

(defn routes [ds settings]
  [["/api/reports/bank" {:get {:handler (endpoint ds settings :bank)
                               :responses {200 {:body contract/bank-response}}}}]
   ["/api/reports/sources/:batch-id" {:get {:handler (endpoint ds settings :evidence)
                                            :responses {200 {:body contract/evidence-response}}}}]
   ["/api/reports/bank/export" {:post {:handler (endpoint ds settings :export) :body-session :full}}]])
