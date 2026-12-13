(ns alma-spei.api.http.mailings
  (:require [alma-spei.api.auth.crypto :as crypto]
            [alma-spei.api.auth.service :as auth]
            [alma-spei.api.http.auth :as auth-http]
            [alma-spei.api.mailings.service :as service]
            [alma-spei.common.contracts.mailings :as contract]
            [ring.middleware.params :refer [wrap-params]]))

(def ^:private query-fields {"bank-year" :bank-year "tax-year" :tax-year "limit" :limit "offset" :offset})

(defn- query-input [params]
  (into {}
        (map (fn [[field value]]
               [(get query-fields field :unknown)
                (if (and (string? value) (re-matches #"[0-9]{1,10}" value))
                  (Long/parseLong value) value)]))
        params))

(defn- validate! [schema input]
  (when-let [errors (seq (contract/errors schema input))]
    (throw (ex-info "Invalid mailing request"
                    {:status 400 :code "validation" :public-message "Sprawdź kryteria listy wysyłkowej."
                     :errors (vec errors)})))
  input)

(defn- download [ds settings sign actor request]
  (let [csrf (get-in request [:cookies "alma-csrf" :value])]
    (when-not (and (= (:origin settings) (get-in request [:headers "origin"]))
                   (auth-http/valid-csrf? (:csrf-secret settings) csrf)
                   (crypto/equal? csrf (get-in request [:headers "x-csrf-token"]))
                   (crypto/equal? (:csrf-digest actor) (crypto/digest csrf)))
      (auth/fail! 403 "csrf" "Sesja formularza wygasła. Odśwież stronę."))
    (when (seq (:query-params request))
      (auth/fail! 400 "validation" "Parametry eksportu podaj w formularzu."))
    (service/download! ds sign actor (validate! contract/export-request (:body-params request)))))

(defn- endpoint [ds settings action]
  (wrap-params
   (fn [request]
     (try
       (let [actor (auth/authorize! ds (get-in request [:cookies "alma-session" :value]) false false)
             sign #(auth-http/sign (:csrf-secret settings) %)
             params (:query-params request)]
         (case action
           :preview {:status 200 :body (service/preview! ds sign actor (validate! contract/preview-query (query-input params)))}
           :history {:status 200 :body (service/history! ds (validate! contract/history-query (query-input params)))}
           :export (download ds settings sign actor request)))
       (catch clojure.lang.ExceptionInfo e
         (let [{:keys [status code public-message errors]} (ex-data e)]
           (if status
             {:status status :body (cond-> {:code code :message public-message}
                                     errors (assoc :errors errors))}
             (throw e))))))))

(defn routes [ds settings]
  [["/api/mailings/preview" {:get {:handler (endpoint ds settings :preview)
                                   :responses {200 {:body contract/preview-response}}}}]
   ["/api/mailings/history" {:get {:handler (endpoint ds settings :history)
                                   :responses {200 {:body contract/history-response}}}}]
   ["/api/mailings/export" {:post {:handler (endpoint ds settings :export) :body-session :full}}]])
