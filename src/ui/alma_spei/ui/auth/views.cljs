(ns alma-spei.ui.auth.views
  (:require [alma-spei.common.contracts.auth :as contract]
            [alma-spei.ui.donors.views :as donors]
            [alma-spei.ui.donors.location :as donor-location]
            [alma-spei.ui.donors.detail-events :as donor-detail]
            [alma-spei.ui.imports.views :as imports]
            [alma-spei.ui.imports.review-views :as review]
            [alma-spei.ui.imports.execution-views :as execution]
            [alma-spei.ui.imports.execution-location :as execution-location]
            [alma-spei.ui.imports.navigation :as navigation]
            [alma-spei.ui.mailings.views :as mailings]
            [alma-spei.ui.reports.views :as reports]
            [re-frame.core :as rf]
            [re-frame.db :as rf-db]
            [alma-spei.ui.imports.review-location :as review-location]
            [reagent.core :as r]))

(defn result-state [state action result]
  (let [own-account? (= (get-in state [:user :id]) (get-in result [:user :id]))
        auth-action? (#{:session :login :password :logout} action)
        state (cond-> (assoc state :busy false :error (when (and (= action :session) (nil? (:user result))) (:error state)) :temporary-password nil :temporary-account nil :notice nil)
                (contains? result :csrf) (assoc :csrf (:csrf result))
                auth-action? (assoc :user (:user result))
                (and own-account? (= action :edit)) (assoc :user (:user result))
                (and own-account? (= action :reset)) (assoc :user nil :users nil :screen :home)
                (= action :accounts) (assoc :users (:users result))
                (:temporary-password result) (assoc :temporary-password (:temporary-password result) :temporary-account (get-in result [:user :username]))
                (#{:login :password :logout} action) (assoc :screen :home :users nil)
                (= action :password) (assoc :notice "Hasło zostało zmienione.")
                (= action :edit) (assoc :notice (str "Zapisano zmiany konta " (get-in result [:user :username]) "."))
                (= action :logout) (assoc :review-route nil :execution-route nil :donor-route nil :accepted-hash ""))
        state (cond-> state
                (and (#{:session :login :password} action) (:review-route state) (:user state)
                     (not (get-in state [:user :password-change-required]))) (assoc :screen :review)
                (and (#{:session :login :password} action) (:donor-route state) (:user state)
                     (not (get-in state [:user :password-change-required]))) (assoc :screen :donors)
                (and (#{:session :login :password} action) (:execution-route state) (:user state)
                     (not (get-in state [:user :password-change-required]))) (assoc :screen :execution)
                (and (#{:session :login :password} action) (= "#reports" (:accepted-hash state)) (:user state)
                     (not (get-in state [:user :password-change-required]))) (assoc :screen :reports)
                (and (#{:session :login :password} action) (= "#mailings" (:accepted-hash state)) (:user state)
                     (not (get-in state [:user :password-change-required]))) (assoc :screen :mailings))]
    (if (and (:users state) (#{:create :edit :reset} action))
      (update state :users
              (fn [users]
                (let [changed (:user result)]
                  (if (some #(= (:id %) (:id changed)) users)
                    (mapv #(if (= (:id %) (:id changed)) changed %) users)
                    (conj (vec users) changed)))))
      state)))

(def session-ended "Sesja została zakończona. Zaloguj się ponownie.")
(declare purge-workspace!)

(defn end-session! [state]
  (let [csrf (:csrf @state)]
    (reset! state {:user nil :csrf csrf :busy false :screen :home :accepted-hash "" :error session-ended})
    (.replaceState js/history nil "" (str (.-pathname js/location) (.-search js/location)))
    (purge-workspace!)))

(defn request! [state action path method input]
  (let [request (js-obj)]
    (swap! state assoc :request request :busy true :error (when (= action :session) (:error @state))
           :notice nil :temporary-password nil :temporary-account nil)
    (-> (js/fetch path
                  (clj->js (cond-> {:method method :credentials "same-origin"
                                    :headers {"Content-Type" "application/json"
                                              "X-CSRF-Token" (:csrf @state)}}
                             input (assoc :body (js/JSON.stringify (clj->js input))))))
        (.then (fn [response]
                 (.then (.json response)
                        (fn [body] [(.-ok response) (.-status response) (js->clj body :keywordize-keys true)]))))
        (.then (fn [[ok? status result]]
                 (when (identical? request (:request @state))
                   (cond
                     (and (:user @state)
                          (or (= 401 status)
                              (and ok? (= :session action) (nil? (:user result)))
                              (and ok? (= :reset action) (= (get-in @state [:user :id]) (get-in result [:user :id])))))
                     (do (end-session! state) (swap! state assoc :csrf (or (:csrf result) (:csrf @state))))

                     ok? (do (swap! state result-state action result)
                             (when (and (= action :password) (= :home (:screen @state)) (= "#password" (.-hash js/location)))
                               (.replaceState js/history nil "" "#start")
                               (swap! state assoc :accepted-hash "#start"))
                             (when (and (= action :session) (= :accounts (:screen @state)) (get-in @state [:user :administrator]))
                               (request! state :accounts "/api/accounts" "GET" nil)))

                     :else (swap! state assoc :busy false :error (:message result))))))
        (.catch (fn [_]
                  (when (identical? request (:request @state))
                    (swap! state assoc :busy false :error "Nie udało się połączyć z serwerem. Spróbuj ponownie.")))))))

(defn field [label name type & [attrs]]
  [:label label [:input (merge {:name name :type type :required true} attrs)]])
(defn values [event]
  (.preventDefault event)
  (let [form (.-currentTarget event)
        data (js/FormData. form)]
    (.reset form)
    data))
(defn password-field [label name current?]
  [field label name "password" {:auto-complete (if current? "current-password" "new-password")
                                :min-length (if current? 1 8) :max-length 256}])
(defn policy [] [:p "Hasło: co najmniej 8 znaków, wielka litera, cyfra i symbol; bez spacji."])

(defn login-form [state]
  [:form {:on-submit (fn [event]
                       (let [form (.-currentTarget event)
                             _ (.preventDefault event)
                             data (js/FormData. form)]
                         (set! (.-value (.namedItem (.-elements form) "password")) "")
                         (request! state :login "/api/auth/login" "POST"
                                   {:username (.get data "username") :password (.get data "password")})))}
   [:h2 "Logowanie"]
   [field "Nazwa użytkownika" "username" "text" {:auto-complete "username" :max-length 64}]
   [password-field "Hasło" "password" true]
   [:button {:disabled (:busy @state)} "Zaloguj się"]])

(defn password-form [state]
  [:form {:on-submit (fn [event]
                       (let [data (values event)
                             password (.get data "password")]
                         (if-not (contract/password-valid? password)
                           (swap! state assoc :error "Nowe hasło nie spełnia wymagań.")
                           (if-not (= password (.get data "confirmation"))
                             (swap! state assoc :error "Nowe hasła muszą być takie same.")
                             (request! state :password "/api/auth/password" "POST"
                                       {:current-password (.get data "current") :password password})))))}
   [:h2 "Zmiana hasła"]
   (when (get-in @state [:user :password-change-required]) [:p "Przed rozpoczęciem pracy zmień hasło tymczasowe."])
   [policy]
   [password-field "Obecne hasło" "current" true]
   [password-field "Nowe hasło" "password" false]
   [password-field "Powtórz nowe hasło" "confirmation" false]
   [:button {:disabled (:busy @state)} "Zmień hasło"]])

(defn edit-form [state user]
  [:form {:key (str (:id user) (:display-name user) (:active user) (:administrator user))
          :on-submit (fn [event]
                       (let [data (values event)]
                         (when (js/confirm "Zapisać zmiany uprawnień i danych konta? Wyłączenie konta zakończy jego sesje.")
                           (request! state :edit (str "/api/accounts/" (:id user)) "PATCH"
                                     {:display-name (.get data "display-name")
                                      :active (= "on" (.get data "active"))
                                      :administrator (= "on" (.get data "administrator"))}))))}
   [:h3 (:username user)]
   [field "Nazwa wyświetlana" "display-name" "text" {:default-value (:display-name user) :max-length 120 :aria-label (str "Nazwa wyświetlana konta " (:username user))}]
   [:label [:input {:type "checkbox" :name "active" :default-checked (:active user) :aria-label (str "Konto aktywne: " (:username user))}] "Konto aktywne"]
   [:label [:input {:type "checkbox" :name "administrator" :default-checked (:administrator user) :aria-label (str "Może zarządzać kontami (administrator): " (:username user))}] "Może zarządzać kontami (administrator)"]
   [:button {:disabled (:busy @state) :aria-label (str "Zapisz konto " (:username user))} "Zapisz"]
   [:button {:type "button" :disabled (:busy @state) :aria-label (str "Resetuj hasło konta " (:username user))
             :on-click #(when (js/confirm "Zresetować hasło? Wszystkie sesje tego użytkownika zostaną zakończone.")
                          (request! state :reset (str "/api/accounts/" (:id user) "/reset-password") "POST" {}))}
    "Resetuj hasło"]])

(defn accounts [state]
  [:section
   [:h2 "Zarządzanie kontami"]
   (when-let [password (:temporary-password @state)]
     [:aside {:class "temporary-credential" :role "status"}
      [:h3 (str "Hasło tymczasowe dla konta " (:temporary-account @state))]
      [:p "Przekaż je bezpiecznie. Po zamknięciu nie będzie można go ponownie wyświetlić."]
      [:output password]
      [:button {:type "button" :on-click #(swap! state dissoc :temporary-password :temporary-account)} "Zamknij hasło"]])
   [:button {:disabled (:busy @state)
             :on-click #(request! state :accounts "/api/accounts" "GET" nil)} "Odśwież listę kont"]
   [:form {:on-submit (fn [event]
                        (let [data (values event)]
                          (request! state :create "/api/accounts" "POST"
                                    {:username (.get data "username") :display-name (.get data "display-name")
                                     :administrator (= "on" (.get data "administrator"))})))}
    [:h3 "Nowe konto"]
    [field "Nazwa użytkownika (niezmienna)" "username" "text" {:min-length 3 :max-length 64 :pattern "[A-Za-z0-9._-]{3,64}"}]
    [field "Nazwa wyświetlana" "display-name" "text" {:max-length 120}]
    [:label [:input {:name "administrator" :type "checkbox"}] "Może zarządzać kontami (administrator)"]
    [:button {:disabled (:busy @state)} "Utwórz konto"]]
   (for [user (:users @state)] ^{:key (:id user)} [edit-form state user])])

(defn can-navigate? []
  (let [card (get-in @rf-db/app-db [:donors :detail])]
    (and (not= :saving (:save-status card))
         (navigation/allow-leave!)
         (or (not (donor-detail/dirty? card))
             (js/confirm "Opuścić kartę darczyńcy i odrzucić niezapisane zmiany?")))))

(defn route-state [state hash]
  (let [revision (inc (get state :route-sequence 0))
        review (review-location/parse hash)
        execution (execution-location/parse hash)
        donor (donor-location/parse hash)
        section (get {"#new-import" :imports "#accounts" :accounts "#password" :password
                      "#reports" :reports "#mailings" :mailings} hash)]
    (assoc state :accepted-hash hash :route-sequence revision :temporary-password nil :temporary-account nil :notice nil
           :screen (cond execution :execution review :review donor :donors section section :else :home)
           :review-route (when review (assoc review :revision revision))
           :execution-route (when execution (assoc execution :revision revision))
           :donor-route donor)))

(defn accept-route! [state hash]
  (swap! state route-state hash))

(defn navigate! [state screen]
  (when (can-navigate?)
    (let [hash (get {:home "#start" :donors "#donors" :imports "#new-import" :accounts "#accounts"
                     :password "#password" :review "#review" :execution "#imports/history/0"
                     :reports "#reports" :mailings "#mailings"} screen)]
      (when (not= hash (.-hash js/location))
        (.pushState js/history nil "" hash))
      (accept-route! state hash)
      (case screen
        :donors (swap! state update :donor-route assoc :reset? true :revision (:route-sequence @state))
        :imports (rf/dispatch-sync [:imports/open])
        nil)
      true)))

(defn open-review! [state] (navigate! state :review))
(defn open-history! [state] (navigate! state :execution))

(defn hash-route! [state event]
  (let [hash (.-hash js/location)
        previous (.-hash (js/URL. (.-oldURL event)))]
    (when (not= hash (:accepted-hash @state))
      (if (can-navigate?)
        (do (accept-route! state hash)
            (when (and (= :accounts (:screen @state)) (get-in @state [:user :administrator]))
              (request! state :accounts "/api/accounts" "GET" nil)))
        (do (swap! state assoc :accepted-hash previous)
            (set! (.-hash js/location) previous))))))

(defn purge-workspace! []
  (rf/dispatch-sync [:reports/close])
  (rf/dispatch-sync [:mailings/close])
  (rf/dispatch-sync [:execution/close])
  (rf/dispatch-sync [:review/close])
  (rf/dispatch-sync [:imports/close])
  (rf/dispatch-sync [:donors/close]))

(defn lost-session? [db]
  (some #{:unauthenticated} [(get-in db [:donors :error]) (get-in db [:review :error])
                             (get-in db [:imports :error]) (get-in db [:execution :session-error])
                             (get-in db [:reports :session-error])
                             (get-in db [:mailings :session-error])]))

(defn nav-item [label active? disabled? action]
  [:button {:type "button" :class (str "sidebar-link" (when active? " is-active"))
            :aria-current (when active? "page") :disabled disabled? :on-click action} label])

(defn home [state disabled?]
  [:section {:class "home-screen" :aria-labelledby "home-heading"}
   [:header {:class "page-heading"}
    [:h2 {:id "home-heading"} "Od czego zaczynamy?"]
    [:p "Znajdź darczyńcę lub przygotuj import nowych przelewów."]]
   [:div {:class "task-grid"}
    [:article {:class "task-card"}
     [:span {:class "task-symbol" :aria-hidden true} "01"]
     [:h3 "Baza darczyńców"]
     [:p "Wyszukaj osobę lub organizację. Sprawdź dane kontaktowe i historię wpłat."]
     [:button {:type "button" :class "button-primary" :disabled disabled?
               :on-click #(navigate! state :donors)} "Znajdź darczyńcę"]]
    [:article {:class "task-card"}
     [:span {:class "task-symbol" :aria-hidden true} "02"]
     [:h3 "Nowe przelewy"]
     [:p "Prześlij plik. System dopasuje darczyńców, przygotuje nowe wpłaty i pokaże wyjątki."]
     [:button {:type "button" :class "button-primary" :disabled disabled?
               :on-click #(navigate! state :imports)} "Importuj przelewy"]]]
   [:section {:class "resume-card" :aria-labelledby "resume-heading"}
    [:div [:h3 {:id "resume-heading"} "Masz już rozpoczęty import?"]
     [:p "Wróć do sprawdzania wierszy albo zobacz wynik wcześniejszego importu."]]
    [:div {:class "resume-actions"}
     [:button {:type "button" :disabled disabled? :on-click #(open-review! state)} "Wznów weryfikację"]
     [:button {:type "button" :class "button-quiet" :disabled disabled? :on-click #(open-history! state)} "Historia importów"]]]
   [:div {:class "home-guide"}
    [:h3 "Jak działa import?"]
    [:ol
     [:li [:strong "Wybierz plik"] [:span "Prześlij przelewy z banku."]]
     [:li [:strong "Sprawdź dane"] [:span "Wyjaśnij tylko niejednoznaczne pozycje."]]
     [:li [:strong "Zatwierdź zmiany"] [:span "Najpierw zobaczysz pełne podsumowanie."]]]]])

(defn sidebar [state user screen disabled? busy]
  (r/with-let [expanded? (r/atom false)
               choose (fn [action] (when (action) (reset! expanded? false)))]
    [:aside {:class "app-sidebar" :aria-label "Panel aplikacji"}
     [:div {:class "brand"} [:img {:class "brand-logo" :src "/images/alma-spei-logo.png" :alt "Alma Spei — Hospicjum dla Dzieci"}]
      [:span {:class "brand-caption"} "Baza darczyńców"]]
     [:button {:type "button" :class "sidebar-toggle" :aria-expanded @expanded? :aria-controls "sidebar-navigation"
               :on-click #(swap! expanded? not)} (if @expanded? "Zamknij menu" "Menu")]
     [:div {:id "sidebar-navigation" :class (str "sidebar-menu" (when @expanded? " is-open"))}
      [:nav {:class "sidebar-nav" :aria-label "Nawigacja główna"}
       (when-not (:password-change-required user)
         [:<>
          [nav-item "Start" (= screen :home) disabled? #(choose (fn [] (navigate! state :home)))]
          [nav-item "Darczyńcy" (= screen :donors) disabled? #(choose (fn [] (navigate! state :donors)))]
          [nav-item "Zestawienia finansowe" (= screen :reports) disabled? #(choose (fn [] (navigate! state :reports)))]
          [nav-item "Listy wysyłkowe" (= screen :mailings) disabled? #(choose (fn [] (navigate! state :mailings)))]
          [:p {:class "nav-group-label"} "IMPORTY"]
          [nav-item "Nowy import" (= screen :imports) disabled? #(choose (fn [] (navigate! state :imports)))]
          [nav-item "Do weryfikacji" (= screen :review) disabled? #(choose (fn [] (open-review! state)))]
          [nav-item "Historia importów" (= screen :execution) disabled? #(choose (fn [] (open-history! state)))]
          [:p {:class "nav-group-label"} "USTAWIENIA"]
          [nav-item "Zmień hasło" (= screen :password) disabled? #(choose (fn [] (navigate! state :password)))]
          (when (:administrator user)
            [nav-item "Konta użytkowników" (= screen :accounts) disabled?
             #(choose (fn [] (when (navigate! state :accounts) (request! state :accounts "/api/accounts" "GET" nil) true)))])])]
      [:div {:class "sidebar-account"}
       [:span {:class "account-label"} "Zalogowano jako"] [:strong (:display-name user)]
       [:button {:type "button" :class "button-quiet" :disabled busy
                 :on-click #(do (purge-workspace!) (.replaceState js/history nil "" (str (.-pathname js/location) (.-search js/location)))
                                (request! state :logout "/api/auth/logout" "POST" {}))} "Wyloguj się"]]]]))

(defn panel []
  (r/with-let [state (r/atom (route-state {:busy true} (.-hash js/location)))
               watch-key (gensym)
               _ (add-watch rf-db/app-db watch-key
                            (fn [_ _ _ db]
                              (when (and (:user @state) (lost-session? db))
                                (js/setTimeout #(when (and (:user @state) (lost-session? @rf-db/app-db))
                                                  (end-session! state)
                                                  (request! state :session "/api/auth/session" "GET" nil))
                                               0))))
               hash-handler (fn [event] (hash-route! state event))
               _ (.addEventListener js/window "hashchange" hash-handler)
               _ (request! state :session "/api/auth/session" "GET" nil)]
    (let [{:keys [user csrf screen busy error notice]} @state
          disabled? (or busy (navigation/operation?))]
      [:div {:class (if user "workspace" "signin-shell")}
       (when user [sidebar state user screen disabled? busy])
       [:main {:id "workspace-content" :class (if user "workspace-content" "signin-content") :tab-index -1 :aria-busy busy}
        (when-not user
          [:div {:class "brand signin-brand"} [:img {:class "brand-logo" :src "/images/alma-spei-logo.png" :alt "Alma Spei — Hospicjum dla Dzieci"}]
           [:span {:class "brand-caption"} "Baza darczyńców"]])
        (when error [:p {:role "alert" :class "notice notice-error"} error])
        (when busy [:p {:role "status"} "Proszę czekać…"])
        (when notice [:p {:role "status"} notice])
        (cond
          (nil? csrf) [:button {:disabled busy :on-click #(request! state :session "/api/auth/session" "GET" nil)} "Ponów połączenie"]
          (nil? user) [login-form state]
          (or (:password-change-required user) (= screen :password)) [password-form state]
          (and (= screen :accounts) (:administrator user)) [accounts state]
          (= screen :execution) [execution/panel #(request! state :session "/api/auth/session" "GET" nil) csrf (:execution-route @state)]
          (= screen :review) [review/panel #(request! state :session "/api/auth/session" "GET" nil) (:review-route @state) csrf]
          (= screen :imports) [imports/panel #(request! state :session "/api/auth/session" "GET" nil) csrf]
          (= screen :donors) [donors/panel #(request! state :session "/api/auth/session" "GET" nil) csrf (:donor-route @state)]
          (= screen :reports) [reports/panel csrf]
          (= screen :mailings) [mailings/panel csrf]
          :else [home state disabled?])]])
    (finally (remove-watch rf-db/app-db watch-key) (.removeEventListener js/window "hashchange" hash-handler) (reset! state {}))))
