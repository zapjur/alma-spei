(ns alma-spei.ui.reports.views
  (:require [alma-spei.ui.display :as display]
            [alma-spei.ui.donors.location :as donor-location]
            [alma-spei.ui.imports.execution-location :as execution-location]
            [alma-spei.ui.reports.events :as events]
            [clojure.string :as str]
            [re-frame.core :as rf]
            [reagent.core :as r]))

(def ^:private messages
  {:validation "Sprawdź wartości filtrów."
   :forbidden "Brak dostępu do zestawienia. Odśwież stronę i spróbuj ponownie."
   :unauthenticated display/session-ended
   :export-limit "Raport zawiera ponad 5000 wpłat. Zawęź kryteria i spróbuj ponownie."})

(defn- request-status [{:keys [status error errors]}]
  (cond
    (seq errors) [:ul {:role "alert" :class "notice notice-error"}
                  (for [message (distinct (map :message errors))]
                    ^{:key message} [:li message])]
    error [:p {:role "alert" :class "notice notice-error"}
           (get messages error "Nie udało się pobrać danych. Spróbuj ponownie.")]
    (= status :loading) [:p {:role "status"} "Proszę czekać…"]))

(defn- input [label state field attrs]
  [:label label
   [:input (merge attrs {:value (get @state field)
                         :on-change #(swap! state assoc field (.. % -target -value))})]])

(defn- select-field [label state field choices]
  [:label label
   [:select {:value (get @state field)
             :on-change #(swap! state assoc field (.. % -target -value))}
    (for [[value text] choices] ^{:key value} [:option {:value value} text])]])

(defn- data-table [caption headings rows]
  [:div {:class "import-table-scroll"}
   [:table {:class "import-table"}
    [:caption caption]
    [:thead [:tr (for [heading headings] ^{:key heading} [:th {:scope "col"} heading])]]
    [:tbody
     (for [[key cells] rows]
       ^{:key key} [:tr (map-indexed (fn [index cell] ^{:key index} [:td cell]) cells)])]]])

(defn- pagination [label offset next? change!]
  (when (or (pos? offset) next?)
    [:nav {:class "report-pagination" :aria-label label}
     [:button {:type "button" :disabled (zero? offset) :on-click #(change! (max 0 (- offset 25)))} "Poprzednia"]
     [:span (str "Strona " (inc (quot offset 25)))]
     [:button {:type "button" :disabled (not next?) :on-click #(change! (+ offset 25))} "Następna"]]))

(defn- period-label [grain date]
  (if (= grain "year") (subs date 0 4)
      (str (subs date 5 7) "." (subs date 0 4))))

(defn- source-location [{:keys [worksheet-index row-number]}]
  (str "Arkusz " worksheet-index ", wiersz " row-number))

(defn- bank-results [bank draft]
  (when-let [{:keys [totals payments total-payments]} (:data bank)]
    (let [{:keys [offset filters]} (:criteria bank)]
      (if (zero? total-payments)
        [:p {:role "status"} "Brak wpłat spełniających kryteria."]
        [:<>
         [data-table "Sumy wpłat bankowych" ["Okres" "Waluta" "Kwota" "Liczba wpłat"]
          (map (fn [{:keys [period-start currency amount payment-count]}]
                 [(str period-start currency) [(period-label (:grain filters) period-start) currency
                                               (display/amount amount) payment-count]]) totals)]
         [data-table "Wpłaty bankowe" ["Data wpłaty" "Waluta" "Kwota" "Darczyńca" "Źródło"]
          (map (fn [{:keys [payment-id donor-id received-on amount currency provenance]}]
                 [payment-id [(display/calendar-date received-on) currency (display/amount amount)
                              [:a {:href (donor-location/fragment donor-id)
                                   :aria-label (str "Otwórz kartę darczyńcy, wpłata z " (display/calendar-date received-on))} "Otwórz kartę"]
                              (when provenance
                                [:a {:href (execution-location/fragment {:mode :batch :batch-id (:batch-id provenance)})}
                                 (source-location provenance)])]]) payments)]
         [pagination "Strony wpłat bankowych" offset (< (+ offset 25) total-payments)
          #(when (events/downloadable? bank @draft) (rf/dispatch [:reports/bank @draft %]))]]))))

(defn- bank-panel [draft bank download csrf]
  (let [loading? (= :loading (:status bank))
        downloading? (= :loading (:status download))
        matches? (events/downloadable? bank @draft)]
    [:section
     [:form {:class "report-filters"
             :on-submit #(do (.preventDefault %) (rf/dispatch [:reports/bank @draft 0]))}
      [input "Data od" draft :from {:type "date" :required true}]
      [input "Data do" draft :to {:type "date" :required true}]
      [select-field "Grupowanie" draft :grain [["month" "Miesięczne"] ["year" "Roczne"]]]
      [input "Minimalna kwota" draft :minimum {:type "text" :input-mode "decimal" :max-length 21}]
      [select-field "Status darczyńcy" draft :donor-status [["all" "Wszyscy"] ["active" "Aktywni"] ["archived" "Archiwalni"]]]
      [:button {:type "submit" :disabled loading?} "Pokaż zestawienie"]]
     [request-status bank]
     [:div {:class "report-actions"}
      (for [[format label] [["csv" "Pobierz CSV"] ["xlsx" "Pobierz XLSX"]]]
        ^{:key format} [:button {:type "button" :disabled (or downloading? (not matches?))
                                 :on-click #(rf/dispatch [:reports/download @draft format csrf])} label])]
     [request-status download]
     (when (and (:data bank) (not matches?))
       [:p {:role "status"} "Zastosuj zmienione filtry, aby odświeżyć zestawienie i pobrać plik."])
     (when matches? [bank-results bank draft])]))

(defn- evidence-rows [evidence]
  (let [{:keys [kind]} (:criteria evidence)
        rows (get-in evidence [:data :rows])
        present {"present" "Podano" "absent" "Brak" "unknown" "Nie ustalono"}]
    (if (empty? rows)
      [:p {:role "status"} "Brak zapisów spełniających kryteria."]
      (let [[caption headings cells]
            (case kind
              "tax-source" ["Wykaz 1,5%" ["Wpis" "Podatnik" "Małżonek" "Kwota w pliku" "Źródło"]
                            (fn [{:keys [taxpayer-presence spouse-presence source-amount]}]
                              [(cond
                                 (= "absent" taxpayer-presence spouse-presence) "Anonimowy"
                                 (some #{"present"} [taxpayer-presence spouse-presence]) "Z danymi"
                                 :else "Nie ustalono")
                               (get present taxpayer-presence) (get present spouse-presence)
                               (if source-amount (str/replace source-amount "." ",") "—")])]
              "tax-evidence" ["Identyfikacja 1,5%" ["Rola" "Rok podatkowy" "Darczyńca" "Źródło"]
                              (fn [{:keys [subject-role tax-year donor-id]}]
                                [(if (= subject-role "taxpayer") "Podatnik" "Małżonek") (or tax-year "Nie ustalono")
                                 (if donor-id [:a {:href (donor-location/fragment donor-id)} "Otwórz kartę"] "Nie powiązano")])]
              "historical-observation" ["Obserwacje historyczne" ["Rok" "Kolumna" "Wartość w pliku" "Źródło"]
                                        (fn [{:keys [year column-index value]}] [(or year "—") column-index value])])]
        [data-table caption headings
         (map (fn [{:keys [provenance column-index subject-role] :as row}]
                [(pr-str [provenance column-index subject-role]) (conj (cells row) (source-location provenance))]) rows)]))))

(defn- source-panel [draft batches evidence]
  (let [page (:data batches)
        choices (events/eligible-batches (:batches page))
        {:keys [batch kind year]} @draft
        criteria (when batch (events/evidence-criteria batch kind year))
        current? (and (:data evidence) (= criteria (dissoc (:criteria evidence) :offset)))
        offset (get-in evidence [:criteria :offset] 0)]
    [:section
     [request-status batches]
     (when (and (:error batches) (not= :loading (:status batches)))
       [:button {:type "button" :on-click #(rf/dispatch [:reports/batches (get-in batches [:criteria :offset] 0)])} "Ponów pobieranie importów"])
     (when page
       [:<>
        [:form {:class "report-filters"
                :on-submit #(do (.preventDefault %) (rf/dispatch [:reports/evidence criteria 0]))}
         [:label "Plik źródłowy"
          [:select {:value (or (:id batch) "") :required true
                    :on-change #(let [id (.. % -target -value)
                                      selected (some (fn [candidate] (when (= id (:id candidate)) candidate)) choices)]
                                  (reset! draft {:batch selected :kind (if (= "tax" (:source-type selected))
                                                                         "tax-source" "historical-observation") :year ""}))}
           [:option {:value ""} "Wybierz import"]
           (for [{:keys [id original-filename created-at]} (cond-> choices
                                                             (and batch (not (some #(= (:id %) (:id batch)) choices))) (conj batch))]
             ^{:key id} [:option {:value id} (str original-filename " · " (display/timestamp created-at))])]]
         (when (= "tax" (:source-type batch))
           [select-field "Dane z wykazu 1,5%" draft :kind [["tax-source" "Kwoty źródłowe"] ["tax-evidence" "Identyfikacja"]]])
         (when (= kind "tax-evidence") [input "Rok podatkowy" draft :year {:type "text" :input-mode "numeric" :max-length 4}])
         [:button {:type "submit" :disabled (or (nil? batch) (= :loading (:status evidence)))} "Pokaż dane źródłowe"]]
        [pagination "Strony historii importów" (:offset page) (< (+ (:offset page) (:limit page)) (:total page))
         #(rf/dispatch [:reports/batches %])]
        (when (and (empty? choices) (nil? batch))
          [:p {:role "status"} "Na tej stronie historii nie ma dostępnych plików bazy głównej ani wykazu 1,5%."])])
     [request-status evidence]
     (when current?
       [:<>
        (when (= kind "tax-source") [:p "Kwoty z anonimowych wierszy są widoczne w wykazie. Suma za okres wymaga potwierdzonego roku i waluty."])
        [evidence-rows evidence]
        [pagination "Strony danych źródłowych" offset (get-in evidence [:data :has-more])
         #(rf/dispatch [:reports/evidence criteria %])]])]))

(defn- focus-heading [node] (when node (.focus node)))

(defn panel [csrf]
  (r/with-let [year (.getFullYear (js/Date.))
               draft (r/atom {:from (str year "-01-01") :to (str year "-12-31") :grain "month" :minimum "" :donor-status "all"})
               source (r/atom {:batch nil :year ""})
               section (r/atom :bank)
               state (rf/subscribe [:reports/state])
               _ (rf/dispatch [:reports/bank @draft 0])]
    [:section {:class "report-screen" :aria-labelledby "reports-heading"}
     [:header {:class "page-heading"}
      [:h2 {:id "reports-heading" :tab-index -1 :ref focus-heading} "Zestawienia finansowe"]]
     [:div {:class "report-actions" :role "group" :aria-label "Rodzaj zestawienia"}
      [:button {:type "button" :aria-pressed (= :bank @section) :on-click #(reset! section :bank)} "Wpłaty bankowe"]
      [:button {:type "button" :aria-pressed (= :sources @section)
                :on-click #(do (reset! section :sources)
                               (when-not (:batches @state) (rf/dispatch [:reports/batches 0])))} "Dane źródłowe"]]
     (if (= :bank @section)
       [bank-panel draft (:bank @state) (:download @state) csrf]
       [source-panel source (:batches @state) (:evidence @state)])]
    (finally (rf/dispatch-sync [:reports/close]))))
