(ns bench-test
  (:require [clojure.test :refer [deftest is run-tests]]))

(load-file "script/bench.clj")

(deftest parse-report-line-cold-sample
  (let [text (str "START RequestId: abc Version: $LATEST\n"
                  "REPORT RequestId: 3f6c1234-5678-90ab-cdef-1234567890ab\t"
                  "Duration: 16.10 ms\tBilled Duration: 937 ms\t"
                  "Memory Size: 256 MB\tMax Memory Used: 234 MB\t"
                  "Init Duration: 920.00 ms\n"
                  "END RequestId: abc")]
    (is (= {:duration-ms 16.1
            :billed-duration-ms 937.0
            :memory-size-mb 256.0
            :max-memory-used-mb 234.0
            :init-duration-ms 920.0}
           (script.bench/parse-report-line text)))))

(deftest parse-report-line-warm-sample-has-no-init-duration
  (let [text (str "REPORT RequestId: 3f6c1234-5678-90ab-cdef-1234567890ab "
                  "Duration: 4.60 ms Billed Duration: 5 ms "
                  "Memory Size: 512 MB Max Memory Used: 237 MB")]
    (is (= {:duration-ms 4.6
            :billed-duration-ms 5.0
            :memory-size-mb 512.0
            :max-memory-used-mb 237.0}
           (script.bench/parse-report-line text)))
    (is (nil? (:init-duration-ms (script.bench/parse-report-line text))))))

(deftest parse-report-line-no-report-line-returns-nil
  (is (nil? (script.bench/parse-report-line "some unrelated log line\nanother one"))))

(deftest format-table-renders-markdown-rows
  (let [table (script.bench/format-table
               [{:tier 256 :cold-init-ms 920.0 :cold-duration-ms 16.1
                 :warm-min-ms 3.2 :warm-median-ms 3.8 :warm-max-ms 4.6
                 :max-memory-used-mb 234.0}
                {:tier 512 :cold-init-ms 1339.0 :cold-duration-ms 5.1
                 :warm-min-ms 4.9 :warm-median-ms 5.0 :warm-max-ms 5.2
                 :max-memory-used-mb 237.0}])]
    (is (= (str "| Metric | 256 MB | 512 MB |\n"
                "|---|---|---|\n"
                "| Cold Init Duration | 920.0 ms | 1339.0 ms |\n"
                "| Cold Duration | 16.1 ms | 5.1 ms |\n"
                "| Warm Duration (min/median/max) | 3.2 / 3.8 / 4.6 ms | 4.9 / 5.0 / 5.2 ms |\n"
                "| Max Memory Used | 234 MB | 237 MB |")
           table))))

(deftest format-table-shows-n-a-when-cold-init-missing
  (let [table (script.bench/format-table
               [{:tier 256 :cold-init-ms nil :cold-duration-ms 16.1
                 :warm-min-ms 3.2 :warm-median-ms 3.8 :warm-max-ms 4.6
                 :max-memory-used-mb 234.0}])]
    (is (re-find #"\| Cold Init Duration \| n/a \|" table))))

(deftest median-odd-even-and-empty
  (is (= 2.0 (script.bench/median [3.0 1.0 2.0])))
  (is (= 2.5 (script.bench/median [4.0 1.0 3.0 2.0])))
  (is (nil? (script.bench/median []))))

(deftest tier-sample-aggregates-one-run
  (is (= {:tier 2048 :cold-init-ms 320.0 :cold-duration-ms 2.0
          :warm-min-ms 1.6 :warm-median-ms 1.75 :warm-max-ms 1.9
          :max-memory-used-mb 77.0}
         (script.bench/tier-sample
          2048
          {:duration-ms 2.0 :init-duration-ms 320.0 :max-memory-used-mb 77.0}
          [{:duration-ms 1.9} {:duration-ms 1.6} {:duration-ms 1.8} {:duration-ms 1.7}]))))

(deftest summarize-runs-takes-medians-and-ranges
  (let [s (script.bench/summarize-runs
           [{:tier 2048 :cold-init-ms 400.0 :cold-duration-ms 2.0
             :warm-min-ms 1.5 :warm-median-ms 1.7 :warm-max-ms 2.5 :max-memory-used-mb 78.0}
            {:tier 2048 :cold-init-ms 300.0 :cold-duration-ms 1.8
             :warm-min-ms 1.6 :warm-median-ms 1.8 :warm-max-ms 1.9 :max-memory-used-mb 77.0}
            {:tier 2048 :cold-init-ms nil :cold-duration-ms 2.2
             :warm-min-ms 1.4 :warm-median-ms 1.6 :warm-max-ms 2.0 :max-memory-used-mb 77.0}])]
    (is (= {:tier 2048 :runs 3
            :cold-init-ms 350.0 :cold-init-min-ms 300.0 :cold-init-max-ms 400.0
            :cold-duration-ms 2.0
            :warm-min-ms 1.4 :warm-median-ms 1.7 :warm-max-ms 2.5
            :max-memory-used-mb 77.0 :max-memory-min-mb 77.0 :max-memory-max-mb 78.0}
           s))))

(deftest format-table-multi-run-shows-median-and-range
  (let [table (script.bench/format-table
               [{:tier 2048 :runs 3
                 :cold-init-ms 350.0 :cold-init-min-ms 300.0 :cold-init-max-ms 400.0
                 :cold-duration-ms 2.0
                 :warm-min-ms 1.4 :warm-median-ms 1.7 :warm-max-ms 2.5
                 :max-memory-used-mb 77.0 :max-memory-min-mb 77.0 :max-memory-max-mb 78.0}
                {:tier 3008 :runs 3
                 :cold-init-ms nil :cold-init-min-ms nil :cold-init-max-ms nil
                 :cold-duration-ms 1.9
                 :warm-min-ms 1.5 :warm-median-ms 1.6 :warm-max-ms 1.8
                 :max-memory-used-mb 77.0 :max-memory-min-mb 77.0 :max-memory-max-mb 77.0}])]
    (is (= (str "| Metric | 2048 MB | 3008 MB |\n"
                "|---|---|---|\n"
                "| Cold Init Duration (median of 3) | 350.0 ms | n/a |\n"
                "| Cold Init Duration (range) | 300.0-400.0 ms | n/a |\n"
                "| Cold Duration (median) | 2.0 ms | 1.9 ms |\n"
                "| Warm Duration (min / median of medians / max) | 1.4 / 1.7 / 2.5 ms | 1.5 / 1.6 / 1.8 ms |\n"
                "| Max Memory Used | 77-78 MB | 77 MB |")
           table))))

(deftest format-build-info-describes-the-build
  (is (= "jolt 0.8.33, Chez 10.4.1 (patched), joltc build --closed-world --opt, bootstrap 13,042,126 bytes"
         (script.bench/format-build-info
          {:jolt-version "0.8.33" :chez-version "10.4.1" :chez-patches "1"
           :build-flags "--closed-world --opt" :bootstrap-bytes 13042126})))
  (is (= "jolt 0.8.27, Chez 10.4.1 (stock), joltc build (no flags), bootstrap 20,578,056 bytes"
         (script.bench/format-build-info
          {:jolt-version "0.8.27" :chez-version "10.4.1" :chez-patches "0"
           :build-flags "" :bootstrap-bytes 20578056})))
  (is (= (str "web variant (plumeria behind the Lambda Web Adapter), jolt 0.8.33, "
              "Chez 10.4.1 (patched), joltc build --closed-world --opt, bootstrap 14,843,671 bytes")
         (script.bench/format-build-info
          {:variant "web" :jolt-version "0.8.33" :chez-version "10.4.1" :chez-patches "1"
           :build-flags "--closed-world --opt" :bootstrap-bytes 14843671}))))

(let [{:keys [fail error]} (run-tests 'bench-test)]
  (System/exit (if (zero? (+ fail error)) 0 1)))
