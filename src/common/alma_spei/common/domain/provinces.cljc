(ns alma-spei.common.domain.provinces
  (:require [clojure.string :as str]))

(def values
  ["dolnośląskie" "kujawsko-pomorskie" "lubelskie" "lubuskie"
   "łódzkie" "małopolskie" "mazowieckie" "opolskie"
   "podkarpackie" "podlaskie" "pomorskie" "śląskie"
   "świętokrzyskie" "warmińsko-mazurskie" "wielkopolskie" "zachodniopomorskie"])

(def allowed (set values))

(defn ascii-key [value]
  (-> value str/lower-case
      (str/escape {\ą "a" \ć "c" \ę "e" \ł "l" \ń "n" \ó "o" \ś "s" \ź "z" \ż "z"})))

(def by-ascii (into {} (map (juxt ascii-key identity)) values))

(defn normalize-source [value]
  (get by-ascii (ascii-key value)))
