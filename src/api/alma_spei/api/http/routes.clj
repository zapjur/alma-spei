(ns alma-spei.api.http.routes
  (:require [alma-spei.api.http.health :as health]
            [alma-spei.api.http.auth :as auth]
            [alma-spei.api.auth.service :as auth-service]
            [alma-spei.api.http.donors :as donors]
            [alma-spei.api.http.imports :as imports]
            [alma-spei.api.http.import-execution :as execution]
            [alma-spei.api.http.review-decisions :as decisions]
            [alma-spei.api.http.mailings :as mailings]
            [alma-spei.api.http.reports :as reports]
            [alma-spei.api.http.middleware :as middleware]
            [alma-spei.common.contracts.health :as contract]
            [muuntaja.core :as muuntaja]
            [reitit.coercion.malli :as coercion]
            [reitit.core :as reitit]
            [reitit.ring :as ring]
            [reitit.ring.coercion :as ring-coercion]
            [reitit.ring.middleware.muuntaja :as format]
            [ring.middleware.content-type :refer [wrap-content-type]]
            [ring.middleware.cookies :refer [wrap-cookies]]
            [ring.util.response :as response]))

(defn wrap-body-session [handler router ds]
  (fn [request]
    (let [session-mode (get-in (reitit/match-by-path router (:uri request))
                               [:data (:request-method request) :body-session])
          refusal (when session-mode
                    (try
                      (auth-service/authorize! ds (get-in request [:cookies "alma-session" :value])
                                               false (= :limited session-mode) false)
                      nil
                      (catch clojure.lang.ExceptionInfo e
                        (let [{:keys [status code public-message]} (ex-data e)]
                          (if (#{401 403} status)
                            {:status status :headers {"Content-Type" "application/json; charset=utf-8"}
                             :body (slurp (muuntaja/encode "application/json" {:code code :message public-message}))}
                            (throw e))))))]
      (or refusal (handler request)))))

(defn handler
  ([ds timeout] (handler ds timeout {}))
  ([ds timeout settings]
   (let [router (ring/router
                 (into [["/api/health/live" {:get {:handler health/live
                                                   :responses {200 {:body contract/response}}}}]
                        ["/api/health/ready" {:get {:handler (health/readiness ds timeout)
                                                    :responses {200 {:body contract/response}
                                                                503 {:body contract/response}}}}]]
                       (concat (auth/routes ds settings) (donors/routes ds settings) (execution/routes ds settings)
                               (imports/routes ds settings) (decisions/routes ds settings) (mailings/routes ds settings)
                               (reports/routes ds settings)))
                 {:data {:muuntaja muuntaja/instance
                         :coercion coercion/coercion
                         :middleware [format/format-middleware
                                      ring-coercion/coerce-response-middleware]}})]
     (-> (ring/ring-handler
          router
          (fn [request]
            (if (.startsWith ^String (:uri request) "/api/")
              {:status 404 :headers {"Content-Type" "application/json; charset=utf-8"}
               :body "{\"code\":\"not-found\",\"message\":\"Nie znaleziono zasobu.\"}"}
              (or (response/resource-response (if (= "/" (:uri request)) "index.html" (subs (:uri request) 1))
                                              {:root "public"})
                  {:status 404 :body "Nie znaleziono strony."}))))
         auth/wrap-body-limit
         (wrap-body-session router ds)
         wrap-cookies
         middleware/wrap-safe-errors
         wrap-content-type
         (middleware/wrap-security-headers settings)))))
