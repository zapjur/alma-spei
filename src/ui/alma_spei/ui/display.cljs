(ns alma-spei.ui.display
  (:require [clojure.string :as str]))

(def session-ended "Sesja została zakończona. Zaloguj się ponownie.")

(defn calendar-date [value]
  (when-let [[_ year month day] (and value (re-matches #"([0-9]{4})-([0-9]{2})-([0-9]{2})" value))]
    (str day "." month "." year)))

(defn timestamp [value]
  (let [date (when value (js/Date. value))]
    (if (and date (not (js/isNaN (.getTime date))))
      (str (.toLocaleDateString date "pl-PL" #js {:day "2-digit" :month "2-digit" :year "numeric"})
           ", " (.toLocaleTimeString date "pl-PL"))
      "—")))

(defn amount [value]
  (when-let [[_ sign whole fraction] (and value (re-matches #"(-?)([0-9]+)(?:\.([0-9]+))?" value))]
    ;; Round decimal text directly so amounts beyond JavaScript's safe integer retain their digits.
    (let [digits (str whole (subs (str fraction "00") 0 2))
          rounded (if (and (> (count fraction) 2) (>= (js/parseInt (nth fraction 2) 10) 5))
                    (let [[_ prefix digit nines] (re-matches #"(.*)([0-8])(9*)" (str "0" digits))]
                      (str (str/replace-first prefix #"^0" "") (inc (js/parseInt digit 10))
                           (str/replace nines "9" "0")))
                    digits)
          split (- (count rounded) 2)]
      (str (when (re-find #"[1-9]" rounded) sign) (subs rounded 0 split) "," (subs rounded split)))))

(defn csv? [batch]
  (some-> (:original-filename batch) str/lower-case (str/ends-with? ".csv")))

(defn source-row [batch {:keys [worksheet-index row-number]}]
  (if (csv? batch)
    (str "Wiersz " row-number)
    (str "Arkusz " worksheet-index ", wiersz " row-number)))
