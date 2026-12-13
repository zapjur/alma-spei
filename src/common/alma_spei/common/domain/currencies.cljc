(ns alma-spei.common.domain.currencies)

(def values ["PLN" "EUR" "USD" "GBP" "CHF"])
(def allowed (set values))
(def schema (into [:enum] values))
