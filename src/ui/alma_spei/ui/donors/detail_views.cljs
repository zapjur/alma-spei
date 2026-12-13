(ns alma-spei.ui.donors.detail-views
  (:require [alma-spei.common.domain.provinces :as provinces]
            [alma-spei.ui.donors.detail-effects]
            [alma-spei.ui.donors.correspondence-views :as correspondence]
            [alma-spei.ui.donors.detail-events :as events]
            [alma-spei.ui.donors.labels :as labels]
            [alma-spei.ui.donors.location :as location]
            [alma-spei.ui.donors.management-events :as management]
            [alma-spei.ui.display :as display]
            [clojure.string :as str]
            [re-frame.core :as rf]
            [reagent.core :as r]))

(defn focus-heading [element] (when element (.focus element)))
(defn refresh! [card]
  (when (or (not (events/dirty? card)) (js/confirm "Wczytać aktualne dane i odrzucić niezapisane zmiany?"))
    (rf/dispatch [:donors/card-reload])))

(defn audit-label [field value]
  (cond (nil? value) "Brak danych"
        (= "" value) "Pusty tekst"
        (= field "entity-type") (get labels/entity-types value value)
        (= field "is-active") (if value "Aktywny" "Archiwalny")
        (= field "correspondence-group")
        (str (:mailing-header value) " · " (str/join ", " (map #(str (:name %) (when (= (:id %) (:primary-donor-id value)) " (główny adresat)")) (:members value))))
        (boolean? value) (if value "Tak" "Nie")
        :else value))

(defn read-error [error retry refresh-session]
  [:div {:role "alert"}
   [:p (case error :not-found "Nie znaleziono darczyńcy. Wróć do listy."
             :unauthenticated display/session-ended
             :forbidden "Nie można wyświetlić danych. Odśwież sesję."
             :invalid-response "Nie udało się odczytać danych darczyńcy. Spróbuj ponownie."
             "Nie udało się pobrać danych. Sprawdź połączenie i spróbuj ponownie.")]
   (if (#{:unauthenticated :forbidden} error)
     [:button {:type "button" :on-click refresh-session} "Odśwież sesję"]
     (when-not (= error :not-found) [:button {:type "button" :on-click retry} "Spróbuj ponownie"]))])

(defn page-controls [card channel title]
  (let [{:keys [offset limit rows total status]} (get card channel)
        ready? (and (= :ready status) (not= :saving (:save-status card)))]
    [:nav {:class "donor-pagination" :aria-label (str "Strony " title)}
     [:button {:type "button" :disabled (not (and ready? (pos? offset))) :aria-label (str "Poprzednia strona " title)
               :on-click #(rf/dispatch [:donors/card-page channel :previous])} "Poprzednia"]
     [:span {:role "status" :aria-live "polite"}
      (when (= :ready status) (if (empty? rows) "Pozycje na stronie: 0"
                                  (str "Pozycje: " (inc offset) "–" (+ offset (count rows)) " z " total)))]
     [:button {:type "button" :disabled (not (and ready? (< (+ offset limit) total))) :aria-label (str "Następna strona " title)
               :on-click #(rf/dispatch [:donors/card-page channel :next])} "Następna"]]))

(defn payment-history [card refresh-session]
  (let [{:keys [status rows error]} (:payments card)]
    [:section {:aria-labelledby "payments-heading" :aria-busy (= :loading status)}
     [:h3 {:id "payments-heading"} "Historia wpłat"]
     (case status
       :loading [:p {:role "status"} "Pobieranie historii wpłat…"]
       :error [read-error error #(rf/dispatch [:donors/card-retry :payments]) refresh-session]
       (if (empty? rows) [:p "Brak wpłat dla tego darczyńcy."]
           [:div {:class "donor-table-scroll" :role "region" :aria-label "Historia wpłat" :tab-index 0}
            [:table {:class "donor-payment-table"}
             [:caption "Wpłaty — tylko do odczytu"]
             [:thead [:tr [:th {:scope "col"} "Data wpływu"] [:th {:scope "col"} "Kwota"] [:th {:scope "col"} "Waluta"]]]
             [:tbody (for [payment rows]
                       ^{:key (:id payment)} [:tr [:td (display/calendar-date (:received-on payment))]
                                              [:td {:class "donor-amount"} (display/amount (:amount payment))]
                                              [:td (:currency payment)]])]]]))
     [page-controls card :payments "historii wpłat"]]))

(defn change-history [card refresh-session]
  (let [{:keys [status rows error]} (:history card)]
    [:section {:aria-labelledby "changes-heading" :aria-busy (= :loading status)}
     [:h3 {:id "changes-heading"} "Historia zmian profilu"]
     (case status
       :loading [:p {:role "status"} "Pobieranie historii zmian…"]
       :error [read-error error #(rf/dispatch [:donors/card-retry :history]) refresh-session]
       (if (empty? rows) [:p "Brak zarejestrowanych zmian profilu."]
           [:div {:class "donor-change-history"}
            (for [event rows]
              ^{:key (:id event)}
              [:article
               [:h4 (get labels/actions (:action event))]
               [:p [:time {:date-time (:occurred-at event)} (display/timestamp (:occurred-at event))]
                " · " (:actor-name event)]
               [:table {:class "donor-change-table"}
                [:caption "Zmienione pola"]
                [:thead [:tr [:th {:scope "col"} "Pole"] [:th {:scope "col"} "Przed zmianą"] [:th {:scope "col"} "Po zmianie"]]]
                [:tbody (for [change (:changes event)]
                          ^{:key (:field change)}
                          [:tr [:th {:scope "row"} (get labels/fields (keyword (:field change)))]
                           [:td (audit-label (:field change) (:before change))]
                           [:td (audit-label (:field change) (:after change))]])]]])]))
     [page-controls card :history "historii zmian"]]))

(defn error-for [errors field]
  (:message (first (filter #(= [field] (:field %)) errors))))

(defn edit-field [card field]
  (let [id (str "donor-edit-" (name field))
        error (error-for (:field-errors card) field)
        attrs {:id id :value (get-in card [:draft field] "") :disabled (= :saving (:save-status card))
               :aria-invalid (boolean error) :aria-describedby (when error (str id "-error"))
               :on-change #(rf/dispatch [:donors/edit-field field (.. % -target -value)])}]
    [:div {:class "donor-edit-field"}
     [:label {:for id} (get labels/fields field) (when (#{:entity-type :name :city} field) " *")]
     (cond (= field :entity-type)
           [:select attrs [:option {:value "individual"} "Osoba"] [:option {:value "business"} "Firma"] [:option {:value "organization"} "Organizacja"]]
           (= field :province)
           [:select attrs [:option {:value ""} "— nie podano —"]
            (for [value provinces/values] ^{:key value} [:option {:value value} value])]
           :else
           [:input (assoc attrs :type "text" :auto-complete "off" :required (boolean (#{:name :city} field)))])
     (when error [:p {:id (str id "-error") :class "donor-field-error" :role "alert"} error])]))

(defn edit-form [card csrf]
  (let [blocked? (or (#{:saving :conflict :uncertain} (:save-status card)) (seq (:field-errors card)))]
    [:form {:class "donor-edit-form" :no-validate true
            :on-submit (fn [e] (.preventDefault e) (rf/dispatch [:donors/card-save csrf]))}
     [:h3 "Edycja danych darczyńcy"]
     [:p "Pola oznaczone * są wymagane."]
     [:div {:class "donor-edit-grid"}
      (for [field events/editable-fields] ^{:key field} [edit-field card field])]
     (when-let [error (:save-error card)]
       [:div {:role "alert"}
        [:p (case error
              :conflict "Dane darczyńcy zmieniły się od otwarcia formularza. Twoje zmiany nie zostały zapisane. Zachowaj potrzebne zmiany z formularza, a następnie wczytaj aktualne dane."
              :uncertain "Nie udało się potwierdzić zapisu. Odśwież kartę, aby sprawdzić, czy zmiany zostały zapisane."
              :not-found "Nie znaleziono darczyńcy. Zmiany nie zostały zapisane."
              :too-large "Dane formularza są zbyt długie. Skróć wpisane wartości."
              "Sprawdź zaznaczone pola. Zmiany nie zostały zapisane.")]
        (when (#{:conflict :uncertain} error)
          [:button {:type "button" :on-click #(refresh! card)} "Wczytaj aktualne dane"])])
     (when (= :saving (:save-status card)) [:p {:role "status"} "Zapisywanie zmian…"])
     [:button {:type "submit" :disabled (boolean blocked?)} "Zapisz zmiany"]
     [:button {:type "button" :disabled (= :saving (:save-status card))
               :on-click #(rf/dispatch [:donors/edit-cancel])} "Anuluj edycję"]]))

(defn target-search [source {:keys [search status]}]
  (let [{:keys [query result]} search
        {:keys [offset limit]} query
        disabled? (not= status :idle)
        page! #(rf/dispatch [:donors/management-search (:search query) %])]
    [:<>
     [:form {:on-submit (fn [event]
                          (.preventDefault event)
                          (let [value (.. event -currentTarget -elements (namedItem "target") -value)]
                            (rf/dispatch [:donors/management-search (str/trim value) 0])))}
      [:label {:for "donor-merge-search"} "Nazwa aktywnego profilu"]
      [:input {:name "target" :id "donor-merge-search" :max-length 200 :disabled disabled? :auto-complete "off"}]
      [:button {:type "submit" :disabled disabled?} "Szukaj"]]
     (case (:status search)
       :loading [:p {:role "status"} "Wyszukiwanie profili…"]
       :error [:p {:role "alert"} "Nie udało się wyszukać profili. Spróbuj ponownie."]
       :ready (let [targets (remove #(= (:id source) (:id %)) (:donors result))]
                [:<>
                 (if (seq targets)
                   [:ul
                    (for [{:keys [id name city street]} targets]
                      ^{:key id} [:li [:button {:type "button" :disabled disabled?
                                                :on-click #(rf/dispatch [:donors/management-select id])}
                                       (str name (when (seq city) (str ", " city)) (when (seq street) (str ", " street)))]])]
                   [:p "Na tej stronie nie ma innych aktywnych profili."])
                 (when (or (pos? offset) (> (:total result) limit))
                   [:nav {:aria-label "Strony wyników wyszukiwania"}
                    [:button {:type "button" :disabled (or disabled? (zero? offset))
                              :on-click #(page! (max 0 (- offset limit)))} "Poprzednia strona"]
                    [:button {:type "button" :disabled (or disabled? (>= (+ offset limit) (:total result)))
                              :on-click #(page! (+ offset limit))} "Następna strona"]])])
       nil)]))

(defn merge-summary [card]
  (let [{:keys [profile management payments]} card
        {:keys [target choices status]} management
        fields (management/differences profile target)]
    (when target
      [:section {:aria-label "Podsumowanie połączenia"}
       [:p "Zostanie zachowany profil: " [:strong (:name target)]]
       [:p "Zostanie zarchiwizowany profil: " [:strong (:name profile)]]
       [:p "Cała historia wpłat zostanie przeniesiona do zachowanego profilu."
        (when (= :ready (:status payments)) (str " Wpłaty widoczne na karcie źródłowej: " (:total payments) "."))]
       (when (seq fields)
         [:fieldset {:disabled (not= :idle status)}
          [:legend "Wybierz wartość każdego różniącego się pola"]
          (for [field fields :let [id (str "merge-choice-" (name field))]]
            ^{:key field}
            [:div {:class "donor-edit-field"}
             [:label {:for id} (get labels/fields field)]
             [:select {:id id :value (get choices field "")
                       :on-change #(rf/dispatch [:donors/management-choice field (.. % -target -value)])}
              [:option {:value "" :disabled true} "Wybierz wartość"]
              [:option {:value "source"} (str "Z profilu archiwizowanego: " (audit-label (name field) (get profile field)))]
              [:option {:value "target"} (str "Z profilu zachowywanego: " (audit-label (name field) (get target field)))]]])])])))

(defn management-dialog [card csrf]
  (r/with-let [element (volatile! nil)
               opener (.-activeElement js/document)
               show! (fn [node]
                       (when (and node (not (.-open node)))
                         (vreset! element node)
                         (.showModal node)
                         (some-> (.querySelector node "[data-initial-focus]") .focus)))]
    (let [{:keys [kind status error] :as dialog} (:management card)
          merge? (= :merge kind)
          saving? (= :saving status)
          cancel! #(rf/dispatch [:donors/management-cancel])]
      [:dialog {:class "execution-dialog" :aria-labelledby "donor-management-heading" :aria-busy saving? :ref show!
                :on-cancel (fn [event] (.preventDefault event) (when-not saving? (cancel!)))}
       [:h3 {:id "donor-management-heading"} (if merge? "Połącz z innym profilem" "Archiwizuj profil")]
       (if merge?
         [:<> [target-search (:profile card) dialog] [merge-summary card]]
         [:p "Profil zniknie z domyślnej listy aktywnych darczyńców. Wpłaty i historia zmian pozostaną przy tym profilu."])
       (when error
         [:div {:role "alert"}
          [:p (case error
                :conflict "Dane profilu się zmieniły. Wczytaj aktualną kartę i porównaj profile ponownie."
                :uncertain "Nie udało się potwierdzić zapisu. Wczytaj aktualną kartę przed ponowną próbą."
                :not-found "Nie znaleziono profilu. Wczytaj aktualną kartę."
                "Nie udało się zapisać operacji. Sprawdź wybrane dane.")]
          (when (= :blocked status)
            [:button {:type "button" :on-click #(rf/dispatch [:donors/card-reload])} "Wczytaj aktualną kartę"])])
       (when saving? [:p {:role "status"} "Zapisywanie zmian…"])
       [:button {:type "button" :data-initial-focus true :disabled saving? :on-click cancel!} "Anuluj"]
       [:button {:type "button" :disabled (or (not= :idle status) (nil? (management/input card)))
                 :on-click #(rf/dispatch [:donors/management-save csrf])}
        (if merge? "Potwierdź połączenie" "Potwierdź archiwizację")]])
    (finally
      (when-let [node @element] (when (.-open node) (.close node)))
      (js/requestAnimationFrame
       (fn []
         (if (and opener (.-isConnected opener))
           (.focus opener)
           (some-> (.getElementById js/document "donor-detail-heading") .focus)))))))

(defn card [state refresh-session csrf]
  (let [profile (:profile state)
        saving? (= :saving (:save-status state))]
    [:section {:class "donor-details" :aria-labelledby "donor-detail-heading"}
     [:header {:class "donor-detail-heading"}
      [:h2 {:id "donor-detail-heading" :tab-index -1 :ref focus-heading} (or (:name profile) "Karta darczyńcy")]
      [:button {:type "button" :disabled saving?
                :on-click #(location/open! nil)} "Wróć do listy"]]
     (when-let [notice (get {:saved "Zapisano zmiany." :merged "Profile zostały połączone." :archived "Profil został zarchiwizowany."} (:notice state))]
       [:p {:role "status"} notice])
     (cond
       (= :loading (:status state)) [:p {:role "status"} "Pobieranie danych darczyńcy…"]
       (nil? profile) [read-error (get-in state [:payments :error]) #(refresh! state) refresh-session]
       :else
       [:<>
        [:section {:class "donor-profile-section" :aria-labelledby "donor-profile-heading"}
         [:h3 {:id "donor-profile-heading"} "Dane darczyńcy"]
         [:dl {:class "donor-profile"}
          (for [field (concat events/editable-fields [:is-active])]
            ^{:key field} [:div [:dt (get labels/fields field)]
                           [:dd (case field :entity-type (get labels/entity-types (get profile field))
                                      :is-active (if (:is-active profile) "Aktywny" "Archiwalny")
                                      (or (not-empty (get profile field)) "—"))]])]
         (if (:editing? state) [edit-form state csrf]
             [:div {:class "donor-detail-actions"}
              [:button {:type "button" :on-click #(rf/dispatch [:donors/edit-start])} "Edytuj dane"]
              [:button {:type "button" :disabled saving? :on-click #(refresh! state)} "Odśwież kartę"]
              (when (and (:is-active profile) (not (:editing? state)))
                [:<>
                 [:button {:type "button" :disabled saving? :on-click #(rf/dispatch [:donors/management-open :archive])} "Archiwizuj profil"]
                 [:button {:type "button" :disabled saving? :on-click #(rf/dispatch [:donors/management-open :merge])} "Połącz z innym profilem"]])])]
        (when (:management state) [management-dialog state csrf])
        ^{:key (:id profile)} [correspondence/panel state csrf]
        [payment-history state refresh-session]
        [change-history state refresh-session]])]))
