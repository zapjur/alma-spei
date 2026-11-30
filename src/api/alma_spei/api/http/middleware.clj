(ns alma-spei.api.http.middleware)

(defn wrap-safe-errors [handler]
  (fn [request]
    (try (handler request)
         (catch Exception e
           (if (and (= :muuntaja/decode (:type (ex-data e))) (:request (ex-data e)))
             {:status 400 :headers {"Content-Type" "application/json; charset=utf-8"}
              :body "{\"code\":\"malformed-body\",\"message\":\"Nieprawidłowy format danych formularza.\"}"}
             {:status 500 :headers {"Content-Type" "application/json; charset=utf-8"}
              :body "{\"code\":\"internal-error\",\"message\":\"Wystąpił błąd serwera.\"}"})))))

(defn content-security-policy [{:keys [ui-watch environment]}]
  (let [watch? (and ui-watch (= :development environment))]
    (str "default-src 'self'; "
         "script-src 'self'" (when watch? " 'unsafe-eval'") "; "
         "connect-src 'self'" (when watch? " ws://127.0.0.1:9630 ws://localhost:9630") "; "
         "object-src 'none'; frame-ancestors 'none'; base-uri 'none'; form-action 'self'")))

(defn wrap-security-headers [handler settings]
  (let [headers {"Content-Security-Policy" (content-security-policy settings)
                 "X-Frame-Options" "DENY"
                 "X-Content-Type-Options" "nosniff"
                 "Referrer-Policy" "no-referrer"
                 "Cache-Control" "no-store"}]
    (fn [request]
      (update (handler request) :headers merge headers))))
