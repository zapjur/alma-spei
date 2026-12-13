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
(def group-response [:map {:closed true} [:group group]])
(def donor-group-response
  [:map {:closed true} [:group [:maybe group]] [:members [:vector donors/donor]]])
(def suggestions-query
  [:map {:closed true} [:limit {:optional true} [:int {:min 1 :max 100}]]
   [:cursor {:optional true} donors/identifier]])
(def suggestions-response
  [:map {:closed true} [:donors [:vector donors/donor]] [:next-cursor [:maybe donors/identifier]]])
(def field-messages {:mailing-header "Podaj nagłówek przesyłki (maksymalnie 500 znaków)."
                     :primary-donor-id "Wybierz głównego adresata z członków grupy."
                     :member-ids "Wybierz co najmniej dwóch różnych darczyńców."
                     :version "Odśwież dane grupy."
                     :limit "Liczba wyników musi wynosić od 1 do 100."
                     :cursor "Nieprawidłowa pozycja na liście podpowiedzi."})
(defn errors [schema input]
  (let [errors (validation/errors schema input field-messages)
        primary (:primary-donor-id input)
        selected (:member-ids input)
        missing-primary? (and (or (identical? schema group-input) (identical? schema update-input))
                              (validation/valid? donors/identifier primary)
                              (validation/valid? members selected)
                              (not (contains? (set (map str/lower-case selected)) (str/lower-case primary))))]
    (if missing-primary?
      (mapv (fn [error]
              (if (and (= [] (:field error)) (= :invalid (:code error)))
                {:field [:primary-donor-id] :code :invalid :message (:primary-donor-id field-messages)}
                error)) errors)
      errors)))
