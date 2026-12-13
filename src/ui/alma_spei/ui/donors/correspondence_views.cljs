(ns alma-spei.ui.donors.correspondence-views
  (:require [alma-spei.common.contracts.correspondence :as contract]
            [alma-spei.common.validation :as validation]
            [alma-spei.ui.donors.correspondence-events :as events]
            [alma-spei.ui.donors.location :as location]
            [clojure.string :as str]
            [re-frame.core :as rf]
            [reagent.core :as r]))

(defn donor-description [donor]
  (str/join ", " (remove str/blank? [(:name donor) (:street donor) (:postal-code donor) (:city donor)])))

(defn candidate-list [rows selected disabled? & [locked-id]]
  [:ul {:class "correspondence-candidates"}
   (for [donor rows :let [id (:id donor)]]
     ^{:key id}
     [:li [:label [:input {:type "checkbox" :checked (contains? selected id) :disabled (or disabled? (= id locked-id))
                           :on-change #(rf/dispatch [:donors/group-toggle donor])}]
           " " (donor-description donor)]])])

(defn suggestion-panel [dialog csrf]
  (let [{:keys [status rows next-cursor]} (:suggestions dialog) disabled? (not= :idle (:status dialog))]
    [:section {:aria-labelledby "group-suggestions-heading"}
     [:h4 {:id "group-suggestions-heading"} "Podpowiedzi spod tego samego adresu"]
     [:p "Wspólny adres nie oznacza automatycznego połączenia. Wybierz osoby, które mają otrzymywać wspólną korespondencję."]
     (case status
       :loading [:p {:role "status"} "Pobieranie podpowiedzi…"]
       :error [:div {:role "alert"} "Nie udało się pobrać podpowiedzi."
               [:button {:type "button" :disabled disabled? :on-click #(rf/dispatch [:donors/group-suggestions csrf false])} "Spróbuj ponownie"]]
       :ready [:<> (when (empty? rows) [:p "Brak podpowiedzi na tej stronie."])
               [candidate-list rows (:selected dialog) disabled? (when-not (:group dialog) (:anchor-id dialog))]
               (when next-cursor [:button {:type "button" :disabled disabled? :on-click #(rf/dispatch [:donors/group-suggestions csrf true])} "Szukaj dalej"])]
       nil)]))

(defn search-panel [dialog]
  (let [{:keys [status result query]} (:search dialog) disabled? (not= :idle (:status dialog))
        {:keys [offset limit search]} query]
    [:section {:aria-labelledby "group-search-heading"}
     [:h4 {:id "group-search-heading"} "Wyszukaj aktywnego darczyńcę"]
     [:form {:on-submit (fn [e] (.preventDefault e)
                          (rf/dispatch [:donors/group-search (str/trim (.. e -currentTarget -elements (namedItem "group-search") -value)) 0]))}
      [:label {:for "group-search"} "Nazwa, nazwisko lub adres"]
      [:input {:id "group-search" :name "group-search" :type "search" :max-length 200 :disabled disabled?}]
      [:button {:type "submit" :disabled disabled?} "Szukaj"]]
     (case status
       :loading [:p {:role "status"} "Wyszukiwanie…"]
       :error [:p {:role "alert"} "Nie udało się wyszukać darczyńców. Spróbuj ponownie."]
       :ready [:<> (when (empty? (:donors result)) [:p "Brak wyników na tej stronie."])
               [candidate-list (:donors result) (:selected dialog) disabled? (when-not (:group dialog) (:anchor-id dialog))]
               [:nav {:aria-label "Strony wyników wyszukiwania"}
                [:button {:type "button" :disabled (or disabled? (zero? offset))
                          :on-click #(rf/dispatch [:donors/group-search search (max 0 (- offset limit))])} "Poprzednia"]
                [:button {:type "button" :disabled (or disabled? (>= (+ offset limit) (:total result)))
                          :on-click #(rf/dispatch [:donors/group-search search (+ offset limit)])} "Następna"]]]
       nil)]))

(defn group-dialog [dialog csrf]
  (r/with-let [element (volatile! nil)
               opener (.-activeElement js/document)
               _ (rf/dispatch [:donors/group-suggestions csrf false])
               show! (fn [node] (when (and node (not (.-open node)))
                                  (vreset! element node) (.showModal node)
                                  (some-> (.querySelector node "[data-initial-focus]") .focus)))]
    (let [{:keys [group header primary selected status error]} dialog
          saving? (= :saving status) blocked? (= :blocked status)
          body (events/payload dialog)
          dissolve? (and group (< (count selected) 2))
          valid? (or dissolve? (validation/valid? (if group contract/update-input contract/group-input)
                                                  (cond-> body group (assoc :version (:version group)))))
          cancel! #(rf/dispatch [:donors/group-cancel])
          submit! #(when (or (not dissolve?) (js/confirm "W grupie pozostanie mniej niż dwóch członków. Rozwiązać grupę?"))
                     (rf/dispatch [:donors/group-save csrf (boolean dissolve?)]))]
      [:dialog {:class "execution-dialog correspondence-dialog" :aria-labelledby "group-dialog-heading" :aria-busy saving? :ref show!
                :on-cancel (fn [e] (.preventDefault e) (when-not saving? (cancel!)))}
       [:h3 {:id "group-dialog-heading"} (if group "Edytuj grupę korespondencyjną" "Utwórz grupę korespondencyjną")]
       [:p "Grupa dotyczy tylko wspólnej korespondencji. Historia wpłat każdego darczyńcy pozostaje osobna."]
       [:label {:for "group-header"} "Nagłówek przesyłki"]
       [:input {:id "group-header" :value header :max-length 500 :disabled (not= :idle status)
                :on-change #(rf/dispatch [:donors/group-field :header (.. % -target -value)])}]
       [:h4 "Wybrani darczyńcy"]
       (when-not group [:p "Bieżący darczyńca pozostaje w nowej grupie."])
       (if (seq selected) [candidate-list (sort-by (juxt :name :id) (vals selected)) selected (not= :idle status) (when-not group (:anchor-id dialog))]
           [:p "Nie wybrano darczyńców."])
       [:label {:for "group-primary"} "Główny adresat"]
       [:select {:id "group-primary" :value primary :disabled (not= :idle status)
                 :on-change #(rf/dispatch [:donors/group-field :primary (.. % -target -value)])}
        [:option {:value ""} "— wybierz adresata —"]
        (for [donor (sort-by (juxt :name :id) (vals selected))]
          ^{:key (:id donor)} [:option {:value (:id donor)} (:name donor)])]
       [suggestion-panel dialog csrf]
       [search-panel dialog]
       (when error [:div {:role "alert"}
                    [:p (case error
                          :conflict "Dane grupy się zmieniły lub wybrany darczyńca należy do innej grupy. Wczytaj aktualne dane."
                          :uncertain "Nie udało się potwierdzić zapisu. Wczytaj aktualne dane przed ponowną próbą."
                          :not-found "Nie znaleziono grupy. Wczytaj aktualne dane."
                          "Nie udało się zapisać grupy. Sprawdź wybrane dane.")]
                    (when blocked? [:button {:type "button" :on-click #(do (rf/dispatch [:donors/group-load csrf])
                                                                           (rf/dispatch [:donors/card-retry :history]))} "Wczytaj aktualne dane"])])
       (when saving? [:p {:role "status"} "Zapisywanie grupy…"])
       (when (and (not dissolve?) (not valid?)) [:p "Podaj nagłówek, wybierz od 2 do 100 różnych darczyńców i głównego adresata."])
       [:button {:type "button" :data-initial-focus true :disabled saving? :on-click cancel!} "Anuluj"]
       [:button {:type "button" :disabled (or (not= :idle status) (not valid?)) :on-click submit!}
        (if dissolve? "Rozwiąż grupę" "Zapisz grupę")]])
    (finally
      (when-let [node @element] (when (.-open node) (.close node)))
      (js/requestAnimationFrame (fn [] (if (and opener (.-isConnected opener)) (.focus opener)
                                           (some-> (.getElementById js/document "donor-detail-heading") .focus)))))))

(defn panel [card csrf]
  (r/with-let [_ (rf/dispatch [:donors/group-load csrf])]
    (let [{:keys [status data dialog notice]} (:correspondence card) group (:group data)]
      [:section {:class "correspondence-section" :aria-labelledby "correspondence-heading" :aria-busy (= status :loading)}
       [:h3 {:id "correspondence-heading"} "Grupa korespondencyjna"]
       (when notice [:p {:role "status"} notice])
       (case status
         :loading [:p {:role "status"} "Pobieranie grupy…"]
         :error [:div {:role "alert"} [:p "Nie udało się pobrać grupy korespondencyjnej."]
                 [:button {:type "button" :on-click #(rf/dispatch [:donors/group-load csrf])} "Spróbuj ponownie"]]
         :ready [:<>
                 (if group
                   [:<> [:p "Nagłówek: " [:strong (:mailing-header group)]]
                    [:ul (for [donor (:members data)] ^{:key (:id donor)}
                              [:li [:button {:type "button" :class "donor-name" :on-click #(location/open! (:id donor))} (:name donor)]
                               (when (= (:id donor) (:primary-donor-id group)) " — główny adresat")])]]
                   [:p "Ten darczyńca nie należy do grupy korespondencyjnej."])
                 (when (:is-active (:profile card))
                   [:button {:type "button" :disabled (or (:editing? card) (:management card) (= :saving (:save-status card)))
                             :on-click #(rf/dispatch [:donors/group-open])}
                    (if group "Edytuj grupę" "Utwórz grupę")])]
         nil)
       (when dialog [group-dialog dialog csrf])])))
