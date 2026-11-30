(ns alma-spei.ui.imports.navigation
  (:require [alma-spei.ui.imports.decision-events :as decisions]
            [alma-spei.ui.imports.execution-events :as execution]
            [re-frame.db :as db]))

(defn operation? [] (or (= :saving (get-in @db/app-db [:donors :detail :management :status]))
                        (execution/busy? (:execution @db/app-db)) (= :uploading (get-in @db/app-db [:imports :status]))
                        (and (= :loading (get-in @db/app-db [:review :automation :status]))
                             (= :reconcile (get-in @db/app-db [:review :automation :op])))))
(defn allow-leave! []
  (and (not (operation?))
       (let [state (:review @db/app-db)]
         (or (not (or (decisions/dirty? state) (decisions/busy? state)))
             (js/confirm (if (decisions/busy? state)
                           "Zapis jest w toku. Jeśli opuścisz wiersz, wróć do niego, aby sprawdzić wynik. Opuścić wiersz?"
                           "Opuścić wiersz i odrzucić niezapisane zmiany?"))))))
