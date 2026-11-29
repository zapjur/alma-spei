(ns alma-spei.api.http.routes
  (:require [alma-spei.api.http.health :as health]
            [alma-spei.api.http.auth :as auth]
            [alma-spei.api.http.donors :as donors]
            [alma-spei.api.http.imports :as imports]
            [alma-spei.api.http.import-execution :as execution]
            [alma-spei.api.http.review-decisions :as decisions]
            [alma-spei.api.http.middleware :as middleware]
            [alma-spei.common.contracts.health :as contract]
            [muuntaja.core :as muuntaja]
            [reitit.coercion.malli :as coercion]
            [reitit.ring :as ring]
            [reitit.ring.coercion :as ring-coercion]
            [reitit.ring.middleware.muuntaja :as format]
            [ring.middleware.content-type :refer [wrap-content-type]]
            [ring.middleware.cookies :refer [wrap-cookies]]
            [ring.util.response :as response]))

(defn handler
  ([ds timeout] (handler ds timeout {}))
  ([ds timeout settings]
   (-> (ring/ring-handler
        (ring/router
         (into [["/api/health/live" {:get {:handler health/live
                                           :responses {200 {:body contract/response}}}}]
                ["/api/health/ready" {:get {:handler (health/readiness ds timeout)
                                            :responses {200 {:body contract/response}
                                                        503 {:body contract/response}}}}]]
               (concat (auth/routes ds settings) (donors/routes ds settings) (execution/routes ds settings) (imports/routes ds settings) (decisions/routes ds settings)))
         {:data {:muuntaja muuntaja/instance
                 :coercion coercion/coercion
                 :middleware [format/format-middleware
                              ring-coercion/coerce-response-middleware]}})
        (fn [request]
          (if (.startsWith ^String (:uri request) "/api/")
            {:status 404 :headers {"Content-Type" "application/json; charset=utf-8"}
             :body "{\"code\":\"not-found\",\"message\":\"Nie znaleziono zasobu.\"}"}
            (or (response/resource-response (if (= "/" (:uri request)) "index.html" (subs (:uri request) 1))
                                            {:root "public"})
                {:status 404 :body "Nie znaleziono strony."}))))
       wrap-cookies
       auth/wrap-body-limit
       middleware/wrap-safe-errors
       wrap-content-type
       (middleware/wrap-security-headers settings))))
