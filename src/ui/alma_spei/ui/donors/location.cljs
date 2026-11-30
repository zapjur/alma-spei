(ns alma-spei.ui.donors.location
  (:require [alma-spei.common.contracts.imports :as imports]
            [alma-spei.common.validation :as validation]
            [clojure.string :as str]))

(defn parse [hash]
  (when-let [[_ id] (re-matches #"#donors(?:/([0-9a-fA-F-]{36}))?" (or hash ""))]
    (when (or (nil? id) (validation/valid? imports/identifier id))
      {:id (some-> id str/lower-case)})))

(defn open! [id]
  (set! (.-hash js/location) (str "#donors" (when id (str "/" id)))))
