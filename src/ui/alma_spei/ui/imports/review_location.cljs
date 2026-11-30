(ns alma-spei.ui.imports.review-location
  (:require [alma-spei.common.contracts.imports :as imports]
            [alma-spei.common.validation :as validation]
            [clojure.string :as str]))

(defn parse [hash]
  (if (= hash "#review") {:offset 0}
      (when-let [[_ id offset worksheet row] (re-matches #"#review/([0-9a-fA-F-]{36})(?:/([0-9]{1,5})(?:/exception/([1-9][0-9]{0,6})/([1-9][0-9]{0,6}))?)?" (or hash ""))]
        (when (validation/valid? imports/identifier id)
          (cond-> {:batch-id (str/lower-case id) :offset (if offset (js/parseInt offset 10) 0)}
            row (assoc :exception {:worksheet (js/parseInt worksheet 10) :row (js/parseInt row 10)}))))))
(defn fragment [{:keys [batch-id offset exception]}]
  (str "#review" (when batch-id (str "/" batch-id "/" (or offset 0)))
       (when exception (str "/exception/" (:worksheet exception) "/" (:row exception)))))
(defn write! [route] (.replaceState js/history nil "" (fragment route)))
(defn open! [route] (set! (.-hash js/location) (fragment route)))
(defn clear! []
  (when (parse (.-hash js/location))
    (.replaceState js/history nil "" (str (.-pathname js/location) (.-search js/location)))))
