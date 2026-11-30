(ns alma-spei.ui.donors.location
  (:require [alma-spei.common.contracts.imports :as imports]
            [alma-spei.common.validation :as validation]
            [clojure.string :as str]
            [re-frame.core :as rf]))

(defn parse [hash]
  (when-let [[_ id] (re-matches #"#donors(?:/([0-9a-fA-F-]{36}))?" (or hash ""))]
    (when (or (nil? id) (validation/valid? imports/identifier id))
      {:id (some-> id str/lower-case)})))

(defn fragment [id] (str "#donors" (when id (str "/" id))))

(defn open! [id]
  (set! (.-hash js/location) (fragment id)))

(rf/reg-fx :donors/replace-location
           (fn [id] (.replaceState js/history nil "" (fragment id))))
