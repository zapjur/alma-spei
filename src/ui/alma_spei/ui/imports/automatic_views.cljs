(ns alma-spei.ui.imports.automatic-views
  (:require [alma-spei.common.contracts.reconciliation :as contract]
            [alma-spei.common.domain.currencies :as currencies]
            [alma-spei.ui.display :as display]
            [alma-spei.ui.imports.decision-views :as decisions]
            [alma-spei.ui.imports.review-location :as location]
            [re-frame.core :as rf]
            [reagent.core :as r]))

(def reasons {"stale-row-duplicate" "Zachowywany wiersz się zmienił. Wskaż go ponownie."
              "sender-format" "Nie można pewnie odczytać nazwy i adresu nadawcy."
              "identity-ambiguity" "Dane pasują do kilku profili lub różnią się od danych w bazie."
              contract/archived-identity-match "Pełna nazwa i adres pasują wyłącznie do profili archiwalnych."
              "donor-type" "Nowy darczyńca wymaga określenia typu: osoba, firma lub organizacja."
              "payment-ambiguity" "Możliwa powtórzona wpłata. Sama data i kwota nie wystarczają do jej pominięcia."
              "invalid-row" "Błędy w danych źródłowych — popraw plik."
              "unsupported-amount" "Kwota ujemna wymaga wyjaśnienia zasad zwrotów."
              "stale-catalog" "Baza zmieniła się po analizie. Potrzebna jest ponowna weryfikacja."
              "manual-review" "Ta pozycja wymaga potwierdzenia człowieka."})
(defn settings-form [state csrf]
  (r/with-let [policy (r/atom {:currency "" :new-donor-type nil})]
    [:form {:on-submit (fn [event] (.preventDefault event) (rf/dispatch [:decision/automatic-run csrf @policy]))}
     [:h3 "Ustawienia źródła — raz dla całego pliku"]
     [:p "Plik nie zawiera osobnych kolumn waluty i typu darczyńcy. Potwierdź walutę; typ nowych darczyńców możesz pozostawić do wyjaśnienia."]
     [:label {:for "automatic-currency"} "Waluta przelewów"
      [:select {:id "automatic-currency" :required true
                :value (:currency @policy) :on-change #(swap! policy assoc :currency (.. % -target -value))}
       [:option {:value ""} "— wybierz walutę —"]
       (for [currency currencies/values] ^{:key currency} [:option {:value currency} currency])]]
     [:label {:for "automatic-type"} "Typ nowych darczyńców, jeśli znany dla tego źródła"
      [:select {:id "automatic-type" :value (or (:new-donor-type @policy) "") :on-change #(swap! policy assoc :new-donor-type (not-empty (.. % -target -value)))}
       [:option {:value ""} "Nie wiem — pokaż wyjątki"] [:option {:value "individual"} "Osoby"]
       [:option {:value "business"} "Firmy"] [:option {:value "organization"} "Organizacje"]]]
     [:button {:type "submit" :class "button-primary" :disabled (= :loading (get-in state [:automation :status]))} "Dopasuj i pokaż podsumowanie"]]))
(defn queue-panel [{:keys [queue exact-matches exact-match-count exceptions limit offset counts policy batch]} busy?]
  (let [exact? (= "exact" queue)
        total (if exact? exact-match-count (:exceptions counts))
        go #(rf/dispatch [:decision/automatic-report %1 %2])]
    [:section {:aria-labelledby "reconciliation-queue-heading"}
     [:h3 {:id "reconciliation-queue-heading"} "Weryfikacja przelewów"]
     [:div {:role "group" :aria-label "Filtr przelewów"}
      [:button {:type "button" :aria-pressed (not exact?) :disabled busy?
                :on-click #(go 0 "exceptions")} (str "Do wyjaśnienia (" (:exceptions counts) ")")]
      [:button {:type "button" :aria-pressed exact? :disabled busy?
                :on-click #(go 0 "exact")} (str "Dopasowane w 100% (" exact-match-count ")")]]
     (when (zero? total)
       [:p (if exact? "Brak automatycznych dopasowań w 100%." "Brak przelewów do wyjaśnienia.")])
     (if exact?
       (for [{:keys [row donor]} exact-matches]
         ^{:key (str (:worksheet-index row) ":" (:row-number row))}
         [:article {:class "exception-card"}
          [:div [:strong (get-in row [:payload :sender])]
           [:p (str (or (display/calendar-date (get-in row [:payload :date])) "—") " · " (display/amount (get-in row [:payload :amount])) " " (:currency policy))]]
          [:div [:strong (:name donor)]
           [:p (str (:street donor) ", " (:postal-code donor) " " (:city donor))]]])
       (for [{:keys [row reason]} exceptions]
         ^{:key (str (:worksheet-index row) ":" (:row-number row))}
         [:article {:class "exception-card"}
          [:div [:strong (get-in row [:payload :sender])]
           [:p (str (or (display/calendar-date (get-in row [:payload :date])) "—") " · " (or (display/amount (get-in row [:payload :amount])) "—") " " (:currency policy))]
           [:p (get reasons reason (get reasons "manual-review"))]]
          [:button {:type "button" :disabled busy?
                    :on-click #(location/open! {:batch-id (:id batch) :offset offset
                                                :exception {:worksheet (:worksheet-index row) :row (:row-number row)}})} "Wyjaśnij tę pozycję"]]))
     (when (or (pos? offset) (> total limit))
       [:nav {:class "import-pagination" :aria-label "Strony przelewów"}
        [:button {:type "button" :disabled (or busy? (zero? offset))
                  :on-click #(go (max 0 (- offset limit)) queue)} "Poprzednia strona"]
        [:button {:type "button" :disabled (or busy? (>= (+ offset limit) total))
                  :on-click #(go (+ offset limit) queue)} "Następna strona"]])]))

(defn panel [state csrf]
  (let [{:keys [status error data]} (:automation state)
        counts (:counts data) busy? (or (= status :loading) (= :loading (get-in state [:work :status])))
        preview (:preview state)]
    [:section {:class "automatic-summary" :aria-busy busy?}
     [:div {:class "review-batch-bar"} [:strong (get-in state [:work :batch :original-filename])]
      [:button {:type "button" :class "button-quiet" :disabled busy? :on-click #(rf/dispatch [:decision/automatic-report 0 (:queue data)])} "Odśwież wyniki"]]
     (when busy? [:p {:role "status"} "Dopasowywanie darczyńców i sprawdzanie wpłat…"])
     (when error [:div {:role "alert"} [:p (get decisions/errors error "Nie udało się odczytać analizy.")]
                  [:p "Jeśli wynik jest nieznany, odśwież analizę. Nie powtarzamy zapisu automatycznie."]])
     (when (and data (not (:policy data)) (not (:ready data))) [settings-form state csrf])
     (when (and data (or (:policy data) (:ready data)))
       [:<>
        [:p {:class "field-help"} "Dopasowania i nowe profile zostały przygotowane automatycznie. Baza darczyńców i wpłat nie została jeszcze zmieniona."]
        [:dl {:class "automatic-counts"}
         (for [[field label] [[:matched "Dopasowane przelewy"] [:new-donors "Nowi darczyńcy"] [:new-payments "Nowe wpłaty"]
                              [:duplicates "Potwierdzone duplikaty"] [:exceptions "Do wyjaśnienia"]]]
           ^{:key field} [:div [:dt label] [:dd (get counts field)]])]
        (for [total (:totals data)] ^{:key (:currency total)} [:p {:class "automatic-total"} "Do dodania: " [:strong (display/amount (:amount total)) " " (:currency total)]])
        (if (:ready data)
          [:div {:class "next-step-card"}
           [:div [:h3 "Wszystko gotowe do zatwierdzenia"] [:p "Sprawdź pełną listę planowanych zmian. Zapis nastąpi dopiero po Twoim zatwierdzeniu."]]
           [:button {:type "button" :class "button-primary" :disabled (or busy? (= :loading (:status preview)))
                     :on-click #(rf/dispatch [:decision/automatic-preview csrf])} "Sprawdź zmiany i zatwierdź"]]
          [:button {:type "button" :disabled busy? :on-click #(rf/dispatch [:decision/automatic-run csrf (:policy data)])} "Uruchom dopasowanie ponownie"])
        [queue-panel data busy?]
        [decisions/error-text preview]])]))
