(ns alma-spei.ui.mailings.effects
  (:require [alma-spei.common.contracts.mailings :as contract]
            [alma-spei.common.validation :as validation]
            [re-frame.core :as rf]))

(defonce pending (atom {}))

(defn request-url [{:keys [slot offset filters]}]
  (if (= slot :export)
    "/api/mailings/export"
    (let [query (js/URLSearchParams. (clj->js (assoc filters :limit 25 :offset offset)))]
      (str (case slot :preview "/api/mailings/preview" :history "/api/mailings/history") "?" query))))

(defn- valid-response? [{:keys [slot offset filters]} response]
  (let [[schema entries total] (case slot
                                 :preview [contract/preview-response :rows :row-count]
                                 :history [contract/history-response :exports :total])]
    (and (validation/valid? schema response)
         (= offset (:offset response))
         (= 25 (:limit response))
         (= (count (get response entries)) (min 25 (max 0 (- (get response total) offset))))
         (or (= slot :history) (= filters (:filters response))))))

(defn- status-error [status exporting?]
  (case status
    400 :validation 401 :unauthenticated 403 :forbidden 409 :stale 422 :selection-limit
    (if exporting? :uncertain :unavailable)))

(defn request! [fetch-fn dispatch {:keys [slot id csrf input] :as request}]
  (when-let [previous (get @pending slot)] (.abort previous))
  (let [controller (js/AbortController.)
        timeout (js/setTimeout #(.abort controller) 120000)
        exporting? (= slot :export)
        reply (fn [value]
                (js/clearTimeout timeout)
                (when (identical? controller (get @pending slot))
                  (swap! pending dissoc slot)
                  (dispatch [:mailings/loaded slot id value])))
        options (cond-> {:method "GET" :credentials "same-origin" :cache "no-store"
                         :signal (.-signal controller) :headers {"Accept" "application/json"}}
                  exporting? (assoc :method "POST" :body (js/JSON.stringify (clj->js input))
                                    :headers {"Content-Type" "application/json" "X-CSRF-Token" csrf}))]
    (swap! pending assoc slot controller)
    (-> (fetch-fn (request-url request) (clj->js options))
        (.then (fn [response]
                 (if-not (.-ok response)
                   (reply {:error (status-error (.-status response) exporting?)})
                   (if exporting?
                     (let [expected (case (:format input)
                                      "csv" "text/csv"
                                      "xlsx" "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet")
                           media-type (some-> (.get (.-headers response) "content-type") (.split ";") (aget 0))]
                       (if (= expected media-type)
                         (.then (.blob response) #(reply {:blob %}))
                         (reply {:error :uncertain})))
                     (.then (.json response)
                            (fn [body]
                              (let [data (js->clj body :keywordize-keys true)]
                                (reply (if (valid-response? request data) {:data data} {:error :unavailable})))))))))
        (.catch (fn [_] (reply {:error (if exporting? :uncertain :unavailable)}))))))

(defn- save-download! [{:keys [blob format]}]
  (let [href (js/URL.createObjectURL blob)
        link (.createElement js/document "a")]
    (try
      (set! (.-href link) href)
      (set! (.-download link) (str "lista-wysylkowa." format))
      (.appendChild (.-body js/document) link)
      (.click link)
      (finally (.remove link) (js/setTimeout #(js/URL.revokeObjectURL href) 1000)))))

(rf/reg-fx :mailings/request #(request! js/fetch rf/dispatch %))
(rf/reg-fx :mailings/save-download save-download!)
(rf/reg-fx :mailings/abort
           (fn [_]
             (let [active @pending]
               (reset! pending {})
               (doseq [[_ controller] active] (.abort controller)))))
