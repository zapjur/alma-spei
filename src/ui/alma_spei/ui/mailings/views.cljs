(ns alma-spei.ui.mailings.views
  (:require [alma-spei.ui.display :as display]
            [alma-spei.ui.mailings.events :as events]
            [clojure.string :as str]
            [re-frame.core :as rf]
            [reagent.core :as r]))

(def ^:private messages
  {:validation "Sprawdź kryteria listy wysyłkowej."
   :forbidden "Brak dostępu do listy. Odśwież stronę i spróbuj ponownie."
   :unauthenticated display/session-ended
   :stale "Podgląd wygasł lub lista odbiorców się zmieniła. Wczytaj podgląd ponownie."
   :selection-limit "Lista przekracza limit eksportu. Zawęź kryteria lub sprawdź adresy."
   :uncertain "Nie udało się potwierdzić pobrania. Sprawdź historię przed ponowieniem."})

(defn- request-status [{:keys [status error errors]} loading-text]
  (cond
    (seq errors) [:ul {:role "alert" :class "notice notice-error"}
                  (for [message (distinct (map :message errors))]
                    ^{:key message} [:li message])]
    error [:p {:role "alert" :class "notice notice-error"}
           (get messages error "Nie udało się pobrać danych. Spróbuj ponownie.")]
    (= status :loading) [:p {:role "status"} loading-text]))

(defn- year-input [label draft field]
  [:label label
   [:input {:type "text" :input-mode "numeric" :max-length 4 :value (get @draft field "")
            :on-change #(swap! draft assoc field (.. % -target -value))}]])

(defn- table [caption headings rows]
  [:div {:class "import-table-scroll mailing-table-scroll" :tab-index 0 :role "region" :aria-label caption}
   [:table {:class "import-table mailing-table"}
    [:caption caption]
    [:thead [:tr (for [heading headings] ^{:key heading} [:th {:scope "col"} heading])]]
    [:tbody
     (for [[key cells] rows]
       ^{:key key} [:tr (map-indexed (fn [index content] ^{:key index} [:td content]) cells)])]]])

(defn- pagination [label {:keys [offset limit]} total disabled? change!]
  (let [next? (< (+ offset limit) total)]
    (when (or (pos? offset) next?)
      [:nav {:class "mailing-actions" :aria-label label}
       [:button {:type "button" :disabled (or disabled? (zero? offset))
                 :on-click #(change! (max 0 (- offset limit)))} "Poprzednia"]
       [:span (str "Strona " (inc (quot offset limit)))]
       [:button {:type "button" :disabled (or disabled? (not next?))
                 :on-click #(change! (+ offset limit))} "Następna"]])))

(defn- preview-results [preview draft downloading?]
  (let [{:keys [rows row-count skipped-incomplete-profiles skipped-incomplete-groups] :as data} (:data preview)]
    (when data
      [:<>
       [:dl {:class "mailing-counts" :aria-label "Podsumowanie listy"}
        [:div [:dt "Koperty"] [:dd row-count]]
        [:div [:dt "Pominięte profile bez pełnego adresu"] [:dd skipped-incomplete-profiles]]
        [:div [:dt "Pominięte grupy bez pełnego adresu"] [:dd skipped-incomplete-groups]]]
       (if (seq rows)
         [table "Odbiorcy wysyłki" ["Adresat" "Rodzaj" "Ulica" "Kod pocztowy" "Miejscowość"]
          (map-indexed (fn [index {:keys [kind recipient street postal-code city]}]
                         [index [recipient (if (= kind "group") "Grupa korespondencyjna" "Pojedynczy odbiorca")
                                 street postal-code city]]) rows)]
         [:p {:role "status"} "Brak odbiorców na tej stronie."])
       [pagination "Strony odbiorców" data row-count downloading?
        #(rf/dispatch [:mailings/preview @draft %])]])))

(defn- filters-label [{:keys [bank-year tax-year]}]
  (let [parts (cond-> []
                bank-year (conj (str "Rok wpłaty " bank-year))
                tax-year (conj (str "Rok podatkowy " tax-year)))]
    (if (seq parts) (str/join " · " parts) "Bez filtrowania według roku")))

(defn- history-panel [{:keys [data status] :as history}]
  (let [loading? (= :loading status)]
    [:section {:class "mailing-section" :aria-labelledby "mailing-history-heading" :aria-busy loading?}
     [:div {:class "mailing-actions"}
      [:h3 {:id "mailing-history-heading"} "Historia eksportów"]
      [:button {:type "button" :class "button-quiet" :disabled loading?
                :on-click #(rf/dispatch [:mailings/history 0])} "Odśwież historię"]]
     [request-status history "Wczytywanie historii…"]
     (when data
       [:<>
        (if (seq (:exports data))
          [table "Wygenerowane listy" ["Data" "Pracownik" "Format" "Koperty" "Kryteria"]
           (map (fn [{:keys [id created-at creator-name format row-count filters]}]
                  [id [(display/timestamp created-at) creator-name (str/upper-case format)
                       row-count (filters-label filters)]]) (:exports data))]
          [:p {:role "status"} "Nie wygenerowano jeszcze żadnych list."])
        [pagination "Strony historii eksportów" data (:total data) loading?
         #(rf/dispatch [:mailings/history %])]])]))

(defn- focus-heading [node] (when node (.focus node)))

(defn panel [csrf]
  (r/with-let [draft (r/atom {})
               state (rf/subscribe [:mailings/state])
               _ (rf/dispatch [:mailings/history 0])]
    (let [{:keys [preview export history]} @state
          downloading? (= :loading (:status export))
          previewing? (= :loading (:status preview))
          current? (and (:data preview) (= (events/filters @draft) (get-in preview [:data :filters])))
          can-download? (events/downloadable? preview @draft)]
      [:section {:class "mailing-screen" :aria-labelledby "mailing-heading"}
       [:header {:class "page-heading"}
        [:h2 {:id "mailing-heading" :tab-index -1 :ref focus-heading} "Listy wysyłkowe"]]
       [:section {:class "mailing-section" :aria-label "Podgląd listy wysyłkowej" :aria-busy previewing?}
        [:form {:class "mailing-filters"
                :on-submit #(do (.preventDefault %) (rf/dispatch [:mailings/preview @draft 0]))}
         [:fieldset {:disabled downloading?}
          [year-input "Rok wpłaty bankowej" draft :bank-year]
          [year-input "Rok podatkowy 1,5%" draft :tax-year]
          [:button {:type "submit" :disabled previewing?} "Pokaż podgląd"]]]
        [request-status preview "Wczytywanie podglądu…"]
        (when (and (:data preview) (not current?))
          [:p {:role "status"} "Kryteria się zmieniły. Wczytaj podgląd ponownie."])
        (when current? [preview-results preview draft downloading?])
        (when (:data preview)
          [:div {:class "mailing-actions"}
           (for [[format label] [["csv" "Pobierz CSV"] ["xlsx" "Pobierz XLSX"]]]
             ^{:key format} [:button {:type "button" :disabled (or downloading? (not can-download?))
                                      :on-click #(rf/dispatch [:mailings/download @draft format csrf])} label])])
        [request-status export "Przygotowywanie pliku…"]
        (when (= :ready (:status export))
          [:p {:role "status"} "Rozpoczęto pobieranie pliku."])]
       [history-panel history]])
    (finally (rf/dispatch-sync [:mailings/close]))))
