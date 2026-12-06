(ns script.bench
  "Pure parsing/formatting helpers for the jolt bench task. No AWS I/O here --
  see script/bench_run.clj for the orchestration that calls these."
  (:require [clojure.string :as str]))

(def ^:private report-line-pattern
  (re-pattern (str "REPORT RequestId: \\S+\\s+"
                   "Duration: ([0-9.]+) ms\\s+"
                   "Billed Duration: ([0-9.]+) ms\\s+"
                   "Memory Size: ([0-9.]+) MB\\s+"
                   "Max Memory Used: ([0-9.]+) MB"
                   "(?:\\s+Init Duration: ([0-9.]+) ms)?")))

(defn parse-report-line
  "Parse a block of CloudWatch log text for its REPORT line, returning a map
  of numeric fields (ms/MB). Returns nil if no REPORT line is present.
  :init-duration-ms is present only on a cold-start sample. The pattern is a
  single ordered regex over the REPORT line's fixed field order (RequestId,
  Duration, Billed Duration, Memory Size, Max Memory Used, [Init Duration])
  rather than one regex per label -- searching for the bare label \"Duration\"
  on its own would also match inside \"Billed Duration\"/\"Init Duration\"."
  [text]
  (when-let [line (->> (str/split-lines text)
                       (filter #(str/starts-with? % "REPORT "))
                       first)]
    (when-let [[_ duration billed memsize maxused init] (re-find report-line-pattern line)]
      (cond-> {:duration-ms (Double/parseDouble duration)
               :billed-duration-ms (Double/parseDouble billed)
               :memory-size-mb (Double/parseDouble memsize)
               :max-memory-used-mb (Double/parseDouble maxused)}
        init (assoc :init-duration-ms (Double/parseDouble init))))))

(defn median
  "The median of a seq of numbers: the middle value, or the mean of the two
  middle values for an even count. nil for an empty seq."
  [xs]
  (let [v (vec (sort xs))
        n (count v)]
    (cond
      (zero? n) nil
      (odd? n) (nth v (quot n 2))
      :else (/ (+ (nth v (dec (quot n 2))) (nth v (quot n 2))) 2.0))))

(defn tier-sample
  "One bench run at one memory tier: the cold sample's REPORT map plus the
  warm samples' REPORT maps, reduced to the numbers the table shows."
  [tier cold warm]
  (let [durations (map :duration-ms warm)]
    {:tier tier
     :cold-init-ms (:init-duration-ms cold)
     :cold-duration-ms (:duration-ms cold)
     :warm-min-ms (apply min durations)
     :warm-median-ms (median durations)
     :warm-max-ms (apply max durations)
     :max-memory-used-mb (:max-memory-used-mb cold)}))

(defn summarize-runs
  "Fold several tier-sample maps for the same tier into one: medians across
  runs, plus the Cold Init and Max Memory ranges. Cold Init is the noisiest
  number Lambda reports, so its range sits beside the median. A run whose cold
  sample had no Init Duration is left out of the Cold Init figures."
  [samples]
  (let [inits (keep :cold-init-ms samples)
        mems (map :max-memory-used-mb samples)]
    {:tier (:tier (first samples))
     :runs (count samples)
     :cold-init-ms (median inits)
     :cold-init-min-ms (when (seq inits) (apply min inits))
     :cold-init-max-ms (when (seq inits) (apply max inits))
     :cold-duration-ms (median (map :cold-duration-ms samples))
     :warm-min-ms (apply min (map :warm-min-ms samples))
     :warm-median-ms (median (map :warm-median-ms samples))
     :warm-max-ms (apply max (map :warm-max-ms samples))
     :max-memory-used-mb (median mems)
     :max-memory-min-mb (apply min mems)
     :max-memory-max-mb (apply max mems)}))

(defn- ms [x] (if x (format "%.1f ms" x) "n/a"))

(defn- single-run-rows [row]
  [(row "Cold Init Duration" #(ms (:cold-init-ms %)))
   (row "Cold Duration" #(ms (:cold-duration-ms %)))
   (row "Warm Duration (min/median/max)"
        #(format "%.1f / %.1f / %.1f ms" (:warm-min-ms %) (:warm-median-ms %) (:warm-max-ms %)))
   (row "Max Memory Used" #(format "%.0f MB" (:max-memory-used-mb %)))])

(defn- multi-run-rows [row runs]
  [(row (str "Cold Init Duration (median of " runs ")") #(ms (:cold-init-ms %)))
   (row "Cold Init Duration (range)"
        #(if (:cold-init-min-ms %)
           (format "%.1f-%.1f ms" (:cold-init-min-ms %) (:cold-init-max-ms %))
           "n/a"))
   (row "Cold Duration (median)" #(ms (:cold-duration-ms %)))
   (row "Warm Duration (min / median of medians / max)"
        #(format "%.1f / %.1f / %.1f ms" (:warm-min-ms %) (:warm-median-ms %) (:warm-max-ms %)))
   (row "Max Memory Used"
        #(let [lo (Math/round (double (:max-memory-min-mb %)))
               hi (Math/round (double (:max-memory-max-mb %)))]
           (if (= lo hi) (str lo " MB") (str lo "-" hi " MB"))))])

(defn format-table
  "Render per-memory-tier bench results as a markdown table, one column per
  tier. `results` holds either tier-sample maps (one run) or summarize-runs
  maps; when :runs is above 1 the table shows medians and ranges."
  [results]
  (let [runs (or (:runs (first results)) 1)
        header (str "| Metric | " (str/join " | " (map #(str (:tier %) " MB") results)) " |")
        sep (str "|---|" (str/join "" (repeat (count results) "---|")))
        row (fn [label f] (str "| " label " | " (str/join " | " (map f results)) " |"))]
    (str/join "\n"
              (concat [header sep]
                      (if (> runs 1) (multi-run-rows row runs) (single-run-rows row))))))

(defn- group-thousands [n]
  (str/replace (str n) #"\B(?=(\d{3})+(?!\d))" ","))

(defn format-build-info
  "One line naming the build `jolt image` wrote to dist/build-info.edn."
  [{:keys [variant jolt-version chez-version chez-patches build-flags bootstrap-bytes]}]
  (str (case variant
         "web" "web variant (plumeria behind the Lambda Web Adapter), "
         "runtime" "runtime variant (Runtime API loop on jolt-lang/http-client), "
         "")
       "jolt " jolt-version
       ", Chez " chez-version (if (= "0" (str chez-patches)) " (stock)" " (patched)")
       ", joltc build " (if (str/blank? build-flags) "(no flags)" build-flags)
       ", bootstrap " (group-thousands bootstrap-bytes) " bytes"))
