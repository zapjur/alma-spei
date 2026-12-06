(ns alma-spei.common.contracts.correspondence
  (:require [alma-spei.common.contracts.donors :as donors]
            [alma-spei.common.validation :as validation]
            [clojure.string :as str]))

(def members
  [:and [:vector {:min 2 :max 100} donors/identifier]
   [:fn #(= (count %) (count (set (map str/lower-case %))))]])

(def group-input
  [:and
   [:map {:closed true}
    [:mailing-header [:and donors/required-text [:string {:max 500}]]]
    [:primary-donor-id donors/identifier]
    [:member-ids members]]
   [:fn #(contains? (set (map str/lower-case (:member-ids %)))
                    (str/lower-case (:primary-donor-id %)))]])

(def update-input
  [:and [:map {:closed true}
         [:version donors/version]
         [:mailing-header [:and donors/required-text [:string {:max 500}]]]
         [:primary-donor-id donors/identifier]
         [:member-ids members]]
   [:fn #(contains? (set (map str/lower-case (:member-ids %)))
                    (str/lower-case (:primary-donor-id %)))]])

(def version-input [:map {:closed true} [:version donors/version]])
(def group
  [:map {:closed true} [:id donors/identifier] [:version donors/version]
   [:mailing-header :string] [:primary-donor-id donors/identifier]
   [:is-active :boolean] [:member-ids [:vector donors/identifier]]])
(def field-messages {:mailing-header "Podaj nagłówek przesyłki (maksymalnie 500 znaków)."
                     :primary-donor-id "Wybierz głównego adresata z członków grupy."
                     :member-ids "Wybierz co najmniej dwóch różnych darczyńców."
                     :version "Odśwież dane grupy."})
(defn errors [schema input] (validation/errors schema input field-messages))
