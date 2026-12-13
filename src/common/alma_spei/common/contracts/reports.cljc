(ns alma-spei.common.contracts.reports
  (:require [alma-spei.common.contracts.imports :as imports]
            [alma-spei.common.contracts.source-rows :as source-rows]
            [alma-spei.common.validation :as validation]))

(defn parse-number [s]
  #?(:clj (Long/parseLong s) :cljs (js/parseInt s 10)))

(defn leap-year? [year]
  (and (zero? (mod year 4)) (or (not (zero? (mod year 100))) (zero? (mod year 400)))))

(defn calendar-date? [value]
  (boolean
   (when (string? value)
     (when-let [[_ y m d] (re-matches #"([0-9]{4})-([0-9]{2})-([0-9]{2})" value)]
       (let [year (parse-number y) month (parse-number m) day (parse-number d)
             days (if (<= 1 month 12)
                    (nth [31 (if (leap-year? year) 29 28) 31 30 31 30 31 31 30 31 30 31] (dec month)) 0)]
         (and (pos? year) (<= 1 day days)))))))

(def calendar-date [:fn calendar-date?])
(def year [:int {:min 1 :max 9999}])

(def date-range
  [:and [:map {:closed true} [:kind [:= "date-range"]] [:from calendar-date] [:to calendar-date]]
   [:fn #(not (pos? (compare (:from %) (:to %))))]])
(def tax-year [:map {:closed true} [:kind [:= "tax-year"]] [:year year]])
(def period [:multi {:dispatch :kind} ["date-range" date-range] ["tax-year" tax-year]])

;; Decimal strings are validated lexically; no binary floating-point conversion.
(def minimum-amount [:re #"^(?:0|[1-9][0-9]{0,15})(?:\.[0-9]{1,4})?$"])
(def payment-amount [:re #"^-?[0-9]{1,16}\.[0-9]{4}$"])
(def currency [:re #"^[A-Z]{3}$"])
(def filters
  [:map {:closed true}
   [:period period]
   [:minimum-amount {:optional true} minimum-amount]
   [:tax-evidence {:optional true} [:enum "all" "evidenced" "unknown"]]
   [:donor-status {:optional true} [:enum "all" "active" "archived"]]])

(def source-locator
  [:map {:closed true} [:batch-id imports/identifier]
   [:worksheet-index imports/positive-integer] [:row-number imports/positive-integer]])

(def payment-row
  [:map {:closed true} [:kind [:= "payment"]] [:payment-id imports/identifier]
   [:donor-id imports/identifier] [:received-on calendar-date] [:amount payment-amount]
   [:currency currency] [:provenance [:maybe source-locator]]])

;; Source amounts and historical values are observations, not allocated payments.
(def tax-source-row
  [:map {:closed true} [:kind [:= "tax-source"]] [:provenance source-locator]
   [:source-amount [:maybe source-rows/decimal-text]]
   [:taxpayer-presence [:enum "present" "absent" "unknown"]]
   [:spouse-presence [:enum "present" "absent" "unknown"]]])

(def tax-evidence-row
  [:map {:closed true} [:kind [:= "tax-evidence"]] [:provenance source-locator]
   [:donor-id [:maybe imports/identifier]] [:subject-role [:enum "taxpayer" "spouse"]]
   [:tax-year [:maybe year]]])

(def historical-row
  [:map {:closed true} [:kind [:= "historical-observation"]] [:provenance source-locator]
   [:column-index [:int {:min 1 :max 16384}]] [:value [:string {:min 1 :max 32767}]]
   [:source-value-type [:enum "text" "number" "boolean"]]
   [:year [:maybe year]] [:month [:maybe [:int {:min 1 :max 12}]]]])

(def report-row
  [:multi {:dispatch :kind}
   ["payment" payment-row] ["tax-source" tax-source-row] ["tax-evidence" tax-evidence-row]
   ["historical-observation" historical-row]])

(def messages
  {:period "Wybierz prawidłowy okres lub rok podatkowy."
   :minimum-amount "Podaj kwotę jako liczbę dziesiętną z kropką, z maksymalnie czterema miejscami po przecinku."
   :tax-evidence "Wybierz prawidłowy status identyfikacji podatkowej."
   :donor-status "Wybierz prawidłowy status darczyńcy."})

(defn errors [schema input] (validation/errors schema input messages))
