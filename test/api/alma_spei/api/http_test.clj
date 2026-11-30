(ns alma-spei.api.http-test
  (:require [alma-spei.api.db.core :as db]
            [alma-spei.api.http.middleware :as middleware]
            [alma-spei.api.http.routes :as routes]
            [clojure.test :refer [deftest is]]))

(deftest health-and-routing
  (let [handler (routes/handler nil 1)]
    (is (= 200 (:status (handler {:request-method :get :uri "/api/health/live"}))))
    (with-redefs [db/ready? (constantly false)]
      (is (= 503 (:status (handler {:request-method :get :uri "/api/health/ready"})))))
    (with-redefs [db/ready? (constantly true)]
      (is (= 200 (:status (handler {:request-method :get :uri "/api/health/ready"})))))
    (is (= 404 (:status (handler {:request-method :get :uri "/api/missing"}))))
    (is (= 200 (:status (handler {:request-method :get :uri "/"}))))))

(deftest safe-errors
  (let [response ((middleware/wrap-safe-errors
                   (fn [_] (throw (ex-info "sensitive payload" {:password "hidden"})))) {})]
    (is (= 500 (:status response)))
    (is (not (.contains (:body response) "hidden")))
    (is (not (.contains (:body response) "sensitive")))))

(deftest browser-and-api-responses-use-a-strict-content-security-policy
  (let [handler (routes/handler nil 1)]
    (doseq [uri ["/" "/css/app.css" "/api/health/live" "/api/missing"]]
      (let [headers (:headers (handler {:request-method :get :uri uri}))
            policy (get headers "Content-Security-Policy")]
        (is (= "DENY" (get headers "X-Frame-Options")))
        (is (.contains policy "frame-ancestors 'none'"))
        (is (.contains policy "script-src 'self';"))
        (is (not (.contains policy "'unsafe-eval'")))
        (is (not (.contains policy "'unsafe-inline'")))))))

(deftest ui-watch-exceptions-are-development-only-and-keep-frame-denial
  (let [strict (middleware/content-security-policy {:ui-watch true :environment :test})
        watch (middleware/content-security-policy {:ui-watch true :environment :development})]
    (is (not (.contains strict "'unsafe-eval'")))
    (is (.contains watch "script-src 'self' 'unsafe-eval';"))
    (is (.contains watch "ws://127.0.0.1:9630"))
    (is (.contains watch "frame-ancestors 'none'"))))
