(ns script.bench-run
  "Orchestrates `jolt bench`: BENCH_RUNS times over, for each memory tier,
  force a fresh execution environment (a configuration update does this),
  measure one cold sample, then BENCH_WARM_SAMPLES back-to-back warm samples.
  Runs interleave the tiers (2048, 3008, 2048, 3008, ...) so a slow minute on
  AWS's side doesn't land on one tier only. Prints the build being measured
  and a table of medians and ranges. See docs/guide/cold-warm-boot.md.")

(load-file "script/bench.clj")
(load-file "script/localstack.clj")
(load-file "script/build_info.clj")

(require '[babashka.process :as p]
         '[cheshire.core :as json]
         '[clojure.string :as str])

(def function-name (or (System/getenv "LAMBDA_MVP_FUNCTION_NAME")
                       (script.build-info/default-function-name
                        (script.build-info/read-info))))

(def localstack-endpoint
  "Non-nil when LAMBDA_ENDPOINT_URL is set: every aws call below is redirected
   there (normally a LocalStack on localhost) with dummy credentials, so the
   same bench runs against a local emulator instead of a real account."
  (script.localstack/endpoint (System/getenv)))

(def memory-tiers
  (mapv #(Integer/parseInt (str/trim %))
        (str/split (or (System/getenv "BENCH_MEMORY_TIERS") "2048,3008") #",")))

(def warm-samples
  (Integer/parseInt (or (System/getenv "BENCH_WARM_SAMPLES") "5")))

(def runs
  "How many times to bench every tier. One Cold Init sample can't tell a jolt
  version change from whatever hardware AWS handed out that minute, so the
  default is three, the count the guide's comparison tables use."
  (Integer/parseInt (or (System/getenv "BENCH_RUNS") "3")))


(defn- sh [& args]
  (let [{:keys [exit out err]}
        (apply p/shell {:out :string :err :string :continue true
                        :extra-env (script.localstack/credentials-env
                                    (System/getenv) localstack-endpoint)}
               (script.localstack/with-endpoint args localstack-endpoint))]
    {:exit exit :out out :err err}))

(defn- die! [& msg]
  (binding [*out* *err*] (apply println "lambda-mvp-jlt:" msg))
  (System/exit 1))

(defn- require-aws-identity!
  "Fail fast with a clear message if the aws CLI has no usable
  credentials/region, rather than letting a later call fail obscurely."
  []
  (if localstack-endpoint
    (println "lambda-mvp-jlt: LAMBDA_ENDPOINT_URL set -- using" localstack-endpoint
             "; skipping the real-AWS identity check")
    (let [{:keys [exit err]} (sh "aws" "sts" "get-caller-identity" "--output" "json")]
      (when-not (zero? exit)
        (die! "aws CLI has no usable credentials/region."
              "Set AWS_PROFILE/AWS_REGION or run `aws configure`, then retry.\n"
              (str/trim (or err "")))))))

(defn- env-variables
  "The function's current environment variables, nil when it has none."
  []
  (let [{:keys [exit out err]} (sh "aws" "lambda" "get-function-configuration"
                                   "--function-name" function-name
                                   "--query" "Environment.Variables" "--output" "json")]
    (when-not (zero? exit) (die! "get-function-configuration failed:" err))
    (json/parse-string out)))

(defn- force-cold! [tier]
  ;; The memory size alone doesn't guarantee a fresh environment: with one
  ;; tier, or a first tier equal to the size `jolt deploy` set, nothing would
  ;; change. A new BENCH_NONCE value always does, since environment variables
  ;; are part of what a running sandbox was started with. The function's other
  ;; variables are kept.
  (let [{:keys [exit err]} (sh "aws" "lambda" "update-function-configuration"
                               "--function-name" function-name
                               "--memory-size" (str tier)
                               "--environment" (json/generate-string
                                                (script.build-info/with-nonce
                                                 (env-variables) (System/nanoTime))))]
    (when-not (zero? exit) (die! "update-function-configuration failed for" tier "MB:" err))
    (let [{:keys [exit err]} (sh "aws" "lambda" "wait" "function-updated" "--function-name" function-name)]
      (when-not (zero? exit) (die! "function did not reach Active state after resizing to" tier "MB:" err)))))

(defn- invoke-sample! []
  (let [out-file (str (System/getProperty "java.io.tmpdir")
                      "/lambda-mvp-jlt-bench-" (System/nanoTime) ".json")
        {:keys [exit out err]}
        (sh "aws" "lambda" "invoke"
            "--function-name" function-name
            "--payload" "{}"
            "--cli-binary-format" "raw-in-base64-out"
            "--log-type" "Tail"
            "--output" "json"
            out-file)]
    (when-not (zero? exit) (die! "invoke failed:" err))
    (let [response (json/parse-string out true)
          body (slurp out-file)]
      (.delete (java.io.File. out-file))
      (when (:FunctionError response)
        (die! "function invocation failed (FunctionError:" (:FunctionError response) "):" body))
      (script.bench/parse-report-line
       (String. (.decode (java.util.Base64/getDecoder) (:LogResult response)))))))

(defn- bench-tier [run tier]
  (println "lambda-mvp-jlt: run" (str run "/" runs) "--" tier "MB...")
  (force-cold! tier)
  (let [cold (invoke-sample!)]
    (when-not cold
      (die! "no REPORT line parsed for the" tier "MB cold sample"))
    (when-not (:init-duration-ms cold)
      (println "lambda-mvp-jlt: WARNING -- cold sample for" tier
               "MB has no Init Duration; the execution environment may not"
               "have been fresh (see docs/guide/cold-warm-boot.md)"))
    (let [warm (mapv (fn [_] (invoke-sample!)) (range warm-samples))]
      (when (some nil? warm)
        (die! "a warm sample for" tier "MB produced no parseable REPORT line"
              "(likely a transient invoke or log-delivery issue) -- rerun jolt bench"))
      (when (some :init-duration-ms warm)
        (println "lambda-mvp-jlt: WARNING -- a 'warm' sample for" tier
                 "MB unexpectedly showed Init Duration; the execution"
                 "environment may have been recycled mid-run (see"
                 "docs/guide/cold-warm-boot.md)"))
      (script.bench/tier-sample tier cold warm))))

(defn- print-build-info []
  (if-let [info (script.build-info/read-info)]
    (println "Build:" (script.bench/format-build-info info))
    (println "Build: unknown (no" script.build-info/path "-- rebuild with `jolt image`)"))
  (println "Function:" function-name)
  (println "That is the build in dist/, which is what the function runs if"
           "`jolt deploy` ran after the last `jolt image`."))

(defn run-bench! []
  (when-not (and (pos? runs) (pos? warm-samples))
    (die! "BENCH_RUNS and BENCH_WARM_SAMPLES must both be at least 1"))
  (require-aws-identity!)
  (let [samples (doall (for [run (range 1 (inc runs))
                             tier memory-tiers]
                         (bench-tier run tier)))
        results (mapv (fn [tier]
                        (let [mine (filter #(= tier (:tier %)) samples)]
                          (if (= 1 runs)
                            (first mine)
                            (script.bench/summarize-runs mine))))
                      memory-tiers)]
    (println)
    (print-build-info)
    (println (str runs " run(s) x " (count memory-tiers) " tier(s), "
                  warm-samples " warm sample(s) per run"))
    (println)
    (println (script.bench/format-table results))))

(run-bench!)
