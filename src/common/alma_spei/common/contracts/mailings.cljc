(ns alma-spei.common.contracts.mailings
  (:require [alma-spei.common.contracts.donors :as donors]
            [alma-spei.common.validation :as validation]))

(def year [:int {:min 1 :max 9999}])
(def filters [:map {:closed true}
              [:bank-year {:optional true} year]
              [:tax-year {:optional true} year]])
(def page-fields [[:limit {:optional true} [:int {:min 1 :max 100}]]
                  [:offset {:optional true} [:int {:min 0 :max 2147483647}]]])
(def preview-query (into filters page-fields))
(def history-query (into [:map {:closed true}] page-fields))
(def format-type [:enum "csv" "xlsx"])
(def preview-token [:re #"^[0-9]{1,12}\.[A-Za-z0-9_-]{43}$"])
(def export-request [:map {:closed true} [:format format-type] [:filters filters] [:preview-token preview-token]])

(def recipient [:map {:closed true}
                [:kind [:enum "donor" "group"]]
                [:recipient donors/required-text]
                [:street donors/required-text]
                [:postal-code donors/required-text]
                [:city donors/required-text]])
(def nonnegative [:int {:min 0}])
(def preview-response [:map {:closed true}
                       [:rows [:vector recipient]]
                       [:row-count nonnegative]
                       [:skipped-incomplete-profiles nonnegative]
                       [:skipped-incomplete-groups nonnegative]
                       [:filters filters]
                       [:preview-token preview-token] [:offset nonnegative] [:limit [:int {:min 1}]]])
(def history-response [:map {:closed true}
                       [:exports [:vector [:map {:closed true}
                                           [:id donors/identifier] [:created-by donors/identifier]
                                           [:creator-name :string] [:created-at :string] [:format format-type]
                                           [:row-count nonnegative] [:filter-schema-version [:int {:min 1}]]
                                           [:filters filters]]]]
                       [:total nonnegative] [:offset nonnegative] [:limit [:int {:min 1}]]])

(defn errors [schema input]
  (validation/errors schema input
                     {:bank-year "Podaj prawidłowy rok wpłaty."
                      :tax-year "Podaj prawidłowy rok podatkowy."
                      :format "Wybierz format CSV albo XLSX."
                      :preview-token "Odśwież podgląd listy wysyłkowej."}))
