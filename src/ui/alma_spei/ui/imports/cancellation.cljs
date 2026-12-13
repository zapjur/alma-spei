(ns alma-spei.ui.imports.cancellation
  (:require [alma-spei.common.contracts.imports :as contract]
            [alma-spei.common.validation :as validation]
            [reagent.core :as r]))

(defn eligible? [batch] (contains? #{"review" "approved" "failed" "undone"} (:state batch)))

(defn button [batch csrf]
  (r/with-let [status (r/atom :idle)]
    [:div
     [:button {:type "button" :disabled (or (not csrf) (not= :idle @status))
               :on-click
               (fn []
                 (when (and (= :idle @status)
                            (js/confirm "Anulować import? Historia pozostanie zachowana, a dane darczyńców i wpłat nie zmienią się."))
                   (reset! status :saving)
                   (-> (js/fetch (str "/api/imports/" (js/encodeURIComponent (:id batch)) "/cancel")
                                 (clj->js {:method "POST" :credentials "same-origin" :cache "no-store"
                                           :headers {"Accept" "application/json" "Content-Type" "application/json" "X-CSRF-Token" csrf}
                                           :body (js/JSON.stringify (clj->js {:version (:version batch) :confirmed true}))}))
                       (.then (fn [response]
                                (if (.-ok response)
                                  (-> (.json response)
                                      (.then (fn [body]
                                               (let [data (js->clj body :keywordize-keys true)]
                                                 (if (and (validation/valid? contract/batch-response data)
                                                          (= (:id batch) (get-in data [:batch :id]))
                                                          (= "cancelled" (get-in data [:batch :state])))
                                                   (do (set! (.-hash js/location) "#imports/history/0") (.reload js/location))
                                                   (reset! status :uncertain))))))
                                  (reset! status (if (#{400 403 404 409} (.-status response)) :error :uncertain)))))
                       (.catch (fn [_] (reset! status :uncertain))))))}
      (if (= :saving @status) "Anulowanie…" "Usuń import")]
     (when (#{:error :uncertain} @status)
       [:p {:role "alert"} (if (= :uncertain @status)
                             "Nie potwierdzono wyniku. Sprawdź aktualny stan w historii importów przed ponowieniem."
                             "Nie udało się anulować importu. Odśwież historię i sprawdź stan sesji oraz importu.")
        " " [:a {:href "#imports/history/0"} "Historia importów"]])]))
