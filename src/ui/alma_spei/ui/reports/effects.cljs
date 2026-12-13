(ns alma-spei.ui.reports.effects
  (:require [alma-spei.common.contracts.execution :as execution]
            [alma-spei.common.contracts.reports :as contract]
            [alma-spei.common.validation :as validation]
            [re-frame.core :as rf]))

(defonce pending (atom {}))

(defn request-url [{:keys [slot filters batch-id kind tax-year offset]}]
  (let [params (js/URLSearchParams. (clj->js (cond-> {:limit 25 :offset (or offset 0)}
                                               (= slot :bank) (merge (dissoc filters :period)
                                                                     (select-keys (:period filters) [:from :to]))
                                               (= slot :evidence) (assoc :kind kind)
                                               tax-year (assoc :tax-year tax-year))))
        path (case slot
               :bank "/api/reports/bank"
               :batches "/api/imports"
               :evidence (str "/api/reports/sources/" (js/encodeURIComponent batch-id))
               :download "/api/reports/bank/export")]
    (if (= slot :download) path (str path "?" params))))

(defn- valid-response? [{:keys [slot batch-id kind]} data]
  (case slot
    :bank (validation/valid? contract/bank-response data)
    :batches (validation/valid? execution/history data)
    :evidence (and (validation/valid? contract/evidence-response data)
                   (every? #(and (= kind (:kind %)) (= batch-id (get-in % [:provenance :batch-id])))
                           (:rows data)))))

(defn request! [fetch-fn dispatch {:keys [slot id csrf format filters] :as request}]
  (when-let [previous (get @pending slot)] (.abort previous))
  (let [controller (js/AbortController.)
        download? (= slot :download)
        timeout (js/setTimeout #(.abort controller) 120000)
        reply (fn [result]
                (js/clearTimeout timeout)
                (when (identical? controller (get @pending slot))
                  (swap! pending dissoc slot)
                  (dispatch [:reports/loaded slot id result])))
        options (cond-> {:method "GET" :credentials "same-origin" :cache "no-store"
                         :signal (.-signal controller) :headers {"Accept" "application/json"}}
                  download? (assoc :method "POST" :body (js/JSON.stringify (clj->js {:format format :filters filters}))
                                   :headers {"Content-Type" "application/json" "X-CSRF-Token" csrf}))]
    (swap! pending assoc slot controller)
    (-> (fetch-fn (request-url request) (clj->js options))
        (.then (fn [response]
                 (if (.-ok response)
                   (if download?
                     (let [media-type (some-> (.get (.-headers response) "content-type") (.split ";") (aget 0))
                           expected (if (= format "csv") "text/csv" "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet")]
                       (if (= media-type expected)
                         (.then (.blob response) #(reply {:blob %}))
                         (reply {:error :invalid-response})))
                     (.then (.json response)
                            (fn [body]
                              (let [data (js->clj body :keywordize-keys true)]
                                (reply (if (valid-response? request data) {:data data} {:error :invalid-response}))))))
                   (reply {:error (case (.-status response)
                                    400 :validation 401 :unauthenticated 403 :forbidden
                                    422 :export-limit :unavailable)}))))
        (.catch (fn [_] (reply {:error :unavailable}))))))

(defn- save-download! [{:keys [blob format]}]
  (let [url (js/URL.createObjectURL blob)
        link (.createElement js/document "a")]
    (try
      (set! (.-href link) url)
      (set! (.-download link) (str "zestawienie-wplat." format))
      (.appendChild (.-body js/document) link)
      (.click link)
      (finally
        (.remove link)
        (js/setTimeout #(js/URL.revokeObjectURL url) 1000)))))

(rf/reg-fx :reports/request #(request! js/fetch rf/dispatch %))
(rf/reg-fx :reports/save-download save-download!)
(rf/reg-fx :reports/abort
           (fn [_]
             (let [active @pending]
               (reset! pending {})
               (doseq [[_ controller] active] (.abort controller)))))
